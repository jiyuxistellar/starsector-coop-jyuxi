package coop.compat;

import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CoopNexerelinOperationMessageTest {
    @Test
    void envelopeRoundTripsOperationSnapshotAndUsesReplaceableDeliveryPolicy() {
        var snapshot = CoopNexerelinOperationCodecTest.sample(17);
        String body = CoopNexerelinOperationCodec.encode(snapshot);
        var outbound = CoopMessages.nexOperationIntelSnapshot("session-ops", 3, 88, body).withSenderId("host-player");
        var inbound = CoopMessages.decode(CoopMessages.encode(outbound));
        assertEquals(CoopMessages.Type.NEX_OPERATION_INTEL_SNAPSHOT, inbound.type());
        assertEquals("host-player", inbound.senderId());
        assertEquals(body, CoopMessages.parseNexOperationIntelSnapshot(inbound));
        assertEquals(snapshot, CoopNexerelinOperationCodec.decode(CoopMessages.parseNexOperationIntelSnapshot(inbound)));
        assertFalse(CoopMessages.isReliableOneShot(inbound.type()));
    }

    @Test
    void rejectsWrongTypeAndOversizedWireBodies() {
        assertThrows(IllegalArgumentException.class,
                () -> CoopMessages.parseNexOperationIntelSnapshot(CoopMessages.ping("s", 1, 1)));
        assertThrows(IllegalArgumentException.class,
                () -> CoopMessages.nexOperationIntelSnapshot("s", 1, 1,
                        "A".repeat(CoopNexerelinOperationCodec.MAX_ENCODED_CHARS + 1)));
    }
}
