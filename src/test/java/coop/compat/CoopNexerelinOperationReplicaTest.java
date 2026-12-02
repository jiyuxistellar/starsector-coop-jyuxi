package coop.compat;

import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CoopNexerelinOperationReplicaTest {
    private static CoopMessages.Message message(String session, String sender, long tick) {
        String body = CoopNexerelinOperationCodec.encode(CoopNexerelinOperationCodecTest.sample(tick));
        return CoopMessages.nexOperationIntelSnapshot(session, tick, tick * 1000, body).withSenderId(sender);
    }

    @Test
    void onlyAcceptsAuthenticatedHostCurrentSessionAndIncreasingTicks() {
        var replica = new CoopNexerelinOperationReplica();
        assertEquals(CoopNexerelinOperationReplica.Outcome.ACCEPTED,
                replica.accept("s", "host", message("s", "host", 2), 10_000).outcome());
        assertEquals(2, replica.latestTick());
        assertEquals(CoopNexerelinOperationReplica.Outcome.STALE_TICK,
                replica.accept("s", "host", message("s", "host", 2), 10_100).outcome());
        assertEquals(CoopNexerelinOperationReplica.Outcome.WRONG_SENDER,
                replica.accept("s", "host", message("s", "guest", 3), 10_200).outcome());
        assertEquals(CoopNexerelinOperationReplica.Outcome.WRONG_SESSION,
                replica.accept("s", "host", message("different", "host", 3), 10_300).outcome());
        assertEquals(2, replica.latest(10_300, 20_000).authorityTick());
    }

    @Test
    void expiresVisibleMirrorButKeepsReplayFenceAndResetsFenceOnNewSession() {
        var replica = new CoopNexerelinOperationReplica();
        assertEquals(CoopNexerelinOperationReplica.Outcome.ACCEPTED,
                replica.accept("session-1", "host", message("session-1", "host", 42), 1000).outcome());
        assertNull(replica.latest(21_001, CoopNexerelinOperationReplica.DEFAULT_MAX_AGE_MILLIS));
        assertEquals(42, replica.latestTick());
        assertEquals(CoopNexerelinOperationReplica.Outcome.STALE_TICK,
                replica.accept("session-1", "host", message("session-1", "host", 42), 21_002).outcome());
        assertEquals(CoopNexerelinOperationReplica.Outcome.ACCEPTED,
                replica.accept("session-2", "host", message("session-2", "host", 1), 22_000).outcome());
        assertEquals(1, replica.latest(22_000, 20_000).authorityTick());
    }

    @Test
    void refusesWrongMessageAndMalformedPayloadWithoutInventingState() {
        var replica = new CoopNexerelinOperationReplica();
        assertEquals(CoopNexerelinOperationReplica.Outcome.WRONG_TYPE,
                replica.accept("s", "host", CoopMessages.ping("s", 1, 1).withSenderId("host"), 10).outcome());
        var malformed = CoopMessages.nexOperationIntelSnapshot("s", 1, 1, "not-base64").withSenderId("host");
        assertEquals(CoopNexerelinOperationReplica.Outcome.INVALID_BODY,
                replica.accept("s", "host", malformed, 10).outcome());
        assertNull(replica.latest(10, 20_000));
    }
}
