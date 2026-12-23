package coop.session;

import coop.net.CoopNetStartupConfig;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** DB 1.1 §3.1.1. Use the host's serial processing order and the actual peer registry. */
class CoopSeatDeadlineTest {
    private final CoopSessionState room = new CoopSessionState();
    private final CoopPeerSessionRegistry peers = room.peerRegistry();
    private final List<String> expired = new ArrayList<>();
    private CoopPeerRecoveryRuntime recovery;
    private CoopPeerRecoveryRuntime.Context context;

    private void admit(String id) {
        room.hostAcceptGuest(new CoopPlayerInfo(id, id), 3);
        room.hostAcceptHandshakeForPeer(id);
        room.recordHostSeedLockOfferForPeer(id, 27L, "seed", "world");
        assertTrue(room.confirmPeerSeedLock(id));
    }

    private void open(long millis) {
        room.startHost("H");
        for (var id : List.of("A","B","C")) admit(id);
        room.releaseLobby();
        assertTrue(room.independentGuestRecovery());
        recovery = new CoopPeerRecoveryRuntime(millis);
        context = new CoopPeerRecoveryRuntime.Context(true, true, null, room.sessionId());
    }

    private CoopPeerSessionRegistry.PeerSnapshot peer(String id) { return peers.find(id).orElse(null); }

    private CoopPeerReconnectGraceRegistry.Window drop(String id) {
        var w = recovery.disconnected(context,id,this::peer,10_000,19);
        assertNotNull(w);
        assertTrue(peers.markReconnecting(id));
        return w;
    }

    private void tick(long now) {
        recovery.expire(() -> context,now,this::peer,w -> {
            expired.add(w.playerId());
            assertTrue(room.removePeer(w.playerId()));
        });
    }

    @Test void fullRoomRejectsFourthGuestAndDuplicateWithoutChangingAnyRow() {
        open(60_000);
        for (var id : List.of("D","B",room.localPlayerId())) {
            var before = peers.snapshot();
            assertThrows(IllegalStateException.class,() -> admit(id));
            assertEquals(before,peers.snapshot());
        }
    }

    @Test void freshHelloCannotConvertAReservationIntoAnAuthenticatedSeat() {
        open(60_000);
        drop("A");
        var before = peers.snapshot();
        long version = peers.membershipVersion();
        assertFalse(room.canAcceptGuest("D",3));
        assertFalse(room.canAcceptLobbyHello("A",3));
        assertTrue(room.canAcceptGuest("A",3), "internal authenticated renewal is still possible");
        assertEquals(before,peers.snapshot());
        assertEquals(version,peers.membershipVersion());
    }

    @Test void zeroGraceReleasesOneSeatOnTheSameTick() {
        open(0);
        var before = peer("B");
        var w = drop("A");
        assertEquals(10_000,w.expiresAtMillis());
        tick(10_000);
        tick(10_000);
        assertEquals(List.of("A"),expired);
        assertEquals(before,peer("B"));
        admit("D");
        assertFalse(room.canAcceptGuest("A",3));
    }

    @Test void configuredHourIsNotShortenedToHalfAnHour() {
        open(CoopNetStartupConfig.MAX_RECONNECT_GRACE_SECONDS * 1000L);
        var w = drop("C");
        tick(1_810_000);
        assertFalse(room.canAcceptGuest("D",3));
        assertEquals(3_610_000,w.expiresAtMillis());
        tick(3_610_000);
        assertTrue(room.canAcceptGuest("D",3));
    }

    @Test void repeatedDropAtDeadlineCannotReopenAWindowBeforeExpiryIsProcessed() {
        open(60_000);
        var w = drop("B");
        var again = recovery.registry().begin("B",room.sessionId(),w.peerSessionId(),70_000,19).orElseThrow();
        assertEquals(w,again);
        tick(70_000);
        assertEquals(List.of("B"),expired);
    }

    @Test void atDeadlineFirstVerifiedNewcomerWinsAndCannotEnterOldRound() {
        open(60_000);
        var w = drop("A");
        var original = Set.of(room.localPlayerId(),"A","B","C");
        var round = coop.career.CoopEncounterRounds.seal(new HashMap<>(),"battle","",room.localPlayerId(),
                room.localPlayerId(),original,Set.of("npc"));
        var b = peer("B");
        tick(69_999);
        assertFalse(room.canAcceptGuest("D",3));
        assertEquals(CoopPeerReconnectGraceRegistry.ResumeDecision.REJECT_EXPIRED,
                recovery.registry().evaluate("A",room.sessionId(),w.peerSessionId(),70_000));
        tick(70_000);
        admit("D");
        assertThrows(IllegalStateException.class,() -> admit("A"));
        assertEquals(original,round.players());
        assertNotEquals(w.peerSessionId(),peers.peerSessionId("D"));
        assertEquals(b,peer("B"));
        assertFalse(recovery.provesTail(context,room.sessionId(),"A",19,this::peer,() -> 70_001));
    }

    @Test void firstVerifiedFormerMemberGetsFreshAdmissionAfterExpiration() {
        open(60_000);
        var w = drop("B");
        tick(70_000);
        room.hostAcceptGuest(new CoopPlayerInfo("B","B"),3);
        assertFalse(peer("B").seedLocked());
        assertFalse(peer("B").handshakeValidated());
        assertFalse(room.canAcceptGuest("D",3));
        room.hostAcceptHandshakeForPeer("B");
        assertNotEquals(w.peerSessionId(),peers.peerSessionId("B"));
        assertFalse(recovery.provesTail(context,room.sessionId(),"B",19,this::peer,() -> 70_001));
    }
    @Test void d15TwoWaitersAndDuplicateIdentityCompeteOnlyForReleasedSeat() throws Exception {
        open(60_000); var grace=drop("A");var b=peer("B");var c=peer("C");
        for(String id:List.of("B","A","D","E")){
            assertFalse(room.canAcceptLobbyHello(id,3));
            assertFalse(recovery.registry().evaluate(id,room.sessionId(),"foreign",69_999).name().startsWith("ACCEPT"));
        }
        assertEquals(b,peer("B"));assertEquals(c,peer("C"));
        tick(70_000);assertEquals(List.of("A"),expired);
        var ready=new java.util.concurrent.CyclicBarrier(3);
        var executor=java.util.concurrent.Executors.newFixedThreadPool(3);
        try{
            var attempts=new ArrayList<java.util.concurrent.Future<String>>();
            for(String id:List.of("D","E","D"))attempts.add(executor.submit(()->{
                ready.await(3,java.util.concurrent.TimeUnit.SECONDS);
                try {room.hostAcceptGuest(new CoopPlayerInfo(id,id),3);return id;}
                catch(IllegalStateException rejected){return "";}
            }));
            var winners=new ArrayList<String>();
            for(var attempt:attempts){var winner=attempt.get();if(!winner.isEmpty())winners.add(winner);}
            assertEquals(1,winners.size());var winner=winners.get(0);
            assertFalse(peer(winner).seedLocked());assertFalse(peer(winner).handshakeValidated());
            room.hostAcceptHandshakeForPeer(winner);
            assertNotEquals(grace.peerSessionId(),peers.peerSessionId(winner));
            assertEquals(b,peer("B"));assertEquals(c,peer("C"));
            assertFalse(recovery.provesTail(context,room.sessionId(),"A",19,this::peer,()->70001));
        }finally{executor.shutdownNow();}
    }
}
