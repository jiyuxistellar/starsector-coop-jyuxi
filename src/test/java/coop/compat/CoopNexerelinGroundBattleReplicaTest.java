package coop.compat;

import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoopNexerelinGroundBattleReplicaTest {
    private static CoopMessages.Message message(String session, String sender, long tick) {
        String body = CoopNexerelinGroundBattleCodec.encode(CoopNexerelinGroundBattleFixtures.sample(tick));
        return CoopMessages.nexGroundBattleSnapshot(session, tick, tick * 1000, body).withSenderId(sender);
    }

    @Test
    void requiresAuthenticatedHostCurrentSessionAndStrictlyIncreasingTick() {
        var replica = new CoopNexerelinGroundBattleReplica();
        assertEquals(CoopNexerelinGroundBattleReplica.Outcome.ACCEPTED,
                replica.accept("s", "host", message("s", "host", 3), 5000).outcome());
        assertEquals(3, replica.latestTick());
        assertEquals(CoopNexerelinGroundBattleReplica.Outcome.STALE_TICK,
                replica.accept("s", "host", message("s", "host", 3), 5100).outcome());
        assertEquals(CoopNexerelinGroundBattleReplica.Outcome.WRONG_SENDER,
                replica.accept("s", "host", message("s", "guest", 4), 5200).outcome());
        assertEquals(CoopNexerelinGroundBattleReplica.Outcome.WRONG_SESSION,
                replica.accept("s", "host", message("other", "host", 4), 5300).outcome());
        assertEquals(3, replica.latest(5300, 20_000).authorityTick());
    }

    @Test
    void expiryHidesGroundBattleButPreservesReplayFenceAndNewSessionResetsIt() {
        var replica = new CoopNexerelinGroundBattleReplica();
        assertEquals(CoopNexerelinGroundBattleReplica.Outcome.ACCEPTED,
                replica.accept("one", "host", message("one", "host", 9), 1000).outcome());
        assertNull(replica.latest(21_001, 20_000));
        assertEquals(9, replica.latestTick());
        assertEquals(CoopNexerelinGroundBattleReplica.Outcome.STALE_TICK,
                replica.accept("one", "host", message("one", "host", 9), 21_002).outcome());
        assertEquals(CoopNexerelinGroundBattleReplica.Outcome.ACCEPTED,
                replica.accept("two", "host", message("two", "host", 1), 22_000).outcome());
        assertEquals(1, replica.latest(22_000, 20_000).authorityTick());
    }

    @Test
    void refusesWrongTypeMalformedPayloadAndHostMigrationWithoutInventingState() {
        var replica = new CoopNexerelinGroundBattleReplica();
        assertEquals(CoopNexerelinGroundBattleReplica.Outcome.WRONG_TYPE,
                replica.accept("s", "host", CoopMessages.ping("s", 1, 1).withSenderId("host"), 10).outcome());
        var malformed = CoopMessages.nexGroundBattleSnapshot("s", 1, 1, "bad").withSenderId("host");
        assertEquals(CoopNexerelinGroundBattleReplica.Outcome.INVALID_BODY,
                replica.accept("s", "host", malformed, 10).outcome());
        assertNull(replica.latest(10, 20_000));
        assertEquals(CoopNexerelinGroundBattleReplica.Outcome.ACCEPTED,
                replica.accept("s", "host", message("s", "host", 2), 20).outcome());
        assertEquals(CoopNexerelinGroundBattleReplica.Outcome.WRONG_AUTHORITY,
                replica.accept("s", "new-host", message("s", "new-host", 3), 30).outcome());
        assertNull(replica.latest(30, 20_000));
        assertEquals(2, replica.latestTick());
    }
}
