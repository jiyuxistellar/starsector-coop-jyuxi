package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import coop.handshake.CoopHandshakeManifest;
import coop.session.*;
import coop.testing.ApiProxies;
import coop.testing.RecordingNetService;
import coop.testing.TestSessions;
import coop.testing.OwnedState;
import org.apache.log4j.Logger;
import org.apache.log4j.AppenderSkeleton;
import org.apache.log4j.spi.LoggingEvent;
import coop.time.CoopTimeLock;
import coop.ui.*;
import java.lang.reflect.*;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.json.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Same baseline-110 business entry points, compiled once and replayed on old/new actual JARs.
 * Owner-aware reflection changes fixture placement, never messages or observations.
 */
class CoopLobbyFlowEquivalence311Test {
    @AfterEach void cleanup(){Global.setSector(null);CoopSessionIntelFeed.uninstall();coop.fleet.CoopGuestMirrorHandle.clear();}

    @TestFactory Stream<DynamicTest> admissionScenarios(){
        List<DynamicTest> cases=new ArrayList<>();
        for(int capacity:List.of(1,2,3))for(String mode:List.of("open","correct","wrong","empty-proof","throttled","duplicate","sender-mismatch","full","first-proof-replay","fresh-generation","changing-generation")){
            String id="admission-"+capacity+"-"+mode;
            cases.add(DynamicTest.dynamicTest(id,()->{
                try(var r=Rig.host(capacity,false)){
                    r.pump.setLobbyPasswordForTest(mode.equals("open")||mode.equals("duplicate")||mode.equals("sender-mismatch")||mode.equals("full")||mode.equals("changing-generation")?"":" secret ");
                    if(mode.equals("full"))for(int i=0;i<capacity;i++)r.session.hostAcceptGuest(new CoopPlayerInfo("old-"+i,"Old "+i),capacity);
                    r.net.throttled=mode.equals("throttled");r.net.other=mode.equals("duplicate")||mode.equals("changing-generation");r.net.proven=false;
                    r.net.changeGeneration=mode.equals("changing-generation");
                    CoopMessages.Message hello=CoopMessages.lobbyHello(91,1000,new CoopPlayerInfo("new-player","New"))
                            .withSenderId(mode.equals("sender-mismatch")?"different":"new-player");
                    // Bind the simulated socket to its actual envelope identity.
                    r.net.remoteSenderId=hello.senderId();
                    r.clear();
                    if(mode.equals("first-proof-replay"))hello=CoopMessages.lobbyHello(91,1000,new CoopPlayerInfo("new-player","New"),CoopMessages.passwordProof("secret","old-nonce")).withSenderId("new-player");
                    call(r.pump,"handleLobbyHello",new Class<?>[]{CoopMessages.Message.class},hello);
                    if(Set.of("correct","wrong","empty-proof","fresh-generation").contains(mode)){
                        var challenge=r.net.lastOfType(CoopMessages.Type.LOBBY_CHALLENGE);
                        String nonce=CoopMessages.parseLobbyChallengeNonce(challenge);
                        String proof=mode.equals("wrong")?"bad":mode.equals("empty-proof")?"":CoopMessages.passwordProof("secret",nonce);
                        if(mode.equals("fresh-generation")){set(r.pump,"channelWasConnected",true);r.net.connected=false;call(r.pump,"detectPeerDisconnect");r.net.connected=true;r.net.connectionGeneration=2;set(r.pump,"dispatchingConnectionGeneration",2L);}
                        call(r.pump,"handleLobbyHello",new Class<?>[]{CoopMessages.Message.class},CoopMessages.lobbyHello(92,1001,new CoopPlayerInfo("new-player","New"),proof).withSenderId("new-player"));
                    }
                    boolean accepted=mode.equals("open")||mode.equals("correct");
                    assertEquals(accepted,r.net.sent.stream().anyMatch(m->m.type()==CoopMessages.Type.LOBBY_ACCEPT));
                    assertEquals(accepted?1:mode.equals("full")?capacity:0,r.session.peerRegistry().size());
                    if(mode.equals("throttled"))assertTrue(r.net.sent.isEmpty());
                    if(mode.equals("changing-generation"))assertTrue(r.trace.contains("proven:2:new-player"),"dispatch provenance is re-read after transport callback");
                    emit(id,r.observe());
                }
            }));
        }
        return cases.stream();
    }

    @TestFactory Stream<DynamicTest> sharedProofAndGuestAdmissionScenarios(){
        List<DynamicTest> cases=new ArrayList<>();
        for(int capacity:List.of(1,3))for(String mode:List.of("allow","challenge","wrong","empty","throttled","replay")){
            String id="resume-password-"+capacity+"-"+mode;
            cases.add(DynamicTest.dynamicTest(id,()->{
                try(var r=Rig.host(capacity,true)){
                    r.pump.setLobbyPasswordForTest(mode.equals("allow")?"":"secret");r.net.throttled=mode.equals("throttled");r.clear();
                    var message=CoopMessages.sessionResumeRequest("session-a",7,1000,"guest-player").withSenderId("guest-player");
                    if(mode.equals("replay"))message=CoopMessages.sessionResumeRequest("session-a",7,1000,"guest-player","unissued").withSenderId("guest-player");
                    boolean allowed=(boolean)call(r.pump,"checkResumePassword",new Class<?>[]{CoopMessages.Message.class},message);
                    if(Set.of("wrong","empty").contains(mode)){
                        var challenge=r.net.lastOfType(CoopMessages.Type.LOBBY_CHALLENGE);
                        String nonce=CoopMessages.parseLobbyChallengeNonce(challenge);
                        allowed=(boolean)call(r.pump,"checkResumePassword",new Class<?>[]{CoopMessages.Message.class},CoopMessages.sessionResumeRequest("session-a",8,1001,"guest-player",mode.equals("empty")?"":"wrong").withSenderId("guest-player"));
                        assertFalse(nonce.isBlank());
                    }
                    assertEquals(mode.equals("allow"),allowed);
                    emit(id,new JSONArray().put(allowed).put(r.observe()));
                }
            }));
        }
        for(String mode:List.of("hello","hello-repeat","accept-no-password","accept-unused-password","challenge-password","challenge-empty","reject-password","reject-retry","reject-during-grace")){
            cases.add(DynamicTest.dynamicTest(mode,()->{
                try(var r=Rig.guest(false)){
                    r.pump.setLobbyPasswordForTest(mode.equals("challenge-empty")?"":" secret ");r.clear();
                    switch(mode){
                        case "hello","hello-repeat"->{call(r.pump,"maybeSendLobbyHello");if(mode.equals("hello-repeat"))call(r.pump,"maybeSendLobbyHello");assertEquals(1,r.net.sent.size());}
                        case "accept-no-password","accept-unused-password"->{if(mode.equals("accept-no-password"))r.pump.setLobbyPasswordForTest("");call(r.pump,"handleLobbyAccept",new Class<?>[]{CoopMessages.Message.class},CoopMessages.lobbyAccept(3,1000,"lobby-a",new CoopPlayerInfo("host-player","Host")));assertEquals(CoopLobbyState.GUEST_CONNECTED,r.session.connectionState());}
                        case "challenge-password","challenge-empty"->{call(r.pump,"handleLobbyChallenge",new Class<?>[]{CoopMessages.Message.class},CoopMessages.lobbyChallenge(4,1000,"fixed-challenge"));assertEquals(CoopMessages.Type.LOBBY_HELLO,r.net.sent.get(0).type());}
                        case "reject-password"->{call(r.pump,"handleLobbyReject",new Class<?>[]{CoopMessages.Message.class},CoopMessages.lobbyReject(5,1000,"password rejected"));assertTrue(r.session.rejectTerminal());assertFalse(r.net.connected);}
                        case "reject-retry","reject-during-grace"->{if(mode.endsWith("grace"))set(r.pump.reconnectCoordinatorForTest(),"state",CoopReconnectCoordinator.State.GUEST_RECONNECTING);call(r.pump,"handleLobbyReject",new Class<?>[]{CoopMessages.Message.class},CoopMessages.lobbyReject(5,1000,"room busy"));assertEquals(mode.endsWith("grace")?0:1,r.net.lobbyRejectBackoffs);}
                    }
                    emit("guest-"+mode,r.observe());
                }
            }));
        }
        return cases.stream();
    }

    @TestFactory Stream<DynamicTest> hostLobbyScenarios(){
        List<DynamicTest> cases=new ArrayList<>();
        for(int guests:List.of(1,2,3))for(String mode:List.of("all-ready","unready","override","cancel","coalesce","reset")){
            String id="host-lobby-"+guests+"-"+mode;
            cases.add(DynamicTest.dynamicTest(id,()->{
                try(var r=Rig.host(guests,true)){
                    for(int i=1;i<guests;i++){
                        String player="guest-"+i;r.session.hostAcceptGuest(new CoopPlayerInfo(player,"Guest "+i),guests);r.session.hostAcceptHandshakeForPeer(player);r.session.peerRegistry().recordSeedLock(player,123,"seed-a","fingerprint-a");
                    }
                    fixLeases(r.session);
                    r.clear();
                    List<String> ids=r.session.peerRegistry().snapshot().stream().map(CoopPeerSessionRegistry.PeerSnapshot::playerId).toList();
                    for(String player:ids){
                        call(r.pump,"handleReadyState",new Class<?>[]{CoopMessages.Message.class},CoopMessages.readyState("session-a",90,1000,"SNAPSHOT_APPLIED",true).withSenderId(player));
                        call(r.pump,"tickHostLobby",new Class<?>[]{long.class},1000L);
                    }
                    assertTrue(r.pump.lobbyRosterForTest().allReady());
                    r.pump.lobbyStartForTest();assertTrue(r.pump.lobbyRosterForTest().countdownActive());
                    switch(mode){
                        case "all-ready"->{r.now.set(4000);call(r.pump,"tickHostLobby",new Class<?>[]{long.class},4000L);assertTrue(r.session.lobbyReleased());}
                        case "unready"->{call(r.pump,"handleReadyState",new Class<?>[]{CoopMessages.Message.class},CoopMessages.readyState("session-a",91,1001,"SNAPSHOT_APPLIED",false).withSenderId(ids.get(ids.size()-1)));call(r.pump,"tickHostLobby",new Class<?>[]{long.class},1001L);assertFalse(r.pump.lobbyRosterForTest().countdownActive());}
                        case "override"->{r.pump.lobbyCancelCountdownForTest();r.pump.lobbyStartAnywayForTest();r.now.set(4000);call(r.pump,"tickHostLobby",new Class<?>[]{long.class},4000L);assertTrue(r.session.lobbyReleased());}
                        case "cancel"->{r.pump.lobbyCancelCountdownForTest();assertFalse(r.pump.lobbyRosterForTest().countdownActive());}
                        case "coalesce"->{int before=r.net.sent.size();call(r.pump,"tickHostLobby",new Class<?>[]{long.class},1001L);int after=r.net.sent.size();call(r.pump,"tickHostLobby",new Class<?>[]{long.class},1002L);assertEquals(after,r.net.sent.size());assertTrue(after>=before);call(r.pump,"tickHostLobby",new Class<?>[]{long.class},2001L);assertTrue(r.net.sent.size()>after);}
                        case "reset"->{call(r.pump,"resetLobbyState");assertEquals(0,r.pump.lobbyRosterForTest().size());}

                    }
                    emit(id,r.observe());
                }
            }));
        }
        return cases.stream();
    }

    @TestFactory Stream<DynamicTest> guestLobbyAndUiScenarios(){
        List<DynamicTest> cases=new ArrayList<>();
        for(String mode:List.of("seed-only","snapshot","ready","cancel-countdown","join-cancel","disconnected","retry-failure","owned-failure","timeout")){
            cases.add(DynamicTest.dynamicTest(mode,()->{
                try(var r=Rig.guest(true)){
                    if(!mode.equals("seed-only"))set(r.pump,"latestTimeSnapshot",new CoopTimeLock.TimeSnapshot(true,false,100,1,1000,""));
                    if(mode.equals("retry-failure")||mode.equals("owned-failure")){r.session.guestRejectLobby("busy");set(r.pump,"desyncOwnsFailure",(Predicate<String>)x->mode.equals("owned-failure"));}
                    if(mode.equals("timeout")){r.session.onChannelDisconnected();set(r.pump,"guestConnectStartedAtMillis",1L);r.now.set(100000);}
                    if(mode.equals("disconnected"))r.net.connected=false;
                    r.clear();call(r.pump,"tickGuestLobby",new Class<?>[]{long.class},r.now.get());
                    if(mode.equals("ready")){r.pump.lobbyReadyToggleForTest(true);call(r.pump,"tickGuestLobby",new Class<?>[]{long.class},1001L);assertTrue(CoopMessages.parseReadyState(r.net.lastOfType(CoopMessages.Type.READY_STATE)).ready());}
                    if(mode.equals("cancel-countdown")){r.pump.lobbyCancelCountdownForTest();call(r.pump,"tickGuestLobby",new Class<?>[]{long.class},1001L);assertFalse(CoopMessages.parseReadyState(r.net.lastOfType(CoopMessages.Type.READY_STATE)).ready());}
                    if(mode.equals("join-cancel")){call(r.pump,"onConnectingCancelled");assertFalse(r.net.connected);assertEquals(1,r.net.stopReconnectingReasons.size());}
                    emit("guest-flow-"+mode,r.observe());
                }
            }));
        }
        for(int players:List.of(2,3,4))for(String mode:List.of("active","released","reset","unknown")){
            cases.add(DynamicTest.dynamicTest("roster-"+players+"-"+mode,()->{
                try(var r=Rig.guest(true)){
                    var rows=new ArrayList<CoopMessages.LobbyPlayer>();for(int i=0;i<players;i++)rows.add(new CoopMessages.LobbyPlayer(i==0?"host-player":i==1?"guest-player":"guest-"+i,"P"+i,mode.equals("unknown")&&i==players-1?"future-phase":"READY",true,i==players-1?7000:-1,""));
                    r.clear();call(r.pump,"handleLobbyStatus",new Class<?>[]{CoopMessages.Message.class},CoopMessages.lobbyStatus("session-a",93,1000,rows,1300,mode.equals("released"),mode.equals("reset")?"membership changed":"",55000));
                    assertEquals(mode.equals("released")?0:players,r.pump.lobbyRosterForTest().size());
                    emit("mirror-"+players+"-"+mode,r.observe());
                }
            }));
        }
        for(String mode:List.of("ordinary-close","desync-yield","twice-close","pump-close")){
            cases.add(DynamicTest.dynamicTest(mode,()->{
                try(var r=Rig.guest(true)){
                    call(r.pump,"requestLobbyDialog");Object lobby=get(r.pump,"lobbyDialog");
                    call(r.pump,"requestConnectingDialog",new Class<?>[]{CoopConnectingDialog.Failure.class},(Object)null);Object connecting=get(r.pump,"connectingDialog");
                    set(r.pump,"lobbyDialog",lobby);set(r.pump,"connectingDialog",connecting);
                    var lc=(CoopDialogController)get(r.pump,"lobbyDialogs");var cc=(CoopDialogController)get(r.pump,"connectingDialogs");
                    lc.request(closeProbe(r,"lobby"));cc.request(closeProbe(r,"connecting"));r.clear();
                    if(mode.equals("desync-yield"))call(r.pump,"requestDesyncDialog",new Class<?>[]{CoopDesyncReason.class},CoopDesyncReason.classify("campaignId mismatch",CoopDesyncReason.Source.OTHER));
                    else if(mode.equals("pump-close")){r.pump.close();r.pump.close();assertTrue(r.pump.isDone());}
                    else{call(r.pump,"closeLobbyUi");if(mode.equals("twice-close"))call(r.pump,"closeLobbyUi");}
                    assertNull(get(r.pump,"lobbyDialog"));assertNull(get(r.pump,"connectingDialog"));
                    assertTrue(r.trace.contains("close:lobby:true:true"));
                    assertTrue(r.trace.contains("close:connecting:"+(!mode.equals("desync-yield"))+":true"));
                    emit("ui-"+mode,r.observe());
                }
            }));
        }
        return cases.stream();
    }

    @TestFactory Stream<DynamicTest> browserProjectionOwnership(){
        List<DynamicTest> cases=new ArrayList<>();
        for(int players:List.of(2,3,4))for(String mode:List.of("fresh","window-edge","expired","future","foreign-session","released","reset")){
            String id="browser-"+players+"-"+mode;
            cases.add(DynamicTest.dynamicTest(id,()->{
                try(var r=Rig.guest(true)){
                    set(r.pump,"browserGuestRosterAtNanos",123456L);set(r.pump,"browserGuestRosterCount",players);
                    set(r.pump,"browserGuestRosterSessionId",mode.equals("foreign-session")?"other-session":"session-a");
                    if(mode.equals("released"))r.session.releaseLobby();
                    r.clear();if(mode.equals("reset"))call(r.pump,"resetLobbyState");
                    long n=mode.equals("expired")?5_000_123_457L:mode.equals("window-edge")?5_000_123_456L:mode.equals("future")?123455L:123456L;
                    var result=r.pump.captureBrowserStatus(n);
                    assertEquals(Set.of("fresh","window-edge").contains(mode)?players:-1,result.players());
                    emit(id,new JSONArray().put(result.connectionStatus()).put(result.role()).put(result.players()).put(r.observe()));
                }
            }));
        }
        return cases.stream();
    }

    static InteractionDialogPlugin closeProbe(Rig rig,String id){return (InteractionDialogPlugin)Proxy.newProxyInstance(CoopLobbyFlowEquivalence311Test.class.getClassLoader(),new Class<?>[]{InteractionDialogPlugin.class,CoopDismissableDialog.class},(p,m,a)->{if(m.getName().equals("close")){rig.trace.add("close:"+id+":"+(get(rig.pump,"lobbyDialog")!=null)+":"+(get(rig.pump,"connectingDialog")!=null));return null;}if(m.getName().equals("toString"))return id;if(m.getReturnType()==boolean.class)return false;return null;});}
    static final class Rig implements AutoCloseable {
        final AtomicLong now=new AtomicLong(1000);final List<String> trace=new ArrayList<>();final Net net;final CoopSessionState session;final CoopNetPump pump;final AppenderSkeleton logs;
        Rig(CoopConnectionRole role,int capacity,boolean active)throws Throwable{
            Global.setSettings(ApiProxies.whiteSettings());Global.setSector(null);CoopSessionIntelFeed.uninstall();
            net=new Net(role,capacity,trace);net.connectionGeneration=1;
            session=active?(role==CoopConnectionRole.HOST?TestSessions.activeHostSession():TestSessions.activeGuestSession()):new CoopSessionState(TestSessions.sequencedIds("lobby-a",role==CoopConnectionRole.HOST?"host-player":"guest-player","session-a"));
            if(!active){if(role==CoopConnectionRole.HOST)session.startHost("Host");else session.startGuest("Guest");}
            pump=new CoopNetPump(net,session,()->{trace.add("clock:"+now.get());return now.get();},()->new CoopHandshakeManifest("game","coop","forks",List.of()),()->false);
            net.pump=pump;set(pump,"dispatchingConnectionGeneration",1L);set(pump,"lobbyNonceSource",new FixedRandom());fixLeases(session);
            logs=new AppenderSkeleton(){protected void append(LoggingEvent e){trace.add("log:"+e.getLevel()+":"+e.getRenderedMessage());}public void close(){}public boolean requiresLayout(){return false;}};
            Logger.getLogger(CoopNetPump.class).addAppender(logs);
        }
        static Rig host(int cap,boolean active)throws Throwable{return new Rig(CoopConnectionRole.HOST,cap,active);}
        static Rig guest(boolean active)throws Throwable{return new Rig(CoopConnectionRole.GUEST,1,active);}
        void clear(){trace.clear();net.sent.clear();net.flushed.clear();}
        JSONArray observe()throws Throwable{
            String connectingView=pump.connectingViewForTest().toString();
            JSONArray out=new JSONArray();
            out.put(new JSONArray(Arrays.asList(session.connectionState().name(),nullValue(session.provisionalLobbyId()),nullValue(session.sessionId()),nullValue(session.localPlayerId()),nullValue(session.remotePlayerId()),session.handshakeValidated(),session.lobbyReleased(),nullValue(session.rejectReason()),session.rejectTerminal())));
            JSONArray peers=new JSONArray();for(var peer:session.peerRegistry().snapshot())peers.put(new JSONArray(Arrays.asList(peer.playerId(),peer.name(),peer.status().name(),peer.handshakeValidated(),peer.seedLocked())));out.put(peers);
            JSONArray rows=new JSONArray();for(var row:pump.lobbyRosterForTest().rows())rows.put(new JSONArray(Arrays.asList(row.playerId(),row.name(),row.host(),row.phase().name(),row.ready(),nullValue(row.reconnectingUntilMillis()),row.reason())));out.put(rows);
            for(String f:List.of("lobbyHelloSent","pendingLobbyNonce","lobbyChallengeSeen","lobbyPasswordUnusedWarned","lobbyStartAnyway","lastLobbyStatusKey","nextLobbyStatusAtMillis","guestReadyRequested","lastSentJoinPhase","lastSentReady","guestConnectStartedAtMillis","guestJoinCancelled"))out.put(nullValue(get(pump,f)));
            out.put(new ArrayList<>(((Map<?,?>)get(pump,"admittedLobbyConnections")).entrySet()).toString());out.put(new ArrayList<>(((Map<?,?>)get(pump,"peerLobbyNonces")).entrySet()).toString());
            out.put(((CoopLobbyPeerProgressRegistry)get(pump,"guestLobbyProgress")).snapshots().toString());
            out.put(pump.lobbyDialogRequestedForTest()).put(pump.connectingDialogRequestedForTest()).put(connectingView);
            return new JSONArray().put(new JSONArray(trace)).put(messages(net.sent)).put(messages(net.flushed)).put(out);
        }
        public void close(){Logger.getLogger(CoopNetPump.class).removeAppender(logs);pump.close();net.shutdown();Global.setSector(null);CoopSessionIntelFeed.uninstall();}
    }
    static final class FixedRandom extends SecureRandom { @Override public void nextBytes(byte[] bytes){Arrays.fill(bytes,(byte)0x3a);} }
    static final class Net extends RecordingNetService {
        final List<String> trace;boolean throttled,other,proven=true,changeGeneration;CoopNetPump pump;
        Net(CoopConnectionRole role,int cap,List<String> trace){super(role,cap);this.trace=trace;}
        @Override public CoopConnectionRole role(){var r=super.role();if(trace!=null)trace.add("role:"+r);return r;}
        @Override public boolean isConnected(){trace.add("connected:"+connected);return connected;}
        @Override public long nextSeq(){long n=super.nextSeq();trace.add("seq:"+n);return n;}
        @Override public void send(CoopMessages.Message m){trace.add("send:"+m.type()+":"+m.seq());super.send(m);}
        @Override public boolean sendToConnection(long g,String id,CoopMessages.Message m){trace.add("route:"+g+":"+id+":"+m.type());send(m);return true;}
        @Override public boolean hasOtherPeerConnection(long g,String id){trace.add("other:"+g+":"+id);if(changeGeneration)try{set(pump,"dispatchingConnectionGeneration",g+1);}catch(Throwable x){throw new AssertionError(x);}return other;}
        @Override public boolean isPeerConnectionProven(long g,String id){trace.add("proven:"+g+":"+id);return proven;}
        @Override public InetAddress pinnedPeerAddress(long g,String id){trace.add("address:"+g+":"+id);try{return InetAddress.getByAddress(new byte[]{127,0,0,1});}catch(Exception e){throw new AssertionError(e);}}
        @Override public boolean isProofThrottled(InetAddress p){trace.add("throttle:"+throttled);return throttled;}
        @Override public void noteFailedProof(InetAddress p){trace.add("bad-proof");}
        @Override public void flushOutbound(){trace.add("flush");super.flushOutbound();}
        @Override public boolean removePeerConnection(long g,String id,String reason){trace.add("remove:"+g+":"+id+":"+reason);return true;}
        @Override public void noteLobbyRejected(){trace.add("backoff");super.noteLobbyRejected();}
        @Override public void stopReconnecting(String reason){trace.add("stop:"+reason);super.stopReconnecting(reason);}
    }

    static JSONArray messages(List<CoopMessages.Message> ms){JSONArray r=new JSONArray();for(var m:ms)r.put(new JSONArray(Arrays.asList(m.type().name(),nullValue(m.sessionId()),m.seq(),m.sentAtMillis(),m.payloadJson(),nullValue(m.senderId()))));return r;}
    static Object nullValue(Object v){return v==null?JSONObject.NULL:v instanceof Enum<?> e?e.name():v;}
    static void emit(String id,Object data){System.out.println("COOP_EQUIVALENCE lobby311/"+id+" "+Base64.getEncoder().encodeToString(data.toString().getBytes(StandardCharsets.UTF_8)));}
    static Object get(Object o,String name){return OwnedState.get(o,name);}
    static void set(Object o,String name,Object v){OwnedState.set(o,name,v);}
    static Object call(Object o,String name,Class<?>[] types,Object... args)throws Throwable{return OwnedState.invoke(o,name,types,args);}
    static Object call(Object o,String name)throws Throwable{return call(o,name,new Class<?>[]{});}
    static void fixLeases(CoopSessionState s)throws Throwable{
        Object map=get(s.peerRegistry(),"peers");for(var e:((Map<?,?>)map).entrySet())set(e.getValue(),"peerSessionId","lease-"+e.getKey());
    }

    @org.junit.jupiter.api.Test void newAdmissionAfterRejectedResumeMustReportProgressBeforeTheFirstClick()throws Throwable{
        try(var r=Rig.guest(true)){
            set(r.pump,"latestTimeSnapshot",new CoopTimeLock.TimeSnapshot(true,false,100,1,1000,""));
            var t=new Class<?>[]{long.class};
            call(r.pump,"tickGuestLobby",t,1001L);
            r.pump.lobbyReadyToggleForTest(true);call(r.pump,"tickGuestLobby",t,1002L);
            assertTrue(CoopMessages.parseReadyState(r.net.lastOfType(CoopMessages.Type.READY_STATE)).ready());
            r.clear();
            r.session.guestAcceptHandshake(r.session.sessionId(),"resumed-lease");
            call(r.pump,"tickGuestLobby",t,1003L);
            var renewed=r.net.lastOfType(CoopMessages.Type.READY_STATE);
            assertNotNull(renewed);assertTrue(CoopMessages.parseReadyState(renewed).ready());
            r.clear();
            r.session.guestAcceptHandshake("new-campaign-room","new-lease");
            call(r.pump,"tickGuestLobby",t,1004L);
            var phase=r.net.lastOfType(CoopMessages.Type.READY_STATE);
            assertNotNull(phase);assertEquals("new-campaign-room",phase.sessionId());
            assertFalse(CoopMessages.parseReadyState(phase).ready());
            r.clear();call(r.pump,"tickGuestLobby",t,1005L);
            assertTrue(r.net.sent.stream().noneMatch(x->x.type()==CoopMessages.Type.READY_STATE));
            r.pump.lobbyReadyToggleForTest(true);call(r.pump,"tickGuestLobby",t,1006L);
            assertTrue(CoopMessages.parseReadyState(r.net.lastOfType(CoopMessages.Type.READY_STATE)).ready());
        }
    }
}
