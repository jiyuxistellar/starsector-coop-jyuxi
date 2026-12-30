package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.combat.CoopBattleBridge;
import coop.handshake.CoopHandshakeManifest;
import coop.seed.CoopSeedSync;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.parallel.ResourceLock;
import static coop.net.CoopMessages.Type.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real connection handlers; the transport, clock and sector are in-process fixtures. */
@ResourceLock("java.lang.System.properties")
class CoopRemoteControl56Test {
    static final String CONTROL="coop.remoteBattleControl", PREP="coop.remoteBattlePrepare";
    static final String H="host-player", A="guest-player", SID="session-a";
    final String priorControl=System.getProperty(CONTROL), priorPrep=System.getProperty(PREP);
    final SectorAPI originalSector=Global.getSector();
    final com.fs.starfarer.api.SettingsAPI originalSettings=Global.getSettings();
    static final CoopHandshakeManifest MANIFEST=new CoopHandshakeManifest("0.98a-RC8","fixture","current","fork",List.of());
    static void restore(String name,String value) {
        if(value==null)System.clearProperty(name);else System.setProperty(name,value);
    }
    @AfterEach void clean(){
        restore(CONTROL,priorControl);restore(PREP,priorPrep);
        coop.ui.CoopSessionIntelFeed.uninstall();coop.presence.CoopPresenceRegistry.clear();
        Global.setSector(originalSector);Global.setSettings(originalSettings);
    }
    static void mode(String name){
        System.setProperty(CONTROL,"control".equals(name)?"true":"false");
        System.setProperty(PREP,"prepare".equals(name)?"true":"false");
    }
    static class Link extends RecordingNetService {
        List<PeerDisconnectEvent> drops=List.of();
        Link(boolean host){super(host?CoopConnectionRole.HOST:CoopConnectionRole.GUEST,3);connectionGeneration=7;}
        @Override public List<PeerDisconnectEvent> drainPeerDisconnectEvents(){
            var list=drops;drops=List.of();return list;
        }
    }
    static class Seat implements AutoCloseable {
        final CoopSessionState session;
        final CoopNetPump pump;
        final AtomicLong time=new AtomicLong(1000);
        final Link net;
        final SectorAPI sector;
        Seat(String id,String preset){
            mode(preset);
            Global.setSettings(ApiProxies.whiteSettings());
            var data=new HashMap<String,Object>();
            sector=(SectorAPI)java.lang.reflect.Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),
                    new Class<?>[]{SectorAPI.class}, (p,m,a)->m.getName().equals("getPersistentData")?data:ProxyDefaults.defaultValue(m.getReturnType()));
            Global.setSector(sector);
            net=new Link(id.equals(H));
            if(id.equals(H)){
                session=new CoopSessionState(TestSessions.sequencedIds("lobby-a",H,SID));
                session.startHost("H");add(A);
            }else{
                session=new CoopSessionState(()->id);session.startGuest(id);
                session.guestAcceptLobby("lobby-a",new CoopPlayerInfo(H,"H"));
                net.connectedPeerIds.add(H);
            }
            pump=new CoopNetPump(net,session,time::get,()->MANIFEST,()->false,
                    ()->new CoopSeedSync.SeedData(123,"seed","fp"),()->"fp",()->"seed",
                    new coop.time.CoopTimeLock(),()->"campaign-a",v->{},()->false,()->"canonical",()->false);
            OwnedState.set(pump,"dispatchingConnectionGeneration",7L);
        }
        void add(String id){
            session.hostAcceptGuest(new CoopPlayerInfo(id,id),3);
            net.remoteSenderId=id;net.connectedPeerIds.add(id);
        }
        void run(String name,CoopMessages.Message... args)throws Throwable{
            Global.setSector(sector);
            OwnedState.invoke(pump,name,args.length==0?new Class<?>[0]:new Class<?>[]{CoopMessages.Message.class},(Object[])args);
        }
        CoopMessages.Message last(CoopMessages.Type type){
            return CoopMessages.decode(CoopMessages.encode(net.lastOfType(type).withSenderId(session.localPlayerId())));
        }
        long count(CoopMessages.Type type){return net.sent.stream().filter(m->m.type()==type).count();}
        public void close(){Global.setSector(sector);pump.close();}
    }
    static void join(Seat h,Seat g)throws Throwable{
        String id=g.session.localPlayerId();
        g.run("maybeSendHandshakeManifest");
        var request=g.last(HANDSHAKE_MANIFEST);
        assertTrue(CoopMessages.requiredPayloadString(request,"protocolMajor").startsWith(CoopMessages.ROOM_PROTOCOL_MAJOR+".control2."));
        h.run("handleHandshakeManifest",request);
        g.run("handleHandshakeResult",h.last(HANDSHAKE_RESULT));
        assertFalse(h.session.remoteControlAgreed(id));assertFalse(g.session.remoteControlAgreed(H));
        h.run("maybeSendSeedLockRequest");
        g.run("handleSeedLockRequest",h.last(SEED_LOCK_REQUEST));
        var ack=g.last(SEED_LOCK_ACK);
        assertTrue(ack.payloadJson().contains("remoteControlV2"));
        assertFalse(ack.payloadJson().contains("remoteControlV1"));
        assertFalse(ack.payloadJson().contains("remotePrepareV1"));
        String lease=g.session.peerSessionId();
        var legacy=CoopMessages.withRemoteBattleLease(CoopMessages.seedLockAck(SID,1,1,"fp"),lease).withSenderId(id);
        var previous=new CoopMessages.Message(ack.type(),ack.sessionId(),ack.seq(),ack.sentAtMillis(),
                ack.payloadJson().replace("remoteControlV2","remoteControlV1"),ack.senderId());
        assertFalse(CoopMessages.confirmsRemoteLease(previous,lease,true));
        assertFalse(CoopMessages.confirmsRemoteLease(CoopMessages.withRemoteBattleLease(previous,lease,true),lease,true));
        for(var invalid:List.of(previous,legacy,CoopMessages.withRemoteBattleLease(ack,lease),
                CoopMessages.withRemoteBattleLease(CoopMessages.seedLockAck(SID,1,1,"fp"),"old",true).withSenderId(id))){
            h.run("handleSeedLockAck",invalid);
            assertFalse(h.session.remoteControlAgreed(id));assertFalse(h.session.peerRegistry().find(id).orElseThrow().seedLocked());
        }
        h.run("handleSeedLockAck",ack);
        assertTrue(h.session.remoteControlAgreed(id));assertTrue(g.session.remoteControlAgreed(H));
        assertFalse(h.session.reversibleRemoteBattleAgreed(id));assertFalse(g.session.reversibleRemoteBattleAgreed(H));
    }
    @Test void separateControlBodyIsBoundedAndDiesWithItsConnection(){
        String data="{\"verb\":\"准备\",\"round\":123}";
        var message=CoopMessages.remoteControl(SID,41,10,data);
        var copy=CoopMessages.decode(CoopMessages.encode(message));
        assertEquals(REMOTE_CONTROL,copy.type());assertEquals(data,CoopMessages.parseRemoteControl(copy));
        assertEquals(SID,copy.sessionId());assertEquals(41,copy.seq());assertEquals(10,copy.sentAtMillis());
        assertTrue(CoopNetPump.isCombatInboundType(copy.type()));
        assertTrue(CoopNetService.isConnectionScopedControl(copy.type()));
        assertFalse(CoopNetService.allowedBeforeProof(copy.type()));
        assertFalse(CoopNetPump.survivesTheDropEdge(copy.type()));
        assertFalse(CoopMessages.isReliableOneShot(copy.type()));
        var boundary="{\"x\":\""+"x".repeat(32768-8)+"\"}";
        assertEquals(boundary,CoopMessages.parseRemoteControl(CoopMessages.remoteControl(SID,1,2,boundary)));
        for(String bad:List.of("","{}","[]","{\"broken\":1}junk",boundary+" ","{\"x\":\""+"船".repeat(12000)+"\"}")){
            assertThrows(IllegalArgumentException.class,()->CoopMessages.remoteControl(SID,1,1,bad));
            assertThrows(IllegalArgumentException.class,()->CoopMessages.parseRemoteControl(new CoopMessages.Message(REMOTE_CONTROL,SID,1,1,bad)));
        }
        assertThrows(IllegalArgumentException.class,()->CoopMessages.parseRemoteControl(new CoopMessages.Message(BATTLE_ENTRY,SID,1,2,data)));
    }
    @Test void simultaneousModesCannotSilentlyStartALegacyRoom(){
        mode("control");System.setProperty(PREP,"true");
        var s=new CoopSessionState();s.startHost("H");
        assertTrue(s.conflictingRemoteModes());assertFalse(s.remoteControlEnabled());
        assertFalse(s.reversibleRemoteBattleEnabled());assertFalse(s.canAcceptLobbyHello(A,3));
        assertFalse(s.armRemoteControlRecovery());
    }
    @Test void legacyOrPreparationOnEitherSideDeniedBeforeAnySeed()throws Throwable{
        for(var other:List.of("prepare","legacy"))for(boolean hostNew:new boolean[]{true,false}){
            try(var h=new Seat(H,hostNew?"control":other);var g=new Seat(A,hostNew?other:"control")){
                g.run("maybeSendHandshakeManifest");h.run("handleHandshakeManifest",g.last(HANDSHAKE_MANIFEST));
                var result=h.last(HANDSHAKE_RESULT);
                assertEquals("false",CoopMessages.requiredPayloadString(result,"accepted"));
                g.run("handleHandshakeResult",result);h.run("maybeSendSeedLockRequest");
                assertFalse(h.session.handshakeValidated());assertFalse(g.session.handshakeValidated());
                assertEquals(0,h.count(SEED_LOCK_REQUEST));
            }
        }
    }
    @Test void currentAgreementAndProvedTransportRequiredForCampaignCombatFrames()throws Throwable{
        try(var h=new Seat(H,"control");var a=new Seat(A,"control")){
            mode("prepare"); // changing properties must not change an existing room
            join(h,a);
            assertFalse(h.session.armRemoteControlRecovery());
            var inbox=(CoopDatagramInbox)OwnedState.get(a.pump,"datagramInbox");
            var port=(CoopDatagramInbox.Port)OwnedState.get(inbox,"port");
            assertFalse(port.receivesCampaignAuthority(H));
            h.session.releaseLobby();a.session.releaseLobby();assertTrue(h.session.armRemoteControlRecovery());
            assertTrue(port.receivesCampaignAuthority(H));
            assertFalse(port.receivesCampaignAuthority("B"));
            var bridge=(CoopBattleBridge)OwnedState.get(a.pump,"battleBridge");
            for(var type:List.of(COMBAT_SYNC,COMBAT_PAUSE,REMOTE_CONTROL)){
                assertTrue(bridge.inboundTypes().contains(type));assertTrue(bridge.inboundRequiresProvenSocket(type));
            }
            a.net.connected=false;assertFalse(port.receivesCampaignAuthority(H));
            a.net.connected=true;a.pump.reconnectCoordinatorForTest().beginGuestReconnect(SID,H,999);
            assertFalse(port.receivesCampaignAuthority(H));
        }
    }
    @Test void completingThirdSeatCannotTransferTheFirstAgreementOrOpenAFourth()throws Throwable{
        try(var h=new Seat(H,"control");var a=new Seat(A,"control");var b=new Seat("B","control")){
            join(h,a);h.add("B");
            h.session.releaseLobby();
            assertFalse(h.session.armRemoteControlRecovery());
            assertFalse(h.session.canAcceptLobbyHello("C",3));
            assertThrows(IllegalStateException.class,()->h.add("C"));
            join(h,b);
            assertTrue(h.session.armRemoteControlRecovery());assertTrue(h.session.independentGuestRecovery());
            assertNotEquals(a.session.peerSessionId(),b.session.peerSessionId());
            h.session.peerRegistry().markReconnecting("B");
            assertFalse(h.session.remoteControlAgreed("B"));assertTrue(h.session.remoteControlAgreed(A));
            assertFalse(h.session.canAcceptLobbyHello("B",3));assertFalse(h.session.canAcceptLobbyHello("C",3));
        }
    }
    static long drop(Seat h,Seat a)throws Throwable{
        join(h,a);h.session.releaseLobby();a.session.releaseLobby();
        assertFalse(h.session.independentGuestRecovery());
        assertTrue(h.session.armRemoteControlRecovery());
        h.run("drainCombatInbound");
        h.net.connected=false;h.net.connectedPeerIds.clear();
        h.net.drops=List.of(new CoopNetService.PeerDisconnectEvent(A,7,1000));
        h.run("drainCombatInbound");
        assertFalse(h.pump.reconnectCoordinatorForTest().hostWaiting());
        assertFalse(h.session.remoteControlAgreed(A));
        var w=h.pump.peerReconnectGraceForTest().find(A).orElseThrow();
        assertEquals(a.session.peerSessionId(),w.peerSessionId());
        return w.expiresAtMillis();
    }
    @Test void soleGuestExpiresWithoutErasingTheHostsPlayableSession()throws Throwable{
        try(var h=new Seat(H,"control");var a=new Seat(A,"control")){
            long deadline=drop(h,a);
            h.time.set(deadline-1);h.run("drainCombatInbound");
            assertTrue(h.pump.peerReconnectGraceForTest().active(A,h.time.get()));
            h.time.set(deadline);h.run("drainCombatInbound");
            assertTrue(h.session.peerRegistry().find(A).isEmpty());
            assertEquals(SID,h.session.sessionId());assertTrue(h.session.lobbyReleased());
            assertTrue(h.session.handshakeValidated());assertNotNull(h.session.seedLong());
            assertTrue((Boolean)OwnedState.invoke(h.pump,"isSessionPlayable",new Class<?>[0]));
            assertFalse(h.session.hasRemoteBattleAgreement(A,a.session.peerSessionId()));
            h.net.connected=true;h.add(A);
            h.run("handleHandshakeManifest", CoopMessages.handshakeManifest(5,3,MANIFEST,false).withSenderId(A));
            assertEquals("false",CoopMessages.requiredPayloadString(h.last(HANDSHAKE_RESULT),"accepted"));
            assertTrue(h.session.peerRegistry().find(A).isEmpty());
            assertEquals(SID,h.session.sessionId());assertTrue(h.session.lobbyReleased());
            assertTrue(h.session.handshakeValidated());assertNotNull(h.session.seedLong());
        }
    }
    @Test void independentResumeRotatesOnlyOnceAndOldProofCannotReopenTheSeat()throws Throwable{
        try(var h=new Seat(H,"control");var a=new Seat(A,"control")){
            drop(h,a);String old=a.session.peerSessionId();
            h.net.connected=true;h.net.connectedPeerIds.add(A);
            h.net.connectionGeneration=8;a.net.connectionGeneration=8;
            OwnedState.set(h.pump,"dispatchingConnectionGeneration",8L);
            OwnedState.set(a.pump,"dispatchingConnectionGeneration",8L);
            a.pump.reconnectCoordinatorForTest().beginGuestReconnect(SID,H,999);
            a.run("maybeSendSessionResumeRequest");
            var req=a.last(SESSION_RESUME_REQUEST);
            var downgrade=CoopMessages.withRemoteBattleLease(req,old);
            h.run("handleSessionResumeRequest",downgrade);
            assertEquals(0,h.count(SESSION_RESUME_ACCEPT));assertEquals(1,h.count(SESSION_RESUME_REJECT));
            h.run("handleSessionResumeRequest",req);
            assertEquals(old,h.session.peerRegistry().peerSessionId(A));
            a.run("handleSessionResumeAccept",h.last(SESSION_RESUME_ACCEPT));
            assertTrue(a.pump.reconnectCoordinatorForTest().active());
            var applied=a.last(SESSION_RESUME_REQUEST);
            h.run("handleSessionResumeRequest",applied);
            String current=h.session.peerRegistry().peerSessionId(A);
            assertNotEquals(old,current);assertFalse(h.session.hasRemoteBattleAgreement(A,old));
            h.run("handleSessionResumeRequest",applied);
            assertEquals(3,h.count(SESSION_RESUME_ACCEPT));assertEquals(current,h.session.peerRegistry().peerSessionId(A));
            var accept=h.last(SESSION_RESUME_ACCEPT);
            a.run("handleSessionResumeAccept",CoopMessages.withRemoteBattleLease(accept,old));
            assertEquals(old,a.session.peerSessionId());
            a.run("handleSessionResumeAccept",accept);
            assertEquals(current,a.session.peerSessionId());assertTrue(a.session.remoteControlAgreed(H));
            assertTrue(h.session.remoteControlAgreed(A));assertFalse(a.session.hasRemoteBattleAgreement(H,old));
            assertTrue(h.session.armRemoteControlRecovery());
        }
    }
    @Test void liveHostChunksBypassCampaignWatermarkButCannotBypassSocketProof()throws Throwable{
        try(var h=new Seat(H,"control");var a=new Seat(A,"control");var tap=new CoopWiretap(a.time::get,line->{})){
            join(h,a);h.session.releaseLobby();a.session.releaseLobby();
            var port=(CoopDatagramInbox.Port)OwnedState.get(OwnedState.get(a.pump,"datagramInbox"),"port");
            var received=new ArrayList<CoopMessages.Datagram>();
            var inbox=new CoopDatagramInbox(a.net,a.time::get,new CoopLinkQuality(),tap,new CoopDatagramInbox.Port(){
                public boolean matchesSession(String token){return port.matchesSession(token);}
                public String playerForToken(String token){return port.playerForToken(token);}
                public boolean receivesCampaignAuthority(String player){return port.receivesCampaignAuthority(player);}
                public boolean routeDelegated(String id,CoopMessages.Datagram d,long t){return port.routeDelegated(id,d,t);}
                public void authorityFrame(String id,CoopMessages.Datagram d){assertEquals(H,id);received.add(d);}
                public void combatInput(String id,CoopMessages.Datagram d){fail();}
                public void fleetTick(String player,CoopMessages.DatagramSection item){fail();}
                public void relayedFleetTick(String player,CoopMessages.DatagramSection item){fail();}
                public void fleetMotion(CoopMessages.DatagramSection item,List<coop.fleet.CoopNpcFleetMotion> list){fail();}
            });
            String room=CoopMessages.wireToken(SID), host=CoopMessages.wireToken(H);
            var head=CoopMessages.datagram(room,host,COMBAT_AUTHORITY_FRAME,83,504,0,"first");
            var tail=CoopMessages.datagram(room,host,COMBAT_AUTHORITY_FRAME,83,504,1,"last");
            inbox.receiveCampaign(CoopMessages.datagram(room,CoopMessages.wireToken("foreign"),COMBAT_AUTHORITY_FRAME,83,504,"bad"));
            inbox.receiveCampaign(CoopMessages.datagram(CoopMessages.wireToken("other"),host,COMBAT_AUTHORITY_FRAME,83,504,"bad"));
            assertTrue(received.isEmpty());
            a.net.inboundDatagrams.add(tail);inbox.drainCampaign();
            inbox.receiveCampaign(CoopMessages.parseStateDatagram(CoopMessages.stateDatagram(SID,8,1050,head)));
            assertEquals(List.of(CoopMessages.parseDatagram(tail),CoopMessages.parseDatagram(head)),received);
            for(int chunk=0;chunk<2;chunk++)
                assertEquals(Long.MIN_VALUE,inbox.watermark().watermarkFor(host,COMBAT_AUTHORITY_FRAME,chunk));
            a.net.connected=false;inbox.receiveCampaign(head);
            assertEquals(2,received.size());
            assertEquals(0,inbox.decodeFailures());
        }
    }

    @Test void onlyAnOutstandingOfferCanRejectAndOnlyTheProvedLeaveCanRetireTheSeat()throws Throwable{
        try(var h=new Seat(H,"control");var a=new Seat(A,"control")){
            join(h,a);h.session.releaseLobby();a.session.releaseLobby();
            assertTrue(h.session.armRemoteControlRecovery());
            String lease=a.session.peerSessionId();
            var reject=CoopMessages.seedLockReject(SID,99,1001,"stale");
            h.run("handleSeedLockReject",CoopMessages.withRemoteBattleLease(reject,lease,true).withSenderId(A));
            h.run("handleSeedLockAck",CoopMessages.withRemoteBattleLease(CoopMessages.seedLockAck(
                    SID,101,1001,"other sector"),lease,true).withSenderId(A));
            a.run("handleSeedLockReject",reject.withSenderId(H));
            a.run("handleSeedLockRequest",CoopMessages.seedLockRequest(
                    SID,105,1001,123,"wrong seed","fp","campaign-a",false).withSenderId(H));
            var leave=CoopMessages.sessionLeave(SID,109,1001,"quit");
            h.run("handleSessionLeave",leave);
            h.run("handleSessionLeave",CoopMessages.sessionLeave("stale",110,1001,"quit").withSenderId(A));
            OwnedState.set(h.pump,"dispatchingConnectionGeneration",6L);
            h.run("handleSessionLeave",leave.withSenderId(A));
            assertTrue(h.session.remoteControlAgreed(A));assertTrue(a.session.remoteControlAgreed(H));
            assertEquals(0,a.count(SEED_LOCK_REJECT));
            OwnedState.set(h.pump,"dispatchingConnectionGeneration",7L);
            h.run("handleSessionLeave",leave.withSenderId(A));
            assertFalse(h.session.remoteControlAgreed(A));assertEquals(SID,h.session.sessionId());
            assertTrue((Boolean)OwnedState.invoke(h.pump,"isSessionPlayable",new Class<?>[0]));
        }
        try(var h=new Seat(H,"control");var a=new Seat(A,"control")){
            a.run("maybeSendHandshakeManifest");h.run("handleHandshakeManifest",a.last(HANDSHAKE_MANIFEST));
            a.run("handleHandshakeResult",h.last(HANDSHAKE_RESULT));
            h.run("maybeSendSeedLockRequest");
            String lease=a.session.peerSessionId();
            a.run("handleSeedLockRequest",CoopMessages.seedLockRequest(
                    SID,105,1001,123,"wrong seed","fp","campaign-a",false).withSenderId(H));
            var reject=a.last(SEED_LOCK_REJECT);
            assertTrue(CoopMessages.confirmsRemoteLease(reject,lease,true));
            h.run("handleSeedLockReject",CoopMessages.seedLockReject(SID,99,1001,"stale").withSenderId(A));
            assertTrue(h.session.handshakeValidated());
            h.run("handleSeedLockReject",reject);
            assertFalse(h.session.handshakeValidated());assertFalse(a.session.handshakeValidated());
        }
    }
}
