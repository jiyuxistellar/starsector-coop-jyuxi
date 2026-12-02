package coop.session;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CoopLobbyPeerProgressRegistryTest {
    @Test
    void reportsAreIndependentAndStableInInsertionOrder() {
        CoopLobbyPeerProgressRegistry registry = new CoopLobbyPeerProgressRegistry();
        registry.report("guest-a", CoopJoinPhase.SEED_LOCKED, true);
        registry.report("guest-b", CoopJoinPhase.LINK_ESTABLISHED, false);

        assertEquals(CoopJoinPhase.SEED_LOCKED, registry.find("guest-a").reportedPhase());
        assertTrue(registry.find("guest-a").reportedReady());
        assertTrue(registry.find("guest-a").pending());
        assertEquals(CoopJoinPhase.LINK_ESTABLISHED, registry.find("guest-b").reportedPhase());
        assertFalse(registry.find("guest-b").reportedReady());
        assertEquals(List.of("guest-a", "guest-b"), registry.snapshots().stream()
                .map(CoopLobbyPeerProgressRegistry.ProgressSnapshot::playerId).toList());
    }

    @Test
    void applyingOnePlayersReadyReportDoesNotConsumeAnotherPlayersPendingReport() {
        CoopLobbyPeerProgressRegistry registry = new CoopLobbyPeerProgressRegistry();
        var a = registry.report("guest-a", CoopJoinPhase.SNAPSHOT_APPLIED, true);
        var b = registry.report("guest-b", CoopJoinPhase.SNAPSHOT_APPLIED, false);

        assertTrue(registry.markApplied("guest-a", a.revision()));
        assertFalse(registry.find("guest-a").pending());
        assertTrue(registry.find("guest-b").pending());
        assertTrue(registry.markApplied("guest-b", b.revision()));
        assertFalse(registry.find("guest-b").pending());
    }

    @Test
    void newerReportCannotBeClearedByADeferredApplyFromAnOlderRevision() {
        CoopLobbyPeerProgressRegistry registry = new CoopLobbyPeerProgressRegistry();
        var oldReport = registry.report("guest-a", CoopJoinPhase.SNAPSHOT_APPLIED, true);
        var newReport = registry.report("guest-a", CoopJoinPhase.SNAPSHOT_APPLIED, false);

        assertNotEquals(oldReport.revision(), newReport.revision());
        assertFalse(registry.markApplied("guest-a", oldReport.revision()));
        assertTrue(registry.find("guest-a").pending());
        assertFalse(registry.find("guest-a").reportedReady());
        assertTrue(registry.markApplied("guest-a", newReport.revision()));
        assertFalse(registry.find("guest-a").pending());
    }

    @Test
    void removingOrResettingOnePlayerDoesNotLeakItsReadinessIntoAReplacementPlayer() {
        CoopLobbyPeerProgressRegistry registry = new CoopLobbyPeerProgressRegistry();
        registry.report("old-guest", CoopJoinPhase.READY, true);
        registry.report("staying-guest", CoopJoinPhase.SNAPSHOT_APPLIED, false);

        assertTrue(registry.remove("old-guest"));
        assertNull(registry.find("old-guest"));
        assertEquals(CoopJoinPhase.SNAPSHOT_APPLIED, registry.find("staying-guest").reportedPhase());
        registry.clear();
        var newReport = registry.report("old-guest", CoopJoinPhase.LINK_ESTABLISHED, false);
        assertFalse(registry.markApplied("old-guest", newReport.revision() - 1L));
        assertTrue(registry.find("old-guest").pending());
    }

    @Test
    void rejectsBlankIdsAndNullPhases() {
        CoopLobbyPeerProgressRegistry registry = new CoopLobbyPeerProgressRegistry();
        assertThrows(IllegalArgumentException.class,
                () -> registry.report("  ", CoopJoinPhase.READY, true));
        assertThrows(NullPointerException.class,
                () -> registry.report("guest-a", null, true));
    }
}
