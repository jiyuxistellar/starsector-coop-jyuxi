package coop.career;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NativeDiktatPatrolStateTest {
    @Test void checksTheRemainingRosterOnlyAfterTheRoomHasSettledTheLostHull() {
        var offer = new NativeDiktatHandoverLedger.Offer("transfer", "owner", "lion-patrol", "commander", "original",
                NativeDiktatHandoverLedger.Choice.DIRECT);
        var escrow = NativeDiktatHandoverLedger.Escrow.capture(offer, "prior-surrender-state");
        var state = new NativeDiktatPatrolState("askonia", 21.5f, -0f, Set.of("support", "escort"), null);
        var received = NativeDiktatPatrolState.read(state.wire());
        assertEquals(state, received);
        assertEquals(Float.floatToRawIntBits(-0f), Float.floatToRawIntBits(received.y()));
        assertFalse(received.matchesRecipient(escrow, Set.of("escort", "support"), false));
        assertFalse(received.matchesRecipient(escrow, Set.of("escort"), true));
        assertFalse(received.matchesRecipient(escrow, Set.of("escort", "support", "original"), true));
        assertTrue(received.matchesRecipient(escrow, Set.of("escort", "support"), true));
    }

    @Test void rejectsAmbiguousMembersAndNonFinitePositionsOnTheWire() {
        assertThrows(IllegalArgumentException.class, () -> NativeDiktatPatrolState.read(
                List.of("askonia", "0x1.0p0", "0x1.0p0", List.of("escort", "escort"), "")));
        assertThrows(IllegalArgumentException.class, () -> NativeDiktatPatrolState.read(
                List.of("askonia", "NaN", "0x1.0p0", List.of("escort"), "")));
        assertThrows(IllegalArgumentException.class, () -> NativeDiktatPatrolState.read(
                List.of("askonia", "0x1.0p0", "0x1.0p0", List.of("support", "escort"), "")));
    }
}
