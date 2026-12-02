package coop.combat;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CoopBattleTransitionTest {

    @Test
    void committedRewardRosterSurvivesWithdrawalButPursuitRequiresAWinningReturn() {
        var transition = new CoopBattleTransition("session", "t1", "b1", "a", Set.of("b"), 0);
        String authority = "a";
        transition.apply(CoopBattleTransition.Action.OFFER, authority, "", 1);
        transition.apply(CoopBattleTransition.Action.ACCEPT, "b", "", 2);
        transition.apply(CoopBattleTransition.Action.START, authority, "", 3);
        transition.apply(CoopBattleTransition.Action.SCENE_READY, "b", "", 4);
        assertNull(transition.committedRound());
        transition.apply(CoopBattleTransition.Action.COMMIT, authority, "", 5);
        assertFalse(transition.returnedVictory());
        assertTrue(transition.withdrawParticipant("b", 6));
        transition.apply(CoopBattleTransition.Action.RETURN_BEGIN, authority, "WIN", 7);
        assertTrue(transition.returnedVictory());
        assertEquals(Set.of("a", "b"), transition.committedRound().rewardPlayers());
        assertEquals(Set.of(), transition.participantPlayerIds());
    }

    @Test
    void transitionMovesFromCampaignToCombatAndBackOnlyAfterBothSidesAreReady() {
        CoopBattleTransition transition = transition();
        assertEquals(CoopBattleTransition.Phase.CAMPAIGN, transition.phase());

        assertTrue(transition.apply(CoopBattleTransition.Action.OFFER, "host", "", 100));
        assertEquals(CoopBattleTransition.Phase.OFFERED, transition.phase());
        assertTrue(transition.apply(CoopBattleTransition.Action.ACCEPT, "guest", "", 120));
        assertEquals(CoopBattleTransition.Phase.ACCEPTED, transition.phase());
        assertTrue(transition.apply(CoopBattleTransition.Action.START, "host", "", 140));
        assertEquals(CoopBattleTransition.Phase.STARTING, transition.phase());
        assertTrue(transition.apply(CoopBattleTransition.Action.SCENE_READY, "guest", "", 160));
        assertEquals(CoopBattleTransition.Phase.SCENE_READY, transition.phase());
        assertTrue(transition.apply(CoopBattleTransition.Action.COMMIT, "host", "", 170));
        assertEquals(CoopBattleTransition.Phase.ACTIVE, transition.phase());
        assertFalse(transition.isTimedOut(3_600_000), "the gameplay phase must not time out by itself");

        assertTrue(transition.apply(CoopBattleTransition.Action.RETURN_BEGIN, "host", "WIN", 3_600_010));
        assertEquals("WIN", transition.outcome());
        assertTrue(transition.apply(CoopBattleTransition.Action.RETURN_READY, "guest", "", 3_600_100));
        assertTrue(transition.apply(CoopBattleTransition.Action.RETURN_COMMIT, "host", "", 3_600_120));
        assertEquals(CoopBattleTransition.Phase.CLOSED, transition.phase());
    }

    @Test
    void rejectsWrongActorAndOutOfOrderActions() {
        CoopBattleTransition transition = transition();
        assertThrows(IllegalArgumentException.class,
                () -> transition.apply(CoopBattleTransition.Action.OFFER, "guest", "", 101));
        assertThrows(IllegalStateException.class,
                () -> transition.apply(CoopBattleTransition.Action.COMMIT, "host", "", 101));
        transition.apply(CoopBattleTransition.Action.OFFER, "host", "", 102);
        assertThrows(IllegalArgumentException.class,
                () -> transition.apply(CoopBattleTransition.Action.ACCEPT, "host", "", 103));
        assertThrows(IllegalArgumentException.class,
                () -> transition.apply(CoopBattleTransition.Action.START, "guest", "", 103));
    }

    @Test
    void duplicateMessagesAreIdempotentButCannotBeSpoofedByAnotherActor() {
        CoopBattleTransition transition = transition();
        assertTrue(transition.apply(CoopBattleTransition.Action.OFFER, "host", "", 10));
        assertFalse(transition.apply(CoopBattleTransition.Action.OFFER, "host", "", 11));
        assertThrows(IllegalArgumentException.class,
                () -> transition.apply(CoopBattleTransition.Action.OFFER, "guest", "", 12));
        assertTrue(transition.apply(CoopBattleTransition.Action.ACCEPT, "guest", "", 13));
        assertFalse(transition.apply(CoopBattleTransition.Action.ACCEPT, "guest", "", 14));
        assertTrue(transition.apply(CoopBattleTransition.Action.START, "host", "", 15));
        assertFalse(transition.apply(CoopBattleTransition.Action.START, "host", "", 16));
    }

    @Test
    void joinAndReturnHandshakesCanTimeOutButAnActiveBattleCannot() {
        CoopBattleTransition transition = transition();
        transition.apply(CoopBattleTransition.Action.OFFER, "host", "", 100);
        assertTrue(transition.isTimedOut(100 + CoopBattleTransition.DEFAULT_JOIN_TIMEOUT_MILLIS));
        transition.apply(CoopBattleTransition.Action.ACCEPT, "guest", "", 200);
        assertFalse(transition.isTimedOut(200 + CoopBattleTransition.DEFAULT_JOIN_TIMEOUT_MILLIS - 1));
        transition.apply(CoopBattleTransition.Action.START, "host", "", 300);
        assertFalse(transition.isTimedOut(300 + CoopBattleTransition.DEFAULT_START_TIMEOUT_MILLIS - 1));
        assertTrue(transition.isTimedOut(300 + CoopBattleTransition.DEFAULT_START_TIMEOUT_MILLIS));
        transition.apply(CoopBattleTransition.Action.SCENE_READY, "guest", "", 400);
        transition.apply(CoopBattleTransition.Action.COMMIT, "host", "", 500);
        assertFalse(transition.isTimedOut(10_000_000));
        transition.apply(CoopBattleTransition.Action.RETURN_BEGIN, "host", "LOSS", 500);
        assertTrue(transition.isTimedOut(500 + CoopBattleTransition.DEFAULT_RETURN_TIMEOUT_MILLIS));
    }

    @Test
    void participantAbortOnlyAbortsJoinTransactionNotCombatOutcome() {
        CoopBattleTransition transition = transition();
        transition.apply(CoopBattleTransition.Action.OFFER, "host", "", 1);
        assertTrue(transition.apply(CoopBattleTransition.Action.ACCEPT, "guest", "", 2));
        assertTrue(transition.apply(CoopBattleTransition.Action.START, "host", "", 3));
        assertTrue(transition.apply(CoopBattleTransition.Action.ABORT, "guest", "local scene unavailable", 4));
        assertEquals(CoopBattleTransition.Phase.ABORTED, transition.phase());
        assertEquals("local scene unavailable", transition.abortReason());
        assertEquals("", transition.outcome(), "aborting a join must not manufacture a battle outcome");
        assertFalse(transition.apply(CoopBattleTransition.Action.ABORT, "host", "again", 5));

        CoopBattleTransition active = transition();
        active.apply(CoopBattleTransition.Action.OFFER, "host", "", 10);
        active.apply(CoopBattleTransition.Action.ACCEPT, "guest", "", 11);
        active.apply(CoopBattleTransition.Action.START, "host", "", 12);
        active.apply(CoopBattleTransition.Action.SCENE_READY, "guest", "", 13);
        active.apply(CoopBattleTransition.Action.COMMIT, "host", "", 14);
        assertThrows(IllegalStateException.class,
                () -> active.apply(CoopBattleTransition.Action.ABORT, "guest", "mid-combat", 15),
                "an active battle must use the explicit return handshake, not ABORT");
    }

    @Test
    void backwardsClockAndSamePlayerAuthorityAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new CoopBattleTransition("s", "t", "b", "host", "host", 0));
        CoopBattleTransition transition = transition();
        transition.apply(CoopBattleTransition.Action.OFFER, "host", "", 10);
        assertThrows(IllegalArgumentException.class,
                () -> transition.apply(CoopBattleTransition.Action.ACCEPT, "guest", "", 9));
    }

    private static CoopBattleTransition transition() {
        return new CoopBattleTransition("session", "transition-1", "battle-1", "host", "guest", 0);
    }
}
