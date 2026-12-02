package coop.combat;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.Test;

import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.Rig;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.set;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static org.junit.jupiter.api.Assertions.*;

class CoopBattleAdmissionCancellationTest {
    @Test
    void abortedDelegatedOfferCanBeRetiredAfterItsNativeEntryWasNeverRequested() throws Exception {
        try (var room = new Rig(3); var bridge = bridge(room, room.a)) {
            String battle = room.invite();
            var model = new CoopBattleTransition(room.a.session.sessionId(), "st1." + battle, battle,
                    room.a.id(), room.b.id(), room.now.get());
            model.apply(CoopBattleTransition.Action.OFFER, room.a.id(), "", room.now.get());
            model.apply(CoopBattleTransition.Action.ACCEPT, room.b.id(), "", room.now.get());
            model.apply(CoopBattleTransition.Action.START, room.a.id(), "", room.now.get());
            set(bridge, "delegated", room.a.co);
            set(bridge, "sharedBattleTransition", model);

            call(bridge, "abortSharedTransition", new Class<?>[]{String.class}, "support scene preparation expired");

            assertEquals(CoopBattleTransition.Phase.ABORTED, model.phase());
            assertDoesNotThrow(room.a.co::retireLocal);
            assertNull(room.a.co.binding());
            assertTrue(room.saved.keySet().stream().noneMatch(key -> key.startsWith("coop.sharedRewardPools")));
        }
    }

    @Test
    void closingTheOldBridgeLeavesItsQueuedNativeCallbackInert() {
        try (var room = new Rig(2); var old = bridge(room, room.h); var replacement = bridge(room, room.h)) {
            var oldDialog = api(InteractionDialogAPI.class, (method, args) -> {
                throw new AssertionError("closed bridge read its original dialog: " + method);
            });
            old.close();
            old.refreshEncounterContinuation(oldDialog);
            assertTrue(room.h.net.wire.isEmpty());
        }
    }

    private static CoopBattleBridge bridge(Rig room, CoopDelegatedBattleCoordinatorTest.End player) {
        return new CoopBattleBridge(player.net, player.session, room.now::get, new CoopSharedPauseCoordinator());
    }
}
