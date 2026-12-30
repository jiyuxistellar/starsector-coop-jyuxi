package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.handshake.CoopHandshakeManifest;
import coop.session.CoopSessionState;
import coop.testing.ApiProxies;
import coop.testing.RecordingNetService;
import coop.testing.TestSessions;
import coop.seed.CoopSeedSync;
import static coop.net.CoopMessages.Type.*;
import static org.junit.jupiter.api.Assertions.*;

import coop.session.CoopPlayerInfo;
import coop.testing.OwnedState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

/** Two pumps, real handshake, seed lock and hot resume handlers. Transport and sector are fixtures. */
@ResourceLock("java.lang.System.properties")
class CoopRemotePreparation55Test {
    static final String H="host-player", G="guest-player", SID="session-a", SEED="seed-a", FP="fp-a";
    static final CoopHandshakeManifest MANIFEST = new CoopHandshakeManifest(
            "0.98a-RC8","fixture","fixture","fork-fixture",java.util.List.of());

    private static final class Rig implements AutoCloseable {
        final CoopSessionState session;
        final RecordingNetService net;
        final CoopNetPump pump;
        final SectorAPI sector;
        Rig(boolean host, String id) {
            Global.setSettings(ApiProxies.whiteSettings());
            var data = new java.util.HashMap<String,Object>();
            sector = (SectorAPI) java.lang.reflect.Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),
                    new Class<?>[] {SectorAPI.class}, (p,m,args) -> "getPersistentData".equals(m.getName())
                    ? data : coop.testing.ProxyDefaults.defaultValue(m.getReturnType()));
            Global.setSector(sector);
            net = new RecordingNetService(host ? CoopConnectionRole.HOST : CoopConnectionRole.GUEST, 3);
            net.connectionGeneration = 7;
            if (host) {
                session = new CoopSessionState(TestSessions.sequencedIds("lobby-a",H,SID));
                session.startHost("Host");
                session.hostAcceptGuest(new CoopPlayerInfo(G,"A"),3);
                net.connectedPeerIds.add(G);
            } else {
                session = new CoopSessionState(() -> id);
                session.startGuest("A");
                session.guestAcceptLobby("lobby-a",new CoopPlayerInfo(H,"H"));
            }
            pump = new CoopNetPump(net,session,()->1000L,()->MANIFEST,()->false,
                    ()->new CoopSeedSync.SeedData(123L,SEED,FP),()->FP,()->SEED,
                    new coop.time.CoopTimeLock(),()->"campaign-a",v->{},()->false,()->"canonical",()->false);
            OwnedState.set(pump,"dispatchingConnectionGeneration",7L);
        }

        void call(String name,Object... args)throws Throwable {
            Global.setSector(sector);
            OwnedState.invoke(pump,name,args.length==0?new Class<?>[0]:new Class<?>[]{CoopMessages.Message.class},args);
        }
        public void close(){pump.close();Global.setSector(null);}
    }

    private static int count(RecordingNetService net, CoopMessages.Type type){
        return (int)net.sent.stream().filter(m -> type == m.type()).count();
    }
    static final String SWITCH = "coop.remoteBattlePrepare";
    private final String previous = System.getProperty(SWITCH);

    @AfterEach void clean() {
        if (previous == null) System.clearProperty(SWITCH);
        else System.setProperty(SWITCH, previous);
        coop.ui.CoopSessionIntelFeed.uninstall();
        coop.presence.CoopPresenceRegistry.clear();
    }

    private static Rig seat(boolean host, boolean enabled) {
        System.setProperty(SWITCH, Boolean.toString(enabled));
        var r = new Rig(host,G);
        assertEquals(enabled, r.session.reversibleRemoteBattleEnabled());
        return r;
    }

    private static CoopMessages.Message last(Rig r, CoopMessages.Type type) {
        return CoopMessages.decode(CoopMessages.encode(r.net.lastOfType(type).withSenderId(r.session.localPlayerId())));
    }

    private static CoopMessages.Message offer(Rig guest) throws Throwable {
        guest.call("maybeSendHandshakeManifest");
        return last(guest, HANDSHAKE_MANIFEST);
    }

    private static void join(Rig h, Rig g) throws Throwable {
        var manifest = offer(g);
        h.call("handleHandshakeManifest", manifest);
        var result = last(h, HANDSHAKE_RESULT);
        assertEquals("true", CoopMessages.requiredPayloadString(result, "accepted"));
        assertFalse(h.session.reversibleRemoteBattleAgreed(G));
        g.call("handleHandshakeResult", result);
        assertTrue(g.session.handshakeValidated());
        assertFalse(g.session.reversibleRemoteBattleAgreed(H));
        h.call("maybeSendSeedLockRequest");
        var seed = last(h, SEED_LOCK_REQUEST);
        g.call("handleSeedLockRequest", seed);
        var ack = last(g, SEED_LOCK_ACK);
        if (h.session.reversibleRemoteBattleEnabled()) {
            var stale = CoopMessages.withRemoteBattleLease(CoopMessages.seedLockAck(SID,1,1,FP),"old");
            h.call("handleSeedLockAck", stale.withSenderId(G));
            assertFalse(h.session.peerRegistry().find(G).orElseThrow().seedLocked());
        }
        h.call("handleSeedLockAck", ack);
        assertTrue(h.session.peerRegistry().find(G).orElseThrow().seedLocked());
        assertTrue(g.session.handshakeValidated());
        boolean negotiated = h.session.reversibleRemoteBattleEnabled();
        assertEquals(negotiated, h.session.reversibleRemoteBattleAgreed(G));
        assertEquals(negotiated, g.session.reversibleRemoteBattleAgreed(H));
        assertEquals(h.session.peerRegistry().peerSessionId(G), g.session.peerSessionId());
        assertFalse(h.session.reversibleRemoteBattleAgreed("foreign"));
        assertFalse(g.session.reversibleRemoteBattleAgreed(G));
        assertEquals(negotiated, ack.payloadJson().contains("remotePrepareV1"));
    }

    @Test void legacyFramesStayExactAndNeverEnablePreparation() throws Throwable {
        try (var h = seat(true, false); var g = seat(false, false)) {
            System.setProperty(SWITCH, "true");
            join(h,g);
            var sent = last(g,HANDSHAKE_MANIFEST);
            assertEquals(CoopMessages.handshakeManifest(sent.seq(),sent.sentAtMillis(),MANIFEST,false)
                    .withSenderId(G),sent);
            assertEquals("2",CoopMessages.requiredPayloadString(last(h,HANDSHAKE_RESULT),"protocolMajor"));
        }
    }

    @Test void currentLeaseRequiredAcrossDuplicateHandshakeAndFreshJoin() throws Throwable {
        try (var h = seat(true,true); var g = seat(false,true)) {
            System.clearProperty(SWITCH);
            join(h,g);
            String lease = g.session.peerSessionId();
            h.call("handleHandshakeManifest", last(g,HANDSHAKE_MANIFEST));
            g.call("handleHandshakeResult", CoopMessages.handshakeResultAccept(1,2,SID,"foreign").withSenderId(H));
            assertTrue(h.session.reversibleRemoteBattleAgreed(G));
            assertTrue(g.session.reversibleRemoteBattleAgreed(H));
            assertEquals(lease,h.session.peerRegistry().peerSessionId(G));
            assertEquals(lease,g.session.peerSessionId());
            h.session.hostAcceptHandshakeForPeer(G);
            h.call("handleSeedLockAck",last(g,SEED_LOCK_ACK));
            assertFalse(h.session.reversibleRemoteBattleAgreed(G));
            assertFalse(h.session.confirmRemoteBattleCapability(G,SID,lease));
            g.session.onChannelDisconnected();
            assertFalse(g.session.reversibleRemoteBattleAgreed(H));
            g.session.reset();
            assertFalse(g.session.hasRemoteBattleAgreement(H,lease));
        }
    }

    @Test void optInOffInEitherDirectionIsRejectedBeforeSeed() throws Throwable {
        for (boolean hEnabled : new boolean[]{false,true}) {
            try (var h = seat(true,hEnabled); var g = seat(false,!hEnabled)) {
                var manifest = offer(g);
                assertEquals(hEnabled, CoopMessages.ROOM_PROTOCOL_MAJOR.equals(
                        CoopMessages.requiredPayloadString(manifest,"protocolMajor")));
                h.call("handleHandshakeManifest",manifest);
                var decline = last(h,HANDSHAKE_RESULT);
                assertEquals("false",CoopMessages.requiredPayloadString(decline,"accepted"));
                g.call("handleHandshakeResult",decline);
                assertFalse(g.session.handshakeValidated());
                assertFalse(h.session.handshakeValidated());
                assertEquals(0,count(h.net,SEED_LOCK_REQUEST));
            }
        }
    }

    @Test void staleHostEchoAndForeignSenderCannotAcceptCurrentOffer() throws Throwable {
        try (var h = seat(true,true); var g = seat(false,true); var old = seat(false,true)) {
            String oldProof = CoopMessages.requiredPayloadString(offer(old),"protocolMajor");
            var fresh = offer(g);
            h.call("handleHandshakeManifest",fresh);
            g.call("handleHandshakeResult",CoopMessages.handshakeResultAccept(1,1,SID,"L",oldProof).withSenderId(H));
            assertFalse(g.session.handshakeValidated());
            var result = last(h,HANDSHAKE_RESULT);
            g.call("handleHandshakeResult",new CoopMessages.Message(result.type(),SID,1,1,result.payloadJson(),"foreign"));
            assertFalse(g.session.handshakeValidated());
            g.call("handleHandshakeResult",result);
            assertTrue(g.session.handshakeValidated());
        }
    }

    @Test void mixedThirdSeatAndBuildCannotAffectAcceptedFirstSeat() throws Throwable {
        try (var h = seat(true,true); var g = seat(false,true)) {
            join(h,g);
            for (boolean sameMode : new boolean[]{true,false}) {
                String second = "other";
                h.session.hostAcceptGuest(new CoopPlayerInfo(second,"B"),3);
                h.net.remoteSenderId = second;
                var mismatch = new coop.handshake.CoopHandshakeManifest("0.98a-RC8","fixture","wrong","fork-fixture",java.util.List.of());
                String token = sameMode ? CoopMessages.requiredPayloadString(last(g,HANDSHAKE_MANIFEST),"protocolMajor")
                        : CoopMessages.ROOM_PROTOCOL_MAJOR;
                h.call("handleHandshakeManifest",CoopMessages.handshakeManifest(5,3,sameMode ? mismatch : MANIFEST,
                        false,token).withSenderId(second));
                assertEquals("false",CoopMessages.requiredPayloadString(last(h,HANDSHAKE_RESULT),"accepted"));
                assertTrue(h.session.reversibleRemoteBattleAgreed(G));
                assertFalse(h.session.reversibleRemoteBattleAgreed(second));
                assertTrue(h.session.peerRegistry().find(second).isEmpty());
            }
        }
    }

    @Test void threeSeatsCannotExchangeLeaseReceiptsOrResumeAnotherSeat() throws Throwable {
        try (var h = seat(true,true); var g = seat(false,true); var b = new Rig(false,"B")) {
            join(h,g);
            String first = g.session.peerSessionId();
            h.session.hostAcceptGuest(new CoopPlayerInfo("B","B"),3);
            h.net.remoteSenderId="B";
            h.net.connectedPeerIds.add("B");
            h.call("handleHandshakeManifest",offer(b));
            b.call("handleHandshakeResult",last(h,HANDSHAKE_RESULT));
            b.call("handleSeedLockRequest",last(h,SEED_LOCK_REQUEST));
            var ack = last(b,SEED_LOCK_ACK);
            String second = b.session.peerSessionId();
            assertNotEquals(first,second);
            var cross = CoopMessages.withRemoteBattleLease(CoopMessages.seedLockAck(SID,1,1,FP),first);
            h.call("handleSeedLockAck",cross.withSenderId("B"));
            assertFalse(h.session.reversibleRemoteBattleAgreed("B"));
            assertTrue(h.session.reversibleRemoteBattleAgreed(G));
            h.call("handleSeedLockAck",ack);
            assertTrue(h.session.reversibleRemoteBattleAgreed("B"));
            assertTrue(b.session.reversibleRemoteBattleAgreed(H));
            h.session.releaseLobby();g.session.releaseLobby();b.session.releaseLobby();
            assertTrue(h.session.independentGuestRecovery());
            h.pump.peerReconnectGraceForTest().begin("B", SID, second, 990, 6).orElseThrow();
            h.session.peerRegistry().markReconnecting("B");
            assertFalse(h.session.reversibleRemoteBattleAgreed("B"));
            b.pump.reconnectCoordinatorForTest().beginGuestReconnect(SID,H,999);
            b.call("maybeSendSessionResumeRequest");
            var req = last(b,SESSION_RESUME_REQUEST);
            h.call("handleSessionResumeRequest",req);
            b.call("handleSessionResumeAccept",last(h,SESSION_RESUME_ACCEPT));
            assertTrue(b.pump.reconnectCoordinatorForTest().active());
            h.call("handleSessionResumeRequest",last(b,SESSION_RESUME_REQUEST));
            b.call("handleSessionResumeAccept",last(h,SESSION_RESUME_ACCEPT));
            assertTrue(h.session.reversibleRemoteBattleAgreed("B"));
            assertTrue(b.session.reversibleRemoteBattleAgreed(H));
            assertFalse(h.session.hasRemoteBattleAgreement("B",second));
            assertNotEquals(second,b.session.peerSessionId());
            assertEquals(first,h.session.peerRegistry().peerSessionId(G));
            assertTrue(h.session.reversibleRemoteBattleAgreed(G));
            assertTrue(h.session.removePeer("B"));
            assertFalse(h.session.reversibleRemoteBattleAgreed("B"));
            assertTrue(h.session.reversibleRemoteBattleAgreed(G));
        }
    }

    @Test void staleForeignAcceptDoesNotEndThisLeasesGrace() throws Throwable {
        try (var h = seat(true,true); var g = seat(false,true)) {
            join(h,g);
            String lease = g.session.peerSessionId();
            h.session.releaseLobby();g.session.releaseLobby();
            h.pump.reconnectCoordinatorForTest().beginHostWait(SID,G,999);
            g.pump.reconnectCoordinatorForTest().beginGuestReconnect(SID,H,999);
            g.call("maybeSendSessionResumeRequest");
            var stale = CoopMessages.withResumePeerLease(CoopMessages.sessionResumeAccept("past",1,2),"foreign");
            g.call("handleSessionResumeAccept",CoopMessages.withRemoteBattleLease(stale,"old").withSenderId(H));
            assertTrue(g.pump.reconnectCoordinatorForTest().guestReconnecting());
            assertTrue(g.session.hasRemoteBattleAgreement(H,lease));
            var req=last(g,SESSION_RESUME_REQUEST);
            h.call("handleSessionResumeRequest",req);
            g.call("handleSessionResumeAccept",last(h,SESSION_RESUME_ACCEPT));
            assertTrue(g.pump.reconnectCoordinatorForTest().active());
            h.call("handleSessionResumeRequest",last(g,SESSION_RESUME_REQUEST));
            g.call("handleSessionResumeAccept",last(h,SESSION_RESUME_ACCEPT));
            assertNotEquals(lease,g.session.peerSessionId());
            assertTrue(g.session.reversibleRemoteBattleAgreed(H));
        }
    }

    @Test void foreignEnvelopeCannotRotateAValidCurrentLease() throws Throwable {
        try (var h = seat(true,true); var g = seat(false,true)) {
            join(h,g);
            String lease = g.session.peerSessionId();
            h.session.releaseLobby();g.session.releaseLobby();
            h.pump.reconnectCoordinatorForTest().beginHostWait(SID,G,999);
            g.pump.reconnectCoordinatorForTest().beginGuestReconnect(SID,H,999);
            g.call("maybeSendSessionResumeRequest");
            var req=last(g,SESSION_RESUME_REQUEST);
            h.call("handleSessionResumeRequest",new CoopMessages.Message(req.type(),"past",
                    req.seq(),req.sentAtMillis(),req.payloadJson(),G));
            assertTrue(h.pump.reconnectCoordinatorForTest().hostWaiting());
            assertEquals(lease,h.session.peerRegistry().peerSessionId(G));
            assertEquals(0,count(h.net,SESSION_RESUME_ACCEPT));
            h.call("handleSessionResumeRequest",req);
            g.call("handleSessionResumeAccept",last(h,SESSION_RESUME_ACCEPT));
            assertTrue(g.pump.reconnectCoordinatorForTest().active());
            h.call("handleSessionResumeRequest",last(g,SESSION_RESUME_REQUEST));
            g.call("handleSessionResumeAccept",last(h,SESSION_RESUME_ACCEPT));
            assertNotEquals(lease,g.session.peerSessionId());
            assertTrue(g.session.reversibleRemoteBattleAgreed(H));
        }
    }

    @Test void resumeRotatesOnceAndStaleReceiptCannotAuthorizeAnotherLease() throws Throwable {
        try (var h = seat(true,true); var g = seat(false,true)) {
            join(h,g);
            String old = g.session.peerSessionId();
            h.session.releaseLobby();g.session.releaseLobby();
            h.pump.reconnectCoordinatorForTest().beginHostWait(SID,G,999);
            g.pump.reconnectCoordinatorForTest().beginGuestReconnect(SID,H,999);
            g.call("maybeSendSessionResumeRequest");
            var request = last(g,SESSION_RESUME_REQUEST);
            var downgrade = CoopMessages.withResumePeerLease(CoopMessages.sessionResumeRequest(SID,8,10,G),old);
            h.call("handleSessionResumeRequest",downgrade.withSenderId(G));
            assertEquals(1,count(h.net,SESSION_RESUME_REJECT));
            assertEquals(old,h.session.peerRegistry().peerSessionId(G));
            h.call("handleSessionResumeRequest",request);
            g.call("handleSessionResumeAccept",last(h,SESSION_RESUME_ACCEPT));
            assertEquals(old,h.session.peerRegistry().peerSessionId(G));
            var applied=last(g,SESSION_RESUME_REQUEST);
            h.call("handleSessionResumeRequest",applied);
            var response = last(h,SESSION_RESUME_ACCEPT);
            String current = h.session.peerRegistry().peerSessionId(G);
            assertNotEquals(current,old);
            h.call("handleSessionResumeRequest",applied);
            assertEquals(3,count(h.net,SESSION_RESUME_ACCEPT));
            assertEquals(current,h.session.peerRegistry().peerSessionId(G));
            assertTrue(h.session.reversibleRemoteBattleAgreed(G));
            assertFalse(h.session.hasRemoteBattleAgreement(G,old));
            var bad = CoopMessages.withResumePeerLease(CoopMessages.sessionResumeAccept(SID,10,10),"fresh");
            g.call("handleSessionResumeAccept",CoopMessages.withRemoteBattleLease(bad,"stale").withSenderId(H));
            assertEquals(old,g.session.peerSessionId());
            g.call("handleSessionResumeAccept",response);
            assertEquals(current,g.session.peerSessionId());
            assertTrue(g.session.reversibleRemoteBattleAgreed(H));
            g.pump.reconnectCoordinatorForTest().beginGuestReconnect(SID,H,1010);
            g.call("handleSessionResumeAccept",response);
            assertTrue(g.pump.reconnectCoordinatorForTest().guestReconnecting());
        }
    }
}
