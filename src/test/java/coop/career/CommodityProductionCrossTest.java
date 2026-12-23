package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.impl.campaign.missions.CommodityProductionMission;
import com.fs.starfarer.api.impl.campaign.shared.SharedData;
import coop.colony.CoopColonyProvenance;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CommodityProductionCrossTest {
    @Test void handingOverMidMonthKeepsAccruedIncomeAndUsesTheRecipientsColoniesAfterTheBoundary() throws Exception {
        var prior = Global.getSector();
        var oldSettings = Global.getSettings();
        var oldFactory = Global.getFactory();
        var installed = new LinkedHashMap<String, CampaignFleetAPI>();
        try {
            Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
            Global.setSettings(proxy(SettingsAPI.class, (method, args) -> switch (method) {
                case "getFloat" -> "economyIterPerMonth".equals(args[0]) ? 4f : null;
                case "getCommoditySpec" -> proxy(CommoditySpecAPI.class, (name, values) -> "getName".equals(name) ? "Ore" : null);
                default -> null;
            }));
            var room = new MarketRaidContractCrossTest.Port("H", false);
            var month = new AtomicInteger(3);
            var remains = new AtomicBoolean(true);
            var first = producer("A", () -> true);
            var second = producer("B", remains::get);
            var clock = proxy(CampaignClockAPI.class, (method, args) -> switch (method) {
                case "getCycle" -> 210;
                case "getMonth" -> month.get();
                default -> null;
            });
            var economy = proxy(EconomyAPI.class, (method, args) -> switch (method) {
                case "getMarketsCopy" -> List.of(first, second);
                case "getMarket" -> "issuer".equals(args[0]) ? room.pair[1] : null;
                default -> null;
            });
            var mission = new CommodityProductionMission();
            mission.setMissionId("cpm");
            FourPlayerFieldReviewTest.field(mission, "personOverride", room.issuer());
            FourPlayerFieldReviewTest.field(mission, "currentStage", CommodityProductionMission.Stage.WAITING);
            FourPlayerFieldReviewTest.field(mission, "doNotEndMission", true);
            for (var field : Map.of("commodityId", "ore", "needed", 6, "monthlyPayment", 101, "monthsRemaining", 3).entrySet())
                NativeContactProductionLifecycleTest.field(CommodityProductionMission.class, mission, field.getKey(), field.getValue());
            room.giver.set("$cpm_ref", mission);
            mission.connectWithCustomCondition(CommodityProductionMission.Stage.WAITING, CommodityProductionMission.Stage.PAYING,
                    new CommodityProductionMission.CheckPlayerProduction("ore", 6));
            var refs = new LinkedHashMap<String, IntelInfoPlugin>(Map.of("production", mission));
            room.save.put(NativeCareerMissions.REFERENCES, refs);
            var manager = proxy(IntelManagerAPI.class, (method, args) -> "getIntel".equals(method) ? List.of(mission) : null);
            var sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getPersistentData" -> room.save;
                case "getClock" -> clock;
                case "getEconomy" -> economy;
                case "getIntelManager" -> manager;
                case "getMemoryWithoutUpdate", "getMemory" -> room.world;
                case "getListenerManager" -> room.listeners;
                case "getPlayerFleet" -> room.personal;
                default -> null;
            });
            Global.setSector(sector);
            for (String actor : List.of("A", "B", "C")) installed.put(actor, room.fleets.get(actor));
            installed.forEach(CoopGuestMirrorHandle::publish);
            var capture = new NativeCommodityProduction(sector, refs);
            var transfers = new CareerTransfers(room.save, "H");
            assertTrue(capture.assign("production", mission, "A"));
            mission.checkStageChangesAndTriggers(null, null);
            assertEquals(CommodityProductionMission.Stage.PAYING, mission.getCurrentStage());
            capture.reportEconomyTick(0);

            var controller = new NativeCareerMissions(sector, "H", actor -> true, () -> 100, () -> 5,
                    transfers, new CareerEntitlements(room.save, transfers, null), (actor, market) -> true);
            controller.scan();
            var card = controller.cards("A").stream().filter(entry -> "production".equals(entry.id())).findFirst().orElseThrow();
            String toB = NativeCommodityProduction.LEGACY_CHOICE + CareerBoard.hash("B");
            String toC = NativeCommodityProduction.LEGACY_CHOICE + CareerBoard.hash("C");
            assertTrue(card.choices().stream().anyMatch(choice -> toB.equals(choice.id())));
            assertTrue(controller.execute("C", card, toB).contains("暂不可移交"));
            assertTrue(controller.execute("A", card, toB).contains("从次月"));
            assertEquals("B", CareerBoard.table(room.save, "owners").get("production"));
            assertTrue(controller.execute("B", card, toC).contains("已变化"));

            capture = new NativeCommodityProduction(sector, refs);
            capture.resume("production", mission);
            capture.reportEconomyTick(1);
            capture.reportEconomyMonthEnd();
            capture.reportEconomyMonthEnd();
            assertEquals(50, pendingIncome(transfers, "A"));
            assertEquals(0, pendingIncome(transfers, "B"));
            capture.reportEconomyTick(2); // A replay from the closed month must not seed B's month.

            month.incrementAndGet();
            capture = new NativeCommodityProduction(sector, refs);
            capture.reportEconomyTick(0);
            remains.set(false);
            capture.reportEconomyTick(1);
            capture.reportEconomyMonthEnd();
            new NativeCommodityProduction(sector, refs).reportEconomyMonthEnd();
            assertEquals(50, pendingIncome(transfers, "A"));
            assertEquals(25, pendingIncome(transfers, "B"));
            assertTrue(transfers.pending("H").isEmpty());
            assertTrue(transfers.pending("C").isEmpty());
        } finally {
            installed.forEach(CoopGuestMirrorHandle::clearIfSame);
            Global.setSector(prior);
            Global.setSettings(oldSettings);
            Global.setFactory(oldFactory);
        }
    }

    private static MarketAPI producer(String owner, java.util.function.BooleanSupplier available) {
        var memory = ApiProxies.memory(new HashMap<>());
        var ore = proxy(CommodityOnMarketAPI.class, (method, args) -> "getMaxSupply".equals(method) ? 9 : null);
        var market = proxy(MarketAPI.class, (method, args) -> switch (method) {
            case "isPlayerOwned" -> true;
            case "isInEconomy" -> available.getAsBoolean();
            case "getCommodityData" -> ore;
            case "getMemoryWithoutUpdate" -> memory;
            default -> null;
        });
        CoopColonyProvenance.record(market, owner);
        return market;
    }

    private static int pendingIncome(CareerTransfers transfers, String player) {
        return transfers.pending(player).stream().filter(effect -> "CREDITS".equals(effect.kind()))
                .mapToInt(CareerTransfers.Effect::quantity).sum();
    }

    @TestFactory Stream<DynamicTest> onlyOriginalProducersReceiveMonthlyContractIncome() {
        return List.of("A","B","C").stream().flatMap(owner -> Stream.of(false, true).map(legacy ->
                DynamicTest.dynamicTest(owner + (legacy ? " existing payment month" : " new contract"), () -> {
            var prior=Global.getSector();var oldSettings=Global.getSettings();var oldFactory=Global.getFactory();
            try {
                Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
                Global.setSettings(proxy(SettingsAPI.class,(n,a) -> switch (n) {
                    case "getFloat" -> a[0].equals("economyIterPerMonth") ? 4f : null;
                    case "getCommoditySpec" -> proxy(CommoditySpecAPI.class, (name, args) -> "getName".equals(name) ? "Ore" : null);
                    default -> null;
                }));
                var saved=new LinkedHashMap<String,Object>();
                var original=new MarketRaidContractCrossTest.Port("H",false);
                var global=ApiProxies.memory(new HashMap<>());
                Map<String,Object> stockValues=new HashMap<>();
                var memory=ApiProxies.memory(stockValues);
                var stockOwner=proxy(com.fs.starfarer.api.campaign.rules.MemoryAPI.class,(n,a)->switch(n) {
                    case "set" -> {memory.set((String)a[0],a[1]);yield null;}
                    case "getString" -> (String) stockValues.get(a[0]);
                    default -> null;
                });
                var month = new AtomicInteger(3);
                var clock=proxy(CampaignClockAPI.class,(n,a)->switch(n){case "getCycle"->210;case "getMonth"->month.get();default->null;});
                var production=new AtomicInteger(9);
                var stock=proxy(CommodityOnMarketAPI.class,(n,a)->n.equals("getMaxSupply")?production.get():null);
                var market=proxy(MarketAPI.class,(n,a)->switch(n) {
                    case "isPlayerOwned","isInEconomy" -> true;case "getCommodityData"->stock;case "getMemoryWithoutUpdate"->stockOwner;
                    default->null;
                });
                var econ=proxy(EconomyAPI.class,(n,a)->n.equals("getMarketsCopy")?List.of(market):null);
                var s=proxy(SectorAPI.class,(n,a)->switch(n){
                    case "getPersistentData"->saved;case "getClock"->clock;case "getEconomy"->econ;
                    case "getMemoryWithoutUpdate","getMemory"->global;case "getListenerManager"->original.listeners;
                    default->null;
                });
                Global.setSector(s);
                var m=new CommodityProductionMission();m.setMissionId("cpm");
                FourPlayerFieldReviewTest.field(m,"personOverride",original.issuer());
                original.giver.set("$cpm_ref",m);
                FourPlayerFieldReviewTest.field(m,"currentStage",CommodityProductionMission.Stage.WAITING);
                FourPlayerFieldReviewTest.field(m,"doNotEndMission",true);
                for (var field:Map.of("commodityId","ore","needed",6,"monthlyPayment",101,"monthsRemaining",3).entrySet())
                    NativeContactProductionLifecycleTest.field(CommodityProductionMission.class,m,field.getKey(),field.getValue());
                m.connectWithCustomCondition(CommodityProductionMission.Stage.WAITING,CommodityProductionMission.Stage.PAYING,
                        new CommodityProductionMission.CheckPlayerProduction("ore",6));
                Map<String,IntelInfoPlugin> jobs=Map.of("production",m);
                var capture=new NativeCommodityProduction(s,jobs);
                CoopColonyProvenance.record(market,"H");
                var pay=new CareerTransfers(saved,"local");
                if (legacy) {
                    FourPlayerFieldReviewTest.field(m, "currentStage", CommodityProductionMission.Stage.PAYING);
                    FourPlayerFieldReviewTest.field(m, "isBarEvent", true);
                    m.reportEconomyTick(0);
                    assertTrue(capture.handOver("production", m, "H", owner));
                    assertFalse(capture.handOver("production", m, "H", "C"));
                    capture.reportEconomyTick(1);
                    new NativeCommodityProduction(s, jobs).reportEconomyTick(1);
                    capture.reportEconomyMonthEnd();
                    capture.reportEconomyMonthEnd();
                    assertEquals(50f, SharedData.getData().getCurrentReport()
                            .getNode(MonthlyReport.OUTPOSTS, "cpm_ore_null").income);
                    for (var other : List.of("H", "A", "B", "C")) assertTrue(pay.pending(other).isEmpty());
                    SharedData.getData().rollOverReport();
                    month.incrementAndGet();
                    CoopColonyProvenance.record(market, owner);
                } else {
                    assertTrue(capture.assign("production",m,owner));
                    m.checkStageChangesAndTriggers(null,null);
                    assertEquals(CommodityProductionMission.Stage.WAITING,m.getCurrentStage());
                    capture.reportEconomyTick(0);
                    CoopColonyProvenance.record(market,owner);
                    m.checkStageChangesAndTriggers(null,null);
                }
                assertEquals(CommodityProductionMission.Stage.PAYING,m.getCurrentStage());
                capture.reportEconomyTick(0);
                new NativeCommodityProduction(s,jobs).reportEconomyTick(0);
                production.set(5);
                capture.reportEconomyTick(1);
                production.set(6);
                capture.reportEconomyTick(2);
                assertTrue(pay.pending(owner).isEmpty());
                capture.reportEconomyMonthEnd();
                new NativeCommodityProduction(s,jobs).reportEconomyMonthEnd();
                assertFalse(global.getBoolean(m.getCompletionFlag()));
                assertEquals(50,pay.pending(owner).stream().mapToInt(CareerTransfers.Effect::quantity).sum());
                for (var other:List.of("H","A","B","C")) if (!other.equals(owner)) assertTrue(pay.pending(other).isEmpty());
                if (legacy) {
                    var resumed=new NativeCommodityProduction(s,jobs);
                    resumed.resume("production",m);
                    resumed.resume("production",m);
                    var offers=pay.pending(owner).stream().filter(effect->NativeCommodityProduction.CONTACT.equals(effect.kind())).toList();
                    assertEquals(1,offers.size());
                    assertEquals(original.issuer().getMarket().getId(),offers.get(0).item());
                    assertTrue(offers.get(0).payload().contains("source1"));
                }
            } finally {Global.setSector(prior);Global.setSettings(oldSettings);Global.setFactory(oldFactory);}
        })));
    }
}
