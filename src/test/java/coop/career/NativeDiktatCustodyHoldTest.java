package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionFleetAutoDespawn;
import coop.combat.CoopBattleBridge;
import coop.net.CoopConnectionRole;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import coop.testing.RecordingNetService;
import coop.testing.TestSessions;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static coop.compat.CoopNexCommandLedger.json;
import static org.junit.jupiter.api.Assertions.*;

class NativeDiktatCustodyHoldTest {
    @Test
    void authoritativeSavedCustodyThwartsEncounterAndNativeCleanupBeforeCareerBinding() {
        var game = new Fixture();
        var service = new RecordingNetService(CoopConnectionRole.HOST);
        var session = TestSessions.activeHostSession();
        var career = new CareerChannel(service, session, () -> 51L, () -> true, () -> game.sector);
        var bridge = new CoopBattleBridge(service, session, () -> 51L, new CoopSharedPauseCoordinator());
        bridge.setDiktatHandoverHold(career::holdsDiktatSurrenderTarget);
        SectorAPI original = Global.getSector();
        Global.setSector(game.sector);
        try {
            var offer = new NativeDiktatHandoverLedger.Offer("token", "custody-A", "native-patrol", "commander",
                    "original", NativeDiktatHandoverLedger.Choice.DIRECT);
            var otherAuthority = new NativeDiktatHandoverLedger(game.save, json(List.of("campaign-a", "different-host")));
            assertTrue(otherAuthority.offer(offer));
            assertFalse(bridge.holdsCampaignTargetId("native-patrol"));
            var nativeLedger = new NativeDiktatHandoverLedger(game.save, json(List.of("campaign-a", session.localPlayerId())));
            assertTrue(nativeLedger.offer(offer));
            assertTrue(bridge.holdsEncounterTarget(game.patrol));
            assertTrue(bridge.holdsCampaignTargetId("native-patrol"));
            assertFalse(bridge.holdsBattleEncounterTargetId("native-patrol"));
            assertFalse(bridge.holdsCampaignTargetId("unrelated-patrol"));

            game.scripts.add(new MissionFleetAutoDespawn(null, game.patrol));
            NativeZigguratPostPatrol.bindCleanup(game.patrol);
            var cleanup = game.scripts.get(0);
            cleanup.advance(60f);
            assertFalse(game.despawned);
            assertEquals(2f, game.noEngaging);

            assertTrue(nativeLedger.awaitCaptain("custody-A", offer));
            assertFalse(bridge.holdsEncounterTarget(game.patrol));
            assertFalse(career.holdsDiktatSurrenderTarget("native-patrol"));
            assertTrue(nativeLedger.approve("custody-A", NativeDiktatHandoverLedger.Escrow.capture(offer, "new-captain")));
            assertTrue(bridge.holdsEncounterTarget(game.patrol));
            assertTrue(nativeLedger.cancel("custody-A", "token"));
            assertFalse(bridge.holdsEncounterTarget(game.patrol));
            cleanup.advance(29f);
            assertFalse(game.despawned);
            cleanup.advance(2f);
            assertTrue(game.despawned);
        } finally {
            bridge.close();
            Global.setSector(original);
        }
    }

    private static final class Fixture {
        final Map<String, Object> save = new HashMap<>(Map.of(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "campaign-a"));
        final List<EveryFrameScript> scripts = new ArrayList<>();
        boolean despawned;
        float noEngaging;
        final FactionAPI faction = proxy(FactionAPI.class, (method, args) -> "getId".equals(method) ? Factions.DIKTAT : null);
        final FleetAssignmentDataAPI assignment = proxy(FleetAssignmentDataAPI.class, (method, args) -> null);
        final CampaignClockAPI clock = proxy(CampaignClockAPI.class, (method, args) -> "convertToDays".equals(method) ? args[0] : null);
        final SectorAPI sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
            case "getClock" -> clock;
            case "getPersistentData" -> save;
            default -> null;
        });
        final CampaignFleetAPI patrol = patrol();

        private CampaignFleetAPI patrol() {
            var memory = ApiProxies.memory(new HashMap<>());
            memory.set(NativeZigguratPostPatrol.OWNER, "custody-A");
            memory.set(NativeZigguratPostPatrol.MEMBER, "original");
            memory.set(NativeZigguratPostPatrol.SCHEDULE, "original.DIKTAT");
            memory.set(NativeZigguratPostPatrol.Branch.DIKTAT.flag, true);
            return proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getId" -> "native-patrol";
                case "getMemoryWithoutUpdate" -> memory;
                case "getFaction" -> faction;
                case "getScripts" -> scripts;
                case "addScript" -> { scripts.add((EveryFrameScript) args[0]); yield null; }
                case "removeScript" -> { scripts.remove(args[0]); yield null; }
                case "setNoEngaging" -> { noEngaging = (Float) args[0]; yield null; }
                case "getCurrentAssignment" -> assignment;
                case "isAlive" -> !despawned;
                case "despawn" -> { despawned = true; yield null; }
                default -> null;
            });
        }
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            if (method.getName().equals("equals")) return self == args[0];
            if (method.getName().equals("hashCode")) return System.identityHashCode(self);
            var result = handler.apply(method.getName(), args);
            return result == null ? ProxyDefaults.defaultValue(method.getReturnType()) : result;
        }));
    }
}
