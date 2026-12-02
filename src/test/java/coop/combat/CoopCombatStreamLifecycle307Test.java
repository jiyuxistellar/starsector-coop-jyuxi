package coop.combat;

import coop.net.CoopConnectionRole;
import coop.testing.CoopBattleStreamTestFields;
import coop.testing.RecordingNetService;
import coop.time.CoopSharedPauseCoordinator;
import java.util.*;
import org.junit.jupiter.api.Test;
import static coop.combat.CoopFleetCommandBridgeRoutingTest.invoke;
import static org.junit.jupiter.api.Assertions.*;

/** Finite scope replacement, partial creation and callback/close ownership tests. */
class CoopCombatStreamLifecycle307Test {
    static final class Resource implements AutoCloseable {
        final String name;
        final List<String> events;
        final CoopCombatStreamLifecycle.ReplicaScope scope;
        Runnable onClose = () -> { };
        int closes, renewals;
        boolean failClose;
        Resource(String name, List<String> events, CoopCombatStreamLifecycle.ReplicaScope scope) {
            this.name = name; this.events = events; this.scope = scope;
        }
        public void close() {
            closes++; events.add(name + ":close"); onClose.run();
            if (failClose) throw new IllegalStateException(name + " close failed");
        }
    }
    static final class Rig {
        final List<String> events = new ArrayList<>();
        final CoopCombatStreamLifecycle<CoopCombatStreamLifecycle.AuthorityScope, Resource, Resource, Resource, Object> owner =
                new CoopCombatStreamLifecycle<>(scope -> scope, client -> client.scope);
        int clients;
        boolean authority(String battle) {
            var key = new CoopCombatStreamLifecycle.AuthorityScope("s", battle, "host");
            return owner.ensureAuthority(key,
                    () -> { events.add(battle + ":sender"); return key; },
                    sender -> { events.add(battle + ":encoder"); return new Resource(battle + ":encoder", events, null); },
                    sender -> { events.add(battle + ":server"); return new Resource(battle + ":server", events, null); });
        }
        Resource replica(String battle, String authority, String lease) {
            var key = new CoopCombatStreamLifecycle.ReplicaScope("s", battle, authority, lease);
            return owner.ensureReplica(key,
                    () -> events.add("pause:reset"),
                    () -> { events.add("client:create"); return new Resource("client" + (++clients), events, key); },
                    client -> {
                        assertSame(client, owner.client(), "renewal applies after the replacement is installed");
                        client.renewals++; events.add("client:baseline");
                    });
        }
    }

    @Test void authorityScopeReusesResourcesAndClosesBeforeReplacementInOrder() {
        var r = new Rig(); assertTrue(r.authority("a"));
        var server = r.owner.server(); var worker = r.owner.encoder();
        server.onClose = () -> { assertNull(r.owner.server()); assertNull(r.owner.encoder()); };
        assertTrue(r.authority("a")); assertSame(server, r.owner.server());
        assertEquals(List.of("a:sender", "a:encoder", "a:server"), r.events);
        assertTrue(r.authority("b"));
        assertEquals(List.of("a:sender", "a:encoder", "a:server", "a:server:close", "a:encoder:close",
                "b:sender", "b:encoder", "b:server"), r.events);
        assertEquals(1, server.closes); assertEquals(1, worker.closes); r.owner.close();
    }

    @Test void encoderStillClosesWhenServerCloseThrowsAndOrdinaryResetCanRecover() {
        var r = new Rig(); r.authority("b"); var client = r.replica("b", "host", "lease");
        var server = r.owner.server(); var worker = r.owner.encoder(); server.failClose = true;
        assertThrows(IllegalStateException.class, r.owner::reset);
        assertEquals(1, server.closes); assertEquals(1, worker.closes);
        assertNull(r.owner.server()); assertNull(r.owner.encoder());
        assertSame(client, r.owner.client(), "ordinary reset preserves the original exception boundary");
        assertEquals(0, client.closes);
        r.owner.reset(); assertEquals(1, client.closes); assertNull(r.owner.client()); assertNull(r.owner.sender());
        r.owner.close();
    }

    @Test void replicaScopeIncludesLeaseAndAuthorityAndRenewalFollowsInstall() {
        var r = new Rig(); var original = r.replica("b", "host", "lease1");
        assertSame(original, r.replica("b", "host", "lease1")); assertEquals(1, r.clients);
        r.events.clear(); var replacement = r.replica("b", "host", "lease2");
        assertEquals(List.of("client1:close", "pause:reset", "client:create", "client:baseline"), r.events);
        assertEquals(1, replacement.renewals);
        var newAuthority = r.replica("b", "other", "lease2"); assertNotSame(replacement, newAuthority);
        assertEquals(1, newAuthority.renewals);
        var newBattle = r.replica("next", "other", "lease2"); assertEquals(0, newBattle.renewals);
        r.owner.close();
    }

    @Test void ordinaryResetRetainsReconnectAndOverflowHistoryAndEncodedDiagnostics() {
        var r = new Rig(); r.replica("b", "host", "lease1");
        assertTrue(r.owner.observeInboundOverflows(4)); assertFalse(r.owner.observeInboundOverflows(4));
        r.owner.encoded("encoded", 2, 100, 30); r.owner.reset();
        assertFalse(r.owner.observeInboundOverflows(4)); assertTrue(r.owner.observeInboundOverflows(5));
        assertEquals("encoded", r.owner.encoderStatistics()); assertEquals(2, r.owner.encodedChunks());
        assertEquals(100, r.owner.encodedBytes()); assertEquals(30, r.owner.encodedMicros());
        assertEquals(1, r.replica("b", "host", "lease2").renewals);
        r.owner.close();
    }

    @Test void partialServerConstructionLeavesTheAcquiredEncoderOwnedForCleanup() {
        var r = new Rig(); var key = new CoopCombatStreamLifecycle.AuthorityScope("s", "b", "host");
        assertThrows(IllegalArgumentException.class, () -> r.owner.ensureAuthority(key, () -> key,
                sender -> new Resource("worker", r.events, null),
                sender -> { throw new IllegalArgumentException("server factory failed"); }));
        var worker = r.owner.encoder(); assertNotNull(worker); assertNull(r.owner.server());
        r.owner.close(); assertEquals(1, worker.closes); assertNull(r.owner.encoder()); assertNull(r.owner.sender());
    }

    @Test void retirementBlocksFactoriesAndPermanentCloseReleasesEveryOwnedResourceOnce() {
        var r = new Rig(); r.authority("b"); var server = r.owner.server(); var worker = r.owner.encoder();
        var client = r.replica("b", "host", "lease"); r.owner.retire();
        assertFalse(r.authority("late")); assertNull(r.replica("late", "host", "lease"));
        assertEquals(1, r.clients); assertSame(server, r.owner.server());
        r.owner.close(); r.owner.close(); r.owner.reset();
        assertEquals(1, server.closes); assertEquals(1, worker.closes); assertEquals(1, client.closes);
        assertFalse(r.authority("later")); assertNull(r.replica("later", "host", "lease2"));
    }

    @Test void permanentCloseStillReleasesClientAfterAuthorityCloseFailure() {
        var r = new Rig(); r.authority("b"); var client = r.replica("b", "host", "lease");
        var server = r.owner.server(); var worker = r.owner.encoder(); server.failClose = true;
        assertThrows(IllegalStateException.class, r.owner::close);
        assertEquals(1, client.closes); assertEquals(1, worker.closes); assertNull(r.owner.client());
        r.owner.close(); assertEquals(1, server.closes); assertFalse(r.authority("late"));
    }

    @Test void disposedRealBridgeCannotRecreateItsDecoderThroughLateCallbacks() throws Exception {
        var bridge = new CoopBattleBridge(new RecordingNetService(CoopConnectionRole.GUEST),
                CoopCombatVideoSession307Test.guestSession(), () -> 0L, new CoopSharedPauseCoordinator());
        invoke(bridge, "ensureSyncClient", new Class<?>[]{String.class, String.class}, "h", "b");
        assertNotNull(CoopBattleStreamTestFields.get(bridge, "syncClient"));
        bridge.close();
        invoke(bridge, "ensureSyncClient", new Class<?>[]{String.class, String.class}, "h", "b");
        assertNull(CoopBattleStreamTestFields.get(bridge, "syncClient")); assertNull(CoopBattleBridge.active());
    }
}
