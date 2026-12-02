package coop.compat;

import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoopNexerelinCovertActionReplicaTest {
    private static CoopMessages.Message message(String session, String sender, long tick) {
        String body = CoopNexerelinCovertActionCodec.encode(CoopNexerelinCovertActionFixtures.sample(tick));
        return CoopMessages.nexCovertActionSnapshot(session, tick, tick * 1000, body).withSenderId(sender);
    }

    @Test
    void requiresHostSessionAndIncreasingTickAndExpiresWithoutDroppingReplayFence() {
        var replica = new CoopNexerelinCovertActionReplica();
        assertEquals(CoopNexerelinCovertActionReplica.Outcome.ACCEPTED,
                replica.accept("s", "host", message("s", "host", 3), 5000).outcome());
        assertEquals(3, replica.latestTick());
        assertEquals(CoopNexerelinCovertActionReplica.Outcome.STALE_TICK,
                replica.accept("s", "host", message("s", "host", 3), 5100).outcome());
        assertEquals(CoopNexerelinCovertActionReplica.Outcome.WRONG_SENDER,
                replica.accept("s", "host", message("s", "guest", 4), 5200).outcome());
        assertNull(replica.latest(25_001, 20_000));
        assertEquals(3, replica.latestTick());
        assertEquals(CoopNexerelinCovertActionReplica.Outcome.STALE_TICK,
                replica.accept("s", "host", message("s", "host", 3), 26_000).outcome());
        assertEquals(CoopNexerelinCovertActionReplica.Outcome.ACCEPTED,
                replica.accept("s2", "host", message("s2", "host", 1), 27_000).outcome());
    }

    @Test
    void rejectsWrongTypeMalformedBodyAndHostIdentityChange() {
        var replica = new CoopNexerelinCovertActionReplica();
        assertEquals(CoopNexerelinCovertActionReplica.Outcome.WRONG_TYPE,
                replica.accept("s", "host", CoopMessages.ping("s", 1, 1).withSenderId("host"), 10).outcome());
        assertEquals(CoopNexerelinCovertActionReplica.Outcome.INVALID_BODY,
                replica.accept("s", "host", CoopMessages.nexCovertActionSnapshot("s", 1, 1, "bad").withSenderId("host"), 10).outcome());
        assertEquals(CoopNexerelinCovertActionReplica.Outcome.ACCEPTED,
                replica.accept("s", "host", message("s", "host", 2), 20).outcome());
        assertEquals(CoopNexerelinCovertActionReplica.Outcome.WRONG_AUTHORITY,
                replica.accept("s", "new-host", message("s", "new-host", 3), 30).outcome());
        assertNull(replica.latest(30, 20_000));
        assertEquals(2, replica.latestTick());
    }
}
