package coop.fleet;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CoopPlayerFleetRelayCodecTest {
    @Test
    void roundTripsPlayerIdentityAndOpaqueTickBody() {
        String playerId = "guest|two\n/玩家";
        String tick = "corvus|1.0|2.0|3.0|4.0|1|hash|0|1";

        CoopPlayerFleetRelayCodec.Relay decoded = CoopPlayerFleetRelayCodec.decode(
                CoopPlayerFleetRelayCodec.encode(playerId, tick));

        assertEquals(playerId, decoded.playerId());
        assertEquals(tick, decoded.encodedTick());
    }

    @Test
    void rejectsUnknownVersion() {
        assertThrows(IllegalArgumentException.class,
                () -> CoopPlayerFleetRelayCodec.decode("PFR2\nYWJj\ntick"));
    }

    @Test
    void rejectsMissingIdentityOrTick() {
        assertThrows(IllegalArgumentException.class,
                () -> CoopPlayerFleetRelayCodec.decode("PFR1\n\ntick"));
        assertThrows(IllegalArgumentException.class,
                () -> CoopPlayerFleetRelayCodec.decode("PFR1\nZ3Vlc3Q=\n"));
    }
}
