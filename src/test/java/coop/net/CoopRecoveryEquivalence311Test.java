package coop.net;

import com.fs.starfarer.api.Global;
import coop.handshake.CoopHandshakeManifest;
import coop.seed.CoopSeedSync;
import coop.session.*;
import coop.testing.ApiProxies;
import coop.testing.OwnedState;
import coop.testing.RecordingNetService;
import coop.testing.TestSessions;
import java.lang.reflect.*;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Actual 110/111 entry-point observations, including full ordered envelopes and queue generations.
 * The fixture follows the real field owner after migration; it never imports a candidate-only class.
 * Native graphics are absent; reconnect dialogs are observed as pending controllers, not shown windows.
 */
class CoopRecoveryEquivalence311Test {
    private static final String SID="session-a",HOST="host-player",PRIMARY="guest-player";
    @BeforeEach void setup(){Global.setSettings(ApiProxies.whiteSettings());Global.setSector(null);}
    @AfterEach void cleanup(){Global.setSector(null);coop.ui.CoopSessionIntelFeed.uninstall();coop.fleet.CoopGuestMirrorHandle.clear();}
    interface Run { void apply(Rig r)throws Throwable; }
    record Scenario(String id,CoopConnectionRole role,int players,Run run) { }
    @TestFactory Stream<DynamicTest> recoveryScenarios(){ return recoveryScenarios(4); }
    @TestFactory Stream<DynamicTest> smallRecovery() { return recoveryScenarios(3); }
    private Stream<DynamicTest> recoveryScenarios(int max) {
        var cases=new ArrayList<Scenario>();
        for(var role:List.of(CoopConnectionRole.HOST,CoopConnectionRole.GUEST)){
            for(String mode:List.of("begin","not-live","deliberate","repeat","extend","expire","give-up","role-none")){
                cases.add(new Scenario("window-"+role+"-"+mode,role,2,r->{
                    OwnedState.set(r.pump,"peerDroppedAfterLiveSession",!mode.equals("not-live"));
                    if(mode.equals("deliberate"))OwnedState.set(r.pump,"partnerLeftDeliberately",true);
                    boolean begun=(Boolean)invoke(r.pump,"beginReconnectGrace");
                    assertEquals(!Set.of("not-live","deliberate").contains(mode),begun);
                    if(mode.equals("repeat"))assertEquals(false,invoke(r.pump,"beginReconnectGrace"));
                    if(mode.equals("extend")){long before=r.reconnect().remainingMillis(r.now.get());r.pump.extendReconnectWaitForTest();assertTrue(r.reconnect().remainingMillis(r.now.get())>before);assertEquals(before,r.reconnect().admissionDeadline()-r.now.get());}
                    if(mode.equals("expire")){r.now.addAndGet(r.reconnect().graceMillis()+1);invoke(r.pump,"tickReconnect");assertFalse(r.reconnect().active());assertNull(r.session.sessionId());}
                    if(mode.equals("give-up")){r.pump.endReconnectWaitForTest();assertFalse(r.reconnect().active());}
                    if(mode.equals("role-none")){r.net.currentRole=CoopConnectionRole.NONE;invoke(r.pump,"tickReconnect");assertFalse(r.reconnect().active());assertEquals(SID,r.session.sessionId());}
                }));
            }
            cases.add(new Scenario("close-keeps-existing-primary-resources-"+role,role,2,r->{
                r.begin();invoke(r.pump,"bufferDuringGrace",delta(40),1L);r.pump.close();
                assertTrue(r.reconnect().active());assertEquals(SID,r.session.sessionId());assertEquals(1,r.pump.graceBufferedPendingForTest());
                assertTrue(r.pump.pauseCoordinatorForBridge().reconnectHold());
                r.pump.close();assertEquals(1,r.pump.graceBufferedPendingForTest());
            }));
            cases.add(new Scenario("end-held-session-clears-buffer-and-session-counters-"+role,role,2,r->{
                r.begin();invoke(r.pump,"bufferDuringGrace",delta(40),1L);r.pump.endReconnectWaitForTest();
                assertFalse(r.reconnect().active());assertNull(r.session.sessionId());assertEquals(0,r.pump.graceBufferedPendingForTest());
                assertEquals(0,r.pump.graceBufferedReleasedForTest());assertEquals(0,r.pump.graceBufferedDiscardedForTest());assertFalse(r.pump.pauseCoordinatorForBridge().reconnectHold());
            }));
            for(String mode:List.of("plain","replacement","second-drop","left")){
                cases.add(new Scenario("drop-"+role+"-"+mode,role,2,r->{
                    if(mode.equals("second-drop"))r.begin();
                    OwnedState.set(r.pump,"channelWasConnected",true);OwnedState.set(r.pump,"connectionGenerationInitialized",true);OwnedState.set(r.pump,"lastConnectionGeneration",1L);
                    if(mode.equals("left"))OwnedState.set(r.pump,"partnerLeftDeliberately",true);
                    r.net.connected=mode.equals("replacement");if(mode.equals("replacement"))r.net.connectionGeneration=2;
                    invoke(r.pump,"detectPeerDisconnect");assertEquals(!mode.equals("left"),r.reconnect().active());
                    if(mode.equals("left"))assertNull(r.session.sessionId());else assertEquals(SID,r.session.sessionId());
                }));
            }
        }
        for(int players:List.of(2,3,4))for(String id:List.of(PRIMARY,"new-id")){
            cases.add(new Scenario("reserved-hello-"+players+"-"+id,CoopConnectionRole.HOST,players,r->{
                r.beginRequest();
                var original=r.session.peerRegistry().snapshot();
                r.net.remoteSenderId=id;
                var hello=CoopMessages.lobbyHello(7,1100,new CoopPlayerInfo(id,"Unproven")).withSenderId(id);
                invoke(r.pump,"handleLobbyHello",hello);
                assertEquals(CoopMessages.Type.LOBBY_REJECT,r.net.sent.get(0).type());
                assertTrue(r.waitingForRequest());
                assertEquals(original,r.session.peerRegistry().snapshot());
                assertEquals(SID,r.session.sessionId());
            }));
        }
        for(int players:List.of(2,3,4))for(String mode:List.of("accept","no-window","sender-mismatch","wrong-session","wrong-lease","empty-lease","unready","unknown","proof-failed","no-session")){
            cases.add(new Scenario("request-"+players+"-"+mode,CoopConnectionRole.HOST,players,r->{
                if(!mode.equals("no-window"))r.beginRequest();
                String target=mode.equals("unknown")?"foreign":PRIMARY;
                if(mode.equals("no-session"))OwnedState.set(r.session,"sessionId",null);
                if(mode.equals("unready"))OwnedState.set(r.peer(target),"handshakeValidated",false);
                r.net.proofAllowed=!mode.equals("proof-failed");
                String sid=mode.equals("wrong-session")?"other-session":SID;
                var request=CoopMessages.sessionResumeRequest(sid,90,1200,target).withSenderId(mode.equals("sender-mismatch")?"foreign":target);
                String lease=mode.equals("empty-lease")?"":mode.equals("wrong-lease")?"wrong":"lease-"+target;
                if(!lease.isEmpty())request=CoopMessages.withResumePeerLease(request,lease);
                if(mode.equals("accept") && players==2){
                    invoke(r.pump,"bufferDuringGrace",delta(40),1L);invoke(r.pump,"bufferDuringGrace",delta(41),7L);
                    r.net.replayMessage=delta(12);r.net.replayHook=()->assertEquals(0,r.pump.graceBufferedPendingForTest());
                }
                invoke(r.pump,"handleSessionResumeRequest",request);
                if(r.net.sent.stream().anyMatch(ResumeExchange::proposal)) r.apply(target);
                long accepts=r.net.sent.stream().filter(m->m.type()==CoopMessages.Type.SESSION_RESUME_ACCEPT && !ResumeExchange.proposal(m)).count();
                assertEquals(mode.equals("accept")?1:0,accepts);
                if(mode.equals("accept") && players>2){
                    assertFalse(r.waitingForRequest());
                    assertFalse(r.reconnect().active());
                    assertEquals(players-1,r.session.peerRegistry().size());
                    assertTrue(r.session.peerRegistry().find(PRIMARY).orElseThrow().seedLocked());
                    assertNotEquals("lease-"+PRIMARY,r.lease(PRIMARY));
                    assertEquals(r.lease(PRIMARY),CoopMessages.payload(r.net.sent.get(0)).optionalString("peerSessionId",""));
                    for(String id:r.guests)if(!id.equals(PRIMARY))assertEquals("lease-"+id,r.lease(id));
                }else if(mode.equals("accept")){
                    assertFalse(r.reconnect().active());assertEquals(1,r.pump.graceBufferedReleasedForTest());assertEquals(1,r.pump.graceBufferedDiscardedForTest());
                    assertEquals(CoopMessages.Type.SESSION_RESUME_ACCEPT,r.net.sent.get(0).type());assertEquals(12,r.net.sent.get(2).seq());
                    var next=r.pollDeferred();assertEquals(40,((CoopMessages.Message)member(next,"message")).seq());
                    r.trace.add("released:"+wire((CoopMessages.Message)member(next,"message"))+":"+member(next,"connectionGeneration"));
                    assertEquals(players-1,r.session.peerRegistry().size());
                    assertTrue(r.session.peerRegistry().find(PRIMARY).orElseThrow().seedLocked());
                    assertNotEquals("lease-"+PRIMARY,r.lease(PRIMARY));
                    assertEquals(r.lease(PRIMARY),CoopMessages.payload(r.net.sent.get(0)).requiredString("peerSessionId"));
                }else if(!mode.equals("no-window"))assertTrue(r.waitingForRequest());
            }));
        }
        for(String mode:List.of("accept-send-fails","replay-throws")){
            cases.add(new Scenario(mode,CoopConnectionRole.HOST,2,r->{
                r.begin();invoke(r.pump,"bufferDuringGrace",delta(40),1L);
                r.net.failAcceptSend=mode.equals("accept-send-fails");r.net.failReplay=mode.equals("replay-throws");
                var request=CoopMessages.withResumePeerLease(CoopMessages.sessionResumeRequest(SID,90,1200,PRIMARY).withSenderId(PRIMARY),r.lease(PRIMARY));
                Throwable failure=null;try{invoke(r.pump,"handleSessionResumeRequest",request);r.apply(PRIMARY);}catch(RuntimeException ex){failure=ex;}
                if(r.net.failAcceptSend){assertNotNull(failure);assertEquals("fixture accept write failed",failure.getMessage());assertTrue(r.reconnect().active());assertEquals(1,r.pump.graceBufferedPendingForTest());assertTrue(r.net.sent.isEmpty());r.trace.add("failure:"+failure.getClass().getName()+":"+failure.getMessage());}
                else{assertNull(failure);assertFalse(r.reconnect().active());assertEquals(1,r.pump.graceBufferedReleasedForTest());assertEquals(CoopMessages.Type.SESSION_RESUME_ACCEPT,r.net.sent.get(0).type());}
            }));
        }
        for(int players:List.of(2,4))for(boolean correct:List.of(false,true)){
            cases.add(new Scenario("resume-password-"+players+"-"+correct,CoopConnectionRole.HOST,players,r->{
                r.beginRequest();OwnedState.set(r.pump,"lobbyPassword","secret");
                if(players==2)OwnedState.set(r.pump,"pendingLobbyNonce","fixed-proof-nonce");else ((Map<Long,String>)OwnedState.get(r.pump,"peerLobbyNonces")).put(1L,"fixed-proof-nonce");
                String proof=CoopMessages.passwordProof(correct?"secret":"wrong","fixed-proof-nonce");
                var request=CoopMessages.withResumePeerLease(CoopMessages.sessionResumeRequest(SID,90,1200,PRIMARY,proof).withSenderId(PRIMARY),r.lease(PRIMARY));
                invoke(r.pump,"handleSessionResumeRequest",request);
                if(correct)r.apply(PRIMARY);
                assertEquals(correct?CoopMessages.Type.SESSION_RESUME_ACCEPT:CoopMessages.Type.SESSION_RESUME_REJECT,r.net.sent.get(0).type());
                assertEquals(!correct,r.waitingForRequest());
            }));
        }
        for(int players:List.of(3,4))for(int seat=2;seat<players;seat++)for(String mode:List.of("success","stale","expired","wrong-session","proof-failed")){
            int targetSeat=seat;
            cases.add(new Scenario("secondary-"+players+"-"+seat+"-"+mode,CoopConnectionRole.HOST,players,r->{
                String target="guest-"+targetSeat,old=r.lease(target);r.net.remoteSenderId=target;
                var recovery=(CoopPeerRecoveryRuntime)OwnedState.get(r.pump,"peerRecovery");
                recovery.registry().begin(target,SID,old,r.now.get(),0L).orElseThrow();r.session.peerRegistry().markReconnecting(target);
                if(mode.equals("expired"))r.now.addAndGet(recovery.registry().graceMillis()+1);
                r.net.proofAllowed=!mode.equals("proof-failed");
                var request=CoopMessages.withResumePeerLease(CoopMessages.sessionResumeRequest(mode.equals("wrong-session")?"foreign":SID,90,1200,target).withSenderId(target),mode.equals("stale")?"stale":old);
                invoke(r.pump,"handleSessionResumeRequest",request);
                assertFalse(r.reconnect().active(),"a secondary peer never starts or ends the primary window");
                if(r.net.sent.stream().anyMatch(ResumeExchange::proposal)) r.apply(target);
                long accepts=r.net.sent.stream().filter(m->m.type()==CoopMessages.Type.SESSION_RESUME_ACCEPT && !ResumeExchange.proposal(m)).count();
                assertEquals(mode.equals("success")?1:0,accepts);
                if(mode.equals("success")){
                    String next=r.lease(target);assertNotEquals(old,next);assertFalse(next.isBlank());
                    assertFalse(recovery.registry().active(target,r.now.get()));
                    assertEquals(CoopPeerSessionRegistry.Status.CONNECTED,r.session.peerRegistry().find(target).orElseThrow().status());
                    assertTrue(r.session.peerRegistry().find(target).orElseThrow().seedLocked());
                    assertEquals(next,CoopMessages.payload(r.net.sent.get(0)).optionalString("peerSessionId",""));
                    invoke(r.pump,"handleSessionResumeRequest",ResumeExchange.applied(r.net.sent.get(0),target,old));
                    var reply=r.net.sent.get(r.net.sent.size()-1);
                    assertEquals(CoopMessages.Type.SESSION_RESUME_ACCEPT,reply.type());
                    assertEquals(next,CoopMessages.payload(reply).optionalString("peerSessionId",""));
                    assertEquals(next,r.lease(target));
                    // A lost reply on the proved socket is idempotent. A different socket must re-prove.
                    OwnedState.set(r.pump,"dispatchingConnectionGeneration",2L);
                    r.net.connectionGeneration=2;
                    invoke(r.pump,"handleSessionResumeRequest",request);
                    assertEquals(CoopMessages.Type.SESSION_RESUME_REJECT,r.net.sent.get(r.net.sent.size()-1).type());
                    assertEquals(next,r.lease(target));
                }else assertEquals(old,r.lease(target));
                for(String id:r.guests)if(!id.equals(target))assertEquals("lease-"+id,r.lease(id));
            }));
        }
        cases.add(new Scenario("host-relaunched-peer-clears-held-session",CoopConnectionRole.HOST,2,r->{
            r.begin();invoke(r.pump,"endHostWaitForReturningPartner");assertFalse(r.reconnect().active());assertNull(r.session.sessionId());assertFalse(r.pump.desyncDialogRequestedForTest());
        }));
        for(var role:List.of(CoopConnectionRole.HOST,CoopConnectionRole.GUEST))for(String reason:List.of("host refused","")){
            cases.add(new Scenario("reject-"+role+"-"+reason.replace(' ','_'),role,2,r->{r.begin();invoke(r.pump,"handleSessionResumeReject",CoopMessages.sessionResumeReject(SID,77,1200,reason).withSenderId(HOST));assertEquals(role==CoopConnectionRole.HOST,r.reconnect().active());}));
        }
        for(String mode:List.of("accept","disconnected","wrong-session","with-lease","no-window","host-role")){
            var role=mode.equals("host-role")?CoopConnectionRole.HOST:CoopConnectionRole.GUEST;
            cases.add(new Scenario("guest-accept-"+mode,role,2,r->{
                if(!mode.equals("no-window"))r.begin();
                if(mode.equals("disconnected"))r.net.connected=false;
                invoke(r.pump,"bufferDuringGrace",delta(40),1L);
                var accept=CoopMessages.sessionResumeAccept(mode.equals("wrong-session")?"foreign":SID,80,1200).withSenderId(HOST);
                if(mode.equals("with-lease"))accept=CoopMessages.withResumePeerLease(accept,"rotated-explicit-lease");
                invoke(r.pump,"handleSessionResumeAccept",ResumeExchange.phase(accept,"PROPOSE"));
                if(Set.of("accept","with-lease").contains(mode)){
                    assertTrue(r.reconnect().active());
                    invoke(r.pump,"handleSessionResumeAccept",ResumeExchange.phase(accept,"COMPLETE"));
                }
                boolean resumed=Set.of("accept","with-lease").contains(mode);
                assertEquals(resumed?1:0,r.pump.graceBufferedReleasedForTest());
                if(resumed)assertFalse(r.reconnect().active());
                if(mode.equals("disconnected"))assertTrue(r.reconnect().active());
                if(mode.equals("wrong-session")){assertFalse(r.reconnect().active());assertNull(r.session.sessionId());}
                if(mode.equals("with-lease"))assertEquals("rotated-explicit-lease",r.session.peerSessionId());
            }));
        }
        for(String mode:List.of("once-per-socket","disconnected","missing-session","missing-player","password","empty-password")){
            cases.add(new Scenario("guest-request-"+mode,CoopConnectionRole.GUEST,2,r->{
                r.begin();
                if(mode.equals("disconnected"))r.net.connected=false;
                if(mode.equals("missing-session"))OwnedState.set(r.session,"sessionId",null);
                if(mode.equals("missing-player"))OwnedState.set(r.session,"localPlayerId",null);
                if(mode.equals("password")||mode.equals("empty-password")){
                    OwnedState.set(r.pump,"lobbyPassword",mode.equals("password")?" secret ":"");invoke(r.pump,"answerResumeChallenge","fixed-challenge");
                    assertEquals(1,r.net.sent.size());
                }else{
                    invoke(r.pump,"maybeSendSessionResumeRequest");invoke(r.pump,"maybeSendSessionResumeRequest");
                    assertEquals(mode.equals("once-per-socket")?1:0,r.net.sent.size());
                    if(mode.equals("once-per-socket")){r.reconnect().noteChannelDown();invoke(r.pump,"maybeSendSessionResumeRequest");assertEquals(2,r.net.sent.size());}
                }
            }));
        }
        for(int count:List.of(0,1,255,256,257))for(String mode:List.of("release","foreign","discard")){
            cases.add(new Scenario("buffer-"+count+"-"+mode,CoopConnectionRole.HOST,2,r->{
                r.begin();for(int i=0;i<count;i++)invoke(r.pump,"bufferDuringGrace",delta(100+i),1L);
                assertEquals(Math.min(count,256),r.pump.graceBufferedPendingForTest());assertEquals(Math.max(0,count-256),r.pump.graceBufferedDiscardedForTest());
                if(mode.equals("discard"))invoke(r.pump,"discardGraceBufferedInbound","fixture terminal boundary");
                else invoke(r.pump,"releaseGraceBufferedInbound",mode.equals("release")?1L:9L);
                assertEquals(0,r.pump.graceBufferedPendingForTest());
                if(mode.equals("release")){
                    assertEquals(Math.min(count,256),r.pump.graceBufferedReleasedForTest());
                    for(int i=0;i<Math.min(count,256);i++){var next=r.pollDeferred();var m=(CoopMessages.Message)member(next,"message");assertEquals(100+i,m.seq());r.trace.add("drain:"+wire(m)+":"+member(next,"connectionGeneration"));}
                }else assertEquals(count,r.pump.graceBufferedDiscardedForTest());
            }));
        }
        for(var type:List.of(CoopMessages.Type.WORLD_DELTA,CoopMessages.Type.MARKET_TXN,CoopMessages.Type.CREDITS_GRANT,CoopMessages.Type.TIME_SNAPSHOT,CoopMessages.Type.INTERACTION_CLAIM)){
            cases.add(new Scenario("admission-"+type,CoopConnectionRole.HOST,2,r->{
                r.begin();var m=new CoopMessages.Message(type,SID,88,1000,"{}",PRIMARY);
                OwnedState.invoke(r.pump,"dispatchInbound",new Class<?>[]{CoopMessages.Message.class,boolean.class,long.class,Boolean.class},m,false,1L,null);
                assertEquals(CoopMessages.isReliableOneShot(type)?1:0,r.pump.graceBufferedPendingForTest());
            }));
        }
        var tests=new ArrayList<DynamicTest>();for(var c:cases)if(c.players<=max)tests.add(DynamicTest.dynamicTest(c.id,()->{
            try(var r=new Rig(c.role,c.players)){r.trace.clear();c.run.apply(r);emit(c.id,r.output());}
            catch(Throwable e){if(e instanceof Exception x)throw x;if(e instanceof Error x)throw x;throw new AssertionError(e);}
        }));
        for(String reason:Arrays.asList(null,""," ",CoopReconnectCoordinator.REASON_GRACE_EXPIRED,CoopReconnectCoordinator.REASON_ENDED_BY_PLAYER,
                CoopReconnectCoordinator.REASON_HOST_REJECTED,CoopReconnectCoordinator.REASON_PARTNER_RELAUNCHED,CoopReconnectCoordinator.REASON_PARTNER_LEFT,
                CoopReconnectCoordinator.LOBBY_REJECT_IN_GRACE,"The Grace Ran Out","the grace ran out.","GRACE EXPIRED","CONNECTION LOST","SESSION ENDED",
                " ended by player ","ENDED BY PLAYER","custom 原因")){
            String id="reason-"+tests.size();tests.add(DynamicTest.dynamicTest(id,()->emit(id,new JSONArray().put(nullable(reason)).put(CoopNetPump.displayReconnectReason(reason)))));
        }
        return tests.stream();
    }
    static final class Rig implements AutoCloseable {
        final AtomicLong now=new AtomicLong(1000);final List<String> trace=new ArrayList<>();
        final Net net;final CoopSessionState session;final CoopNetPump pump;final List<String> guests=new ArrayList<>();
        Rig(CoopConnectionRole role,int players)throws Throwable{
            net=new Net(role,role==CoopConnectionRole.HOST?players-1:1,trace);
            if(role==CoopConnectionRole.HOST){
                session=new CoopSessionState(TestSessions.sequencedIds("lobby-a",HOST,SID));session.startHost("Host");
                for(int i=1;i<players;i++){String id=i==1?PRIMARY:"guest-"+i;guests.add(id);session.hostAcceptGuest(new CoopPlayerInfo(id,"Guest "+i),players-1);session.hostAcceptHandshakeForPeer(id);session.peerRegistry().recordSeedLock(id,123L,"seed-a","fp-a");net.connectedPeerIds.add(id);}
                session.recordSeedLock(123L,"seed-a","fp-a");
            }else{
                session=new CoopSessionState(()->PRIMARY);session.startGuest("Guest");session.guestAcceptLobby("lobby-a",new CoopPlayerInfo(HOST,"Host"));session.guestAcceptHandshake(SID,"lease-primary");session.recordSeedLock(123L,"seed-a","fp-a");
            }
            session.releaseLobby();
            Map<?,?> peers=(Map<?,?>)OwnedState.get(session.peerRegistry(),"peers");for(var e:peers.entrySet())OwnedState.set(e.getValue(),"peerSessionId","lease-"+e.getKey());
            pump=new CoopNetPump(net,session,()->{trace.add("clock:"+now.get());return now.get();},
                    ()->new CoopHandshakeManifest("0.98a-RC8","test","commit-a",List.of()),()->false,
                    ()->new CoopSeedSync.SeedData(123L,"seed-a","fp-a"),()->"fp-a",()->"seed-a");
            OwnedState.set(pump,"dispatchingConnectionGeneration",1L);
        }
        Object peer(String id){return ((Map<?,?>)OwnedState.get(session.peerRegistry(),"peers")).get(id);}
        CoopMessages.Message apply(String id) throws Throwable {
            var proposal=net.lastOfType(CoopMessages.Type.SESSION_RESUME_ACCEPT);
            var ack=ResumeExchange.applied(proposal,id,lease(id));
            invoke(pump,"handleSessionResumeRequest",ack);
            return ack;
        }
        String lease(String id){return session.peerRegistry().peerSessionId(id);}
        CoopReconnectCoordinator reconnect(){return pump.reconnectCoordinatorForTest();}
        Object pollDeferred()throws Throwable{
            return ((CoopReconnectInbox<?>)OwnedState.get(pump,"deferredInbound")).poll();
        }
        void beginRequest()throws Throwable{
            if(guests.size()==1){begin();return;}
            assertTrue(session.independentGuestRecovery());
            var recovery=(CoopPeerRecoveryRuntime)OwnedState.get(pump,"peerRecovery");
            recovery.registry().begin(PRIMARY,SID,lease(PRIMARY),now.get(),0L).orElseThrow();
            assertTrue(session.peerRegistry().markReconnecting(PRIMARY));
            trace.clear();net.sent.clear();net.expectedTokens.clear();net.provenPeers.clear();
        }
        boolean waitingForRequest()throws Throwable{
            if(guests.size()==1)return reconnect().active();
            return ((CoopPeerRecoveryRuntime)OwnedState.get(pump,"peerRecovery")).registry().active(PRIMARY,now.get());
        }
        void begin()throws Throwable{OwnedState.set(pump,"peerDroppedAfterLiveSession",true);assertEquals(true,invoke(pump,"beginReconnectGrace"));trace.clear();net.sent.clear();net.expectedTokens.clear();net.provenPeers.clear();}
        Object output()throws Throwable{
            var state=new JSONArray(Arrays.asList(nullable(session.sessionId()),nullable(session.peerSessionId()),nullable(session.localPlayerId()),nullable(session.remotePlayerId()),session.role().name(),session.connectionState().name(),session.handshakeValidated(),nullable(session.seedLong()),nullable(session.seedString()),session.lobbyReleased()));
            var peers=new JSONArray();for(var p:session.peerRegistry().snapshot())peers.put(new JSONArray(Arrays.asList(p.playerId(),p.name(),p.status().name(),p.handshakeValidated(),nullable(p.sessionId()),nullable(p.peerSessionId()),nullable(p.seedLong()),nullable(p.seedString()),nullable(p.sectorFingerprint()),p.seedLockConfirmed())));
            var held=new JSONArray();for(Object e:(Collection<?>)OwnedState.get(pump,"graceBufferedInbound"))held.put(new JSONArray().put(wire((CoopMessages.Message)member(e,"message"))).put(member(e,"connectionGeneration")));
            var out=new JSONArray().put(new JSONArray(trace)).put(messages(net.sent)).put(new JSONArray(net.expectedTokens)).put(new JSONArray(net.provenPeers)).put(state).put(peers);
            var c=reconnect();out.put(new JSONArray(Arrays.asList(c.state().name(),nullable(c.sessionId()),c.remainingMillis(now.get()),c.resumeRequestDue(),c.expiredWindowMillis(),pump.pauseCoordinatorForBridge().reconnectHold(),pump.coopDialogsForBridge().get(0).isRequested(),pump.desyncDialogRequestedForTest())));
            out.put(new JSONArray(Arrays.asList(pump.graceBufferedReleasedForTest(),pump.graceBufferedDiscardedForTest(),pump.graceBufferedPendingForTest(),pump.preDropMessagesAppliedForTest(),pump.preDropMessagesDiscardedForTest(),OwnedState.get(pump,"peerDroppedAfterLiveSession"),OwnedState.get(pump,"partnerLeftDeliberately"),OwnedState.get(pump,"preDropConnectionGeneration")))).put(held);
            var windows=new JSONArray();
            var recovery=(CoopPeerRecoveryRuntime)OwnedState.get(pump,"peerRecovery");
            for(var w:recovery.registry().snapshot().values())windows.put(new JSONArray(Arrays.asList(w.playerId(),w.sessionId(),w.peerSessionId(),w.openedAtMillis(),w.expiresAtMillis(),w.attachGeneration())));
            var nonces=new JSONArray();for(var e:((Map<?,?>)OwnedState.get(pump,"peerLobbyNonces")).entrySet())nonces.put(new JSONArray(Arrays.asList(e.getKey(),e.getValue())));
            return out.put(windows).put(nullable(OwnedState.get(pump,"pendingLobbyNonce"))).put(nonces);
        }
        public void close(){pump.close();Global.setSector(null);coop.ui.CoopSessionIntelFeed.uninstall();coop.fleet.CoopGuestMirrorHandle.clear();}
    }
    static final class Net extends RecordingNetService {
        final List<String> trace;CoopConnectionRole currentRole;boolean proofAllowed=true,other,promote=true,failAcceptSend,failReplay;
        CoopMessages.Message replayMessage;Runnable replayHook;
        Net(CoopConnectionRole role,int capacity,List<String> trace){super(role,capacity);this.currentRole=role;this.trace=trace;connectionGeneration=1;}
        @Override public CoopConnectionRole role(){trace.add("net.role:"+currentRole);return currentRole;}
        @Override public boolean isConnected(){trace.add("net.connected:"+connected);return connected;}
        @Override public boolean isPeerConnected(String id){trace.add("net.peerConnected:"+id);return super.isPeerConnected(id);}
        @Override public long connectionGeneration(){trace.add("net.generation:"+connectionGeneration);return connectionGeneration;}
        @Override public long peerConnectionGeneration(String id){trace.add("net.peerGeneration:"+id);return connectionGeneration;}
        @Override public long nextSeq(){long n=super.nextSeq();trace.add("net.seq:"+n);return n;}
        @Override public void send(CoopMessages.Message message){trace.add("net.send:"+wire(message));super.send(message);}
        @Override public void sendTo(String recipient,CoopMessages.Message message){trace.add("net.sendTo:"+recipient+":"+wire(message));if(failAcceptSend&&message.type()==CoopMessages.Type.SESSION_RESUME_ACCEPT)throw new IllegalStateException("fixture accept write failed");super.sendTo(recipient,message);}
        @Override public boolean markPeerProven(long generation,String player){trace.add("net.prove:"+generation+":"+player+":"+proofAllowed);return proofAllowed&&super.markPeerProven(generation,player);}
        @Override public boolean hasOtherPeerConnection(long generation,String player){trace.add("net.other:"+generation+":"+player+":"+other);return other;}
        @Override public boolean promoteResumeConnection(long generation,String player,String sid){trace.add("net.promote:"+generation+":"+player+":"+sid+":"+promote);return promote;}
        @Override public void setExpectedSessionToken(String token){trace.add("net.token:"+token);super.setExpectedSessionToken(token);}
        @Override public Map<CoopMessages.Type,Integer> requeueUnackedReliable(String sender){trace.add("net.replay:"+sender);if(failReplay)throw new NoSuchMethodError("fixture replay unavailable");if(replayHook!=null)replayHook.run();if(replayMessage!=null){sendTo(sender,replayMessage);return Map.of(replayMessage.type(),1);}return Map.of();}
        @Override public Map<CoopMessages.Type,Integer> drainUnackedReliable(String why){trace.add("net.writeoff:"+why);return Map.of();}
        @Override public int discardOutboundCreditsGrants(){trace.add("net.refund");return 0;}
        @Override public void diagnosticReconnect(String sender,coop.util.CoopNetworkDiagnostics.Event event){trace.add("net.diagnostic:"+sender+":"+event);}
    }
    static CoopMessages.Message delta(long seq){return CoopMessages.worldDelta(SID,seq,1100,"entity-"+seq,"CONSUME",true,"",PRIMARY);}
    static Object invoke(Object target,String name,Object...args)throws Throwable{
        var types=Arrays.stream(args).map(v->v instanceof Boolean?boolean.class:v instanceof Long?long.class:v.getClass()).toArray(Class<?>[]::new);
        return OwnedState.invoke(target,name,types,args);
    }
    static Object member(Object value,String name)throws Throwable{var m=value.getClass().getDeclaredMethod(name);m.setAccessible(true);return m.invoke(value);}
    static Object nullable(Object value){return value==null?JSONObject.NULL:value;}
    static JSONArray wire(CoopMessages.Message m){return new JSONArray(Arrays.asList(m.type().name(),nullable(m.sessionId()),m.seq(),m.sentAtMillis(),nullable(m.senderId()),m.payloadJson()));}
    static JSONArray messages(List<CoopMessages.Message> values){var out=new JSONArray();for(var m:values)out.put(wire(m));return out;}
    static void emit(String id,Object value){System.out.println("COOP_EQUIVALENCE recovery311/"+id+" "+Base64.getEncoder().encodeToString(value.toString().getBytes(StandardCharsets.UTF_8)));}
}
