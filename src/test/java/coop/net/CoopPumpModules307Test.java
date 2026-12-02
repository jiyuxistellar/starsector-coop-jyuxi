package coop.net;

import coop.session.CoopPeerRecoveryRuntime;
import coop.session.CoopPeerSessionRegistry;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Finite module behavior; real Pump integration remains covered by CoopNetPumpTest. */
class CoopPumpModules307Test {
    enum Key { A, B, C }

    @Test void routesDispatchKnownAndFallbackMessagesAndCloseRejectsLateWork() {
        var calls = new ArrayList<String>();
        var router = new CoopInboundRouter<Key, String>(Key.class, value -> calls.add("default:" + value));
        router.register(Key.A, value -> calls.add("a:" + value));
        router.register(Key.B, value -> calls.add("b:" + value));
        router.dispatch(Key.B, "two"); router.dispatch(Key.A, "one"); router.dispatch(Key.C, "other");
        assertEquals(List.of("b:two", "a:one", "default:other"), calls);
        assertThrows(IllegalArgumentException.class, () -> router.register(Key.A, calls::add));
        router.close(); router.close(); router.dispatch(Key.A, "late");
        assertEquals(3, calls.size());
        assertThrows(IllegalStateException.class, () -> router.register(Key.C, calls::add));
    }

    @Test void oneThrowingHandlerDoesNotDestroyOtherRoutes() {
        var seen = new ArrayList<String>();
        var router = new CoopInboundRouter<Key, String>(Key.class, seen::add);
        router.register(Key.A, ignored -> { throw new LinkageError("injected"); });
        assertThrows(LinkageError.class, () -> router.dispatch(Key.A, "bad"));
        router.dispatch(Key.B, "good");
        assertEquals(List.of("good"), seen);
    }

    @Test void reliableLedgerKeepsSenderNamespacesAndAcknowledgesDuplicatesInOrder() {
        var ledger = new CoopReliableInboundLedger(3);
        assertTrue(ledger.record("A", 1)); assertTrue(ledger.record("B", 1));
        assertFalse(ledger.record("A", 1)); assertTrue(ledger.record("A", 2));
        var acks = new LinkedHashMap<String, List<Long>>();
        ledger.flush(2, (sender, seqs) -> acks.computeIfAbsent(sender, key -> new ArrayList<>()).addAll(seqs));
        assertEquals(List.of(1L, 1L, 2L), acks.get("A")); assertEquals(List.of(1L), acks.get("B"));
        assertEquals(1, ledger.duplicates()); assertFalse(ledger.hasPending());
        assertEquals(3, ledger.total());
        assertFalse(ledger.record("A", 1), "a drained ACK queue is not a new-session reset; resume replay stays a duplicate");
        assertEquals(2, ledger.duplicates());
    }

    @Test void ledgerEvictsOldestWithoutRefreshingDuplicateAndResetAllowsANewSession() {
        var ledger = new CoopReliableInboundLedger(2);
        ledger.record("A", 1); ledger.record("A", 2); ledger.record("A", 1); ledger.record("A", 3);
        assertTrue(ledger.record("A", 1), "duplicate did not move the oldest receipt to the end");
        assertEquals(2, ledger.count("A"));
        ledger.clear(); assertEquals(0, ledger.total()); assertEquals(0, ledger.duplicates());
        assertFalse(ledger.hasPending()); assertTrue(ledger.record("A", 1));
    }

    @Test void anUnhandledAckFailureLeavesReceiptsPendingForTheOuterGuard() {
        var ledger = new CoopReliableInboundLedger(3); ledger.record(null, 1); ledger.record(null, 2);
        assertThrows(LinkageError.class, () -> ledger.flush(1, (sender, seqs) -> { throw new LinkageError("injected"); }));
        assertTrue(ledger.hasPending());
        var batches = new ArrayList<List<Long>>(); ledger.flush(1, (sender, seqs) -> {
            assertEquals("", sender); batches.add(List.copyOf(seqs));
        });
        assertEquals(List.of(List.of(1L), List.of(2L)), batches);
        assertFalse(ledger.hasPending());
    }

    @Test void noticesThrottlePerKindAndResetDoesNotLoseTheTwoOrderedDeliveries() {
        var calls = new ArrayList<String>();
        var delivery = new CoopNoticeDelivery<String>(100, notice -> {
            calls.add("banner:" + notice.text()); calls.add("event:" + notice.kind() + ":" + notice.color());
        });
        delivery.post("drop", 10, "one", "red"); delivery.post("drop", 109, "hidden", "red");
        delivery.post("resume", 109, "two", "green"); delivery.post("drop", 110, "three", "red");
        assertEquals(List.of("banner:one", "event:drop:red", "banner:two", "event:resume:green", "banner:three", "event:drop:red"), calls);
        delivery.reset(); delivery.post("drop", 111, "new session", "red"); assertEquals(8, calls.size());
        delivery.close(); delivery.reset(); delivery.post("drop", 1000, "late", "red"); assertEquals(8, calls.size());
    }

    @Test void graceGateSeparatesProvedTailUnprovedReliableAndSafeControl() {
        usingGrace(false, false, false, false, true, CoopInboundAdmissionPolicy.GraceDecision.DISPATCH);
        usingGrace(true, true, false, false, true, CoopInboundAdmissionPolicy.GraceDecision.DISPATCH);
        usingGrace(true, false, true, true, true, CoopInboundAdmissionPolicy.GraceDecision.APPLY_PROVEN_TAIL);
        usingGrace(true, false, true, false, true, CoopInboundAdmissionPolicy.GraceDecision.DISCARD_PROVEN_TAIL);
        usingGrace(true, false, false, true, true, CoopInboundAdmissionPolicy.GraceDecision.BUFFER_RELIABLE);
        usingGrace(true, false, false, true, false, CoopInboundAdmissionPolicy.GraceDecision.DROP_UNPROVEN);
    }
    private void usingGrace(boolean active, boolean control, boolean proved, boolean survives, boolean reliable,
            CoopInboundAdmissionPolicy.GraceDecision expected) {
        assertEquals(expected, CoopInboundAdmissionPolicy.duringGrace(active, control, proved, survives, reliable));
    }

    private CoopInboundAdmissionPolicy.ReliableEvidence evidence(CoopConnectionRole role, String sender,
            boolean preDrop, boolean liveProof, int count, CoopPeerSessionRegistry.PeerSnapshot peer) {
        return new CoopInboundAdmissionPolicy.ReliableEvidence(role, true, "s", "s", "host", sender,
                preDrop, liveProof, count, "A", peer);
    }

    @Test void guestReliableAdmissionNeverInheritsAnExplicitForeignIdentity() {
        assertTrue(CoopInboundAdmissionPolicy.admitsReliable(evidence(CoopConnectionRole.GUEST, "host", false, false, 1, null)));
        assertTrue(CoopInboundAdmissionPolicy.admitsReliable(evidence(CoopConnectionRole.GUEST, "", false, false, 1, null)));
        assertFalse(CoopInboundAdmissionPolicy.admitsReliable(evidence(CoopConnectionRole.GUEST, "foreign", false, false, 1, null)));
    }

    @Test void hostReliableAdmissionRequiresLiveProofOrTheSameProvedPeerLeaseScope() {
        var ready = peer("A", "old", CoopPeerSessionRegistry.Status.RECONNECTING);
        assertFalse(CoopInboundAdmissionPolicy.admitsReliable(evidence(CoopConnectionRole.HOST, "A", false, false, 1, ready)));
        assertTrue(CoopInboundAdmissionPolicy.admitsReliable(evidence(CoopConnectionRole.HOST, "A", false, true, 1, ready)));
        assertTrue(CoopInboundAdmissionPolicy.admitsReliable(evidence(CoopConnectionRole.HOST, "A", true, false, 2, ready)));
        assertFalse(CoopInboundAdmissionPolicy.admitsReliable(evidence(CoopConnectionRole.HOST, "", true, false, 2, ready)));
        assertTrue(CoopInboundAdmissionPolicy.admitsReliable(evidence(CoopConnectionRole.HOST, "", true, false, 1, ready)));
        assertFalse(CoopInboundAdmissionPolicy.admitsReliable(new CoopInboundAdmissionPolicy.ReliableEvidence(
                CoopConnectionRole.HOST, true, "s", "other", "host", "A", true, true, 1, "A", ready)));
    }

    static final class Lobby implements CoopLobbyLifecycle.Port {
        final List<String> calls = new ArrayList<>(); boolean released, active = true, ui = true, roster;
        final CoopLobbyLifecycle lifecycle = new CoopLobbyLifecycle(3, this);
        public boolean released() { return released; } public boolean hasRoster() { return roster; }
        public boolean gameplayActive() { return active; } public boolean campaignUiAvailable() { return ui; }
        public boolean releaseWithoutUi() { released = true; calls.add("release"); return true; }
        public void closeUi() { calls.add("close"); } public void resetState() { lifecycle.reset(); calls.add("reset"); }
        public void opened(CoopConnectionRole role, long now) { calls.add("open:" + now); }
        public void releasedWithoutUi(int frames) { calls.add("warn:" + frames); }
        public void hostTick(long now) { calls.add("host"); } public void guestTick(long now) { calls.add("guest"); }
        public void tickDialogs() { calls.add("dialogs"); }
    }

    @Test void lobbyOpensBeforeRoleWorkAndTicksDialogsAfterIt() {
        var lobby = new Lobby(); lobby.lifecycle.tick(CoopConnectionRole.HOST, 10);
        lobby.lifecycle.tick(CoopConnectionRole.GUEST, 20);
        assertEquals(List.of("open:10", "host", "dialogs", "guest", "dialogs"), lobby.calls);
        assertEquals(10, lobby.lifecycle.openedAtMillis());
        lobby.lifecycle.close(); lobby.lifecycle.tick(CoopConnectionRole.HOST, 30);
        assertEquals("close", lobby.calls.get(lobby.calls.size() - 1));
    }

    @Test void lobbyRequiresConsecutiveMissingUiFramesAndStopsOnRelease() {
        var lobby = new Lobby(); lobby.ui = false;
        lobby.lifecycle.tick(CoopConnectionRole.HOST, 1); lobby.lifecycle.tick(CoopConnectionRole.HOST, 2);
        assertFalse(lobby.released);
        lobby.ui = true; lobby.lifecycle.tick(CoopConnectionRole.HOST, 3);
        lobby.ui = false;
        lobby.lifecycle.tick(CoopConnectionRole.HOST, 4); lobby.lifecycle.tick(CoopConnectionRole.HOST, 5);
        assertFalse(lobby.released); lobby.lifecycle.tick(CoopConnectionRole.HOST, 6);
        assertTrue(lobby.released); assertTrue(lobby.calls.contains("warn:3"));
        lobby.lifecycle.tick(CoopConnectionRole.HOST, 7);
        assertEquals(List.of("close", "reset"), lobby.calls.subList(lobby.calls.size() - 2, lobby.calls.size()));
    }

    private static CoopPeerSessionRegistry.PeerSnapshot peer(String id, String lease, CoopPeerSessionRegistry.Status status) {
        return new CoopPeerSessionRegistry.PeerSnapshot(id, id, status, true, "s", lease, 1L, "seed", "fp", true);
    }
    private static CoopPeerRecoveryRuntime.Context context() { return new CoopPeerRecoveryRuntime.Context(true, true, "primary", "s"); }

    @Test void independentRecoveryWindowsDoNotProveReplacementSocketsOrExpireFreshLeases() {
        var runtime = new CoopPeerRecoveryRuntime(100);
        var peers = new LinkedHashMap<String, CoopPeerSessionRegistry.PeerSnapshot>();
        peers.put("A", peer("A", "oldA", CoopPeerSessionRegistry.Status.CONNECTED));
        peers.put("B", peer("B", "oldB", CoopPeerSessionRegistry.Status.CONNECTED));
        assertNotNull(runtime.disconnected(context(), "A", peers::get, 10, 7));
        assertNotNull(runtime.disconnected(context(), "B", peers::get, 20, 8));
        peers.put("A", peer("A", "oldA", CoopPeerSessionRegistry.Status.RECONNECTING));
        peers.put("B", peer("B", "oldB", CoopPeerSessionRegistry.Status.RECONNECTING));
        assertTrue(runtime.provesTail(context(), "s", "A", 7, peers::get, () -> 50));
        assertFalse(runtime.provesTail(context(), "s", "A", 8, peers::get, () -> 50));
        peers.put("A", peer("A", "newA", CoopPeerSessionRegistry.Status.CONNECTED));
        var expired = new ArrayList<String>(); runtime.expire(CoopPumpModules307Test::context, 115, peers::get, e -> expired.add(e.playerId()));
        assertTrue(expired.isEmpty()); assertEquals(5, runtime.registry().remainingMillis("B", 115));
        runtime.expire(CoopPumpModules307Test::context, 120, peers::get, e -> expired.add(e.playerId()));
        assertEquals(List.of("B"), expired); runtime.clear(); assertTrue(runtime.registry().find("B").isEmpty());
    }

    @Test void primaryAndForeignSessionRecoveryNeverTouchPeerLookup() {
        var runtime = new CoopPeerRecoveryRuntime(100);
        java.util.function.Function<String, CoopPeerSessionRegistry.PeerSnapshot> forbidden = id -> { throw new AssertionError("lookup"); };
        assertNull(runtime.disconnected(context(), "primary", forbidden, 0, 1));
        assertFalse(runtime.provesTail(context(), "foreign", "A", 1, forbidden, () -> { throw new AssertionError("clock"); }));
    }

    @Test void recoveryExpiryChecksEachPeerAfterThePriorCallback() {
        var runtime = new CoopPeerRecoveryRuntime(10);
        var peers = new LinkedHashMap<String, CoopPeerSessionRegistry.PeerSnapshot>();
        for (String id : List.of("A", "B")) { peers.put(id, peer(id, "old", CoopPeerSessionRegistry.Status.CONNECTED)); runtime.disconnected(context(), id, peers::get, 0, 1); }
        for (String id : List.of("A", "B")) peers.put(id, peer(id, "old", CoopPeerSessionRegistry.Status.RECONNECTING));
        var expired = new ArrayList<String>();
        runtime.expire(CoopPumpModules307Test::context, 10, peers::get, e -> {
            expired.add(e.playerId()); peers.put("B", peer("B", "renewed", CoopPeerSessionRegistry.Status.CONNECTED));
        });
        assertEquals(List.of("A"), expired, "A's callback restored B before B's expiration qualification");
    }
}
