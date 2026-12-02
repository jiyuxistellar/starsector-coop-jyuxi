package coop.net;

import coop.combat.CoopCombatAuthorityFrame;
import coop.combat.CoopCombatInputCommand;
import coop.combat.CoopSharedCombatFrame;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CoopCombatAuthorityMessageTest {
    @Test
    void combatInputIsRoundTrippedThroughTheRealEnvelope() {
        CoopCombatInputCommand input = new CoopCombatInputCommand("session", "battle", "guest", 17,
                272, "guest-ship", .8f, -.3f, .2f, 5, 1, false, true, "enemy-ship");
        CoopMessages.Message encoded = CoopMessages.combatInput("session", 18, 300, input)
                .withSenderId("guest");
        CoopMessages.Message decoded = CoopMessages.decode(CoopMessages.encode(encoded));

        assertEquals(CoopMessages.Type.COMBAT_INPUT, decoded.type());
        assertEquals("guest", decoded.senderId());
        assertEquals(input, CoopMessages.parseCombatInput(decoded));
        assertThrows(IllegalArgumentException.class, () -> CoopMessages.combatInput("other", 1, 1, input));
    }

    @Test
    void hostAuthorityFrameIsRoundTrippedThroughTheRealEnvelope() {
        var entity = new CoopCombatAuthorityFrame.EntityState("host-ship", "host",
                CoopSharedCombatFrame.EntityKind.SHIP, CoopSharedCombatFrame.Side.FRIENDLY,
                "onslaught", "Host Ship", 1, 2, 3, 4, 5, 0, .9f, .1f, .2f, true);
        CoopCombatAuthorityFrame frame = new CoopCombatAuthorityFrame("session", "battle", "host", 4, 64,
                List.of(entity), List.of(new CoopCombatAuthorityFrame.WeaponState("host-ship", "WS1",
                "heavy_autocannon", 12, 4, true, false)), List.of());
        CoopMessages.Message decoded = CoopMessages.decode(CoopMessages.encode(
                CoopMessages.combatAuthorityFrame("session", 19, 400, frame).withSenderId("host")));

        assertEquals(CoopMessages.Type.COMBAT_AUTHORITY_FRAME, decoded.type());
        assertEquals(frame, CoopMessages.parseCombatAuthorityFrame(decoded));
        assertThrows(IllegalArgumentException.class, () -> CoopMessages.combatAuthorityFrame("other", 1, 1, frame));
    }

    @Test
    void highRateCombatMessagesAreTransientAndAreNotReplayedAcrossReconnect() {
        assertFalse(CoopMessages.isReliableOneShot(CoopMessages.Type.COMBAT_INPUT));
        assertFalse(CoopMessages.isReliableOneShot(CoopMessages.Type.COMBAT_AUTHORITY_FRAME));
        assertTrue(CoopNetPump.isHighFrequency(CoopMessages.Type.COMBAT_INPUT));
        assertTrue(CoopNetPump.isHighFrequency(CoopMessages.Type.COMBAT_AUTHORITY_FRAME));
        assertFalse(CoopNetPump.survivesTheDropEdge(CoopMessages.Type.COMBAT_INPUT));
        assertFalse(CoopNetPump.survivesTheDropEdge(CoopMessages.Type.COMBAT_AUTHORITY_FRAME));
    }

    @Test
    void parserRejectsWrongKindAndEnvelopeBodySessionMismatch() {
        CoopCombatInputCommand input = new CoopCombatInputCommand("s", "b", "guest", 1,
                1, "ship", 0, 0, 0, 0, -1, false, false, "");
        assertThrows(IllegalArgumentException.class, () -> CoopMessages.parseCombatInput(
                new CoopMessages.Message(CoopMessages.Type.PING, "s", 1, 1, "{}")));
        assertThrows(IllegalArgumentException.class, () -> CoopMessages.parseCombatInput(
                new CoopMessages.Message(CoopMessages.Type.COMBAT_INPUT, "other", 1, 1,
                        "{\"body\":\"I|1|s|b|guest|1|1|ship|0.0|0.0|0.0|0|-1|0|0|\"}")));
    }
}
