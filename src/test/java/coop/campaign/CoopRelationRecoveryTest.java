package coop.campaign;

import com.fs.starfarer.api.Global;
import coop.net.*;
import coop.session.CoopSessionState;
import coop.testing.TestSessions;
import coop.testing.RecordingNetService;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopRelationRecoveryTest {
    private final CoopSessionState host=TestSessions.activeHostSession(),guest=TestSessions.activeGuestSession();
    private final AtomicLong now=new AtomicLong(30000);
    private final RecordingNetService h=new RecordingNetService(CoopConnectionRole.HOST),g=new RecordingNetService(CoopConnectionRole.GUEST);
    private final CoopCampaignReplicator source=new CoopCampaignReplicator(h,host,now::get),sink=new CoopCampaignReplicator(g,guest,now::get);
    private final CoopFactionRelationsReplayTest.NativeFactions left=new CoopFactionRelationsReplayTest.NativeFactions(),
            right=new CoopFactionRelationsReplayTest.NativeFactions();
    private final com.fs.starfarer.api.campaign.SectorAPI original=Global.getSector();

    private String lease(){return host.peerRegistry().find(guest.localPlayerId()).orElseThrow().peerSessionId();}
    @BeforeEach void begin() {
        guest.guestAcceptHandshake(host.sessionId(),lease());
        guest.recordSeedLock(TestSessions.SEED,"seed-a","fingerprint-a");
        h.connectedPeerIds.add(guest.localPlayerId());
        Global.setSector(left.sector);
        left.set("alpha","target",0.1f);
        source.onEconomyTick(0);
    }
    @AfterEach void done(){Global.setSector(original);}
    private CoopMessages.Message packet(RecordingNetService net,String mode) {
        return net.sent.stream().filter(x->x.type()==CoopMessages.Type.FACTION_REL_DELTA
                && mode.equals(CoopMessages.payload(x).optionalString("diplomacySync","")))
                .reduce((a,b)->b).orElseThrow(()->new AssertionError("no "+mode));
    }
    private CoopMessages.Message change(float value) {
        Global.setSector(left.sector);
        left.set("alpha","target",value);
        source.onEconomyTick(0);
        return packet(h,"LIVE").withSenderId(host.localPlayerId());
    }
    private void apply(CoopMessages.Message msg) {
        Global.setSector(right.sector);
        assertTrue(sink.handle(msg));
        assertFalse(sink.replayGuard().isReplaying());
    }
    private void expect(float value) {
        assertEquals(value,right.value("alpha","target"));
        assertEquals(value,sink.factionRelations().relationship("alpha","target"));
    }
    private CoopMessages.Message recover(String mode) {
        Global.setSector(right.sector);
        now.addAndGet(1000);
        g.sent.clear();
        sink.tickPlayerRepSync();
        var req=packet(g,"ASK").withSenderId(guest.localPlayerId());
        Global.setSector(left.sector);
        h.sent.clear();
        assertTrue(source.handle(req));
        var response=packet(h,mode).withSenderId(host.localPlayerId());
        System.out.println("RELATION mode="+mode+" start="+CoopMessages.payload(response).requiredLong("start")
                +" end="+CoopMessages.payload(response).requiredLong("end"));
        return response;
    }
    @Test void guestD23DiplomacyDriftRequestsFullImageAtSameCursor() {
        left.set("alpha","target",.18f);source.onEconomyTick(0);
        apply(recover("IMAGE"));expect(.18f);
        var before=sink.relationCut();
        right.set("alpha","target",.47f);
        assertEquals(before,sink.relationCut());
        now.addAndGet(31000);
        apply(recover("IMAGE"));expect(.18f);
        assertEquals(before,sink.relationCut());
        right.set("alpha","target",.37f);
        now.addAndGet(31000);
        var delayed=recover("IMAGE");
        now.addAndGet(31000);
        var fresh=recover("IMAGE");
        apply(delayed);assertEquals(.37f,right.value("alpha","target"));
        assertEquals(.18f,sink.factionRelations().relationship("alpha","target"));
        apply(fresh);expect(.18f);
        now.addAndGet(31000);
        apply(recover("PATCH"));expect(.18f);
        assertEquals(before,sink.relationCut());
        System.out.println("D23 controlled native pair 0.18 -> 0.47 -> 0.18 same authority cursor, guest drift repaired");
    }
    @Test void pausedNewRoomCanSeedBeforeFirstEconomyTick() {
        var fresh=new CoopCampaignReplicator(h,host,now::get);
        assertThrows(IllegalStateException.class,fresh::relationCut);
        fresh.tickPlayerRepSync();
        Global.setSector(right.sector);
        sink.tickPlayerRepSync();
        var req=packet(g,"ASK").withSenderId(guest.localPlayerId());
        Global.setSector(left.sector);
        assertTrue(fresh.handle(req));
        apply(packet(h,"IMAGE").withSenderId(host.localPlayerId()));
        expect(.1f);
        assertEquals(fresh.relationCut(),sink.relationCut());
    }
    @Test void contiguousLostRowsThenTruncatedHistoryAndNewDeltas() {
        var initial=recover("IMAGE");
        apply(initial); expect(.1f);
        var first=change(.2f);
        apply(first);expect(.2f);
        var lost=change(.3f);
        var late=change(.4f);
        apply(late);expect(.2f);
        var patch=recover("PATCH");
        assertEquals(2,((List<?>)CoopMessages.payload(patch).raw().get("rows")).size());
        apply(patch);expect(.4f);
        int writes=right.writes;
        apply(first);apply(lost);apply(late);apply(patch);apply(initial);
        assertEquals(writes,right.writes);
        for(int i=0;i<66;i++)change(i%2==0?.5f:.6f);
        var gap=change(.7f);apply(gap);expect(.4f);
        var snapshot=recover("IMAGE");
        apply(new CoopMessages.Message(snapshot.type(),snapshot.sessionId(),snapshot.seq(),snapshot.sentAtMillis(),snapshot.payloadJson(),"other"));expect(.4f);
        apply(new CoopMessages.Message(snapshot.type(),snapshot.sessionId(),snapshot.seq(),snapshot.sentAtMillis(),
                snapshot.payloadJson().replace("0.7","0.8"),snapshot.senderId()));
        expect(.4f);
        apply(snapshot);expect(.7f);
        apply(change(.8f));expect(.8f);
        apply(snapshot);apply(gap);expect(.8f);
    }
    @Test void transportReceiptCannotCoverUnappliedDiplomacy() {
        assertThrows(IllegalStateException.class,sink::relationCut);
        apply(recover("IMAGE"));
        assertEquals(source.relationCut(),sink.relationCut());
        change(.5f);var gap=change(.1f);apply(gap);
        // The final native values coincide even though an entire interval is absent.
        expect(.1f);
        assertNotEquals(source.relationCut(),sink.relationCut());
        apply(recover("PATCH"));expect(.1f);
        assertEquals(source.relationCut(),sink.relationCut());
        apply(gap);assertEquals(source.relationCut(),sink.relationCut());
        System.out.println("WORLD-CUT gap=2 equalNativeBeforePatch=true cursorAfterPatch=2");
    }
    @Test void replacingLinkRejectsOldRequestAndOldReceipt() {
        var stale=recover("IMAGE");
        var req=packet(g,"ASK").withSenderId(guest.localPlayerId());
        var prev=lease();
        var id=guest.localPlayerId();
        host.peerRegistry().markReconnecting(id);
        host.hostAcceptGuest(new coop.session.CoopPlayerInfo(id,"Guest"),2);
        host.hostAcceptHandshakeForPeer(id);
        host.recordSeedLock(TestSessions.SEED,"seed-a","fingerprint-a");
        assertNotEquals(prev,lease());
        guest.guestAcceptHandshake(host.sessionId(),lease());
        guest.recordSeedLock(TestSessions.SEED,"seed-a","fingerprint-a");
        now.addAndGet(1000);
        h.sent.clear();source.handle(req);assertTrue(h.sent.isEmpty());
        assertFalse(sink.readyToRecheckGuestCut());
        apply(stale);expect(0f);
        var valid=recover("IMAGE");
        assertFalse(sink.readyToRecheckGuestCut());
        apply(valid);expect(.1f);
        assertTrue(sink.readyToRecheckGuestCut());
        apply(stale);expect(.1f);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "D03,0x1.851eb8p-3,0x1.5c28f6p-2",
            "D03,0x1.8f5c28p-2,0x1.199998p-1",
            "D06,0x0.0p0,0x1.99999ap-4",
            "D08,0x0.0p0,0x1.c28f5cp-4",
            "D12,0x1.70a3d8p-3,0x1.666668p-2",
            "D14,0x1.851eb8p-2,0x1.570a3cp-1",
            "D14,0x1.0p-2,0x1.70a3d8p-4",
            "D16,0x0.0p0,0x1.eb851ep-4",
            "D17,0x0.0p0,-0x1.eb851ep-4",
            "D25,-0x1.0p-1,-0x1.28f5c4p-2",
            "D28,0x0.0p0,-0x1.70a3d8p-3",
            "D30,0x1.0p-2,0x1.eb852p-4",
            "D12f,0.11,0.0","D03b,-0.19,0.0"})
    void cutRechecksTheActualStandingOnAnAlreadyVerifiedPair(String batch,String a,String b) {
        float hostValue=Float.parseFloat(a),drift=Float.parseFloat(b);
        left.set("alpha","target",hostValue);source.onEconomyTick(0);
        apply(recover("IMAGE"));expect(hostValue);
        var cursor=source.relationCut();
        right.set("player","target",.25f);
        right.set("alpha","target",drift);
        String digest=coop.handshake.CoopChecksum.sha256Text(coop.compat.CoopNexCommandLedger.json(List.of(
                List.of("alpha","beta","0x0.0p0"),List.of("alpha","target",Float.toHexString(hostValue)),
                List.of("beta","target","0x0.0p0"))));
        assertEquals(0,sink.verifyRelationsBeforeReply(right.sector,digest,cursor+"0"));
        assertEquals(0,sink.verifyRelationsBeforeReply(right.sector,"1".repeat(64),cursor));
        assertEquals(drift,right.value("alpha","target"));
        assertEquals(1,sink.verifyRelationsBeforeReply(right.sector,digest,cursor));
        assertEquals(0,sink.verifyRelationsBeforeReply(right.sector,digest,cursor));
        assertEquals(.25f,right.value("player","target"));
        expect(hostValue);assertEquals(cursor,sink.relationCut());
        System.out.println("CUT pair fixture="+batch+" observed="+b+" host="+a+" readback="+Float.toHexString(hostValue));
    }
    @Test void guestDriftWithinIdlePeriodMustRequestAnImageButStablePairsStayQuiet(){
        apply(recover("IMAGE"));g.sent.clear();
        now.addAndGet(1300);sink.tickPlayerRepSync();assertTrue(g.sent.isEmpty());
        right.set("alpha","target",.45f);
        now.addAndGet(1200);sink.tickPlayerRepSync();
        assertEquals("",CoopMessages.payload(packet(g,"ASK")).requiredString("term"));
        assertThrows(IllegalStateException.class,sink::relationCut);
    }
    @Test void nativeEventBeforeEconomyTickStillGetsASignedRevisionBeforeTheCut(){
        apply(recover("IMAGE"));
        Global.setSector(left.sector);left.set("alpha","target",.11f);
        source.publishRelationsBeforeCut();
        apply(packet(h,"LIVE").withSenderId(host.localPlayerId()));
        expect(.11f);assertEquals(source.relationCut(),sink.relationCut());
    }
}
