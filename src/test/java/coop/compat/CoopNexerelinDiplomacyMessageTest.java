package coop.compat;

import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CoopNexerelinDiplomacyMessageTest {
    @Test
    void messageEnvelopeRoundTripsBodyAndSender() {
        var snapshot = new CoopNexerelinDiplomacySnapshot(8,
                List.of(new CoopNexerelinDiplomacySnapshot.Alliance("id", "星际", "COOPERATIVE", List.of("f"))),
                Map.of("f", new CoopNexerelinDiplomacySnapshot.FactionMetrics("f", 0f, null)));
        String body = CoopNexerelinDiplomacyCodec.encode(snapshot);
        var outbound = CoopMessages.nexDiplomacySnapshot("session", 7, 11, body).withSenderId("host");
        var inbound = CoopMessages.decode(CoopMessages.encode(outbound));
        assertEquals(CoopMessages.Type.NEX_DIPLOMACY_SNAPSHOT, inbound.type());
        assertEquals("host", inbound.senderId());
        assertEquals(body, CoopMessages.parseNexDiplomacySnapshot(inbound));
        assertEquals(snapshot, CoopNexerelinDiplomacyCodec.decode(CoopMessages.parseNexDiplomacySnapshot(inbound)));
        assertFalse(CoopMessages.isReliableOneShot(inbound.type()));
    }

    @Test
    void rejectsWrongMessageTypeAndOversizeBody() {
        assertThrows(IllegalArgumentException.class,
                () -> CoopMessages.parseNexDiplomacySnapshot(CoopMessages.ping("s", 1, 1)));
        assertThrows(IllegalArgumentException.class, () -> CoopMessages.nexDiplomacySnapshot("s", 1, 1,
                "A".repeat(CoopNexerelinDiplomacyCodec.MAX_ENCODED_CHARS + 1)));
    }
}
