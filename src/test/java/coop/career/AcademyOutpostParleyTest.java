package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAOutpost;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.plugins.LevelupPlugin;
import coop.career.fixtures.CareerEngineFixture;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class AcademyOutpostParleyTest {
    final SettingsAPI settings = Global.getSettings();
    final SectorAPI sector = Global.getSector();
    final com.fs.starfarer.api.FactoryAPI factory = Global.getFactory();

    @BeforeEach void prepare() {
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
            case "getBonusXP" -> "gaOp_negConvince".equals(args[0]) || NativeStoryPointReceipt.EXTRACTION.equals(args[0]) ? 1f : 0f;
            case "getLevelupPlugin" -> proxy(LevelupPlugin.class, (n, a) -> n.equals("getMaxLevel") ? 15 : null);
            default -> null;
        }));
    }
    @AfterEach void restore() {
        Global.setSettings(settings);
        Global.setSector(sector);
        Global.setFactory(factory);
    }
    @TestFactory Stream<DynamicTest> resolvesEachMutuallyExclusiveOutcomeOnlyForTheActingSeat() {
        return List.of("A", "B", "C").stream().flatMap(actor -> IntStream.range(1, 5).mapToObj(answer ->
                DynamicTest.dynamicTest(actor + " outpost choice " + answer, () -> {
                    var f = new World(actor);
                    var choice = f.choices().get(answer);
                    assertEquals(5, f.choices().size());
                    for (String other : FourPlayerCareerOrdersTest.ROOM) {
                        if (other.equals(actor)) continue;
                        assertTrue(f.board().choices("quest", f.mission, actor, other, null).isEmpty());
                        f.board().execute("quest", f.mission, actor, other, choice.id(), null);
                    }
                    assertFalse(f.board().pending("quest"));
                    f.select(choice);
                    if (answer != 3) {
                        assertTrue(f.board().pending("quest"));
                        f.select(f.initialLeave);
                        assertEquals(GAOutpost.Stage.GO_TO_OUTPOST, f.mission.getCurrentStage());
                        var fee = f.money.pending(actor).get(0);
                        f.money.acknowledge("wrong-seat", fee.id(), "APPLIED");
                        assertEquals("PENDING", f.money.status(fee.id()));
                        assertEquals("REFUSED", f.mine.apply("wrong-seat", fee, f.fleet));
                        assertEquals("APPLIED", f.apply(fee));
                        assertEquals("APPLIED", f.apply(fee));
                        f.ack(fee);
                    }
                    f.reconcile();
                    assertEquals(GAOutpost.Stage.RETURN_TO_ACADEMY, f.mission.getCurrentStage());
                    f.select(choice);
                    f.reconcile();
                    assertFalse(f.board().pending("quest"));
                    for (String other : FourPlayerCareerOrdersTest.ROOM)
                        if (!other.equals(actor)) assertTrue(f.money.pending(other).isEmpty());
                    var payout = f.money.pending(actor);
                    assertEquals(answer == 2 || answer == 3 ? 1 : 0, payout.size());
                    for (var effect : payout) {
                        assertEquals("APPLIED", f.apply(effect));
                        assertEquals("APPLIED", f.apply(effect));
                        f.ack(effect);
                    }
                    assertEquals(answer == 1 ? 10f : 20f, f.goods(Commodities.SUPPLIES));
                    assertEquals(answer == 1 ? 10f : 40f, f.goods(Commodities.FUEL));
                    assertEquals(answer == 1 ? 5f : 10f, f.goods(Commodities.HEAVY_MACHINERY));
                    assertEquals(answer == 2 ? 1f : 0f, f.goods(Commodities.BETA_CORE));
                    assertEquals(answer == 2 ? 1 : 2, f.points);
                    assertEquals(answer == 2 ? 126L : 6L, f.bonus);
                    assertEquals(answer == 2 ? 305L : 5L, f.deferred);
                    assertEquals(answer == 3 ? 3 : 2, f.player.getInt("$ethosAntiAI"));
                    assertEquals(answer == 3 ? 2 : 1, f.player.getInt("$ethosRuthless"));
                    assertEquals(5, f.marines);
                })));
    }

    @Test void aShortManifestOrInsufficientMarinesDoesNotAdvanceOrChargeAnything() throws Exception {
        var f = new World("C");
        f.cargo.put(Commodities.FUEL, 29f);
        f.select(f.choices().get(1));
        var fee = f.money.pending(f.actor).get(0);
        assertEquals("REFUSED", f.apply(fee));
        f.ack(fee);
        f.reconcile();
        assertEquals(20f, f.goods(Commodities.SUPPLIES));
        assertEquals(10f, f.goods(Commodities.HEAVY_MACHINERY));
        f.marines = 4;
        f.select(f.choices().get(4));
        fee = f.money.pending(f.actor).get(0);
        assertEquals("REFUSED", f.apply(fee));
        f.ack(fee);
        f.reconcile();
        assertEquals(GAOutpost.Stage.GO_TO_OUTPOST, f.mission.getCurrentStage());
        assertFalse(f.board().pending("quest"));
    }

    @Test void partialCargoReceiptResumesAfterReloadAndExpiredExchangeRefundsOnce() throws Exception {
        var f = new World("B");
        f.select(f.choices().get(1));
        var fee = f.money.pending(f.actor).get(0);
        f.interrupt = true;
        assertThrows(IllegalStateException.class, () -> f.apply(fee));
        assertEquals("APPLIED", f.apply(fee));
        f.ack(fee);
        FourPlayerFieldReviewTest.field(f.mission, "currentStage", GAOutpost.Stage.FAILED);
        f.reconcile();
        f.reconcile();
        var refund = f.money.pending(f.actor).get(0);
        assertEquals("APPLIED", f.apply(refund));
        assertEquals("APPLIED", f.apply(refund));
        f.ack(refund);
        f.reconcile();
        assertTrue(f.money.pending(f.actor).isEmpty());
        assertEquals(20f, f.goods(Commodities.SUPPLIES));
        assertEquals(40f, f.goods(Commodities.FUEL));
        assertEquals(10f, f.goods(Commodities.HEAVY_MACHINERY));
    }

    @Test void interruptedOutpostSurrenderRefundRestoresTheNativePointAndBothBonusBalances() throws Exception {
        var f = new World("C");
        f.select(f.choices().get(2));
        var fee = f.money.pending(f.actor).get(0);
        assertEquals("APPLIED", f.apply(fee));
        f.ack(fee);
        FourPlayerFieldReviewTest.field(f.mission, "currentStage", GAOutpost.Stage.FAILED);
        f.reconcile();
        f.reconcile();
        var refund = f.money.pending(f.actor).get(0);
        assertEquals("APPLIED", f.apply(refund));
        assertEquals("APPLIED", f.apply(refund));
        f.ack(refund);
        f.reconcile();
        assertEquals(2, f.points);
        assertEquals(6L, f.bonus);
        assertEquals(5L, f.deferred);
        assertEquals(0f, f.goods(Commodities.BETA_CORE));
    }

    @TestFactory Stream<DynamicTest> nativePortStoryFeeAndRefundUseTheConfiguredBonus() {
        return List.of("A", "B", "C").stream().flatMap(actor ->
                List.of(NativeStoryPointReceipt.EXTRACTION, NativeStoryPointReceipt.JAIL).stream().map(option ->
                    DynamicTest.dynamicTest(actor + " " + option, () -> {
                        var f = new World(actor);
                        Global.setSector(f.local);
                        var effect = new CareerTransfers.Effect("port.parley." + java.util.UUID.randomUUID() + ".story",
                                actor, NativeStoryPointReceipt.KIND, option, "port", -1);
                        var receipt = new HashMap<String, String>();
                        String hash = CareerBoard.hash(coop.compat.CoopNexCommandLedger.json(effect.wire()));
                        assertEquals("APPLIED", NativeStoryPointReceipt.apply(effect, hash, f.fleet, receipt, fleet -> true, "test"));
                        assertEquals("APPLIED", NativeStoryPointReceipt.apply(effect, hash, f.fleet, receipt, fleet -> true, "test"));
                        assertEquals(1, f.points);
                        boolean withBonus = NativeStoryPointReceipt.EXTRACTION.equals(option);
                        assertEquals(withBonus ? 126L : 6L, f.bonus);
                        assertEquals(withBonus ? 305L : 5L, f.deferred);
                        var refund = NativeStoryPointReceipt.refund(effect);
                        String refundHash = CareerBoard.hash(coop.compat.CoopNexCommandLedger.json(refund.wire()));
                        f.bonus += 1;
                        assertEquals("REVIEW", NativeStoryPointReceipt.apply(refund, refundHash, f.fleet, receipt, fleet -> false, "test"));
                        assertEquals(1, f.points);
                        f.bonus -= 1;
                        assertEquals("APPLIED", NativeStoryPointReceipt.apply(refund, refundHash, f.fleet, receipt, fleet -> false, "test"));
                        assertEquals("APPLIED", NativeStoryPointReceipt.apply(refund, refundHash, f.fleet, receipt, fleet -> false, "test"));
                        assertEquals(2, f.points);
                        assertEquals(6L, f.bonus);
                        assertEquals(5L, f.deferred);
                    })));
    }

    static final class World {
        final String actor;
        final Map<String, Object> save = new HashMap<>(), guest = new HashMap<>();
        final Map<String, Float> cargo = new HashMap<>(Map.of(Commodities.FUEL, 40f, Commodities.SUPPLIES, 20f,
                Commodities.HEAVY_MACHINERY, 10f));
        final MemoryAPI player = memory(new HashMap<>(Map.of("$ethosAntiAI", 2, "$ethosRuthless", 1)));
        final SectorAPI host, local;
        final CampaignFleetAPI fleet;
        final GAOutpost mission = new GAOutpost();
        final CareerTransfers money = new CareerTransfers(save, "H"), mine;
        final CareerBoard.Choice initialLeave;
        int marines = 5, points = 2;
        long bonus = 6, deferred = 5;
        boolean interrupt;

        World(String actor) throws Exception {
            this(actor, null);
        }

        World(String actor, SectorEntityToken originalSite) throws Exception {
            this.actor = actor;
            mine = new CareerTransfers(guest, actor);
            var global = memory(new HashMap<>());
            var mark = memory(new HashMap<>(Map.of("$gaOp_targetPlanet", true)));
            var location = originalSite == null ? proxy(LocationAPI.class, (name, args) -> null) : originalSite.getContainingLocation();
            var site = originalSite != null ? originalSite : proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getId" -> "outpost";
                case "getLocation" -> new Vector2f(50, 0);
                case "getContainingLocation" -> location;
                case "isAlive" -> true;
                case "getMemoryWithoutUpdate" -> mark;
                default -> null;
            });
            var wallet = proxy(CargoAPI.class, (name, args) -> switch (name) {
                case "getCommodityQuantity" -> goods((String) args[0]);
                case "getMarines" -> marines;
                case "addCommodity", "removeCommodity" -> {
                    String item = (String) args[0];
                    float amount = ((Number) args[1]).floatValue();
                    cargo.put(item, goods(item) + (name.equals("addCommodity") ? amount : -amount));
                    if (interrupt) {
                        interrupt = false;
                        throw new IllegalStateException("interrupted after first item debit");
                    }
                    yield null;
                }
                default -> null;
            });
            fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getLocation" -> site.getLocation();
                case "getContainingLocation" -> location;
                case "getCargo" -> wallet;
                case "getFleetData" -> proxy(com.fs.starfarer.api.campaign.FleetDataAPI.class, (n, a) -> null);
                case "isAlive" -> true;
                default -> null;
            });
            host = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> global;
                case "getEntityById" -> site.getId().equals(args[0]) ? site : null;
                default -> null;
            });
            var stats = proxy(MutableCharacterStatsAPI.class, (name, args) -> switch (name) {
                case "isPlayerStats" -> true;
                case "getLevel" -> 5;
                case "getStoryPoints" -> points;
                case "getBonusXp" -> bonus;
                case "getDeferredBonusXp" -> deferred;
                case "getTotalBonusAndDeferredXPForStoryPoint" -> 420L;
                case "getBonusXPForSpendingStoryPointBeforeSpendingIt" -> 120L;
                case "spendStoryPoints" -> {
                    points -= (Integer) args[0];
                    float fraction = (Float) args[4];
                    bonus += Math.round(120 * fraction); deferred += Math.round(300 * fraction); yield null;
                }
                case "setBonusXp" -> { bonus = (Long) args[0]; yield null; }
                case "setDeferredBonusXp" -> { deferred = (Long) args[0]; yield null; }
                case "setStoryPoints" -> { points = (Integer) args[0]; yield null; }
                default -> null;
            });
            var character = proxy(CharacterDataAPI.class, (name, args) -> "getMemory".equals(name) ? player : null);
            local = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> guest;
                case "getEntityById" -> site.getId().equals(args[0]) ? site : null;
                case "getPlayerFleet" -> fleet;
                case "getCharacterData" -> character;
                case "getPlayerStats" -> stats;
                default -> null;
            });
            Global.setSector(host);
            mission.setMissionId("gaOp");
            FourPlayerFieldReviewTest.field(mission, "currentStage", GAOutpost.Stage.GO_TO_OUTPOST);
            FourPlayerFieldReviewTest.field(mission, "doNotEndMission", true);
            NativeContactProductionLifecycleTest.field(GAOutpost.class, mission, "variation", GAOutpost.Variation.ROGUE_AI);
            mission.connectWithGlobalFlag(GAOutpost.Stage.GO_TO_OUTPOST, GAOutpost.Stage.RETURN_TO_ACADEMY, "$gaOp_needToReturn");
            var marker = new BaseHubMission.ImportanceData();
            marker.flag = "$gaOp_targetPlanet";
            marker.memory = mark;
            marker.entity = site;
            mission.getData(mission.getCurrentStage()).important.add(marker);
            global.set(AcademyOutpostParley.REF, mission);
            save.put(NativeCareerMissions.REFERENCES, Map.of("quest", mission));
            initialLeave = choices().get(0);
        }
        float goods(String item) { return cargo.getOrDefault(item, 0f); }
        NativeFieldContracts board() {
            Global.setSector(host);
            return new NativeFieldContracts(host, "H", money, p -> fleet, (p, m) -> false);
        }
        List<CareerBoard.Choice> choices() { return board().choices("quest", mission, actor, actor, null); }
        void select(CareerBoard.Choice option) { board().execute("quest", mission, actor, actor, option.id(), null); }
        void reconcile() { board().reconcile(Map.of("quest", mission), Map.of("quest", actor), null); }
        void ack(CareerTransfers.Effect effect) { money.acknowledge(actor, effect.id(), apply(effect)); }
        String apply(CareerTransfers.Effect effect) {
            Global.setSector(local);
            return new CareerTransfers(guest, actor).apply(actor, effect, fleet);
        }
        private static MemoryAPI memory(Map<String, Object> data) {
            return proxy(MemoryAPI.class, (name, args) -> switch (name) {
                case "get" -> data.get(args[0]);
                case "getBoolean" -> Boolean.TRUE.equals(data.get(args[0]));
                case "getInt" -> data.getOrDefault(args[0], 0);
                case "set" -> { data.put((String) args[0], args[1]); yield null; }
                default -> null;
            });
        }
    }
}
