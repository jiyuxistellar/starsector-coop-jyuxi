package coop.combat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoopCombatInputCommandTest {
    @Test
    void completeInputCommandRoundTripsAndClampsAxes() {
        CoopCombatInputCommand input = new CoopCombatInputCommand("s|1", "b\n2", "guest", 7, 910,
                "guest-ship", 1.8f, -0.4f, -2f, 0x21L, 1, true, false, "enemy\\ship");
        CoopCombatInputCommand decoded = CoopCombatInputCommand.decodeBody(input.encodeBody());
        assertEquals(input, decoded);
        assertEquals(1f, decoded.throttle());
        assertEquals(-1f, decoded.turn());
    }

    @Test
    void versionTwoBodyCarriesARequiredPeerSessionLease() {
        CoopCombatInputCommand input = new CoopCombatInputCommand("shared-session", "battle", "guest-2", "lease-guest-2",
                3, 140, new CoopBattleEntityId("guest-2", "fleet-member:abc").wireKey(),
                0.25f, 0f, -0.5f, 0, -1, false, false, "");
        String encoded = input.encodeBody();
        assertTrue(encoded.startsWith("I|7|"));
        assertEquals(input, CoopCombatInputCommand.decodeBody(encoded));
        assertThrows(IllegalArgumentException.class,
                () -> new CoopCombatInputCommand("s", "b", "g", " ", 1, 1, "ship", 0, 0, 0, 0, -1, false, false, ""));
    }

    @Test
    void rejectsBadIdentitySequenceTimeAxesShieldStateAndVersion() {
        assertThrows(IllegalArgumentException.class, () -> input(" ", "b", "guest", 0, 0, "ship"));
        assertThrows(IllegalArgumentException.class, () -> input("s", "b", "guest", -1, 0, "ship"));
        assertThrows(IllegalArgumentException.class, () -> input("s", "b", "guest", 1, -1, "ship"));
        assertThrows(IllegalArgumentException.class, () -> new CoopCombatInputCommand("s", "b", "g", 1, 0,
                "ship", Float.NaN, 0, 0, 0, -1, false, false, ""));
        assertThrows(IllegalArgumentException.class, () -> new CoopCombatInputCommand("s", "b", "g", 1, 0,
                "ship", 0, 0, 0, 0, 2, false, false, ""));
        assertThrows(IllegalArgumentException.class, () -> CoopCombatInputCommand.decodeBody("I|99|s|b|g|1|1|ship|0|0|0|0|-1|0|0|"));
    }

    private static CoopCombatInputCommand input(String s, String b, String p, long seq, long time, String entity) {
        return new CoopCombatInputCommand(s, b, p, seq, time, entity, 0, 0, 0, 0, -1, false, false, "");
    }
}
