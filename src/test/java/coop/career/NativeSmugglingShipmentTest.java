package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.impl.campaign.missions.SmugglingMission;
import com.fs.starfarer.api.impl.campaign.rulecmd.CargoScan;
import com.fs.starfarer.api.impl.campaign.rulecmd.CargoScanApplyResult;
import com.fs.starfarer.api.util.MutableValue;
import coop.fleet.CoopGuestMirrorHandle;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static coop.career.NativeSmugglingShipment.*;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativeSmugglingShipmentTest {
    private final SectorAPI previous=Global.getSector();
    private final com.fs.starfarer.api.SettingsAPI settings=Global.getSettings();
    private final com.fs.starfarer.api.FactoryAPI factory=Global.getFactory();

    @BeforeEach void install() {
        Global.setSettings(ApiProxies.whiteSettings());
        var drugs = proxy(CommoditySpecAPI.class, (name, args) -> name.equals("getLowerCaseName") ? "drugs" : null);
        Global.setSettings(proxy(com.fs.starfarer.api.SettingsAPI.class, (name, args) -> switch (name) {
            case "getColor" -> Color.WHITE;
            case "getCommoditySpec" -> drugs;
            case "getFloat" -> "unitsPerLightYear".equals(args[0]) ? 2000f : 0f;
            default -> null;
        }));
        Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
    }
    @AfterEach void restore() {
        CoopGuestMirrorHandle.clear();
        Global.setSector(previous);
        Global.setSettings(settings);
        Global.setFactory(factory);
    }

    @Test void eachSeatCanTakeExactlyOneDepositedShipmentAndOnlyTheCarrierWillBePaid() throws Exception {
        for (String recipient:List.of("H","A","B","C")) {
            var w=new Room();
            w.choose("A",ADOPT);
            assertTrue(w.owners.isEmpty());
            w.choose("H",ADOPT);
            assertTrue(NativeSmugglingShipment.blocksStock(w.sector,w.port));
            w.choose("H",DEPOSIT);
            var debit=w.effect("H",".deposit");
            w.transfers.acknowledge("A",debit.id(),"APPLIED");
            w.advance();
            assertFalse(w.has(recipient,RECEIVE));
            assertEquals("APPLIED",w.apply(debit,"H"));
            assertEquals(0f,w.goods.get("H"));
            w.advance();
            w.adapter=w.adapter();
            w.choose(recipient,RECEIVE);
            String noAccess=recipient.equals("C")?"B":"C";
            w.choose(noAccess,RECEIVE);
            assertTrue(w.transfers.pending(noAccess).isEmpty());
            var issue=w.effect(recipient,".issue");
            assertEquals("APPLIED",w.apply(issue,recipient));
            assertEquals("APPLIED",w.apply(issue,recipient));
            assertEquals(30f,w.goods.get(recipient));
            w.advance();
            assertEquals(recipient,w.owners.get(w.id));
            assertFalse(w.has(recipient,DELIVER));
            w.docked.set(recipient);
            assertTrue(w.has(recipient,DELIVER));
            assertFalse(w.has(noAccess,DELIVER));
            w.choose(recipient,DELIVER);
            var delivery=w.effect(recipient,".land");
            w.portMemory.set("$tradeMode","OPEN");
            assertFalse(NativeSmugglingShipment.localDebit(delivery,w.fleets.get(recipient)));
            w.portMemory.set("$tradeMode","SNEAK");
            w.goods.put(recipient,29f);
            assertFalse(NativeSmugglingShipment.localDebit(delivery,w.fleets.get(recipient)));
            w.goods.put(recipient,30f);
            assertEquals("APPLIED",w.apply(delivery,recipient));
            assertEquals("APPLIED",w.apply(delivery,recipient));
            w.advance();
            w.advance();
            w.advance();
            assertEquals(SmugglingMission.Stage.COMPLETED,w.mission.getCurrentStage());
            assertEquals(0f,w.goods.get(recipient));
            assertEquals(12100,w.effect(recipient,".payout").quantity());
            assertEquals(1,w.transfers.pending(recipient).stream().filter(e -> e.id().endsWith(".payout")).count());
            assertTrue(w.transfers.pending(noAccess).isEmpty());
        }
    }

    @Test void refusedOrConfiscatedGoodsCannotBeReissuedAndExpiredSealedGoodsGoBackOnce() throws Exception {
        var w=new Room();
        w.choose("H",ADOPT);
        w.choose("H",DEPOSIT);
        w.goods.put("H",0f);
        assertEquals("REFUSED",w.apply(w.effect("H",".deposit"),"H"));
        w.advance();
        assertFalse(w.has("A",RECEIVE));
        w.goods.put("H",30f);
        w.choose("H",DEPOSIT);
        assertEquals("APPLIED",w.apply(w.effect("H",".deposit"),"H"));
        w.advance();
        FourPlayerFieldReviewTest.field(w.mission,"currentStage",SmugglingMission.Stage.FAILED);
        w.advance();
        assertFalse(w.has("B",RECEIVE));
        w.advance();
        var refund=w.effect("H",".refund");
        assertEquals("APPLIED",w.apply(refund,"H"));
        assertEquals("APPLIED",w.apply(refund,"H"));
        w.advance();
        w.advance();
        assertEquals(30f,w.goods.get("H"));
        assertTrue(w.transfers.pending("H").stream().noneMatch(e -> e.id().endsWith(".payout")));
    }

    @Test void anotherPlayerCanUseReplacementGoodsAfterTheOriginalCarrierHasBeenOfflineLongEnough() throws Exception {
        var w=new Room();
        w.choose("H",ADOPT);
        w.choose("H",DEPOSIT);
        w.apply(w.effect("H",".deposit"),"H");
        w.advance();
        w.choose("A",RECEIVE);
        w.apply(w.effect("A",".issue"),"A");
        w.advance();
        w.offline.set("A");
        w.advance();
        assertFalse(w.has("B",REPLACE));
        w.clock.addAndGet(301);
        assertTrue(w.has("B",REPLACE));
        w.choose("B",REPLACE);
        assertEquals("B",w.owners.get(w.id));
        assertFalse(w.has("C",REPLACE));
        assertEquals(30f,w.goods.get("A"));
        assertEquals(0f,w.goods.get("B"));
        assertTrue(w.transfers.pending("B").isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"9, true", "9, false", "30, true", "30, false"})
    void afterNativeConfiscationOnlyTheActualCarrierCanRestockAndDeliver(int seized, boolean identified) throws Exception {
        var w = new Room();
        w.choose("H", ADOPT);
        w.choose("H", DEPOSIT);
        assertEquals("APPLIED", w.apply(w.effect("H", ".deposit"), "H"));
        w.advance();
        w.choose("A", RECEIVE);
        assertEquals("APPLIED", w.apply(w.effect("A", ".issue"), "A"));
        w.advance();
        w.choose("A", DEPOSIT);
        assertEquals("APPLIED", w.apply(w.effect("A", ".deposit"), "A"));
        w.advance();
        w.choose("B", RECEIVE);
        assertEquals("APPLIED", w.apply(w.effect("B", ".issue"), "B"));
        w.advance();
        w.goods.put("A", 17f);
        w.goods.put("C", 50f);
        w.docked.set("B");
        w.transponders.add("B");
        assertFalse(w.has("B", DELIVER));
        if (!identified) w.transponders.remove("B");
        w.confiscate("B", seized);
        assertEquals(30f - seized, w.goods.get("B"));
        assertEquals(17f, w.goods.get("A"));
        assertEquals(50f, w.goods.get("C"));
        assertEquals(0f, w.goods.get("H"));

        w.transponders.remove("B");
        assertTrue(w.has("B", DELIVER));
        assertFalse(w.has("A", DELIVER));
        w.choose("B", DELIVER);
        var missing = w.effect("B", ".land");
        assertEquals("REFUSED", w.apply(missing, "B"));
        assertEquals(30f - seized, w.goods.get("B"));
        w.advance();
        w.adapter = w.adapter();
        w.fleets.get("B").getCargo().addCommodity("drugs", seized);
        w.choose("B", DELIVER);
        var delivery = w.effect("B", ".land");
        assertNotEquals(missing.id(), delivery.id());
        assertEquals("APPLIED", w.apply(delivery, "B"));
        w.adapter = w.adapter();
        w.advance();
        w.advance();
        assertEquals(SmugglingMission.Stage.COMPLETED, w.mission.getCurrentStage());
        assertTrue(w.mission.getResult().success);
        assertEquals(12100, w.effect("B", ".payout").quantity());
        assertEquals("APPLIED", w.apply(w.effect("B", ".payout"), "B"));
        w.advance();
        assertEquals(12100f, w.wallets.get("B").get());
        assertEquals(0f, w.goods.get("B"));
        for (String other : List.of("A", "C", "H")) {
            assertEquals(0f, w.wallets.get(other).get());
            assertTrue(w.transfers.pending(other).isEmpty());
        }
    }

    @Test void theOriginalDestinationPatrolTracksTheCurrentCarrierAfterReadback() throws Exception {
        var w = new Room();
        w.mission.triggerCreateMediumPatrolAroundMarket(w.port, SmugglingMission.Stage.SMUGGLE, 1f);
        var trigger = w.mission.getTriggers().get(0);
        var actions = List.copyOf(trigger.getActions());
        w.space.get("H").set(60_000, 0);
        w.space.get("A").set(0, 0);
        w.space.get("B").set(60_000, 0);
        CoopGuestMirrorHandle.publish("A", w.fleets.get("A"));
        CoopGuestMirrorHandle.publish("B", w.fleets.get("B"));
        w.choose("H", ADOPT);
        w.advance();
        assertFalse(trigger.getCondition().conditionsMet());
        w.choose("H", DEPOSIT);
        w.apply(w.effect("H", ".deposit"), "H");
        w.advance();
        w.choose("A", RECEIVE);
        w.apply(w.effect("A", ".issue"), "A");
        w.advance();
        assertTrue(trigger.getCondition().conditionsMet());
        w.offline.set("A");
        CoopGuestMirrorHandle.clearIfSame("A", w.fleets.get("A"));
        w.adapter = w.adapter();
        w.advance();
        assertFalse(trigger.getCondition().conditionsMet());
        w.clock.addAndGet(301);
        w.choose("B", REPLACE);
        assertFalse(trigger.getCondition().conditionsMet());
        w.space.get("B").set(0, 0);
        assertTrue(trigger.getCondition().conditionsMet());
        assertEquals(actions, trigger.getActions());
    }

    private static final class Room {
        final String id=UUID.randomUUID().toString();
        final Map<String,Object> save=new HashMap<>();
        final Map<String,String> owners=new HashMap<>();
        final Map<String,Float> goods=new HashMap<>(Map.of("H",30f,"A",0f,"B",0f,"C",0f));
        final Map<String,CampaignFleetAPI> fleets=new HashMap<>();
        final Map<String,Vector2f> space=new HashMap<>();
        final Map<String,MutableValue> wallets=new HashMap<>();
        final Set<String> transponders=new HashSet<>();
        final AtomicReference<String> local=new AtomicReference<>("H"), docked=new AtomicReference<>(""), offline=new AtomicReference<>("");
        final AtomicLong clock=new AtomicLong(1000);
        final com.fs.starfarer.api.campaign.rules.MemoryAPI portMemory=ApiProxies.memory(new HashMap<>());
        final CareerTransfers transfers=new CareerTransfers(save,"room");
        final SmugglingMission mission=new SmugglingMission();
        final SectorAPI sector;
        final MarketAPI port;
        NativeSmugglingShipment adapter;

        Room() throws Exception {
            var loc=proxy(LocationAPI.class,(name,args) -> null);
            var point=new Vector2f(50,50);
            var source=new MarketRaidContractCrossTest.Port("H",false);
            var tokenMarket=new AtomicReference<MarketAPI>();
            var token=proxy(SectorEntityToken.class,(name,args) -> switch (name) {
                case "getContainingLocation" -> loc;
                case "getLocation" -> point;
                case "getLocationInHyperspace" -> point;
                case "getMemoryWithoutUpdate" -> portMemory;
                case "getMarket" -> tokenMarket.get();
                default -> null;
            });
            port=proxy(MarketAPI.class,(name,args) -> switch (name) {
                case "getId" -> "original";
                case "isInEconomy" -> true;
                case "getPrimaryEntity" -> token;
                case "getMemoryWithoutUpdate" -> portMemory;
                case "getFaction" -> source.faction;
                case "getFactionId" -> source.faction.getId();
                default -> null;
            });
            tokenMarket.set(port);
            var person=proxy(PersonAPI.class,(name,args) -> switch (name) {
                case "getId" -> "broker";
                case "getFaction" -> source.faction;
                case "getMarket" -> port;
                case "getName" -> source.issuer().getName();
                case "getGender" -> source.issuer().getGender();
                case "getImportance" -> PersonImportance.MEDIUM;
                default -> null;
            });
            var economy=proxy(EconomyAPI.class,(name,args) -> name.equals("getMarket") && "original".equals(args[0])?port:null);
            var rule=Proxy.newProxyInstance(RuleBasedDialog.class.getClassLoader(),
                    new Class<?>[]{RuleBasedDialog.class,InteractionDialogPlugin.class},(self,method,args)->null);
            var dialog=proxy(InteractionDialogAPI.class,(name,args) -> switch (name) {
                case "getInteractionTarget" -> token;
                case "getPlugin" -> rule;
                default -> null;
            });
            var engine=coop.career.fixtures.CareerEngineFixture.sector(save,new ArrayList<>());
            var ui=proxy(CampaignUIAPI.class,(name,args) -> name.equals("getCurrentInteractionDialog")
                    ? (local.get().equals(docked.get())?dialog:null):null);
            for (String seat:goods.keySet()) {
                space.put(seat,new Vector2f());
                wallets.put(seat,new MutableValue(0));
                var cargo=proxy(CargoAPI.class,(name,args) -> switch (name) {
                    case "getCredits" -> wallets.get(seat);
                    case "getCommodityQuantity" -> goods.get(seat);
                    case "removeCommodity" -> { goods.put(seat,goods.get(seat)-((Number)args[1]).floatValue()); yield null; }
                    case "removeItems" -> { goods.put(seat,goods.get(seat)-((Number)args[2]).floatValue()); yield null; }
                    case "addCommodity" -> { goods.put(seat,goods.get(seat)+((Number)args[1]).floatValue()); yield null; }
                    default -> null;
                });
                var data=proxy(FleetDataAPI.class,(name,args) -> null);
                fleets.put(seat,proxy(CampaignFleetAPI.class,(name,args) -> switch (name) {
                    case "getContainingLocation" -> loc;
                    case "getLocation" -> point;
                    case "getLocationInHyperspace" -> space.get(seat);
                    case "getCargo" -> cargo;
                    case "getFleetData" -> data;
                    case "isAlive" -> true;
                    case "isTransponderOn" -> transponders.contains(seat);
                    default -> null;
                }));
            }
            sector=proxy(SectorAPI.class,(name,args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getEconomy" -> economy;
                case "getFaction" -> source.faction;
                case "getPlayerFleet" -> fleets.get(local.get());
                case "getMemoryWithoutUpdate","getMemory" -> source.world;
                case "getIntelManager" -> engine.getIntelManager();
                case "getListenerManager" -> engine.getListenerManager();
                case "getCampaignUI" -> ui;
                default -> null;
            });
            Global.setSector(sector);
            var stock=proxy(CommodityOnMarketAPI.class,(name,args) -> switch (name) {
                case "getId" -> "drugs";
                case "getMarket" -> port;
                default -> null;
            });
            NativeContactProductionLifecycleTest.field(SmugglingMission.class,mission,"market",port);
            NativeContactProductionLifecycleTest.field(SmugglingMission.class,mission,"com",stock);
            NativeContactProductionLifecycleTest.field(SmugglingMission.class,mission,"quantity",30);
            FourPlayerFieldReviewTest.field(mission,"currentStage",SmugglingMission.Stage.SMUGGLE);
            FourPlayerFieldReviewTest.field(mission,"personOverride",person);
            mission.setMissionId("smug");
            mission.setGenRandom(new Random(7L));
            mission.addSuccessStages(SmugglingMission.Stage.COMPLETED);
            mission.setTimeLimit(SmugglingMission.Stage.FAILED,60f,null);
            mission.setStageOnMemoryFlag(SmugglingMission.Stage.COMPLETED,port,"$smug_completed");
            mission.setCreditReward(12100);
            portMemory.set("$smug_target",true);
            portMemory.set("$smug_ref",mission);
            portMemory.set("$tradeMode","SNEAK");
            save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID,"H");
            save.put(NativeCareerMissions.REFERENCES,Map.<String,IntelInfoPlugin>of(id,mission));
            adapter=adapter();
        }

        NativeSmugglingShipment adapter() {
            return new NativeSmugglingShipment(sector,"H",transfers,owners,fleets::get,
                    (actor,market) -> actor.equals(docked.get()) && "original".equals(market),
                    actor -> !actor.equals(offline.get()),clock::get,() -> 300);
        }
        boolean has(String seat,String action) { return adapter.choices(id,mission,seat).stream().anyMatch(c -> action.equals(c.id())); }
        void choose(String seat,String action) { adapter.choose(id,mission,seat,action); }
        void advance() { adapter.advance(id,mission); }
        CareerTransfers.Effect effect(String seat,String suffix) {
            return transfers.pending(seat).stream().filter(e -> e.id().endsWith(suffix)).findFirst().orElseThrow();
        }
        String apply(CareerTransfers.Effect effect,String seat) {
            local.set(seat);
            try {
                String status=transfers.apply(seat,effect,fleets.get(seat));
                transfers.acknowledge(seat,effect.id(),status);
                return status;
            } finally { local.set("H"); }
        }

        void confiscate(String seat, int quantity) {
            var drugs = proxy(CargoStackAPI.class, (name, args) -> switch (name) {
                case "getType" -> CargoAPI.CargoItemType.RESOURCES;
                case "getData", "getCommodityId" -> "drugs";
                case "getSize" -> (float) quantity;
                case "isCommodityStack" -> true;
                default -> null;
            });
            var result = new CargoScan.CargoScanResult();
            result.setIllegalFound(proxy(CargoAPI.class, (name, args) -> name.equals("getStacksCopy") ? List.of(drugs) : null));
            var scan = ApiProxies.memory(new HashMap<>());
            scan.set(CargoScan.RESULT_KEY, result);
            var patrol = proxy(CampaignFleetAPI.class, (name, args) -> null);
            var scanDialog = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
                case "getInteractionTarget" -> patrol;
                case "getTextPanel" -> proxy(TextPanelAPI.class, (method, ignored) -> null);
                default -> null;
            });
            local.set(seat);
            try {
                assertTrue(new CargoScanApplyResult().execute("cargoScanContrabandSurrender", scanDialog,
                        List.of(), Map.of(MemKeys.LOCAL, scan)));
            } finally { local.set("H"); }
        }
    }
}
