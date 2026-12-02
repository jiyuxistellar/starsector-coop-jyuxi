package coop.compat;

import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CoopNexerelinDiplomacyReplicaTest {
    private static final long MAX_AGE = CoopNexerelinDiplomacyReplica.DEFAULT_MAX_AGE_MILLIS;

    private static CoopMessages.Message message(String session, long seq, String sender, long tick) {
        var snapshot = new CoopNexerelinDiplomacySnapshot(tick,
                List.of(new CoopNexerelinDiplomacySnapshot.Alliance("a", "Alliance", "COOPERATIVE", List.of("f1"))),
                Map.of("f1", new CoopNexerelinDiplomacySnapshot.FactionMetrics("f1", 1f, 2f)));
        return CoopMessages.nexDiplomacySnapshot(session, seq, 1000 + seq,
                CoopNexerelinDiplomacyCodec.encode(snapshot)).withSenderId(sender);
    }

    @Test
    void onlyAcceptsExactAuthenticatedHostSessionAndIncreasingAuthorityTicks() {
        var replica = new CoopNexerelinDiplomacyReplica();
        assertEquals(CoopNexerelinDiplomacyReplica.Outcome.ACCEPTED,
                replica.accept("session-A", "host-player", message("session-A", 1, "host-player", 1), 1000).outcome());
        assertEquals(1L, replica.latestTick());
        assertEquals(CoopNexerelinDiplomacyReplica.Outcome.STALE_TICK,
                replica.accept("session-A", "host-player", message("session-A", 2, "host-player", 1), 2000).outcome());
        assertEquals(CoopNexerelinDiplomacyReplica.Outcome.WRONG_SENDER,
                replica.accept("session-A", "host-player", message("session-A", 3, "guest-player", 2), 3000).outcome());
        assertEquals(CoopNexerelinDiplomacyReplica.Outcome.WRONG_SESSION,
                replica.accept("session-A", "host-player", message("old-session", 4, "host-player", 2), 4000).outcome());
        assertEquals(1L, replica.latestTick());
        assertEquals("a", replica.latest(4000, MAX_AGE).alliances().get(0).id());
    }

    @Test
    void rejectsWrongTypeAndMalformedSnapshotWithoutChangingMirror() {
        var replica = new CoopNexerelinDiplomacyReplica();
        assertEquals(CoopNexerelinDiplomacyReplica.Outcome.WRONG_TYPE,
                replica.accept("s", "h", new CoopMessages.Message(CoopMessages.Type.PING, "s", 1, 1, "{}", "h"), 1000).outcome());
        var malformed = new CoopMessages.Message(CoopMessages.Type.NEX_DIPLOMACY_SNAPSHOT,
                "s", 2, 2, "{\"body\":\"invalid\"}", "h");
        assertEquals(CoopNexerelinDiplomacyReplica.Outcome.INVALID_BODY,
                replica.accept("s", "h", malformed, 1000).outcome());
        assertNull(replica.latest(1000, MAX_AGE));
    }

    @Test
    void resetClearsSessionAndTickFence() {
        var replica = new CoopNexerelinDiplomacyReplica();
        replica.accept("s", "h", message("s", 1, "h", 7), 1000);
        replica.reset();
        assertNull(replica.latest(1000, MAX_AGE));
        assertEquals(-1L, replica.latestTick());
        assertEquals(CoopNexerelinDiplomacyReplica.Outcome.ACCEPTED,
                replica.accept("s", "h", message("s", 2, "h", 1), 2000).outcome());
    }

    @Test
    void staleMirrorExpiresAfterThreeMissedPollsButRetainsReplayFence() {
        var replica = new CoopNexerelinDiplomacyReplica();
        assertEquals(CoopNexerelinDiplomacyReplica.Outcome.ACCEPTED,
                replica.accept("session-A", "host", message("session-A", 1, "host", 10), 10_000).outcome());
        assertTrue(replica.isFresh(55_000, MAX_AGE)); // boundary inclusive
        assertNull(replica.latest(55_001, MAX_AGE));
        assertEquals(10L, replica.latestTick()); // expiry must not reopen old-tick replay
        assertEquals(CoopNexerelinDiplomacyReplica.Outcome.STALE_TICK,
                replica.accept("session-A", "host", message("session-A", 2, "host", 10), 56_000).outcome());
        assertEquals(CoopNexerelinDiplomacyReplica.Outcome.ACCEPTED,
                replica.accept("session-A", "host", message("session-A", 3, "host", 11), 56_001).outcome());
        assertEquals(11L, replica.latest(56_001, MAX_AGE).authorityTick());
    }

    @Test
    void clockRollbackFailsClosedAndClearsVisibleSnapshot() {
        var replica = new CoopNexerelinDiplomacyReplica();
        replica.accept("s", "h", message("s", 1, "h", 1), 50_000);
        assertNull(replica.latest(49_999, MAX_AGE));
        assertEquals(1L, replica.latestTick());
        assertTrue(replica.accept("s", "h", message("s", 2, "h", 2), 50_001).outcome()
                == CoopNexerelinDiplomacyReplica.Outcome.ACCEPTED);
    }

    @Test
    void authorityCannotChangeWithoutSessionReset() {
        var replica = new CoopNexerelinDiplomacyReplica();
        replica.accept("s", "host-A", message("s", 1, "host-A", 1), 1000);
        assertEquals(CoopNexerelinDiplomacyReplica.Outcome.WRONG_AUTHORITY,
                replica.accept("s", "host-B", message("s", 2, "host-B", 2), 2000).outcome());
        assertNull(replica.latest(2000, MAX_AGE));
        // Even a late packet from old host-A must not preserve a visible snapshot once local
        // authenticated session metadata reports a different authority under the same session ID.
        assertEquals(CoopNexerelinDiplomacyReplica.Outcome.WRONG_AUTHORITY,
                replica.accept("s", "host-B", message("s", 3, "host-A", 3), 2500).outcome());
        // The old authority pin remains in force until the session is explicitly reset.
        assertEquals(CoopNexerelinDiplomacyReplica.Outcome.WRONG_AUTHORITY,
                replica.accept("s", "host-B", message("s", 4, "host-B", 4), 3000).outcome());
        assertEquals(CoopNexerelinDiplomacyReplica.Outcome.ACCEPTED,
                replica.accept("s2", "host-B", message("s2", 4, "host-B", 1), 4000).outcome());
    }

    @Test
    void observingANewExpectedSessionClearsTheOldMirrorBeforeValidatingItsFirstFrame() {
        var replica = new CoopNexerelinDiplomacyReplica();
        replica.accept("old-session", "host-A", message("old-session", 1, "host-A", 12), 1000);
        assertNotNull(replica.latest(1000, MAX_AGE));
        assertEquals(CoopNexerelinDiplomacyReplica.Outcome.WRONG_SESSION,
                replica.accept("new-session", "host-B", message("old-session", 2, "host-B", 13), 2000).outcome());
        assertNull(replica.latest(2000, MAX_AGE));
        assertEquals(-1L, replica.latestTick());
        assertEquals(CoopNexerelinDiplomacyReplica.Outcome.ACCEPTED,
                replica.accept("new-session", "host-B", message("new-session", 3, "host-B", 1), 3000).outcome());
    }

    @Test
    void invalidLocalReceiveClockIsRejected() {
        var replica = new CoopNexerelinDiplomacyReplica();
        assertEquals(CoopNexerelinDiplomacyReplica.Outcome.INVALID_RECEIVE_TIME,
                replica.accept("s", "h", message("s", 1, "h", 1), -1).outcome());
        assertNull(replica.latest(1000, MAX_AGE));
    }
}
