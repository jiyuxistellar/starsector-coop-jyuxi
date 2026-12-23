package coop.fleet;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CoopPlayerFleetMirrorRegistryTest {
    private static final String HASH_A = "aaaaaaaaaaaaaaaa";
    private static final String HASH_B = "bbbbbbbbbbbbbbbb";

    private static final class FakeMirror extends CoopFleetMirror {
        final List<CoopFleetSnapshot> applied = new ArrayList<>();
        final List<Double> cursors = new ArrayList<>();
        int shieldAsserts;
        int sensorAsserts;
        boolean disposed;

        FakeMirror() {
            super(() -> null, new CoopPresenceIndicator());
        }

        @Override
        public void apply(CoopFleetSnapshot snapshot, String localPlayerFactionId,
                          double sampleTimeSeconds) {
            applied.add(snapshot);
        }

        @Override
        public void advanceMotion(double cursorSeconds) {
            cursors.add(cursorSeconds);
        }

        @Override
        public void advanceMotion(double cursorSeconds, double gameDtSeconds) {
            advanceMotion(cursorSeconds);
        }

        @Override
        public void assertEngagementShield(long nowMillis) {
            shieldAsserts++;
        }

        @Override
        public void assertSensorState() {
            sensorAsserts++;
        }

        @Override
        public void dispose() {
            disposed = true;
        }
    }

    private final Map<String, FakeMirror> created = new HashMap<>();

    private CoopPlayerFleetMirrorRegistry registry(int capacity) {
        return new CoopPlayerFleetMirrorRegistry(id -> {
            FakeMirror mirror = new FakeMirror();
            created.put(id, mirror);
            return mirror;
        }, capacity);
    }

    private static CoopFleetRoster roster(String id, String name, String hash) {
        return new CoopFleetRoster(id, name, "hegemony", hash, List.of());
    }

    private static CoopFleetSnapshot.Tick tick(String hash, float x) {
        return new CoopFleetSnapshot.Tick("corvus", x, 10f, 0.5f, 0f, true,
                CoopSensorSync.Profile.UNKNOWN, hash, List.of());
    }

    private static CoopPlayerFleetMirrorRegistry.ApplyResult apply(
            CoopPlayerFleetMirrorRegistry registry, String id, String name, String hash,
            long sampleMillis, float x) {
        return registry.applyTick(id, name, tick(hash, x), sampleMillis, 0L, sampleMillis,
                "hegemony", null, null, null);
    }

    @Test
    void changingPrimaryDoesNotShareACommanderOrRosterWithTheFormerPrimary() {
        var sharedMirror = new FakeMirror();
        var sharedCache = new CoopRosterCache();
        var timeline = new CoopMotionTimeline();
        var registry = new CoopPlayerFleetMirrorRegistry(id -> new FakeMirror());
        assertTrue(registry.ensurePeer("a", "A", sharedMirror, sharedCache, timeline));
        assertTrue(registry.ensurePeer("b", "B", sharedMirror, sharedCache, timeline));
        assertSame(sharedMirror, registry.mirrorFor("a"));
        assertNotSame(sharedMirror, registry.mirrorFor("b"));
        assertNotSame(sharedCache, registry.rosterCacheFor("b"));
    }

    @Test
    void eachPlayerGetsAnIndependentRosterCacheAndMirror() {
        CoopPlayerFleetMirrorRegistry registry = registry(4);
        assertTrue(registry.acceptRoster("alice", "Alice", roster("alice", "Alice", HASH_A),
                null, null, null));
        assertTrue(registry.acceptRoster("bob", "Bob", roster("bob", "Bob", HASH_B),
                null, null, null));

        assertEquals(CoopPlayerFleetMirrorRegistry.ApplyResult.APPLIED,
                apply(registry, "alice", "Alice", HASH_A, 100L, 11f));
        assertEquals(CoopPlayerFleetMirrorRegistry.ApplyResult.APPLIED,
                apply(registry, "bob", "Bob", HASH_B, 100L, 22f));

        assertEquals(1, created.get("alice").applied.size());
        assertEquals(1, created.get("bob").applied.size());
        assertEquals("alice", created.get("alice").applied.get(0).playerId());
        assertEquals("bob", created.get("bob").applied.get(0).playerId());
        assertEquals(11f, created.get("alice").applied.get(0).x());
        assertEquals(22f, created.get("bob").applied.get(0).x());
        assertEquals(List.of("alice", "bob"), registry.playerIds());
    }

    @Test
    void rosterIdentityMustMatchAuthenticatedSender() {
        CoopPlayerFleetMirrorRegistry registry = registry(4);

        assertFalse(registry.acceptRoster("alice", "Alice", roster("mallory", "Mallory", HASH_A),
                null, null, null));
        assertEquals(0, registry.size());
    }

    @Test
    void timestampWatermarksAreIndependentPerPlayer() {
        CoopPlayerFleetMirrorRegistry registry = registry(4);
        assertEquals(CoopPlayerFleetMirrorRegistry.ApplyResult.APPLIED,
                apply(registry, "alice", "Alice", HASH_A, 1_000L, 1f));
        assertEquals(CoopPlayerFleetMirrorRegistry.ApplyResult.INVALID_SAMPLE_STAMP,
                apply(registry, "alice", "Alice", HASH_A, 400_000L, 2f));
        // A's rejected future stamp does not poison B's first sample or high-water mark.
        assertEquals(CoopPlayerFleetMirrorRegistry.ApplyResult.APPLIED,
                apply(registry, "bob", "Bob", HASH_B, 900_000_000L, 3f));
        assertEquals(CoopPlayerFleetMirrorRegistry.ApplyResult.INVALID_SAMPLE_STAMP,
                apply(registry, "bob", "Bob", HASH_B, 901_000_000L, 4f));
        assertEquals(1, created.get("alice").applied.size());
        assertEquals(1, created.get("bob").applied.size());
    }

    @Test
    void capacityIsBoundedAtFourRemotePlayers() {
        CoopPlayerFleetMirrorRegistry registry = registry(4);
        for (int i = 1; i <= 4; i++) {
            assertTrue(registry.ensurePeer("p" + i, "Player " + i, null, null, null));
        }
        assertFalse(registry.ensurePeer("p5", "Player 5", null, null, null));
        assertEquals(CoopPlayerFleetMirrorRegistry.ApplyResult.CAPACITY_REACHED,
                apply(registry, "p5", "Player 5", HASH_A, 1L, 0f));
        assertEquals(4, registry.size());
    }

    @Test
    void perPeerMotionTimelinesAdvanceIndependently() {
        CoopPlayerFleetMirrorRegistry registry = registry(4);
        apply(registry, "alice", "Alice", HASH_A, 10_000L, 1f);
        apply(registry, "bob", "Bob", HASH_B, 50_000L, 2f);

        registry.advanceMotion(null, null, Double.NaN, 0.1);

        assertEquals(1, created.get("alice").cursors.size());
        assertEquals(1, created.get("bob").cursors.size());
        assertEquals(9.8, created.get("alice").cursors.get(0), 1e-6);
        assertEquals(49.8, created.get("bob").cursors.get(0), 1e-6);
    }

    @Test
    void shieldsAndSensorPinsCoverEveryRegisteredPlayerMirror() {
        CoopPlayerFleetMirrorRegistry registry = registry(4);
        registry.ensurePeer("alice", "Alice", null, null, null);
        registry.ensurePeer("bob", "Bob", null, null, null);

        registry.assertEngagementShields(12L);
        registry.assertSensorStates();

        for (FakeMirror mirror : created.values()) {
            assertEquals(1, mirror.shieldAsserts);
            assertEquals(1, mirror.sensorAsserts);
        }
    }

    @Test
    void removingOnePeerDoesNotDisposeAnyOtherPlayerMirror() {
        CoopPlayerFleetMirrorRegistry registry = registry(4);
        registry.ensurePeer("alice", "Alice", null, null, null);
        registry.ensurePeer("bob", "Bob", null, null, null);

        assertTrue(registry.removePeer("alice"));

        assertTrue(created.get("alice").disposed);
        assertFalse(created.get("bob").disposed);
        assertEquals(List.of("bob"), registry.playerIds());
    }
}
