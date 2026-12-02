package coop.compat;

import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoopNexerelinCovertActionMessageTest {
    @Test
    void envelopeRoundTripsReadOnlyCovertActionSnapshotAsCoalescibleState() {
        var snapshot = CoopNexerelinCovertActionFixtures.sample(12);
        String body = CoopNexerelinCovertActionCodec.encode(snapshot);
        var outgoing = CoopMessages.nexCovertActionSnapshot("session", 8, 90, body).withSenderId("host");
        var incoming = CoopMessages.decode(CoopMessages.encode(outgoing));
        assertEquals(CoopMessages.Type.NEX_COVERT_ACTION_SNAPSHOT, incoming.type());
        assertEquals("host", incoming.senderId());
        assertEquals(body, CoopMessages.parseNexCovertActionSnapshot(incoming));
        assertEquals(snapshot, CoopNexerelinCovertActionCodec.decode(CoopMessages.parseNexCovertActionSnapshot(incoming)));
        assertFalse(CoopMessages.isReliableOneShot(incoming.type()));
    }

    @Test
    void rejectsWrongTypeAndOversizedBody() {
        assertThrows(IllegalArgumentException.class, () ->
                CoopMessages.parseNexCovertActionSnapshot(CoopMessages.ping("s", 1, 1)));
        assertThrows(IllegalArgumentException.class, () -> CoopMessages.nexCovertActionSnapshot("s", 1, 1,
                "A".repeat(CoopNexerelinCovertActionCodec.MAX_ENCODED_CHARS + 1)));
    }
}
