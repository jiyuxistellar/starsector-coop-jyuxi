package coop.net;

import com.fs.starfarer.api.Global;
import coop.testing.*;
import org.junit.jupiter.api.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

/** Real local TCP and the production combat drain; no gameplay/FPS acceptance is implied. */
class CoopCombatReconnectPriorityTest {
    static Object field(Object o,String name)throws Exception{
        // Receipt order still belongs to the same runtime, now owned by its composed ledger.
        if(o instanceof CoopNetPump&&name.equals("appliedReliableSeqs"))return field(OwnedState.get(o,"reliableInbound"),"applied");
        if(o instanceof CoopNetPump&&name.equals("deferredInbound"))return OwnedState.get(o,name);
        return coop.testing.CoopBattleStreamTestFields.get(o,name);
    }
    static void set(Object o,String name,Object value)throws Exception{coop.testing.CoopBattleStreamTestFields.set(o,name,value);}
    static void drain(CoopNetPump p)throws Exception{var m=CoopNetPump.class.getDeclaredMethod("drainCombatInbound");m.setAccessible(true);m.invoke(p);}
    static void campaignDrain(CoopNetPump p)throws Exception{var m=CoopNetPump.class.getDeclaredMethod("drainInbound");m.setAccessible(true);m.invoke(p);}
    static void dispatch(CoopNetPump p,CoopMessages.Message m,long generation)throws Exception{var method=CoopNetPump.class.getDeclaredMethod("dispatchOneInbound",CoopMessages.Message.class,long.class);method.setAccessible(true);method.invoke(p,m,generation);}
    @BeforeEach void settings(){Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void cleanup(){Global.setSector(null);coop.ui.CoopSessionIntelFeed.uninstall();coop.presence.CoopPresenceRegistry.clear();}

    static final class Rig implements AutoCloseable {
        final boolean host;final AtomicLong now=new AtomicLong(System.currentTimeMillis());
        final CoopNetService service;
        final coop.session.CoopSessionState session;final CoopNetPump pump;
        final ServerSocket server;final int port;Socket remote;
        final String sender;
        Rig(boolean host)throws Exception{this(host,1);}
        Rig(boolean host,int capacity)throws Exception{
            service=new CoopNetService(now::get,capacity);
            this.host=host;sender=host?"guest-player":"host-player";
            session=host?TestSessions.activeHostSession():TestSessions.activeGuestSession();
            if(host){server=null;try(var reserve=new ServerSocket(0)){port=reserve.getLocalPort();}service.startHost(port);remote=new Socket("127.0.0.1",port);}
            else{server=new ServerSocket(0);server.setSoTimeout(3000);port=server.getLocalPort();service.connect("127.0.0.1",port);remote=server.accept();}
            remote.setTcpNoDelay(true);service.flushOutbound();
            pump=new CoopNetPump(service,session,now::get);if(host)set(pump,"guestSeedLockAcked",true);
            send(CoopMessages.ping("session-a",90000,now.get()).withSenderId(sender));service.flushOutbound();drain(pump);
            if(host)assertTrue(service.markPeerProven(sender));
        }
        void send(CoopMessages.Message... messages)throws Exception{
            StringBuilder wire=new StringBuilder();for(var m:messages)wire.append(CoopMessages.encode(m)).append('\n');
            remote.getOutputStream().write(wire.toString().getBytes(StandardCharsets.UTF_8));remote.getOutputStream().flush();
        }
        void step()throws Exception{service.beginFrame();service.flushOutbound();drain(pump);}
        void dropAndReplace()throws Exception{
            remote.close();service.beginFrame();service.flushOutbound();drain(pump);assertTrue(pump.reconnectCoordinatorForTest().active());
            now.addAndGet(1000);
            if(host)remote=new Socket("127.0.0.1",port);
            else{
                long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
                while(!service.isConnected()&&System.nanoTime()<deadline){service.flushOutbound();Thread.sleep(5);}
                assertTrue(service.isConnected(),"unchanged guest retry reaches new TCP socket");remote=server.accept();
            }
            remote.setTcpNoDelay(true);service.flushOutbound();drain(pump);
        }
        void saturate()throws Exception{
            for(int b=0;b<128;b++){
                var batch=new CoopMessages.Message[64];
                for(int i=0;i<64;i++){long seq=b*64L+i+1;batch[i]=CoopMessages.marketTxn("session-a",seq,now.get(),"market","open_market","commodity","supplies",1,1,sender).withSenderId(sender);}
                send(batch);step();
            }
            for(int i=0;i<8&&deferredSize()!=8192;i++)step();
            assertEquals(8192,deferredSize());
        }
        int deferredSize()throws Exception{return ((CoopReconnectInbox<?>)field(pump,"deferredInbound")).size();}
        void apply(Socket socket,String id)throws Exception{
            socket.setSoTimeout(3000);
            service.flushOutbound();
            var reader=new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream(),StandardCharsets.UTF_8));
            CoopMessages.Message offer;
            do{offer=CoopMessages.decode(reader.readLine());}while(!ResumeExchange.proposal(offer));
            var ack=ResumeExchange.applied(offer,id,session.peerRegistry().peerSessionId(id));
            socket.getOutputStream().write((CoopMessages.encode(ack)+"\n").getBytes(StandardCharsets.UTF_8));
            for(int i=0;i<40&&!service.isPeerConnectionProven(service.peerConnectionGeneration(id),id);i++){step();Thread.sleep(1);}
        }
        void resume()throws Exception{
            if(host){
                send(TestSessions.sessionResumeRequest(session,"session-a",99000,now.get(),sender).withSenderId(sender));
                step();apply(remote,sender);
            }else{
                var frame=CoopMessages.sessionResumeAccept("session-a",99000,now.get()).withSenderId(sender);
                send(ResumeExchange.phase(frame,"PROPOSE"));step();assertTrue(pump.reconnectCoordinatorForTest().active());
                send(ResumeExchange.phase(frame,"COMPLETE"));step();
            }
            assertFalse(pump.reconnectCoordinatorForTest().active(),"control must bypass full campaign deferral");
        }
        @Override public void close()throws Exception{service.shutdown();if(remote!=null)remote.close();if(server!=null)server.close();}
    }
    @Test void saturatedHostResumesThenAppliesEveryOldReliableInOriginalOrderExactlyOnce()throws Exception{
        try(var r=new Rig(true)){
            r.saturate();for(int i=0;i<25;i++)r.step();long old=r.service.connectionGeneration();
            r.dropAndReplace();r.resume();assertEquals(8192,r.deferredSize());
            assertEquals(0,r.pump.appliedReliableSeqCount(r.sender));
            campaignDrain(r.pump);
            @SuppressWarnings("unchecked") var applied=(Map<String,LinkedHashSet<Long>>)field(r.pump,"appliedReliableSeqs");
            assertEquals(java.util.stream.LongStream.rangeClosed(6145,8192).boxed().toList(),new ArrayList<>(applied.get(r.sender)));
            assertEquals(0,r.deferredSize());
            long dup=r.pump.reliableDuplicatesDropped();
            dispatch(r.pump,CoopMessages.marketTxn("session-a",8192,r.now.get(),"market","open_market","commodity","supplies",1,1,r.sender).withSenderId(r.sender),old);
            assertEquals(dup+1,r.pump.reliableDuplicatesDropped());
        }
    }
    @Test void saturatedGuestResumesWithoutAnyCampaignFrame()throws Exception{
        try(var r=new Rig(false)){r.saturate();r.dropAndReplace();r.resume();assertEquals("session-a",r.session.sessionId());assertEquals(8192,r.deferredSize());}
    }
    @Test void staleGenerationAcceptAndRejectCannotResumeOrEndReplacement()throws Exception{
        try(var r=new Rig(false)){
            long old=r.service.connectionGeneration();r.dropAndReplace();
            dispatch(r.pump,CoopMessages.sessionResumeAccept("session-a",11,r.now.get()).withSenderId(r.sender),old);
            dispatch(r.pump,CoopMessages.sessionResumeReject("session-a",12,r.now.get(),"old reject").withSenderId(r.sender),old);
            assertTrue(r.pump.reconnectCoordinatorForTest().guestReconnecting());r.resume();
        }
    }
    @Test void senderMismatchCannotConsumePrimaryPasswordNonceOrResume()throws Exception{
        try(var r=new Rig(true)){
            r.dropAndReplace();set(r.pump,"pendingLobbyNonce","keep-this-nonce");
            r.send(TestSessions.sessionResumeRequest(r.session,"session-a",55,r.now.get(),"guest-player").withSenderId("other-player"));r.step();
            assertTrue(r.pump.reconnectCoordinatorForTest().hostWaiting());assertEquals("keep-this-nonce",field(r.pump,"pendingLobbyNonce"));
        }
    }
    @Test void samePollReplacementEstablishesGraceBeforeItsResumeIsEvaluated()throws Exception{
        try(var r=new Rig(true)){
            r.now.addAndGet(CoopNetService.HALF_OPEN_REPLACE_MILLIS+1);
            Socket old=r.remote;r.remote=new Socket("127.0.0.1",r.port);r.remote.setTcpNoDelay(true);
            r.send(TestSessions.sessionResumeRequest(r.session,"session-a",56,r.now.get(),r.sender).withSenderId(r.sender));
            // Deliberately no pre-flush: regular FIFO's dry poll discovers replacement within the drain.
            drain(r.pump);old.close();r.apply(r.remote,r.sender);
            assertFalse(r.pump.reconnectCoordinatorForTest().active());assertEquals("session-a",r.session.sessionId());
            assertTrue(r.service.peerForTest(0).proven());
        }
    }
    @Test void samePollSecondaryReplacementEstablishesOnlyItsOwnGraceAndRotatesOnlyItsLease()throws Exception{
        try(var r=new Rig(true,2);var secondary=new Socket("127.0.0.1",r.port)){
            secondary.setTcpNoDelay(true);r.service.flushOutbound();
            secondary.getOutputStream().write((CoopMessages.encode(CoopMessages.ping("session-a",91,r.now.get()).withSenderId("guest-two"))+"\n").getBytes(StandardCharsets.UTF_8));
            r.step();assertTrue(r.service.markPeerProven("guest-two"));
            r.session.hostAcceptGuest(new coop.session.CoopPlayerInfo("guest-two","Two"),2);
            r.session.hostAcceptHandshakeForPeer("guest-two");r.session.peerRegistry().recordSeedLock("guest-two",123,"seed-a","fingerprint-a");
            String primaryLease=r.session.peerRegistry().peerSessionId(r.sender);
            String secondaryLease=r.session.peerRegistry().peerSessionId("guest-two");
            long primaryGeneration=r.service.peerConnectionGeneration(r.sender);
            r.now.addAndGet(CoopNetService.HALF_OPEN_REPLACE_MILLIS+1);
            r.send(CoopMessages.ping("session-a",92,r.now.get()).withSenderId(r.sender));r.step();
            try(var replacement=new Socket("127.0.0.1",r.port)){
                replacement.setTcpNoDelay(true);
                var request=CoopMessages.withResumePeerLease(TestSessions.sessionResumeRequest(r.session,"session-a",93,r.now.get(),"guest-two"),secondaryLease).withSenderId("guest-two");
                replacement.getOutputStream().write((CoopMessages.encode(request)+"\n").getBytes(StandardCharsets.UTF_8));
                // The ordinary dry poll sees only the secondary replacement, after frame-start edges.
                drain(r.pump);
                r.apply(replacement,"guest-two");assertTrue(r.service.peerForTest(1).proven());
                assertNotEquals(secondaryLease,r.session.peerRegistry().peerSessionId("guest-two"));
                assertEquals(primaryLease,r.session.peerRegistry().peerSessionId(r.sender));
                assertEquals(primaryGeneration,r.service.peerConnectionGeneration(r.sender));
                assertFalse(r.pump.reconnectCoordinatorForTest().active());
                assertFalse(r.pump.peerReconnectGraceForTest().active("guest-two",r.now.get()));
                assertEquals(coop.session.CoopPeerSessionRegistry.Status.CONNECTED,r.session.peerRegistry().find("guest-two").orElseThrow().status());
            }
        }
    }
    @Test void preDropCombatBacklogCannotStarveDeferredProofAndSharesTheExisting48DispatchSlots()throws Exception{
        var service=new RecordingNetService(CoopConnectionRole.HOST){
            // The real socket has a control index. This fixture's second frame has
            // only the application receipt left at the transport head.
            @Override public Inbound pollReconnectControlInboundEntry(){
                return inbound.peek()!=null && inbound.peek().type()==CoopMessages.Type.SESSION_RESUME_REQUEST
                        ?pollInboundEntry():null;
            }
        };service.connectionGeneration=1;
        var now=new AtomicLong(1000);var session=TestSessions.activeHostSession();var pump=new CoopNetPump(service,session,now::get);
        set(pump,"guestSeedLockAcked",true);drain(pump);service.sent.clear();
        for(int i=0;i<4096;i++){
            service.inbound.add(CoopMessages.ping("session-a",i+1,now.get()).withSenderId("guest-player"));service.inboundGenerations.add(1L);
        }
        service.inbound.add(TestSessions.sessionResumeRequest(session,"session-a",9000,now.get(),"guest-player").withSenderId("guest-player"));service.inboundGenerations.add(2L);
        service.connectionGeneration=2;now.addAndGet(250);drain(pump);
        assertTrue(pump.reconnectCoordinatorForTest().active(),"proposal alone cannot resume");
        assertEquals(1,service.sent.stream().filter(m->m.type()==CoopMessages.Type.SESSION_RESUME_ACCEPT).count());
        assertEquals(47,service.sent.stream().filter(m->m.type()==CoopMessages.Type.PONG).count(),"proof and ordinary safe work share 48 outer dispatches");
        assertEquals(4096-47,((CoopReconnectInbox<?>)field(pump,"deferredInbound")).size());
        service.inbound.add(ResumeExchange.applied(service.lastOfType(CoopMessages.Type.SESSION_RESUME_ACCEPT),
                "guest-player",session.peerRegistry().peerSessionId("guest-player")));
        drain(pump);
        assertFalse(pump.reconnectCoordinatorForTest().active());
        service.shutdown();
    }
    @Test void realTcpPreDropCombatBacklogDoesNotDelayTheReplacementProof()throws Exception{
        try(var r=new Rig(true)){
            for(int b=0;b<16;b++){
                var messages=new CoopMessages.Message[256];
                for(int i=0;i<256;i++)messages[i]=CoopMessages.ping("session-a",b*256L+i+1,r.now.get()).withSenderId(r.sender);
                r.send(messages);r.service.beginFrame();r.service.flushOutbound();
            }
            r.remote.close();r.service.beginFrame();r.service.flushOutbound();
            r.remote=new Socket("127.0.0.1",r.port);r.remote.setTcpNoDelay(true);
            r.send(TestSessions.sessionResumeRequest(r.session,"session-a",9000,r.now.get(),r.sender).withSenderId(r.sender));
            r.service.beginFrame();r.service.flushOutbound();
            drain(r.pump);
            r.apply(r.remote,r.sender);assertFalse(r.pump.reconnectCoordinatorForTest().active());assertTrue(r.service.peerForTest(0).proven());
            assertTrue(r.deferredSize()>3900,"ordinary safe battle backlog remains for subsequent bounded frames");
        }
    }
    @Test void leaveBeforeResumeRemainsTerminalAndNeverGetsPriorityPermission()throws Exception{
        try(var r=new Rig(true)){
            r.send(CoopMessages.sessionLeave("session-a",70,r.now.get(),CoopMessages.LEAVE_REASON_MENU).withSenderId(r.sender),
                    TestSessions.sessionResumeRequest(r.session,"session-a",71,r.now.get(),r.sender).withSenderId(r.sender));
            r.service.beginFrame();r.service.flushOutbound();assertNull(r.service.pollReconnectControlInboundEntry());
            drain(r.pump);assertFalse(r.pump.reconnectCoordinatorForTest().active());assertNull(r.session.sessionId());
        }
    }
    static void parkCombatBacklogAndLeave(Rig r,String sid,int batches)throws Exception{
        for(int b=0;b<batches;b++){
            var messages=new CoopMessages.Message[256];
            for(int i=0;i<256;i++)messages[i]=CoopMessages.ping("session-a",b*256L+i+1,r.now.get()).withSenderId(r.sender);
            r.send(messages);r.service.beginFrame();r.service.flushOutbound();
        }
        r.send(CoopMessages.sessionLeave(sid,8000,r.now.get(),CoopMessages.LEAVE_REASON_MENU).withSenderId(r.sender));
        r.service.beginFrame();r.service.flushOutbound();
    }
    static void replaceWithoutPumpAndRequestResume(Rig r)throws Exception{
        r.remote.close();r.service.beginFrame();r.service.flushOutbound();
        r.remote=new Socket("127.0.0.1",r.port);r.remote.setTcpNoDelay(true);
        r.send(TestSessions.sessionResumeRequest(r.session,"session-a",9000,r.now.get(),r.sender).withSenderId(r.sender));
        r.service.beginFrame();r.service.flushOutbound();
    }
    @Test void provenOldGenerationLeaveCannotBeOvertakenByReplacementProof()throws Exception{
        try(var r=new Rig(true)){
            parkCombatBacklogAndLeave(r,"session-a",16);replaceWithoutPumpAndRequestResume(r);drain(r.pump);
            assertFalse(r.service.peerForTest(0).proven(),"a new socket cannot revive a membership that already left");
            assertTrue(r.service.hasPendingSessionLeave(r.sender,"session-a"));assertEquals("session-a",r.session.sessionId());
            assertTrue(r.deferredSize()>3900,"earlier battle work and leave retain their FIFO positions");
            campaignDrain(r.pump);
            assertNull(r.session.sessionId());assertFalse(r.pump.reconnectCoordinatorForTest().active());
            assertFalse(r.service.hasPendingSessionLeave(r.sender,"session-a"),"consuming the original terminal releases its receipt");
        }
    }
    @Test void trustedOldLeaveStillTerminatesAfterLowFpsBacklogOutlastsReplacementHandshakeDeadline()throws Exception{
        try(var r=new Rig(true)){
            parkCombatBacklogAndLeave(r,"session-a",16);replaceWithoutPumpAndRequestResume(r);drain(r.pump);
            assertFalse(r.service.peerForTest(0).proven());assertTrue(r.service.hasPendingSessionLeave(r.sender,"session-a"));
            for(int frame=0;frame<100;frame++){r.now.addAndGet(250);r.step();}
            assertFalse(r.service.isConnected(),"unchanged 15s handshake deadline closes the unproven replacement");
            assertEquals(0,r.deferredSize());assertNull(r.session.sessionId(),"the proven old leave retains terminal authority across that second drop");
            assertFalse(r.pump.reconnectCoordinatorForTest().active());assertFalse(r.service.hasPendingSessionLeave(r.sender,"session-a"));
        }
    }
    @Test void unprovenImpersonatorsLeaveCannotBlockOrLaterTearDownTheRealResume()throws Exception{
        try(var r=new Rig(true)){
            r.dropAndReplace();assertFalse(r.service.peerForTest(0).proven());
            r.send(CoopMessages.sessionLeave("session-a",8000,r.now.get(),CoopMessages.LEAVE_REASON_MENU).withSenderId(r.sender));
            r.service.beginFrame();r.service.flushOutbound();assertFalse(r.service.hasPendingSessionLeave(r.sender,"session-a"));
            replaceWithoutPumpAndRequestResume(r);drain(r.pump);r.apply(r.remote,r.sender);campaignDrain(r.pump);
            assertTrue(r.service.peerForTest(0).proven());assertEquals("session-a",r.session.sessionId());
            assertFalse(r.pump.reconnectCoordinatorForTest().active());
        }
    }
    @Test void anotherSessionsOldLeaveDoesNotInvalidateTheHeldSessionResume()throws Exception{
        try(var r=new Rig(true)){
            parkCombatBacklogAndLeave(r,"other-session",1);replaceWithoutPumpAndRequestResume(r);drain(r.pump);r.apply(r.remote,r.sender);campaignDrain(r.pump);
            assertTrue(r.service.peerForTest(0).proven());assertEquals("session-a",r.session.sessionId());
            assertFalse(r.service.hasPendingSessionLeave(r.sender,"other-session"));
        }
    }
    @Test void primaryPendingLeaveDoesNotBlockAnotherMembersIndependentResume()throws Exception{
        try(var r=new Rig(true,2);var secondary=new Socket("127.0.0.1",r.port)){
            secondary.setTcpNoDelay(true);r.service.flushOutbound();
            secondary.getOutputStream().write((CoopMessages.encode(CoopMessages.ping("session-a",91,r.now.get()).withSenderId("guest-two"))+"\n").getBytes(StandardCharsets.UTF_8));
            r.step();assertTrue(r.service.markPeerProven("guest-two"));
            r.session.hostAcceptGuest(new coop.session.CoopPlayerInfo("guest-two","Two"),2);r.session.hostAcceptHandshakeForPeer("guest-two");
            r.session.peerRegistry().recordSeedLock("guest-two",123,"seed-a","fingerprint-a");
            String lease=r.session.peerRegistry().peerSessionId("guest-two");
            parkCombatBacklogAndLeave(r,"session-a",1);
            secondary.close();r.service.beginFrame();r.service.flushOutbound();
            try(var replacement=new Socket("127.0.0.1",r.port)){
                var request=CoopMessages.withResumePeerLease(TestSessions.sessionResumeRequest(r.session,"session-a",9001,r.now.get(),"guest-two"),lease).withSenderId("guest-two");
                replacement.getOutputStream().write((CoopMessages.encode(request)+"\n").getBytes(StandardCharsets.UTF_8));
                r.service.beginFrame();r.service.flushOutbound();drain(r.pump);
                r.apply(replacement,"guest-two");assertTrue(r.service.peerForTest(1).proven());assertNotEquals(lease,r.session.peerRegistry().peerSessionId("guest-two"));
                assertTrue(r.service.hasPendingSessionLeave(r.sender,"session-a"));assertFalse(r.pump.reconnectCoordinatorForTest().active());
            }
        }
    }
    @Test void oldReliableMarketShipLossAndRewardWorldEventsSurviveResumeAndReplayDedup()throws Exception{
        var service=new RecordingNetService(CoopConnectionRole.HOST);var session=TestSessions.activeHostSession();var now=new AtomicLong(1000);
        var pump=new CoopNetPump(service,session,now::get);set(pump,"guestSeedLockAcked",true);drain(pump);
        List<CoopMessages.Message> events=List.of(
                CoopMessages.marketTxn("session-a",31,1000,"market","open_market","commodity","supplies",1,1,"guest-player"),
                CoopMessages.shipLost("session-a",29,1000,"guest-player","ISS Test","Wolf","Corvus",42.5f,"battle"),
                CoopMessages.worldDelta("session-a",30,1000,"reward-entity","CONSUME",true,"","guest-player"));
        for(var m:events)service.inbound.add(m.withSenderId("guest-player"));drain(pump);
        for(int i=0;i<20;i++)drain(pump);service.connected=false;drain(pump);service.connected=true;service.connectionGeneration++;
        service.inbound.add(TestSessions.sessionResumeRequest(session,"session-a",80,1100,"guest-player").withSenderId("guest-player"));drain(pump);
        service.inbound.add(ResumeExchange.applied(service.lastOfType(CoopMessages.Type.SESSION_RESUME_ACCEPT),"guest-player",session.peerRegistry().peerSessionId("guest-player")));drain(pump);
        assertFalse(pump.reconnectCoordinatorForTest().active());campaignDrain(pump);
        @SuppressWarnings("unchecked") var applied=(Map<String,LinkedHashSet<Long>>)field(pump,"appliedReliableSeqs");
        assertEquals(List.of(31L,29L,30L),new ArrayList<>(applied.get("guest-player")));
        long duplicates=pump.reliableDuplicatesDropped();for(var m:events)service.inbound.add(m.withSenderId("guest-player"));campaignDrain(pump);
        assertEquals(duplicates+3,pump.reliableDuplicatesDropped());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"stale,PLAN","stale,REQUEST","returning,PLAN","returning,REQUEST","current,REQUEST"})
    void oldDeploymentMustReachThePumpWithoutSpendingTheRenewedSeatsBudget(String mode,String action)throws Exception{
        try(var r=new Rig(true)){
            long old=r.service.connectionGeneration();
            assertTrue(r.service.isPeerConnectionProven(old,r.sender));
            r.dropAndReplace();
            r.resume();
            long current=r.service.connectionGeneration();
            assertNotEquals(old,current);
            assertFalse(r.service.isPeerConnectionProven(old,r.sender));
            assertTrue(r.service.isPeerConnectionProven(current,r.sender));
            var f=new coop.combat.CoopDeploymentReplayFixture(r.pump,r.service,r.session,r.sender);
            if(mode.equals("returning"))f.returning();
            if(!mode.equals("current")){
                dispatch(r.pump,f.request(action,99001),mode.equals("stale")?old:current);
                assertEquals(0,f.plans());assertEquals(0,f.spawns());assertEquals(600,f.dp());
                if(mode.equals("returning"))return;
            }
            r.send(f.request("PLAN",99002),f.request("REQUEST",99003),f.request("REQUEST",99003));
            for(int i=0;i<6&&f.spawns()==0;i++)r.step();
            assertEquals(1,f.spawns());assertEquals(560,f.dp());
            dispatch(r.pump,f.request("REQUEST",99004),old);
            assertEquals(1,f.spawns());assertEquals(560,f.dp());
            System.out.println("DEPLOY cut="+mode+" action="+action+" oldProof=false freshProof=true entities=1 dp=560");
        }
    }
}
