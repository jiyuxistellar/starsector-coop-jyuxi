package coop.combat;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Deterministic two-endpoint protocol tests. These exercise two independent state-machine replicas
 * and an in-memory wire, rather than applying every action to a single transition object.
 * They are not a substitute for a real two-process Starsector test, but catch disagreement caused by
 * delayed/duplicated delivery and different local scene-ready times.
 */
class CoopBattleTransitionDualClientTest {

    private static final String SESSION = "session-dual-test";
    private static final String TRANSITION = "transition-dual-test";
    private static final String BATTLE = "battle-dual-test";
    private static final String HOST_ID = "host-player";
    private static final String GUEST_ID = "guest-player";

    @Test
    void twoIndependentReplicasConvergeOnlyAfterHostAndGuestScenesAreReady() {
        Pair pair = new Pair();
        pair.host.offer(10);
        pair.deliverAll(pair.hostToGuest, pair.guest, 11);
        assertPhase(pair, CoopBattleTransition.Phase.OFFERED);

        pair.guest.accept(20);
        pair.deliverAll(pair.guestToHost, pair.host, 21);
        assertEquals(CoopBattleTransition.Phase.STARTING, pair.host.phase());
        assertEquals(1, pair.hostToGuest.size(), "host should release exactly one START");
        assertEquals(CoopBattleTransition.Action.START, pair.hostToGuest.peekFirst().action());

        // Host may finish loading its local combat scene before START reaches the guest.
        pair.host.localSceneReady();
        pair.host.deliverPendingCommitIfPossible(22);
        assertEquals(CoopBattleTransition.Phase.STARTING, pair.host.phase(),
                "host must not commit before guest scene-ready acknowledgement");

        pair.deliverAll(pair.hostToGuest, pair.guest, 23);
        assertEquals(CoopBattleTransition.Phase.STARTING, pair.guest.phase());
        pair.guest.localSceneReady(24);
        pair.deliverAll(pair.guestToHost, pair.host, 25);
        assertEquals(CoopBattleTransition.Phase.ACTIVE, pair.host.phase());
        assertEquals(CoopBattleTransition.Phase.SCENE_READY, pair.guest.phase(),
                "guest only becomes ACTIVE when COMMIT arrives");
        pair.deliverAll(pair.hostToGuest, pair.guest, 26);
        assertPhase(pair, CoopBattleTransition.Phase.ACTIVE);
    }

    @Test
    void guestMayFinishLoadingFirstButCommitStillWaitsForHostScene() {
        Pair pair = new Pair();
        pair.beginThroughStart();
        pair.guest.localSceneReady(40);
        pair.deliverAll(pair.guestToHost, pair.host, 41);

        assertEquals(CoopBattleTransition.Phase.SCENE_READY, pair.host.phase());
        assertEquals(CoopBattleTransition.Phase.SCENE_READY, pair.guest.phase());
        assertTrue(pair.hostToGuest.isEmpty(), "COMMIT must wait for host local scene readiness");

        pair.host.localSceneReady();
        pair.host.deliverPendingCommitIfPossible(42);
        assertEquals(CoopBattleTransition.Phase.ACTIVE, pair.host.phase());
        pair.deliverAll(pair.hostToGuest, pair.guest, 43);
        assertPhase(pair, CoopBattleTransition.Phase.ACTIVE);
    }

    @Test
    void duplicateDeliveryDoesNotDuplicateStartOrRegressEitherReplica() {
        Pair pair = new Pair();
        pair.host.offer(1);
        Packet offer = pair.hostToGuest.peekFirst();
        pair.deliverOne(pair.hostToGuest, pair.guest, 2);
        pair.guest.receive(offer, 3); // duplicate OFFER
        assertEquals(CoopBattleTransition.Phase.OFFERED, pair.guest.phase());

        pair.guest.accept(4);
        Packet accept = pair.guestToHost.peekFirst();
        pair.deliverOne(pair.guestToHost, pair.host, 5);
        assertEquals(CoopBattleTransition.Phase.STARTING, pair.host.phase());
        pair.host.receive(accept, 6); // duplicate ACCEPT must not send another START
        assertEquals(1, pair.hostToGuest.size());
        Packet start = pair.hostToGuest.peekFirst();
        pair.deliverOne(pair.hostToGuest, pair.guest, 7);
        pair.guest.receive(start, 8); // duplicate START
        assertEquals(CoopBattleTransition.Phase.STARTING, pair.guest.phase());
        assertTrue(pair.guestToHost.isEmpty());
    }

    @Test
    void outOfOrderSceneReadyIsRejectedWithoutChangingHostPhase() {
        Pair pair = new Pair();
        pair.host.offer(10);
        pair.deliverAll(pair.hostToGuest, pair.guest, 11);

        Packet impossibleEarlyReady = new Packet(TRANSITION, BATTLE,
                CoopBattleTransition.Action.SCENE_READY, GUEST_ID, "scene ready before ACCEPT/START");
        pair.host.receive(impossibleEarlyReady, 12);

        assertEquals(CoopBattleTransition.Phase.OFFERED, pair.host.phase());
        assertTrue(pair.hostToGuest.isEmpty());
        assertTrue(pair.host.rejectedActions > 0);
    }

    @Test
    void abortMakesLateStartAndSceneReadyHarmlessAndCannotBeResurrected() {
        Pair pair = new Pair();
        pair.host.offer(10);
        pair.deliverAll(pair.hostToGuest, pair.guest, 11);
        pair.guest.accept(12);
        pair.deliverAll(pair.guestToHost, pair.host, 13);
        Packet delayedStart = pair.hostToGuest.peekFirst();
        assertNotNull(delayedStart);

        pair.guest.abort("guest cancelled before scene", 30);
        pair.deliverAll(pair.guestToHost, pair.host, 31);
        assertPhase(pair, CoopBattleTransition.Phase.ABORTED);

        pair.guest.receive(delayedStart, 32);
        Packet lateReady = new Packet(TRANSITION, BATTLE,
                CoopBattleTransition.Action.SCENE_READY, GUEST_ID, "late ready");
        pair.host.receive(lateReady, 33);
        assertPhase(pair, CoopBattleTransition.Phase.ABORTED);
        assertTrue(pair.hostToGuest.stream().noneMatch(p -> p.action() == CoopBattleTransition.Action.COMMIT),
                "ABORTED transition must never emit COMMIT");
    }

    @Test
    void aPacketFromAnotherTransitionOrBattleIsIgnoredAsStale() {
        Pair pair = new Pair();
        pair.host.offer(1);
        pair.deliverAll(pair.hostToGuest, pair.guest, 2);
        pair.guest.accept(3);
        pair.deliverAll(pair.guestToHost, pair.host, 4);

        pair.guest.receive(new Packet("old-transition", BATTLE,
                CoopBattleTransition.Action.START, HOST_ID, "stale"), 5);
        pair.guest.receive(new Packet(TRANSITION, "old-battle",
                CoopBattleTransition.Action.START, HOST_ID, "stale"), 6);

        assertEquals(CoopBattleTransition.Phase.ACCEPTED, pair.guest.phase(),
                "START sent by host is not applied until delivered over the simulated wire");
        pair.deliverAll(pair.hostToGuest, pair.guest, 7);
        assertEquals(CoopBattleTransition.Phase.STARTING, pair.guest.phase());
        assertTrue(pair.guest.stalePackets >= 2);
    }

    @Test
    void startTimeoutAndAbortCannotTurnIntoActiveCombat() {
        Pair pair = new Pair();
        pair.beginThroughStart();
        long timeoutAt = pair.host.lastProgressAt()
                + CoopBattleTransition.DEFAULT_START_TIMEOUT_MILLIS;
        assertTrue(pair.host.transition.isTimedOut(timeoutAt));
        pair.host.abort("start/scene timeout", timeoutAt);
        pair.deliverAll(pair.hostToGuest, pair.guest, timeoutAt + 1);

        assertPhase(pair, CoopBattleTransition.Phase.ABORTED);
        assertFalse(pair.host.transition.apply(CoopBattleTransition.Action.COMMIT, HOST_ID, "late", timeoutAt + 2));
    }

    @Test
    void deterministicDeliveryAndDuplicateSchedulesStillConvergeForManySeeds() {
        for (int seed = 0; seed < 200; seed++) {
            Pair pair = new Pair();
            Random random = new Random(seed);
            long now = 1;
            pair.host.offer(now++);
            // OFFER can be delayed and duplicated, but there is only one authoritative identity.
            Packet offer = pair.hostToGuest.peekFirst();
            if (random.nextBoolean()) pair.guest.receive(offer, now++);
            pair.deliverAll(pair.hostToGuest, pair.guest, now++);
            pair.guest.receive(offer, now++);
            assertEquals(CoopBattleTransition.Phase.OFFERED, pair.guest.phase(), "seed=" + seed);

            pair.guest.accept(now++);
            Packet accept = pair.guestToHost.peekFirst();
            pair.deliverAll(pair.guestToHost, pair.host, now++);
            pair.host.receive(accept, now++);
            assertEquals(CoopBattleTransition.Phase.STARTING, pair.host.phase(), "seed=" + seed);

            Packet start = pair.hostToGuest.peekFirst();
            boolean hostFinishesBeforeStartArrives = random.nextBoolean();
            if (hostFinishesBeforeStartArrives) {
                pair.host.localSceneReady(); // simulate host scene loading faster than network delivery
            }
            pair.deliverAll(pair.hostToGuest, pair.guest, now++);
            if (random.nextBoolean()) pair.guest.receive(start, now++);
            assertEquals(CoopBattleTransition.Phase.STARTING, pair.guest.phase(), "seed=" + seed);

            // Vary local load completion order. Both sides must ultimately reach ACTIVE exactly once.
            if (random.nextBoolean()) {
                pair.host.localSceneReady();
                pair.guest.localSceneReady(now++);
            } else {
                pair.guest.localSceneReady(now++);
                pair.host.localSceneReady();
            }
            pair.deliverAll(pair.guestToHost, pair.host, now++);
            pair.host.deliverPendingCommitIfPossible(now++);
            pair.deliverAll(pair.hostToGuest, pair.guest, now++);
            assertPhase(pair, CoopBattleTransition.Phase.ACTIVE, "seed=" + seed);
        }
    }

    private static void assertPhase(Pair pair, CoopBattleTransition.Phase phase) {
        assertEquals(phase, pair.host.phase());
        assertEquals(phase, pair.guest.phase());
    }

    private static void assertPhase(Pair pair, CoopBattleTransition.Phase phase, String message) {
        assertEquals(phase, pair.host.phase(), "host " + message);
        assertEquals(phase, pair.guest.phase(), "guest " + message);
    }

    private record Packet(String transitionId, String battleId, CoopBattleTransition.Action action,
                          String actor, String reason) { }

    private static final class Pair {
        final Endpoint host = new Endpoint(true);
        final Endpoint guest = new Endpoint(false);
        final Deque<Packet> hostToGuest = new ArrayDeque<>();
        final Deque<Packet> guestToHost = new ArrayDeque<>();

        Pair() {
            host.wire = hostToGuest;
            guest.wire = guestToHost;
            host.peer = guest;
            guest.peer = host;
        }

        void beginThroughStart() {
            host.offer(10);
            deliverAll(hostToGuest, guest, 11);
            guest.accept(12);
            deliverAll(guestToHost, host, 13);
            deliverAll(hostToGuest, guest, 14);
        }

        void deliverOne(Deque<Packet> queue, Endpoint receiver, long now) {
            assertFalse(queue.isEmpty());
            receiver.receive(queue.removeFirst(), now);
        }

        void deliverAll(Deque<Packet> queue, Endpoint receiver, long now) {
            while (!queue.isEmpty()) receiver.receive(queue.removeFirst(), now++);
        }
    }

    private static final class Endpoint {
        final boolean authority;
        final String playerId;
        final String remoteId;
        Deque<Packet> wire;
        Endpoint peer;
        CoopBattleTransition transition;
        boolean localSceneReady;
        int stalePackets;
        int rejectedActions;

        Endpoint(boolean authority) {
            this.authority = authority;
            this.playerId = authority ? HOST_ID : GUEST_ID;
            this.remoteId = authority ? GUEST_ID : HOST_ID;
        }

        void offer(long now) {
            assertTrue(authority);
            transition = new CoopBattleTransition(SESSION, TRANSITION, BATTLE,
                    HOST_ID, GUEST_ID, now);
            applyLocal(CoopBattleTransition.Action.OFFER, "host offer", now);
        }

        void accept(long now) {
            assertFalse(authority);
            applyLocal(CoopBattleTransition.Action.ACCEPT, "guest accept", now);
        }

        void localSceneReady(long now) {
            assertFalse(authority);
            assertEquals(CoopBattleTransition.Phase.STARTING, phase());
            localSceneReady = true;
            applyLocal(CoopBattleTransition.Action.SCENE_READY, "guest scene ready", now);
        }

        void localSceneReady() {
            assertTrue(authority);
            localSceneReady = true;
        }

        CoopBattleTransition.Phase phase() {
            assertNotNull(transition);
            return transition.phase();
        }

        long lastProgressAt() {
            return transition.lastProgressAtMillis();
        }

        void abort(String reason, long now) {
            if (transition == null || !isActive()) return;
            applyLocal(CoopBattleTransition.Action.ABORT, reason, now);
        }

        void deliverPendingCommitIfPossible(long now) {
            if (!authority || !localSceneReady || phase() != CoopBattleTransition.Phase.SCENE_READY) return;
            applyLocal(CoopBattleTransition.Action.COMMIT, "both local scenes ready", now);
        }

        void receive(Packet packet, long now) {
            if (packet.action() == CoopBattleTransition.Action.OFFER) {
                if (authority) {
                    stalePackets++;
                    return;
                }
                if (transition == null) {
                    transition = new CoopBattleTransition(SESSION, packet.transitionId(), packet.battleId(),
                            HOST_ID, GUEST_ID, now);
                    assertTrue(transition.apply(CoopBattleTransition.Action.OFFER, packet.actor(),
                            packet.reason(), now));
                } else if (!sameIdentity(packet)) {
                    stalePackets++;
                }
                return; // identical repeated OFFER is harmless and never re-prompts the guest
            }
            if (transition == null || !sameIdentity(packet) || !isActive()) {
                stalePackets++;
                return;
            }
            try {
                boolean changed = transition.apply(packet.action(), packet.actor(), packet.reason(), now);
                if (!changed) return;
                if (authority && packet.action() == CoopBattleTransition.Action.ACCEPT) {
                    applyLocal(CoopBattleTransition.Action.START, "release after acceptance", now);
                } else if (authority && packet.action() == CoopBattleTransition.Action.SCENE_READY) {
                    deliverPendingCommitIfPossible(now);
                }
            } catch (IllegalArgumentException | IllegalStateException ex) {
                rejectedActions++;
            }
        }

        private boolean sameIdentity(Packet packet) {
            return TRANSITION.equals(packet.transitionId()) && BATTLE.equals(packet.battleId());
        }

        private boolean isActive() {
            return transition != null && transition.phase() != CoopBattleTransition.Phase.ABORTED
                    && transition.phase() != CoopBattleTransition.Phase.CLOSED;
        }

        private void applyLocal(CoopBattleTransition.Action action, String reason, long now) {
            assertNotNull(transition);
            assertTrue(transition.apply(action, playerId, reason, now), action.toString());
            wire.addLast(new Packet(transition.transitionId(), transition.battleId(), action, playerId, reason));
        }
    }
}
