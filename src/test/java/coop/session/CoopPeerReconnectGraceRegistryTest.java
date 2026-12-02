package coop.session;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoopPeerReconnectGraceRegistryTest {
    @Test
    void peersHaveIndependentDeadlinesAndExpirationDoesNotClearOtherWindows() {
        CoopPeerReconnectGraceRegistry registry = new CoopPeerReconnectGraceRegistry(10_000L);
        var a = registry.begin("player-a", "session-1", "lease-a", 1_000L, 1L).orElseThrow();
        var b = registry.begin("player-b", "session-1", "lease-b", 3_000L, 2L).orElseThrow();
        assertEquals(11_000L, a.expiresAtMillis());
        assertEquals(13_000L, b.expiresAtMillis());

        var expired = registry.expire(11_000L);
        assertEquals(1, expired.size());
        assertEquals("player-a", expired.get(0).playerId());
        assertFalse(registry.active("player-a", 11_000L));
        assertTrue(registry.active("player-b", 11_000L));
        assertEquals(2_000L, registry.remainingMillis("player-b", 11_000L));
    }

    @Test
    void duplicateDropDoesNotResetDeadlineOrOverwriteTheLease() {
        CoopPeerReconnectGraceRegistry registry = new CoopPeerReconnectGraceRegistry(10_000L);
        var first = registry.begin("player-a", "session-1", "lease-a", 1_000L, 11L).orElseThrow();
        var second = registry.begin("player-a", "session-1", "different-lease", 5_000L, 12L).orElseThrow();
        assertEquals(first, second);
        assertEquals(11L, second.attachGeneration());
        assertEquals(11_000L, second.expiresAtMillis());
    }

    @Test
    void resumeRequiresPlayerSessionAndPeerLeaseAndConsumesOnlyMatchingWindow() {
        CoopPeerReconnectGraceRegistry registry = new CoopPeerReconnectGraceRegistry(10_000L);
        registry.begin("player-a", "session-1", "lease-a", 1_000L, 1L);
        registry.begin("player-b", "session-1", "lease-b", 1_000L, 2L);

        assertEquals(CoopPeerReconnectGraceRegistry.ResumeDecision.REJECT_LEASE_MISMATCH,
                registry.evaluate("player-a", "session-1", "lease-b", 2_000L));
        assertEquals(CoopPeerReconnectGraceRegistry.ResumeDecision.REJECT_SESSION_MISMATCH,
                registry.evaluate("player-a", "old-session", "lease-a", 2_000L));
        assertEquals(CoopPeerReconnectGraceRegistry.ResumeDecision.ACCEPT,
                registry.evaluate("player-a", "session-1", "lease-a", 2_000L));
        assertTrue(registry.resume("player-a", "session-1", "lease-a", 2_000L).isPresent());
        assertFalse(registry.find("player-a").isPresent());
        assertTrue(registry.find("player-b").isPresent());
    }

    @Test
    void successfulReconnectMustRotateOnlyThatPlayersLeaseAndConsumesOnlyItsWindow() {
        CoopPeerReconnectGraceRegistry registry = new CoopPeerReconnectGraceRegistry(10_000L);
        registry.begin("player-a", "session-1", "old-lease-a", 1_000L, 7L);
        registry.begin("player-b", "session-1", "lease-b", 1_000L, 8L);

        assertTrue(registry.completeResumeWithRotatedLease(
                "player-a", "session-1", "old-lease-a", "old-lease-a", 2_000L).isEmpty(),
                "unchanged lease must not count as a completed resume");
        assertTrue(registry.find("player-a").isPresent(), "failed rotation must leave the grace window intact");

        var resumed = registry.completeResumeWithRotatedLease(
                "player-a", "session-1", "old-lease-a", "new-lease-a", 2_000L).orElseThrow();
        assertEquals(7L, resumed.attachGeneration());
        assertEquals(CoopPeerReconnectGraceRegistry.ResumeDecision.REJECT_NOT_WAITING,
                registry.evaluate("player-a", "session-1", "old-lease-a", 2_001L),
                "consumed grace window must no longer accept the stale lease");
        assertTrue(registry.active("player-b", 2_001L),
                "one visitor resuming must not consume another visitor's window");
    }

    @Test
    void mismatchedOldLeaseCannotConsumeGraceWindow() {
        CoopPeerReconnectGraceRegistry registry = new CoopPeerReconnectGraceRegistry(10_000L);
        registry.begin("player-a", "session-1", "old-lease-a", 1_000L, 7L);
        assertTrue(registry.completeResumeWithRotatedLease(
                "player-a", "session-1", "stale-lease", "new-lease-a", 2_000L).isEmpty());
        assertTrue(registry.active("player-a", 2_000L));
    }

    @Test
    void expiredWindowCannotResumeAndZeroGraceDoesNotCreateWindow() {
        CoopPeerReconnectGraceRegistry registry = new CoopPeerReconnectGraceRegistry(1_000L);
        registry.begin("player-a", "session-1", "lease-a", 100L, 1L);
        assertEquals(CoopPeerReconnectGraceRegistry.ResumeDecision.REJECT_EXPIRED,
                registry.evaluate("player-a", "session-1", "lease-a", 1_100L));
        assertEquals(1, registry.expire(1_100L).size());

        CoopPeerReconnectGraceRegistry disabled = new CoopPeerReconnectGraceRegistry(0L);
        assertTrue(disabled.begin("player-a", "session-1", "lease-a", 100L, 1L).isEmpty());
    }
}
