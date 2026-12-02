package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.missions.AFavorForKanta;
import coop.colony.CoopRaidOutcomeSync;
import coop.fleet.CoopGuestMirrorHandle;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static coop.colony.CoopRaidOutcomeSync.Kind.BOMBARD_SATURATION;
import static coop.colony.CoopRaidOutcomeSync.Kind.BOMBARD_TACTICAL;
import static org.junit.jupiter.api.Assertions.*;

class NativeKantaOutcomeTest {
    private static final String A = "kanta-fixture-a";
    private static final String B = "kanta-fixture-b";
    private FactoryAPI priorFactory;
    private SectorAPI priorSector;
    private Fixture f;

    @BeforeEach
    void setUp() {
        priorFactory = Global.getFactory();
        priorSector = Global.getSector();
        Global.setFactory(proxy(FactoryAPI.class, (method, args) -> null));
        f = new Fixture();
        Global.setSector(f.sector);
        CoopGuestMirrorHandle.publish(A, f.fleet);
        CoopGuestMirrorHandle.publish(B, f.fleet);
    }

    @AfterEach
    void tearDown() {
        CoopGuestMirrorHandle.clearIfSame(A, f.fleet);
        CoopGuestMirrorHandle.clearIfSame(B, f.fleet);
        Global.setFactory(priorFactory);
        Global.setSector(priorSector);
    }

    @Test
    void onlyOwnerExactMarketAndTacticalActCanCompleteNativeQuest() {
        assertFalse(NativeKantaOutcome.reconcile(f.sector, B, outcome(A, "target", BOMBARD_TACTICAL)));
        assertFalse(NativeKantaOutcome.reconcile(f.sector, B, outcome(B, "target", BOMBARD_TACTICAL)));
        assertFalse(NativeKantaOutcome.reconcile(f.sector, A, outcome(A, "other", BOMBARD_TACTICAL)));
        assertFalse(NativeKantaOutcome.reconcile(f.sector, A, outcome(A, "target", BOMBARD_SATURATION)));
        assertEquals(0, f.removeListener);
        var correct = outcome(A, "target", BOMBARD_TACTICAL);
        assertTrue(NativeKantaOutcome.reconcile(f.sector, A, correct));
        assertEquals(AFavorForKanta.Stage.COMPLETED, f.mission.stage);
        assertFalse(NativeKantaOutcome.reconcile(f.sector, A, correct));
        NativeKantaOutcome.resume(f.sector);
        assertEquals(1, f.removeListener);
        assertEquals(1, f.mission.completed);
    }

    @Test
    void afterSavedConfirmedBombardmentDoesNotNeedTheActorToStayOnline() {
        f.mission.interrupt = true;
        assertThrows(IllegalStateException.class, () ->
                NativeKantaOutcome.reconcile(f.sector, A, outcome(A, "target", BOMBARD_TACTICAL)));
        assertEquals(AFavorForKanta.Stage.BOMBARD, f.mission.stage);
        CoopGuestMirrorHandle.clearIfSame(A, f.fleet);
        f.mission.interrupt = false;
        NativeKantaOutcome.resume(f.sector);
        assertEquals(AFavorForKanta.Stage.COMPLETED, f.mission.stage);
        assertEquals(1, f.removeListener);
        assertEquals(1, f.mission.completed);
    }

    @Test
    void ownerOutsideTheNativeTargetCannotTriggerCompletion() {
        f.position.set(1000f, 0f);
        assertFalse(NativeKantaOutcome.reconcile(f.sector, A, outcome(A, "target", BOMBARD_TACTICAL)));
        assertEquals(0, f.mission.completed);
    }

    private static CoopRaidOutcomeSync.Outcome outcome(String player, String market,
                                                     CoopRaidOutcomeSync.Kind kind) {
        return new CoopRaidOutcomeSync.Outcome("test-act", kind, market, player, 5, 0, "", false,
                false, false, List.of(), List.of());
    }

    private static final class Fixture {
        final Map<String, Object> save = new HashMap<>();
        final Map<String, Object> global = new HashMap<>();
        final Map<String, Object> marketMemory = new HashMap<>();
        final MemoryAPI globalApi = memory(global);
        final MemoryAPI marketApi = memory(marketMemory);
        final LocationAPI location = proxy(LocationAPI.class, (method, args) -> null);
        final Vector2f position = new Vector2f();
        final CampaignFleetAPI fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "isAlive" -> true;
            case "getContainingLocation" -> location;
            case "getLocation" -> position;
            default -> null;
        });
        final SectorEntityToken target = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
            case "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f();
            default -> null;
        });
        final MarketAPI market = proxy(MarketAPI.class, (method, args) -> switch (method) {
            case "getMemoryWithoutUpdate" -> marketApi;
            case "getPrimaryEntity" -> target;
            default -> null;
        });
        final EconomyAPI economy = proxy(EconomyAPI.class, (method, args) -> method.equals("getMarket")
                && "target".equals(args[0]) ? market : null);
        int removeListener;
        final ListenerManagerAPI listener = proxy(ListenerManagerAPI.class, (method, args) -> {
            if (method.equals("removeListener")) removeListener++;
            return null;
        });
        final SectorAPI sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
            case "getMemoryWithoutUpdate" -> globalApi;
            case "getPersistentData" -> save;
            case "getEconomy" -> economy;
            case "getListenerManager" -> listener;
            default -> null;
        });
        final Mission mission = new Mission(market, marketMemory);

        Fixture() {
            global.put("$affk_ref", mission);
            save.put(NativeCareerMissions.REFERENCES, Map.of("mission-one", mission));
            save.put("coop.career.owners.v1", Map.of("mission-one", A));
        }
    }

    private static final class Mission extends AFavorForKanta {
        private final Map<String, Object> flags;
        private Stage stage = Stage.BOMBARD;
        private boolean interrupt;
        private int completed;

        Mission(MarketAPI market, Map<String, Object> flags) {
            this.market = market;
            this.flags = flags;
            var importance = new ImportanceData();
            importance.market = market;
            importance.flag = "$affk_target";
            getData(Stage.BOMBARD).important.add(importance);
        }

        @Override
        public Object getCurrentStage() { return stage; }

        @Override
        public void checkStageChangesAndTriggers(InteractionDialogAPI dialog, Map<String, MemoryAPI> memoryMap) {
            if (interrupt) throw new IllegalStateException("interrupted before native completion was confirmed");
            if (Boolean.TRUE.equals(flags.get("$affk_completed"))) {
                this.stage = Stage.COMPLETED;
                completed++;
            }
        }
    }

    private static MemoryAPI memory(Map<String, Object> values) {
        return proxy(MemoryAPI.class, (method, args) -> switch (method) {
            case "get" -> values.get(args[0]);
            case "getBoolean" -> Boolean.TRUE.equals(values.get(args[0]));
            case "set" -> values.put((String) args[0], args[1]);
            case "unset" -> values.remove(args[0]);
            default -> null;
        });
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> method) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, m, args) -> {
            Object value = method.apply(m.getName(), args);
            if (value != null) return value;
            if (m.getReturnType() == boolean.class) return false;
            if (m.getReturnType() == float.class) return 0f;
            return null;
        }));
    }
}
