package coop.time;

import com.fs.starfarer.api.campaign.*;
import coop.combat.CoopBattleBridge;
import coop.net.*;
import coop.rewards.CoopSharedRewardService;
import coop.testing.RecordingNetService;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.testing.TestSessions.*;
import static coop.time.CoopCoreUiPolicy283Test.api;
import static coop.time.CoopCoreUiPolicy283Test.invoke;
import static org.junit.jupiter.api.Assertions.*;

/** The real pump SCREEN path, before/after a sole guest's native battle; API UI boundaries only. */
class CoopGuestSoloScreen293Test {
    static Object get(Object object, String field) throws Exception {
        var f = object.getClass().getDeclaredField(field); f.setAccessible(true); return f.get(object);
    }
    static void set(Object object, String field, Object value) throws Exception {
        var f = object.getClass().getDeclaredField(field); f.setAccessible(true); f.set(object, value);
    }
    @Test void guestNativeRewardScreenReleasesTheHostWorldAfterCombatEnds() throws Exception {
        var ui = new CoopCoreUiPolicy283Test(); ui.setup();
        try {
            var host = activeHostSession(); var guest = activeGuestSession();
            var hostNet = new RecordingNetService(CoopConnectionRole.HOST);
            var guestNet = new RecordingNetService(CoopConnectionRole.GUEST);
            var hostRewards = new CoopSharedRewardService(hostNet, host);
            String permit = hostRewards.authorizeBattle("npc", guest.localPlayerId(), Set.of(guest.localPlayerId()));
            var guestRewards = new CoopSharedRewardService(guestNet, guest);
            for (var sent : hostNet.sent) guestRewards.handle(sent.withSenderId(host.localPlayerId()));
            assertTrue(guestRewards.ownsRewardPermit(permit));
            var hostPump = new CoopNetPump(hostNet, host, () -> 1000L); ui.pumps.add(hostPump);
            var pump = new CoopNetPump(guestNet, guest, () -> 1000L); ui.pumps.add(pump);
            var acceptIntent = CoopNetPump.class.getDeclaredMethod("applyPauseIntent", CoopMessages.Message.class);
            acceptIntent.setAccessible(true);
            ui.interaction = api(InteractionDialogAPI.class, (m, a) -> null);
            invoke(pump, "syncGuestSharedPauseIntent");
            var initialHold = guestNet.sent.stream().filter(m -> m.type() == CoopMessages.Type.PAUSE_INTENT).reduce((a, b) -> b).orElseThrow();
            acceptIntent.invoke(hostPump, initialHold.withSenderId(guest.localPlayerId()));
            assertTrue(hostPump.pauseCoordinatorForBridge().effectivePaused());
            var bridge = (CoopBattleBridge) get(pump, "battleBridge");
            set(bridge, "rewards", guestRewards);
            var battle = api(BattleAPI.class, (m, a) -> null);
            ((Map<BattleAPI, String>) get(bridge, "soloRewardPermits")).put(battle, permit);
            var context = api(FleetEncounterContextPlugin.class, (m, a) -> m.equals("getBattle") ? battle : null);
            var plugin = api(InteractionDialogPlugin.class, (m, a) -> m.equals("getContext") ? context : null);
            var dialog = api(InteractionDialogAPI.class, (m, a) -> m.equals("getPlugin") ? plugin : null);
            ui.interaction = dialog;
            assertEquals(Set.of(guest.localPlayerId()), bridge.rewardPlayers(dialog));
            // Combat membership is already cleared; the recovery/reward dialog remains open.
            set(bridge, "localBattleActive", false);
            invoke(pump, "syncGuestSharedPauseIntent");
            assertFalse(pump.pauseCoordinatorForBridge().guestScreenLevel(), "a sole guest's native reward page must not send a SCREEN hold");
            var release = guestNet.sent.stream().filter(m -> m.type() == CoopMessages.Type.PAUSE_INTENT).reduce((a, b) -> b).orElseThrow();
            assertEquals("SCREEN", CoopMessages.payload(release).requiredString("source"));
            assertEquals("false", CoopMessages.payload(release).requiredString("paused"));
            acceptIntent.invoke(hostPump, release.withSenderId(guest.localPlayerId()));
            assertFalse(hostPump.pauseCoordinatorForBridge().effectivePaused(), "an absent host's campaign continues after the guest BATTLE_END");
            ui.menu = true; invoke(pump, "syncGuestSharedPauseIntent");
            assertTrue(pump.pauseCoordinatorForBridge().guestScreenLevel(), "the game menu remains a world hold");
            ui.menu = false;
            for (CoreUITabId tab : List.of(CoreUITabId.INTEL, CoreUITabId.MAP)) {
                ui.tab = tab; invoke(pump, "syncGuestSharedPauseIntent");
                assertTrue(pump.pauseCoordinatorForBridge().guestScreenLevel(), tab + " still pauses");
            }
            ui.tab = null; invoke(pump, "syncGuestSharedPauseIntent");
            assertFalse(pump.pauseCoordinatorForBridge().guestScreenLevel());
            ui.interaction = api(InteractionDialogAPI.class, (m, a) -> null);
            invoke(pump, "syncGuestSharedPauseIntent");
            assertTrue(pump.pauseCoordinatorForBridge().guestScreenLevel(), "unrelated interactions retain normal pause behavior");
            ui.interaction = dialog;
            String shared = hostRewards.authorizeBattle("npc", guest.localPlayerId(), Set.of(host.localPlayerId(), guest.localPlayerId()));
            for (var sent : hostNet.sent) guestRewards.handle(sent.withSenderId(host.localPlayerId()));
            ((Map<BattleAPI, String>) get(bridge, "soloRewardPermits")).put(battle, shared);
            invoke(pump, "syncGuestSharedPauseIntent");
            assertTrue(pump.pauseCoordinatorForBridge().guestScreenLevel(), "a host-participating native encounter keeps its hold");
        } finally { ui.cleanup(); }
    }
}
