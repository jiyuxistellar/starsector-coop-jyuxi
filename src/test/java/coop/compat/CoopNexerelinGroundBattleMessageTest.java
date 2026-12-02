package coop.compat;

import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoopNexerelinGroundBattleMessageTest {
    @Test
    void envelopeRoundTripsBoundedGroundBattleSnapshotAsReplaceableSnapshot() {
        var snapshot = CoopNexerelinGroundBattleFixtures.sample(12);
        String body = CoopNexerelinGroundBattleCodec.encode(snapshot);
        var outgoing = CoopMessages.nexGroundBattleSnapshot("session", 8, 90, body).withSenderId("host");
        var incoming = CoopMessages.decode(CoopMessages.encode(outgoing));
        assertEquals(CoopMessages.Type.NEX_GROUND_BATTLE_SNAPSHOT, incoming.type());
        assertEquals("host", incoming.senderId());
        assertEquals(body, CoopMessages.parseNexGroundBattleSnapshot(incoming));
        assertEquals(snapshot, CoopNexerelinGroundBattleCodec.decode(CoopMessages.parseNexGroundBattleSnapshot(incoming)));
        assertFalse(CoopMessages.isReliableOneShot(incoming.type()));
    }

    @Test
    void rejectsWrongTypeAndOversizedGroundBattleBody() {
        assertThrows(IllegalArgumentException.class,
                () -> CoopMessages.parseNexGroundBattleSnapshot(CoopMessages.ping("s", 1, 1)));
        assertThrows(IllegalArgumentException.class,
                () -> CoopMessages.nexGroundBattleSnapshot("s", 1, 1,
                        "A".repeat(CoopNexerelinGroundBattleCodec.MAX_ENCODED_CHARS + 1)));
    }
}
