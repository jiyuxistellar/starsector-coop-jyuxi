package coop.career;

import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketConditionAPI;
import com.fs.starfarer.api.combat.MutableStatWithTempMods;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathCells;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathCellsIntel;
import com.fs.starfarer.api.impl.campaign.intel.bases.PirateActivity;
import com.fs.starfarer.api.impl.campaign.intel.bases.PirateBaseIntel;
import exerelin.campaign.CovertOpsManager;
import exerelin.campaign.CovertOpsManager.CovertActionResult;
import exerelin.campaign.intel.agents.CovertActionIntel;
import exerelin.campaign.intel.agents.CounterInsurgency;
import exerelin.campaign.intel.agents.DestroyCommodityStocks;
import exerelin.campaign.intel.agents.DestabilizeMarket;
import exerelin.campaign.intel.agents.FindPirateBase;
import exerelin.campaign.intel.agents.InfiltrateCell;
import exerelin.campaign.intel.agents.InstigateRebellion;
import exerelin.campaign.intel.agents.RecruitAgent;
import exerelin.campaign.intel.agents.SabotageIndustry;
import exerelin.campaign.intel.rebellion.RebellionCreator;
import exerelin.campaign.intel.rebellion.RebellionIntel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import static coop.career.NativeContactProductionLifecycleTest.field;
import static coop.career.NexAgentLifecycleTest.*;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexAgentCovertActionsTest {
    @Test void twoEmployersReachNativeSabotageStockAndUnrestOutcomesWithSeparateFees() throws Exception {
        try (var f=new NexAgentOfflineFixture()) {
            var otherSystem=f.world.system("other-system");
            var primary=f.world.port("primary",Factions.TRITACHYON,true);
            var secondary=f.world.port("secondary",Factions.DIKTAT,4,true,otherSystem);
            var works=industry(f,primary,"works");
            var otherWorks=industry(f,secondary,"works");
            var stocks=commodity(f,primary,Commodities.SUPPLIES);
            var otherStocks=commodity(f,secondary,Commodities.SUPPLIES);
            f.assign("A",primary);
            f.assign("B",secondary);
            f.credits("A",1_000_000);
            f.credits("B",1_000_000);
            var a=hire(f,"A");
            var b=hire(f,"B");
            int paidA=start(f,"A",label -> label.equals("瘫痪works"));
            int paidB=start(f,"B",label -> label.equals("瘫痪works"));
            var first=assertInstanceOf(SabotageIndustry.class,a.active());
            var second=assertInstanceOf(SabotageIndustry.class,b.active());
            assertSame(primary,first.getMarket());
            assertSame(secondary,second.getMarket());
            assertEquals(CovertActionResult.SUCCESS,resolve(first,true));
            assertEquals(CovertActionResult.FAILURE,resolve(second,false));
            f.roster.advance();
            assertTrue(works.getDisruptedDays()>0);
            assertEquals(0,otherWorks.getDisruptedDays());
            assertNull(a.active());
            assertNull(b.active());
            assertEquals(1_000_000-8_000-paidB,f.credits("B"));

            paidA+=start(f,"A",label -> label.equals("破坏supplies库存"));
            var stockJob=assertInstanceOf(DestroyCommodityStocks.class,a.active());
            assertEquals(CovertActionResult.SUCCESS,resolve(stockJob,true));
            f.reload();
            f.roster.advance();
            assertTrue(stocks.getAvailable()<10);
            assertEquals(10,otherStocks.getAvailable());
            paidA+=start(f,"A",label -> label.startsWith("扰乱primary"));
            var unrest=assertInstanceOf(DestabilizeMarket.class,a.active());
            assertEquals(CovertActionResult.SUCCESS,resolve(unrest,true));
            f.roster.advance();
            assertEquals(2,f.world.unrest.get(primary).getPenalty());
            assertEquals(0,f.world.unrest.get(secondary).getPenalty());
            assertTrue(f.world.alerts.get(primary).getAlertLevel()>0);
            assertEquals(1_000_000-8_000-paidA,f.credits("A"));
            assertTrue(f.world.book.pending("A").isEmpty());
            assertTrue(f.world.book.pending("B").isEmpty());
        }
    }

    @Test void changedGovernmentCannotBeSabotagedByTheOriginalPaidAction() throws Exception {
        try (var f=new NexAgentOfflineFixture()) {
            var port=f.world.port("contested",Factions.TRITACHYON,true);
            var plant=industry(f,port,"industry");
            f.assign("A",port);
            var a=hire(f,"A");
            var charged=start(f,"A",label -> label.equals("瘫痪industry"));
            var action=assertInstanceOf(SabotageIndustry.class,a.active());
            f.world.marketOwners.put(port,Factions.DIKTAT);
            // The native script reaches its final tick before the career controller runs again.
            assertEquals(CovertActionResult.FAILURE,resolve(action,true));
            assertEquals(0,plant.getDisruptedDays());
            f.reload();
            f.roster.advance();
            var refund=pending(f,"A","agent.refund.");
            assertEquals(charged,refund.quantity());
            assertTrue(f.world.book.pending("B").isEmpty());
            f.acknowledge("A",refund);
            assertEquals("APPLIED",f.apply("A",refund));
            f.roster.advance();
            assertEquals(92_000,f.credits("A"));
        }
    }

    @Test void aWarehouseOrderRefundsAfterTransferWhileAnotherOwnersIndustryOrderFinishes() throws Exception {
        try (var f = new NexAgentOfflineFixture()) {
            var stockPort = f.world.port("stock-port", Factions.TRITACHYON, true);
            var worksPort = f.world.port("works-port", Factions.DIKTAT, 4, true, f.world.system("works-system"));
            var stock = commodity(f, stockPort, Commodities.SUPPLIES);
            var works = industry(f, worksPort, "shipworks");
            f.assign("A", stockPort);
            f.assign("B", worksPort);
            var a = hire(f, "A");
            var b = hire(f, "B");
            int initialStockFee = start(f, "A", label -> label.equals("破坏supplies库存"));
            int worksFee = start(f, "B", label -> label.equals("瘫痪shipworks"));
            var sabotage = assertInstanceOf(DestroyCommodityStocks.class, a.active());
            var disruption = assertInstanceOf(SabotageIndustry.class, b.active());
            f.world.marketOwners.put(stockPort, Factions.DIKTAT);
            f.reload();
            assertEquals(CovertActionResult.FAILURE, resolve(sabotage, true));
            assertEquals(CovertActionResult.SUCCESS, resolve(disruption, true));
            f.roster.advance();
            var refund = pending(f, "A", "agent.refund.");
            assertEquals(initialStockFee, refund.quantity());
            f.acknowledge("A", refund);
            f.roster.advance();
            assertTrue(f.world.book.pending("B").isEmpty());
            assertEquals(92_000, f.credits("A"));
            assertEquals(92_000 - worksFee, f.credits("B"));
            assertTrue(works.getDisruptedDays() > 0);
            assertEquals(10, stock.getAvailable());

            f.world.marketOwners.put(stockPort, Factions.TRITACHYON);
            int newFee = start(f, "A", label -> label.equals("破坏supplies库存"));
            assertEquals(CovertActionResult.FAILURE, resolve(assertInstanceOf(DestroyCommodityStocks.class, a.active()), false));
            f.reload();
            f.roster.advance();
            assertEquals(10, stock.getAvailable());
            assertEquals(92_000 - newFee, f.credits("A"));
            assertTrue(f.world.book.pending("A").isEmpty());
        }
    }

    @Test void aFreelanceAgentCreatesTheOriginalRebellionAndAnotherSeatSuppressesIt() throws Exception {
        try (var f=new NexAgentOfflineFixture()) {
            var port=f.world.port("restive",Factions.TRITACHYON,true);
            for (String item:List.of(Commodities.MARINES,Commodities.HAND_WEAPONS,Commodities.SUPPLIES)) commodity(f,port,item);
            f.world.stabilityValues.put(port,3f);
            port.getMemoryWithoutUpdate().set(RebellionCreator.MEMORY_KEY_REBELLION_POINTS,100f);
            CareerBoard.table(f.world.save,"commissions").remove("A");
            CareerBoard.table(f.world.save,"commissions").put("B",json(Map.of("faction",Factions.TRITACHYON)));
            f.assign("A",port);
            f.assign("B",port);
            f.credits("A",1_000_000);
            f.credits("B",1_000_000);
            var a=hire(f,"A");
            var b=hire(f,"B");
            int rebelFee=start(f,"A",label -> label.equals("煽动叛乱"));
            assertEquals(CovertActionResult.FAILURE, resolve(assertInstanceOf(InstigateRebellion.class, a.active()), false));
            f.roster.advance();
            assertNull(RebellionIntel.getOngoingEvent(port));
            rebelFee += start(f, "A", label -> label.equals("煽动叛乱"));
            rebelFee -= withdrawAtStart(f, "A", assertInstanceOf(InstigateRebellion.class, a.active()));
            assertNull(RebellionIntel.getOngoingEvent(port));
            rebelFee += start(f, "A", label -> label.equals("煽动叛乱"));
            var instigate=assertInstanceOf(InstigateRebellion.class,a.active());
            assertEquals(CovertActionResult.SUCCESS,resolve(instigate,true));
            f.roster.advance();
            var event=RebellionIntel.getOngoingEvent(port);
            assertNotNull(event);
            assertSame(f.world.factions.get(Factions.PLAYER),event.getRebelFaction());
            assertSame(port.getFaction(),event.getGovtFaction());
            assertTrue(event.getStabilityPenalty()>0);
            float strength=event.getRebelStrength();
            int counterFee=start(f,"B",label -> label.equals("镇压叛乱"));
            assertEquals(CovertActionResult.FAILURE, resolve(assertInstanceOf(CounterInsurgency.class, b.active()), false));
            f.roster.advance();
            assertEquals(strength, event.getRebelStrength());
            counterFee += start(f, "B", label -> label.equals("镇压叛乱"));
            counterFee -= withdrawAtStart(f, "B", assertInstanceOf(CounterInsurgency.class, b.active()));
            assertEquals(strength, event.getRebelStrength());
            counterFee += start(f, "B", label -> label.equals("镇压叛乱"));
            assertEquals(CovertActionResult.SUCCESS,resolve(assertInstanceOf(CounterInsurgency.class,b.active()),true));
            f.reload();
            f.roster.advance();
            assertSame(event,RebellionIntel.getOngoingEvent(port));
            assertTrue(event.getRebelStrength()<strength);
            assertEquals(1_000_000-8_000-rebelFee,f.credits("A"));
            assertEquals(1_000_000-8_000-counterFee,f.credits("B"));

            var audience = new NexPublicCampaignIntel(f.world.sector,"H");
            event.setPlayerVisibleTimestamp(f.world.time);
            audience.refresh();
            var start = audience.cards("B").stream().filter(c -> port.getId().equals(c.target())).findFirst().orElseThrow();
            assertEquals("已公开",start.state());
            assertTrue(start.choices().isEmpty());
            var journal = new coop.compat.CoopNexEventJournal(f.world.save,true);
            var capture = new coop.compat.CoopNexTerminalCapture();
            capture.capture(f.world.sector,journal);
            event.endEvent(RebellionIntel.RebellionResult.GOVERNMENT_VICTORY);
            audience = new NexPublicCampaignIntel(f.world.sector,"H");
            audience.refresh();
            var result = audience.cards("B").stream().filter(c -> start.id().equals(c.id())).findFirst().orElseThrow();
            assertEquals("政府镇压叛乱",result.state());
            event.endImmediately();
            f.world.intel.remove(event);
            journal = new coop.compat.CoopNexEventJournal(f.world.save,true);
            capture.capture(f.world.sector,journal);
            assertTrue(journal.events().stream().anyMatch(e -> "REBELLION".equals(e.domain()) && "GOVERNMENT_VICTORY".equals(e.result())));
            var late = new coop.compat.CoopNexEventJournal(new java.util.LinkedHashMap<>(),false);
            late.receive(journal.page(0));
            assertEquals(journal.events(),late.events());
        }
    }

    @Test void failedAndCancelledUnrestLeaveOnlyTheOtherOwnersCompletedActionAfterTheMonthTurns() throws Exception {
        try (var f = new NexAgentOfflineFixture()) {
            var first = f.world.port("unrest-a", Factions.TRITACHYON, true);
            var second = f.world.port("unrest-b", Factions.DIKTAT, 4, true, f.world.system("unrest-system"));
            f.assign("A", first);
            f.assign("B", second);
            var a = hire(f, "A");
            var b = hire(f, "B");
            int failedFee = start(f, "A", label -> label.startsWith("扰乱unrest-a"));
            assertEquals(CovertActionResult.FAILURE, resolve(assertInstanceOf(DestabilizeMarket.class, a.active()), false));
            f.roster.advance();
            assertEquals(0, f.world.unrest.get(first).getPenalty());

            int cancelledFee = start(f, "A", label -> label.startsWith("扰乱unrest-a"));
            var withdrawn = assertInstanceOf(DestabilizeMarket.class, a.active());
            int nativeRefund = withdrawn.getAbortRefund();
            int completedFee = start(f, "B", label -> label.startsWith("扰乱unrest-b"));
            var cancel = card(f, "A", "CANCEL");
            assertEquals("此人无法操作", f.roster.execute("B", cancel, "CANCEL"));
            assertEquals("已提交本人撤单请求", f.roster.execute("A", cancel, "CANCEL"));
            f.disconnect("A");
            f.reload();
            f.roster.advance();
            f.roster.advance();
            var refund = pending(f, "A", "agent.refund.");
            assertEquals(nativeRefund, refund.quantity());
            f.present("A");
            f.acknowledge("A", refund);
            assertEquals(CovertActionResult.SUCCESS, resolve(assertInstanceOf(DestabilizeMarket.class, b.active()), true));
            assertNull(a.active());

            f.world.month++;
            f.world.time += 30;
            f.reload();
            f.roster.advance();
            var wageA = pending(f, "A", "agent.wage.");
            var wageB = pending(f, "B", "agent.wage.");
            f.acknowledge("A", wageA);
            f.acknowledge("B", wageB);
            f.roster.advance();
            assertEquals(92_000 - failedFee - cancelledFee + nativeRefund + wageA.quantity(), f.credits("A"));
            assertEquals(92_000 - completedFee + wageB.quantity(), f.credits("B"));
            assertEquals(0, f.world.unrest.get(first).getPenalty());
            assertEquals(2, f.world.unrest.get(second).getPenalty());
            assertTrue(f.world.book.pending("A").isEmpty());
            assertTrue(f.world.book.pending("B").isEmpty());
        }
    }

    private static int withdrawAtStart(NexAgentOfflineFixture fixture, String owner, CovertActionIntel action) {
        int originalRefund = action.getAbortRefund();
        assertEquals("已提交本人撤单请求", fixture.roster.execute(owner, card(fixture, owner, "CANCEL"), "CANCEL"));
        fixture.roster.advance();
        fixture.roster.advance();
        var refund = pending(fixture, owner, "agent.refund.");
        assertEquals(originalRefund, refund.quantity());
        fixture.acknowledge(owner, refund);
        fixture.roster.advance();
        assertNull(((NexAgentRoster.Personal) action.getAgent()).active());
        return originalRefund;
    }

    @Test void nativeCellReconAndRecruitWriteOnlyTheOriginalTargetsAndEmployer() throws Exception {
        try (var f=new NexAgentOfflineFixture()) {
            var aPort=f.world.port("private-colony",Factions.PLAYER,true);
            var bPort=f.world.port("other-colony",Factions.PLAYER,4,true,f.world.system("b-colony-system"));
            var aCell=cell(f,aPort);
            var bCell=cell(f,bPort);
            var aBase=base(f,aPort,"a-hidden-base");
            var bBase=base(f,bPort,"b-hidden-base");
            f.assign("A",aPort);
            f.assign("B",bPort);
            var a=hire(f,"A");
            var b=hire(f,"B");
            int paid=start(f,"A",label -> label.equals("渗透左径细胞"));
            var raid=assertInstanceOf(InfiltrateCell.class,a.active());
            assertEquals(CovertActionResult.SUCCESS,resolve(raid,true));
            f.roster.advance();
            assertTrue(aCell.isSleeper());
            assertTrue(aCell.getSleeperTimeout()>0);
            assertFalse(bCell.isSleeper());
            paid+=start(f,"A",label -> label.equals("侦查海盗基地"));
            var recon=assertInstanceOf(FindPirateBase.class,a.active());
            assertFalse(aBase.isPlayerVisible());
            assertEquals(CovertActionResult.SUCCESS,recon.execute());
            f.roster.advance();
            assertTrue(aBase.isPlayerVisible());
            assertFalse(bBase.isPlayerVisible());
            a.gainXP(20_000);
            paid+=start(f,"A",label -> label.startsWith("招募特工 ·"));
            var recruit=assertInstanceOf(RecruitAgent.class,a.active());
            assertEquals(CovertActionResult.SUCCESS,recruit.execute());
            f.reload();
            f.roster.advance();
            f.roster.advance();
            assertEquals(2,f.agents().values().stream().filter(agent -> "A".equals(agent.owner)).count());
            assertSame(b,agent(f,"B"));
            assertTrue(f.agents().values().stream().anyMatch(agent -> agent!=a && "A".equals(agent.owner) && agent.getMarket()==aPort));
            assertTrue(CovertOpsManager.getManager().getAgents().isEmpty());
            assertEquals(92_000-paid,f.credits("A"));
            assertEquals(92_000,f.credits("B"));
        }
    }

    @Test void anAutomaticPatrolRefundsIfAnotherOwnersAgentAlreadySuppressesTheOriginalCell() throws Exception {
        try (var f = new NexAgentOfflineFixture()) {
            var colony = f.world.port("watch-colony", Factions.PLAYER, true);
            var hiringPort = f.world.port("hire-port", Factions.TRITACHYON, 4, true, f.world.system("hire-system"));
            var originalCell = cell(f, colony);
            f.assign("A", colony);
            f.assign("B", hiringPort);
            var a = hire(f, "A");
            var b = hire(f, "B");
            b.setMarket(colony);
            NexSpecialForcesNavigationTest.publishProfile("A", f.credits("A"));
            assertEquals("已开启本人特工自动巡查", f.roster.execute("A", card(f, "A", "HUNT"), "HUNT"));
            f.roster.advance();
            f.roster.advance();
            var reservedFee = pending(f, "A", "agent.fee.");
            assertNull(a.active());
            assertFalse(originalCell.isSleeper());

            int bFee = start(f, "B", label -> label.equals("渗透左径细胞"));
            assertEquals(CovertActionResult.SUCCESS, resolve(assertInstanceOf(InfiltrateCell.class, b.active()), true));
            assertTrue(originalCell.isSleeper());
            f.acknowledge("A", reservedFee);
            f.disconnect("A");
            f.reload();
            f.roster.advance();
            f.roster.advance();
            var refund = pending(f, "A", "agent.refund.");
            assertEquals(-reservedFee.quantity(), refund.quantity());
            assertEquals("REFUSED", f.apply("B", refund));
            f.present("A");
            f.acknowledge("A", refund);
            f.world.time += 3;
            f.roster.advance();
            f.roster.advance();
            assertNull(a.active());
            assertEquals(92_000, f.credits("A"));
            assertEquals(92_000 - bFee, f.credits("B"));
            assertTrue(f.world.book.pending("A").isEmpty());
            var bStanding = pending(f, "B", "agent.standing.");
            assertEquals(List.of(bStanding), f.world.book.pending("B"));
            assertEquals("REFUSED", f.apply("A", bStanding));
            assertTrue(originalCell.isSleeper());
        } finally { coop.save.CoopGuestSnapshotStore.clear(); }
    }

    static int start(NexAgentOfflineFixture f,String actor,Predicate<String> label) {
        quote(f,actor,label);
        var fee=f.world.book.pending(actor).stream().filter(e -> e.id().startsWith("agent.fee.")).findFirst().orElse(null);
        if (fee==null) return 0;
        int amount=-fee.quantity();
        f.acknowledge(actor,fee);
        f.roster.advance();
        return amount;
    }

    static CovertActionResult resolve(CovertActionIntel action,boolean succeed) {
        var definition=CovertOpsManager.getDef(action.getDefId());
        float success=definition.successChance, first=definition.detectionChance, second=definition.detectionChanceFail;
        boolean alert=definition.useAlertLevel, industry=definition.useIndustrySecurity;
        try {
            // The original counterinsurgency roll also multiplies by the market's stability.
            definition.successChance=succeed ? 3 : 0;
            definition.detectionChance=definition.detectionChanceFail=0;
            definition.useAlertLevel=definition.useIndustrySecurity=false;
            return action.execute();
        } finally {
            definition.successChance=success;
            definition.detectionChance=first;
            definition.detectionChanceFail=second;
            definition.useAlertLevel=alert;
            definition.useIndustrySecurity=industry;
        }
    }

    static Industry industry(NexAgentOfflineFixture f,MarketAPI port,String id) {
        var days=new AtomicReference<>(0f);
        var industry=proxy(Industry.class,(key,args) -> switch (key) {
            case "getId", "getCurrentName" -> id;
            case "getMarket" -> port;
            case "canBeDisrupted" -> true;
            case "getDisruptedDays" -> days.get();
            case "setDisrupted" -> { days.set((float)args[0]);yield null; }
            default -> null;
        });
        f.world.additionalIndustries.get(port).put(id,industry);
        return industry;
    }

    static CommodityOnMarketAPI commodity(NexAgentOfflineFixture f,MarketAPI port,String id) {
        var available=new MutableStatWithTempMods(10);
        var supply=new StatBonus();
        var demand=new StatBonus();
        var spec=proxy(CommoditySpecAPI.class,(key,args) -> "getName".equals(key) ? id : null);
        var commodity=proxy(CommodityOnMarketAPI.class,(key,args) -> switch (key) {
            case "getId" -> id;
            case "getCommodity" -> spec;
            case "getAvailable" -> available.getModifiedInt();
            case "getAvailableStat" -> available;
            case "getPlayerSupplyPriceMod" -> supply;
            case "getPlayerDemandPriceMod" -> demand;
            default -> null;
        });
        f.world.commodities.get(port).put(id,commodity);
        return commodity;
    }

    static LuddicPathCellsIntel cell(NexAgentOfflineFixture f,MarketAPI port) {
        var cellIntel=new LuddicPathCellsIntel(port,false);
        var condition=new LuddicPathCells() {
            @Override public LuddicPathCellsIntel getIntel() { return cellIntel; }
        };
        f.world.extraConditions.get(port).put(Conditions.PATHER_CELLS,proxy(MarketConditionAPI.class,
                (key,args) -> "getPlugin".equals(key) ? condition : null));
        return cellIntel;
    }

    static PirateBaseIntel base(NexAgentOfflineFixture f,MarketAPI port,String id) throws Exception {
        var access=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        access.setAccessible(true);
        var baseIntel=(PirateBaseIntel)((sun.misc.Unsafe)access.get(null)).allocateInstance(PirateBaseIntel.class);
        var market=f.world.port(id,Factions.PIRATES,4,false,f.world.system("hidden-"+id));
        field(PirateBaseIntel.class,baseIntel,"market",market);
        var condition=new PirateActivity() {
            @Override public PirateBaseIntel getIntel() { return baseIntel; }
        };
        f.world.extraConditions.get(port).put(Conditions.PIRATE_ACTIVITY,proxy(MarketConditionAPI.class,
                (key,args) -> "getPlugin".equals(key) ? condition : null));
        return baseIntel;
    }
}
