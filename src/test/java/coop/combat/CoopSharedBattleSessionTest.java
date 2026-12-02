package coop.combat;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CoopSharedBattleSessionTest {

    @Test
    void acceptedDoesNotMeanReadyAndReadyDoesNotMeanBattleAuthority() {
        CoopSharedBattleSession session = active();

        assertTrue(session.acceptJoin("guest"));
        assertEquals(CoopSharedBattleSession.ParticipantState.ACCEPTED,
                session.participants().get("guest"));
        assertFalse(session.acceptsFrame("session", "battle", "guest"),
                "joining client must not publish combat frames before its local engine is ready");

        assertTrue(session.markReady("guest"));
        assertEquals(CoopSharedBattleSession.ParticipantState.READY,
                session.participants().get("guest"));
        assertTrue(session.acceptsFrame("session", "battle", "guest"));
    }

    @Test
    void participantCanDeclineWithoutEndingAuthorityBattle() {
        CoopSharedBattleSession session = active();

        assertTrue(session.declineJoin("guest"));
        assertFalse(session.declineJoin("guest"));
        assertEquals(CoopSharedBattleSession.Phase.ACTIVE, session.phase());
        assertFalse(session.acceptsFrame("session", "battle", "guest"));
        assertTrue(session.acceptsFrame("session", "battle", "host"));
    }

    @Test
    void onlyExactSessionBattleAndReadyRegisteredParticipantFramesAreAccepted() {
        CoopSharedBattleSession session = active();
        session.acceptJoin("guest");

        assertFalse(session.acceptsFrame("wrong", "battle", "host"));
        assertFalse(session.acceptsFrame("session", "other", "host"));
        assertFalse(session.acceptsFrame("session", "battle", "intruder"));
        assertFalse(session.acceptsFrame("session", "battle", "guest"));
        assertTrue(session.acceptsFrame("session", "battle", "host"));

        session.markReady("guest");
        assertTrue(session.acceptsFrame("session", "battle", "guest"));
    }

    @Test
    void onlyAuthorityCanBeginEndingAndCloseLogicalBattle() {
        CoopSharedBattleSession session = active();

        assertThrows(IllegalArgumentException.class, () -> session.beginEnding("guest", "WIN"));
        assertTrue(session.beginEnding("host", "WIN"));
        assertFalse(session.beginEnding("host", "LOSS"));
        assertEquals("WIN", session.outcome());
        assertEquals(CoopSharedBattleSession.Phase.ENDING, session.phase());
        assertThrows(IllegalArgumentException.class, () -> session.close("guest"));
        assertTrue(session.close("host"));
        assertFalse(session.close("host"));
        assertFalse(session.acceptsFrame("session", "battle", "host"));
    }

    @Test
    void authoritativeAbortIsFailClosedAndIdempotent() {
        CoopSharedBattleSession session = active();

        assertThrows(IllegalArgumentException.class, () -> session.abort("guest", "bad sync"));
        assertTrue(session.abort("host", "local combat scene failed"));
        assertFalse(session.abort("host", "again"));
        assertEquals(CoopSharedBattleSession.Phase.ABORTED, session.phase());
        assertEquals("local combat scene failed", session.abortReason());
        assertFalse(session.acceptsFrame("session", "battle", "host"));
    }

    @Test
    void disconnectIsIdempotentAndDoesNotPretendTheSessionEnded() {
        CoopSharedBattleSession session = active();

        assertTrue(session.markDisconnected("guest"));
        assertFalse(session.markDisconnected("guest"));
        assertEquals(CoopSharedBattleSession.Phase.ACTIVE, session.phase());
        assertFalse(session.acceptsFrame("session", "battle", "guest"));
        assertTrue(session.acceptsFrame("session", "battle", "host"));
    }

    @Test
    void validatesAuthorityAndUniqueRoster() {
        assertThrows(IllegalArgumentException.class,
                () -> CoopSharedBattleSession.active("s", "b", "host", List.of("guest", "guest")));
        assertThrows(IllegalArgumentException.class,
                () -> CoopSharedBattleSession.active("s", "b", "host", List.of("host", "host", "guest")));
        assertThrows(IllegalArgumentException.class,
                () -> CoopSharedBattleSession.active("s", "b", "host", List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> CoopSharedBattleSession.active("s", "b", "host", List.of("host", "guest"))
                        .acceptJoin("intruder"));
    }

    @Test
    void rosterSnapshotCannotMutateLiveSession() {
        CoopSharedBattleSession session = active();
        Map<String, CoopSharedBattleSession.ParticipantState> snapshot = session.participants();

        assertThrows(UnsupportedOperationException.class,
                () -> snapshot.put("intruder", CoopSharedBattleSession.ParticipantState.READY));
        session.acceptJoin("guest");
        assertEquals(CoopSharedBattleSession.ParticipantState.INVITED, snapshot.get("guest"));
        assertEquals(CoopSharedBattleSession.ParticipantState.ACCEPTED, session.participants().get("guest"));
    }

    private static CoopSharedBattleSession active() {
        // Both a guest-only list and a full participant roster are accepted by the factory.
        return CoopSharedBattleSession.active("session", "battle", "host", List.of("host", "guest"));
    }
}
