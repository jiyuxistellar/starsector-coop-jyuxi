package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.BaseIntelPlugin;
import com.fs.starfarer.api.impl.campaign.intel.bases.PirateBaseIntel;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD;
import com.fs.starfarer.api.impl.campaign.rulecmd.HA_CMD;
import coop.campaign.CoopWorldWire299;
import coop.colony.CoopRaidOutcomeSync;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CrisisPirateProtectionTest {
    private enum Scenario { PURCHASE, RAID, BATTLE, LATE_STANDING }

    @Test void twoVisitorsCanSeeOneOriginalPactAndOnlyTheSignerPaysAcrossMonthsAndCanCancel() throws Exception {
        runProtection(Scenario.PURCHASE);
    }

    @Test void theOriginalRaidMustExposeLootAndMatchTheActiveAgreementAndAuthenticatedFleet() throws Exception {
        runProtection(Scenario.RAID);
    }

    @Test void aReturnedDelegatedRoundBreaksOnlyTheExactAgreementEvenAfterTheBaseIsDestroyed() throws Exception {
        runProtection(Scenario.BATTLE);
    }

    @Test void aLateStandingReceiptUsesTheSignedCommandersIdentityEvenAfterReplacement() throws Exception {
        runProtection(Scenario.LATE_STANDING);
    }

    private void runProtection(Scenario scenario) throws Exception {
        var previousSector = Global.getSector();
        var previousSettings = Global.getSettings();
        var scripts = new ArrayList<EveryFrameScript>();
        var listeners = new ArrayList<>();
        var system = proxy(StarSystemAPI.class,(name,args) -> switch(name) {
            case "getScripts" -> scripts;
            case "getFleets" -> List.of();
            case "getLocation" -> new Vector2f();
            case "addScript" -> { scripts.add((EveryFrameScript)args[0]); yield null; }
            default -> null;
        });
        var station=nearby(system,0f);
        var siteMemory=ApiProxies.memory(new HashMap<>(Map.of(MemFlags.STATION_FLEET,station)));
        var site = proxy(SectorEntityToken.class,(name,args) -> switch(name) {
            case "getContainingLocation" -> system;
            case "getLocation", "getLocationInHyperspace" -> new Vector2f();
            case "isAlive" -> true;
            case "getMemoryWithoutUpdate" -> siteMemory;
            case "hasTag" -> Tags.STATION.equals(args[0]);
            default -> null;
        });
        var faction = proxy(FactionAPI.class,(name,args) -> name.equals("getId") ? "pirates" : null);
        var market = proxy(MarketAPI.class,(name,args) -> switch(name) {
            case "getId" -> "base";
            case "getPrimaryEntity" -> site;
            case "getFaction" -> faction;
            case "getFactionId" -> "pirates";
            case "getSize" -> 4;
            case "getPeopleCopy" -> List.of();
            default -> null;
        });
        var memory = ApiProxies.memory(new HashMap<>());
        var standing = new HashMap<String,Float>();
        var commander = commander("native-station-commander", faction, memory, standing);
        var access = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        access.setAccessible(true);
        var base = (PirateBaseIntel)((sun.misc.Unsafe)access.get(null)).allocateInstance(PirateBaseIntel.class);
        NativeContactProductionLifecycleTest.field(PirateBaseIntel.class,base,"market",market);
        NativeContactProductionLifecycleTest.field(PirateBaseIntel.class,base,"entity",site);
        NativeContactProductionLifecycleTest.field(PirateBaseIntel.class,base,"system",system);
        base.setBaseCommander(commander);
        var intel = proxy(IntelManagerAPI.class,(name,args) -> name.equals("getIntel") ? List.of(base) : null);
        var portLoaded = new AtomicBoolean(true);
        var player = proxy(FactionAPI.class,(name,args) -> switch (name) {
            case "getId" -> "player";
            case "getRelationship" -> standing.getOrDefault(args[0],0f);
            default -> null;
        });
        var grossIncome = new AtomicInteger(40_000);
        var colony = proxy(MarketAPI.class,(name,args) -> switch (name) {
            case "getId" -> "colony";
            case "getFactionId" -> "player";
            case "getFaction" -> player;
            case "getStarSystem" -> system;
            case "getGrossIncome" -> (float)grossIncome.get();
            case "isPlayerOwned" -> true;
            default -> null;
        });
        var economy = proxy(EconomyAPI.class,(name,args) -> switch(name) {
            case "getMarket" -> portLoaded.get() && "base".equals(args[0]) ? market : null;
            case "getMarketsCopy", "getMarkets" -> portLoaded.get() ? List.of(market,colony) : List.of();
            default -> null;
        });
        var save = new HashMap<String,Object>();
        var manager = ApiProxies.listenerManager(listeners);
        var knowsOriginal = new AtomicBoolean(false);
        var sectorFlags = ApiProxies.memory(new HashMap<>());
        var month = new AtomicInteger(4);
        var clock = proxy(CampaignClockAPI.class,(name,args) -> switch(name) {
            case "getCycle" -> 206;
            case "getMonth" -> month.get();
            default -> null;
        });
        var people = proxy(ImportantPeopleAPI.class,(name,args) -> "getPerson".equals(name)
                && knowsOriginal.get() && "native-station-commander".equals(args[0]) ? commander : null);
        var sector = proxy(SectorAPI.class,(name,args) -> switch(name) {
            case "getIntelManager" -> intel;
            case "getEconomy" -> economy;
            case "getPersistentData" -> save;
            case "getListenerManager" -> manager;
            case "getClock" -> clock;
            case "getMemoryWithoutUpdate" -> sectorFlags;
            case "getImportantPeople" -> knowsOriginal.get() ? people : null;
            case "getPlayerFaction" -> player;
            case "getFaction" -> "pirates".equals(args[0]) ? faction : "player".equals(args[0]) ? player : null;
            case "adjustPlayerReputation" -> {
                var delta = ((CustomRepImpact)((RepActionEnvelope)args[0]).param).delta;
                String target = args[1] instanceof PersonAPI person ? person.getId() : (String)args[1];
                standing.merge(target,delta,Float::sum);
                yield new ReputationAdjustmentResult(delta);
            }
            default -> null;
        });
        try {
            Global.setSector(sector);
            Global.setSettings(proxy(SettingsAPI.class,(name,args) -> switch(name) {
                case "getFloat" -> switch ((String)args[0]) {
                    case "economyIterPerMonth" -> 10f;
                    case "pirateProtectionPaymentFraction" -> .1f;
                    default -> 0f;
                };
                case "getColor" -> java.awt.Color.WHITE;
                default -> null;
            }));
            if (scenario == Scenario.PURCHASE) {
                exerciseNativeQuoteAndDues(sector,save,system,scripts,month,grossIncome,base);
                return;
            }
            String order = "88888888-1888-4888-8888-888888888888";
            var publicState = Map.<String,Object>of("deals",List.of(List.of("base",order,"OPEN")));
            CrisisPirateProtection.mirror(sector,publicState);
            String saved = coop.compat.CoopNexCommandLedger.json(List.of(order,"B","base","OPEN"));
            CareerBoard.table(save,"pirateProtectionContracts").put("base",saved);
            var dealType = Class.forName("coop.career.CrisisPirateProtection$Deal");
            var read = dealType.getDeclaredMethod("read",String.class);
            read.setAccessible(true);
            var scriptType = Class.forName("coop.career.CrisisPirateProtection$PersonalStationDeal");
            var constructor = scriptType.getDeclaredConstructor(PirateBaseIntel.class,dealType,String.class);
            constructor.setAccessible(true);
            scripts.add((EveryFrameScript)constructor.newInstance(base,read.invoke(null,saved),"H"));
            var book = new CareerTransfers(save,"H");
            var protection = new CrisisPirateProtection(sector,"H",book,actor -> switch(actor) {
                case "A" -> nearby(system,1000f);
                case "B", "C" -> nearby(system,0f);
                default -> null;
            });
            if (scenario == Scenario.LATE_STANDING) {
                var replacement = commander("replacement-commander", faction, ApiProxies.memory(new HashMap<>()), standing);
                base.setBaseCommander(replacement);
                String payload = coop.compat.CoopNexCommandLedger.json(List.of("sign", NativeKantaParley.Contact.capture(commander).wire()));
                var effect = new CareerTransfers.Effect("pirate-deal."+order+".sign","B",CrisisPirateProtection.STANDING,"base",payload,1);
                var receipts = new HashMap<String,String>();
                assertEquals("WAIT",CrisisPirateProtection.apply(effect,"original",receipts));
                assertTrue(standing.isEmpty());
                knowsOriginal.set(true);
                assertEquals("APPLIED",CrisisPirateProtection.apply(effect,"original",receipts));
                assertEquals("APPLIED",CrisisPirateProtection.apply(effect,"original",receipts));
                assertTrue(standing.get("native-station-commander") > 0);
                assertFalse(standing.containsKey("replacement-commander"));
                return;
            }
            if (scenario == Scenario.BATTLE) {
                portLoaded.set(false);
                assertEquals(List.of(List.of("base",order,"OPEN")),protection.snapshot().get("deals"),
                        "an empty economy index during load cannot cancel a live pact");
                portLoaded.set(true);
                var players=Set.of("H","A","B","C");
                var targets=Map.of("original-flagged-station",station,"inert-lookalike",nearby(system,10f));
                CoopEncounterRounds.seal(save,"wrong-target","","C","C",players,List.of("inert-lookalike"));
                protection.observeBattle("wrong-target","C",targets);
                protection.settleBattle("wrong-target","C");
                assertTrue(book.pending("C").isEmpty());
                CoopEncounterRounds.seal(save,"cancelled","","C","C",players,List.of("original-flagged-station"));
                protection.observeBattle("cancelled","C",targets);
                protection.releaseEncounter("cancelled");
                protection.settleBattle("cancelled","C");
                assertTrue(book.pending("C").isEmpty());
                CoopEncounterRounds.seal(save,"native-return","","C","C",players,List.of("original-flagged-station"));
                protection.observeBattle("native-return","C",targets);
                protection.settleBattle("native-return","A");
                assertTrue(book.pending("C").isEmpty());
                var ending=BaseIntelPlugin.class.getDeclaredField("ending");
                ending.setAccessible(true);
                ending.set(base,true);
                assertEquals(List.of(List.of("base",order,"BASE_LOST")),protection.snapshot().get("deals"));
                protection.settleBattle("native-return","C");
                protection.settleBattle("native-return","C");
                assertEquals(List.of(List.of("base",order,"BROKEN")),protection.snapshot().get("deals"));
                assertEquals(1,book.pending("C").size());
                var effect=book.pending("C").get(0);
                assertEquals("pirate-deal."+order+".break",effect.id());
                assertTrue(effect.payload().contains("native-station-commander"));
                for (String other:List.of("H","A","B")) assertTrue(book.pending(other).isEmpty());
                return;
            }
            var captures = new ArrayList<CoopRaidOutcomeSync.Outcome>();
            var capture = new CoopRaidOutcomeSync.HostileActCapture(new CoopRaidOutcomeSync.Sink() {
                public boolean shouldCaptureRaidOutcome() { return true; }
                public String raidActingPlayerId() { return "C"; }
                public void onRaidOutcomeCaptured(CoopRaidOutcomeSync.Outcome outcome) { captures.add(outcome); }
            });
            CargoAPI loot = proxy(CargoAPI.class,(name,args) -> null);
            CargoAPI empty = proxy(CargoAPI.class,(name,args) -> name.equals("isEmpty") ? true : null);
            var secret = new MarketCMD.TempData();
            secret.secret = true;
            capture.reportRaidForValuablesFinishedBeforeCargoShown(null,market,secret,loot);
            capture.reportRaidForValuablesFinishedBeforeCargoShown(null,market,new MarketCMD.TempData(),empty);
            capture.reportRaidForValuablesFinishedBeforeCargoShown(null,market,new MarketCMD.TempData(),loot);
            assertEquals(List.of("","",order),captures.stream().map(CoopRaidOutcomeSync.Outcome::protectionOrder).toList());
            for (var rejected : captures.subList(0,2)) protection.observeRaid("C",rejected);
            var overt = CoopRaidOutcomeSync.decode(captures.get(2).encode());
            assertEquals(order,CoopWorldWire299.raid(overt,
                    new CoopWorldWire299.Ids(UnaryOperator.identity(),id->"mapped",UnaryOperator.identity())).protectionOrder());
            protection.observeRaid("A",overt);
            protection.observeRaid("A",raid("A",order));
            protection.observeRaid("C",raid("C","99999999-1999-4999-8999-999999999999"));
            assertTrue(base.playerHasDealWithBaseCommander());

            protection.observeRaid("C",overt);
            protection.observeRaid("C",overt);
            assertFalse(base.playerHasDealWithBaseCommander());
            assertTrue(scripts.get(0).isDone());
            assertTrue(listeners.isEmpty());
            assertEquals(1,book.pending("C").size());
            assertTrue(book.pending("C").get(0).payload().contains("native-station-commander"));
            for (String other : List.of("H","A","B")) assertTrue(book.pending(other).isEmpty());
        } finally {
            Global.setSector(previousSector);
            Global.setSettings(previousSettings);
        }
    }

    private void exerciseNativeQuoteAndDues(SectorAPI sector, Map<String,Object> save, StarSystemAPI system,
                                           List<EveryFrameScript> scripts, AtomicInteger month, AtomicInteger grossIncome,
                                           PirateBaseIntel base) {
        var book = new CareerTransfers(save,"H");
        var protection = new CrisisPirateProtection(sector,"H",book,actor -> nearby(system,0f));
        var accept = Map.<String,Object>of("pirateProtectionAudience",List.of("base",CrisisPirateProtection.ACCEPT));
        protection.observe("B",accept);
        protection.observe("C",accept);
        var b = protection.cards("B").get(0);
        var c = protection.cards("C").get(0);
        assertTrue(b.detail().contains("4000"));
        assertEquals("已按实际签署人登记保护协议和费用",protection.execute("B",b,"accept"));
        assertEquals("原基地、报价或签署人已变化",protection.execute("C",c,"accept"));
        assertTrue(base.playerHasDealWithBaseCommander());
        var nativePact = (HA_CMD.StationKingScript)scripts.get(0);
        nativePact.reportEconomyTick(2);
        grossIncome.set(50_000);
        nativePact.reportEconomyTick(2);
        month.incrementAndGet();
        nativePact.reportEconomyTick(2);
        assertEquals(List.of(400,500),book.pending("B").stream().filter(effect -> CrisisPirateProtection.FEE.equals(effect.kind()))
                .map(CareerTransfers.Effect::quantity).toList());

        var reopened = new CrisisPirateProtection(sector,"H",new CareerTransfers(save,"H"),actor -> nearby(system,0f));
        var cancel = Map.<String,Object>of("pirateProtectionAudience",List.of("base",CrisisPirateProtection.CANCEL));
        reopened.observe("B",cancel);
        reopened.observe("C",cancel);
        assertTrue(reopened.cards("C").isEmpty());
        assertEquals("已解除本人的原海盗保护协议",reopened.execute("B",reopened.cards("B").get(0),"cancel"));
        assertFalse(base.playerHasDealWithBaseCommander());
        assertTrue(nativePact.isDone());
        month.incrementAndGet();
        nativePact.reportEconomyTick(2);
        assertEquals(2,book.pending("B").stream().filter(effect -> CrisisPirateProtection.FEE.equals(effect.kind())).count());
        for (String other : List.of("H","A","C")) assertTrue(book.pending(other).isEmpty());
    }

    private static PersonAPI commander(String id, FactionAPI faction,
                                        com.fs.starfarer.api.campaign.rules.MemoryAPI memory, Map<String,Float> standing) {
        var rel = proxy(RelationshipAPI.class,(name,args) -> "getRel".equals(name) ? standing.getOrDefault(id,0f) : null);
        return proxy(PersonAPI.class,(name,args) -> switch(name) {
            case "getFaction" -> faction;
            case "getMemoryWithoutUpdate" -> memory;
            case "getId" -> id;
            case "getName" -> new FullName("Native","Commander",FullName.Gender.FEMALE);
            case "getGender" -> FullName.Gender.FEMALE;
            case "getRelToPlayer" -> rel;
            default -> null;
        });
    }

    private static CoopRaidOutcomeSync.Outcome raid(String actor,String order) {
        return new CoopRaidOutcomeSync.Outcome(actor+":1",CoopRaidOutcomeSync.Kind.RAID_DISRUPT,
                "base",actor,4,0,"",false,false,false,List.of(),List.of(),order);
    }

    private static CampaignFleetAPI nearby(StarSystemAPI system,float x) {
        var memory=ApiProxies.memory(new HashMap<>());
        return proxy(CampaignFleetAPI.class,(name,args) -> switch(name) {
            case "isAlive" -> true;
            case "getContainingLocation" -> system;
            case "getLocation" -> new Vector2f(x,0);
            case "getMemoryWithoutUpdate" -> memory;
            default -> null;
        });
    }

    @Test void theSameMonthlyChargeStaysWithTheSignerAcrossReloadsAndWrongSeatReceipts() {
        var sector = new HashMap<String,Object>();
        String order="pirate-deal.88888888-1888-4888-8888-888888888888.";
        String base="outer-pirate-base";
        var installment=new CareerTransfers.Effect(order+"fee.206-4-2","B",CrisisPirateProtection.FEE,base,"",3500);
        var signing=new CareerTransfers.Effect(order+"sign","B",CrisisPirateProtection.STANDING,base,"sign",1);
        CareerTransfers.queue(sector,installment);
        CareerTransfers.queue(sector,signing);
        var book=new CareerTransfers(sector,"H");
        assertEquals(List.of(installment,signing),book.pending("B"));
        for(var player:List.of("H","A","C")) {
            assertTrue(book.pending(player).isEmpty());
            book.acknowledge(player,installment.id(),"APPLIED");
        }
        assertEquals("PENDING",book.status(installment.id()));
        book.acknowledge("B",installment.id(),"APPLIED");
        CareerTransfers.queue(sector,installment);
        book=new CareerTransfers(sector,"H");
        assertEquals("APPLIED",book.status(installment.id()));
        assertEquals(List.of(signing),book.pending("B"));
        assertThrows(IllegalArgumentException.class,()->new CareerTransfers.Effect(order+"sign","B",CrisisPirateProtection.STANDING,base,"break",1));
        assertThrows(IllegalArgumentException.class,()->new CareerTransfers.Effect(order+"fee.206-13-2","B",CrisisPirateProtection.FEE,base,"",3500));
    }
}
