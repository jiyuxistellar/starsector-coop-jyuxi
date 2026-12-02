package coop.combat;

import coop.career.CoopRecoveryOnly;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CoopRecoveryOnlyReturnTest {
    @Test
    void committedWinRecordsFallbackForTheGuestAuthorityOnly() throws Exception {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            String battle = rig.invite();
            rig.active(battle);
            var authority = CoopDelegatedBattleCoordinatorTest.bridge(rig.a, rig.now);
            var participant = CoopDelegatedBattleCoordinatorTest.bridge(rig.b, rig.now);
            var beforeReturn = Map.copyOf(rig.saved);
            finish(participant, rig.a.id(), rig.b.id(), "WIN");
            assertEquals(beforeReturn, rig.saved);
            finish(authority, rig.a.id(), rig.b.id(), "WIN");
            assertNotEquals(beforeReturn, rig.saved);
            CoopRecoveryOnly.finish(rig.saved, new CoopRecoveryOnly.Stage(rig.a.session.sessionId(),
                    rig.h.id(), rig.b.id(), battle));
            assertNotEquals(beforeReturn, rig.saved);
            CoopRecoveryOnly.finish(rig.saved, new CoopRecoveryOnly.Stage(rig.a.session.sessionId(),
                    rig.h.id(), rig.a.id(), battle));
            assertEquals(beforeReturn, rig.saved);
        }
    }

    @Test
    void closedDefeatDoesNotAdvertiseAVictoryFollowup() throws Exception {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            String battle = rig.invite();
            rig.active(battle);
            var authority = CoopDelegatedBattleCoordinatorTest.bridge(rig.a, rig.now);
            var beforeReturn = Map.copyOf(rig.saved);
            finish(authority, rig.a.id(), rig.b.id(), "LOSS");
            assertEquals(beforeReturn, rig.saved);
        }
    }

    private static void finish(CoopBattleBridge bridge, String authority, String participant, String outcome)
            throws Exception {
        var transition = (CoopBattleTransition) CoopDelegatedBattleCoordinatorTest.get(bridge, "sharedBattleTransition");
        assertTrue(transition.apply(CoopBattleTransition.Action.RETURN_BEGIN, authority, outcome, 2));
        assertTrue(transition.apply(CoopBattleTransition.Action.RETURN_READY, participant, "", 3));
        var commit = CoopBattleBridge.class.getDeclaredMethod("applyTransitionAction", CoopBattleTransition.Action.class,
                String.class, String.class, long.class, String.class);
        commit.setAccessible(true);
        assertEquals(true, commit.invoke(bridge, CoopBattleTransition.Action.RETURN_COMMIT, authority, "", 4L,
                "authenticated test return"));
    }
}
