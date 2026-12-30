package coop.net;

import com.fs.starfarer.api.Global;
import coop.session.*;
import coop.testing.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

/** Real TCP endpoints and production host dispatch; no graphical-game or FPS acceptance. */
class CoopHalfOpenResumeTest {
    static final String SID="session-a", PRIMARY="guest-player";
    static final List<String> IDS=List.of(PRIMARY,"guest-two","guest-three");
    static final coop.handshake.CoopHandshakeManifest MANIFEST=new coop.handshake.CoopHandshakeManifest(
            "0.98a-RC8","test","test","test-forks",List.of());
    @BeforeEach void settings(){Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void cleanup(){Global.setSector(null);coop.ui.CoopSessionIntelFeed.uninstall();coop.presence.CoopPresenceRegistry.clear();}

    static final class Room implements AutoCloseable {
        final AtomicLong now=new AtomicLong(System.currentTimeMillis());
        final CoopNetService host=new CoopNetService(now::get,3);
        final CoopSessionState session=TestSessions.activeHostSession();
        final CoopNetPump pump;
        final List<CoopNetService> clients=new ArrayList<>();
        final Map<String,CoopNetService> guests=new LinkedHashMap<>();
        final Map<String,CoopSessionState> guestSessions=new LinkedHashMap<>();
        final int port; long seq=100;
        Room(int count)throws Exception{
            try(var reserve=new ServerSocket(0)){port=reserve.getLocalPort();}
            host.setLocalSenderId("host-player");host.startHost(port);
            host.setExpectedSessionToken(CoopMessages.wireToken(SID));
            pump=new CoopNetPump(host,session,now::get,()->MANIFEST,()->false);
            CoopCombatReconnectPriorityTest.set(pump,"guestSeedLockAcked",true);
            for(String id:IDS.subList(0,count)){
                if(!id.equals(PRIMARY)){
                    session.hostAcceptGuest(new CoopPlayerInfo(id,id),3);session.hostAcceptHandshakeForPeer(id);
                    session.peerRegistry().recordSeedLock(id,123,"seed-a","fingerprint-a");
                }
                var gs=new CoopSessionState(TestSessions.sequencedIds(id));gs.startGuest(id);
                gs.guestAcceptLobby("lobby-a",new CoopPlayerInfo("host-player","Host"));
                gs.guestAcceptHandshake(SID,lease(id));gs.recordSeedLock(123,"seed-a","fingerprint-a");
                guestSessions.put(id,gs);
                var guest=candidate(id);guests.put(id,guest);ping(guest);
                await(()->host.peerConnectionGeneration(id)>0);assertTrue(host.markPeerProven(id));receive(guest);
            }
            step();
        }
        final Map<CoopNetService,String> returning=new HashMap<>();
        final Map<CoopNetService,List<CoopMessages.Message>> delivered=new HashMap<>();
        final Map<CoopNetService,CoopMessages.Message> installed=new HashMap<>();
        CoopNetService candidate(String id)throws Exception{
            var client=new CoopNetService(now::get,1);clients.add(client);client.setLocalSenderId(id);
            client.connect("127.0.0.1",port);
            // Connection vocabulary must be queued after this socket attaches, just as in the pump.
            for(int i=0;i<100&&!client.isConnected();i++){client.flushOutbound();Thread.sleep(2);}
            assertTrue(client.isConnected(),"bounded TCP attachment");
            client.setExpectedSessionToken(CoopMessages.wireToken(SID));returning.put(client,id);return client;
        }
        String lease(String id){return session.peerRegistry().peerSessionId(id);}
        long generation(String id){return host.peerConnectionGeneration(id);}
        void ping(CoopNetService c){c.send(CoopMessages.ping(SID,++seq,now.get()));c.beginFrame();c.flushOutbound();}
        void request(CoopNetService c,String id,String lease){
            var m=CoopMessages.sessionResumeRequest(SID,++seq,now.get(),id);
            c.send(lease.isBlank()?m:CoopMessages.withResumePeerLease(m,lease));c.beginFrame();c.flushOutbound();
        }
        void step()throws Exception{
            for(var c:clients){c.beginFrame();c.flushOutbound();}
            host.beginFrame();host.flushOutbound();CoopCombatReconnectPriorityTest.drain(pump);host.flushOutbound();
            for(var c:clients){
                c.beginFrame();c.flushOutbound();
                CoopMessages.Message m;
                while((m=c.pollInbound())!=null){
                    if(ResumeExchange.proposal(m)){
                        String id=returning.get(c);
                        var ack=ResumeExchange.applied(m,id,lease(id));
                        installed.put(c,ack);
                        c.send(ack);c.flushOutbound();
                    } else delivered.computeIfAbsent(c,k->new ArrayList<>()).add(m);
                }
            }
        }
        void await(java.util.function.BooleanSupplier done)throws Exception{
            for(int i=0;i<100;i++){step();if(done.getAsBoolean())return;Thread.sleep(2);}
            assertTrue(done.getAsBoolean(),"bounded loopback operation did not complete");
        }
        List<CoopMessages.Message> receive(CoopNetService c){
            c.beginFrame();c.flushOutbound();var out=new ArrayList<CoopMessages.Message>();CoopMessages.Message m;
            if(delivered.containsKey(c))out.addAll(delivered.remove(c));while((m=c.pollInbound())!=null)out.add(m);return out;
        }
        void remove(String id)throws Exception{host.removePeerConnection(id,"test departure");session.removePeer(id);guests.remove(id).shutdown();step();}
        @Override public void close(){host.shutdown();for(var c:clients)c.shutdown();}
    }
    static final class WirePeer implements AutoCloseable{
        final Socket socket=new Socket(); final BufferedReader reader;
        WirePeer(int port)throws Exception{
            socket.bind(new InetSocketAddress("127.0.0.2",0));socket.connect(new InetSocketAddress("127.0.0.1",port));
            socket.setTcpNoDelay(true);socket.setSoTimeout(3000);
            reader=new BufferedReader(new InputStreamReader(socket.getInputStream(),StandardCharsets.UTF_8));
        }
        void send(CoopMessages.Message m)throws Exception{bytes(CoopMessages.encode(m)+"\n");}
        void bytes(String s)throws Exception{socket.getOutputStream().write(s.getBytes(StandardCharsets.UTF_8));socket.getOutputStream().flush();}
        CoopMessages.Message read()throws Exception{return CoopMessages.decode(reader.readLine());}
        @Override public void close()throws Exception{socket.close();}
    }

    @ParameterizedTest @ValueSource(ints = {0, 1, 2})
    void oneSilentPlayerInReleasedRoomGetsPrivateGraceAndCanResume(int index) throws Exception {
        try (var room = new Room(3)) {
            String absent = IDS.get(index);
            String oldLease = room.lease(absent);
            room.session.releaseLobby();
            assertTrue(room.session.independentGuestRecovery());
            var original = room.host.provenPeerActivity().stream()
                    .filter(peer -> peer.playerId().equals(absent)).findFirst().orElseThrow();
            room.now.addAndGet(CoopLinkQuality.DEAD_TCP_SILENCE_MILLIS + 1);
            for (String id : IDS) if (!id.equals(absent)) room.ping(room.guests.get(id));
            room.await(() -> room.host.provenPeerActivity().stream()
                    .filter(peer -> !peer.playerId().equals(absent)).allMatch(peer -> peer.lastTcp() == room.now.get()));
            assertTrue(room.host.hasPeerTcpActivitySince(absent, original.lastTcp()));
            assertFalse(room.host.hasPeerTcpActivitySince(absent, room.now.get()));
            for (String id : IDS) if (!id.equals(absent))
                assertTrue(room.host.hasPeerTcpActivitySince(id, room.now.get()));
            assertFalse(room.host.hasPeerTcpActivitySince("unknown-player", 0));

            var supervision = CoopNetPump.class.getDeclaredMethod("maybeDeclareLinkDead", long.class);
            supervision.setAccessible(true);
            supervision.invoke(room.pump, room.now.get());
            room.await(() -> room.pump.peerReconnectGraceForTest().active(absent, room.now.get()));
            assertFalse(room.host.hasPeerTcpActivitySince(absent, original.lastTcp()));
            assertFalse(room.pump.reconnectCoordinatorForTest().active());
            assertTrue(room.session.lobbyReleased());
            for (String id : IDS) if (!id.equals(absent)) {
                assertTrue(room.host.isPeerConnectionProven(room.generation(id), id));
                assertFalse(room.pump.peerReconnectGraceForTest().active(id, room.now.get()));
                long marker = ++room.seq;
                room.host.sendTo(id, CoopMessages.pong(SID, marker, room.now.get(), marker));
                room.await(() -> room.receive(room.guests.get(id)).stream().anyMatch(m -> m.seq() == marker));
            }
            var replacement = room.candidate(absent);
            room.request(replacement, absent, oldLease);
            room.await(() -> !room.pump.peerReconnectGraceForTest().active(absent, room.now.get()));
            assertEquals(SID, room.session.sessionId());
            assertNotEquals(oldLease, room.lease(absent));
            assertTrue(room.host.isPeerConnectionProven(room.generation(absent), absent));
            assertFalse(room.host.dropSilentPeer(original, "old timeout after resume"));
        }
    }

    @Test void firstGuestExpiryAndCleanLeaveKeepTheRunningCampaignForOtherPlayers() throws Exception {
        for (boolean leave : List.of(false, true)) {
            try (var room = new Room(3)) {
                room.session.releaseLobby();
                var primary = room.guests.get(PRIMARY);
                if (leave) {
                    primary.send(CoopMessages.sessionLeave(SID, ++room.seq, room.now.get(), CoopMessages.LEAVE_REASON_EXIT));
                    primary.flushOutbound();
                } else {
                    primary.shutdown();
                    room.await(() -> room.pump.peerReconnectGraceForTest().active(PRIMARY, room.now.get()));
                    room.now.addAndGet(room.pump.reconnectCoordinatorForTest().graceMillis() + 1);
                }
                room.await(() -> room.session.peerRegistry().find(PRIMARY).isEmpty());
                assertTrue(room.session.lobbyReleased());
                assertEquals(SID, room.session.sessionId());
                assertTrue(IDS.subList(1, 3).contains(room.session.remotePlayerId()));
                assertFalse(room.pump.reconnectCoordinatorForTest().active());
                for (String id : IDS.subList(1, 3)) {
                    assertTrue(room.host.isPeerConnectionProven(room.generation(id), id));
                    assertEquals(room.guestSessions.get(id).peerSessionId(), room.lease(id));
                }
            }
        }
    }

    @Test void oneHostAndThreeRealGuestsRecognizeDistinctReadyPeersAndKeepUnicastPrivate()throws Exception{
        try(var r=new Room(3)){
            assertEquals(CoopConnectionRole.HOST,r.host.role());assertEquals(3,r.session.peerRegistry().size());
            var leases=new HashSet<String>();var generations=new HashSet<Long>();
            for(String id:IDS){
                assertEquals(CoopConnectionRole.GUEST,r.guests.get(id).role());assertTrue(r.host.isPeerConnected(id));
                var p=r.session.peerRegistry().find(id).orElseThrow();assertEquals(CoopPeerSessionRegistry.Status.CONNECTED,p.status());
                assertTrue(p.handshakeValidated()&&p.seedLocked());assertEquals(r.lease(id),r.guestSessions.get(id).peerSessionId());
                leases.add(r.lease(id));generations.add(r.generation(id));
                r.host.sendTo(id,CoopMessages.pong(SID,++r.seq,r.now.get(),id.hashCode()));
            }
            r.step();assertEquals(3,leases.size());assertEquals(3,generations.size());
            for(String id:IDS){var p=r.receive(r.guests.get(id)).stream().filter(m->m.type()==CoopMessages.Type.PONG).toList();
                assertEquals(1,p.size());assertEquals(id.hashCode(),CoopMessages.payload(p.get(0)).requiredLong("pingSeq"));}
        }
    }
    @ParameterizedTest @ValueSource(ints={0,1,2})
    void fullThreeGuestRoomRecoversEachHalfOpenSeatAfterExistingSilenceBound(int targetIndex)throws Exception{
        try(var r=new Room(3)){
            String target=IDS.get(targetIndex);var generations=new HashMap<String,Long>();var leases=new HashMap<String,String>();
            for(String id:IDS){generations.put(id,r.generation(id));leases.put(id,r.lease(id));}
            r.now.addAndGet(CoopNetService.HALF_OPEN_REPLACE_MILLIS+1);
            for(String id:IDS)if(!id.equals(target))r.ping(r.guests.get(id));r.step();
            var replacement=r.candidate(target);r.request(replacement,target,leases.get(target));
            r.await(()->r.generation(target)!=generations.get(target)&&r.host.peerForTest(targetIndex).proven());
            assertFalse(r.pump.reconnectCoordinatorForTest().active());assertFalse(r.pump.peerReconnectGraceForTest().active(target,r.now.get()));
            assertEquals(SID,r.session.sessionId());
            assertEquals(1,r.receive(replacement).stream().filter(m->m.type()==CoopMessages.Type.SESSION_RESUME_ACCEPT).count());
            for(String id:IDS){assertTrue(r.host.isPeerConnected(id));if(!id.equals(target)){
                assertEquals(generations.get(id).longValue(),r.generation(id));assertEquals(leases.get(id),r.lease(id));}}
            assertNotEquals(leases.get(target),r.lease(target));
            var routeMarkers=IDS.stream().map(String::hashCode).map(Integer::longValue).toList();
            for(String id:IDS)r.host.sendTo(id,CoopMessages.pong(SID,++r.seq,r.now.get(),id.hashCode()));r.step();
            for(String id:IDS){var recipient=id.equals(target)?replacement:r.guests.get(id);
                var received=new ArrayList<CoopMessages.Message>();
                r.await(()->{received.addAll(r.receive(recipient));return received.stream()
                        .anyMatch(m->m.type()==CoopMessages.Type.PONG && routeMarkers.contains(CoopMessages.payload(m).requiredLong("pingSeq")));});
                var markers=received.stream().filter(m->m.type()==CoopMessages.Type.PONG)
                        .map(m->CoopMessages.payload(m).requiredLong("pingSeq")).filter(routeMarkers::contains).toList();
                assertEquals(List.of((long)id.hashCode()),markers,"resuming one seat preserves private routes");}
        }
    }
    @Test void primaryUsesSpareSeatImmediatelyAfterFourPlayerRoomFreesOneSeat()throws Exception{
        try(var r=new Room(3)){
            long old=r.generation(PRIMARY),other=r.generation("guest-two");String otherLease=r.lease("guest-two");r.remove("guest-three");
            var replacement=r.candidate(PRIMARY);r.request(replacement,PRIMARY,r.lease(PRIMARY));
            r.await(()->r.generation(PRIMARY)!=old&&r.host.peerForTest(2).proven());
            assertFalse(r.host.peerForTest(0).occupied());assertFalse(r.pump.reconnectCoordinatorForTest().active());
            assertEquals(other,r.generation("guest-two"));assertEquals(otherLease,r.lease("guest-two"));
            assertEquals(1,r.receive(replacement).stream().filter(m->m.type()==CoopMessages.Type.SESSION_RESUME_ACCEPT).count());
            assertFalse(r.host.removePeerConnection(old,PRIMARY,"late proof failure"));assertFalse(r.host.markPeerProven(old,PRIMARY));
            assertFalse(r.host.sendToConnection(old,PRIMARY,CoopMessages.sessionResumeReject(SID,++r.seq,r.now.get(),"stale")));
            assertTrue(r.host.isPeerConnected(PRIMARY));assertTrue(r.host.peerForTest(2).proven());
        }
    }
    @ParameterizedTest @ValueSource(strings={"","wrong-lease"})
    void sameIdentityWithoutCurrentLeaseCannotKickOldProvenPeer(String lease)throws Exception{
        try(var r=new Room(2)){
            long old=r.generation(PRIMARY),other=r.generation("guest-two");var fake=r.candidate(PRIMARY);r.request(fake,PRIMARY,lease);r.step();
            assertEquals(old,r.generation(PRIMARY));assertTrue(r.host.peerForTest(0).proven());assertEquals(other,r.generation("guest-two"));
            assertFalse(r.host.peerForTest(2).proven());assertFalse(r.pump.reconnectCoordinatorForTest().active());
            assertEquals(1,r.receive(fake).stream().filter(m->m.type()==CoopMessages.Type.SESSION_RESUME_REJECT).count());
            assertTrue(r.receive(r.guests.get(PRIMARY)).stream().noneMatch(m->m.type()==CoopMessages.Type.SESSION_RESUME_REJECT));
        }
    }
    @ParameterizedTest @ValueSource(strings={"","wrong-lease"})
    void primaryActualDisconnectStillRequiresItsOwnLeaseBeforeResuming(String lease)throws Exception{
        try(var r=new Room(2)){
            String real=r.lease(PRIMARY);long other=r.generation("guest-two");r.guests.get(PRIMARY).dropActiveConnection("actual EOF");r.step();
            assertTrue(r.pump.reconnectCoordinatorForTest().hostWaiting());var replacement=r.candidate(PRIMARY);r.request(replacement,PRIMARY,lease);r.step();
            assertTrue(r.pump.reconnectCoordinatorForTest().hostWaiting());assertFalse(r.host.peerForTest(0).proven());
            assertEquals(real,r.lease(PRIMARY));assertEquals(other,r.generation("guest-two"));
            assertEquals(1,r.receive(replacement).stream().filter(m->m.type()==CoopMessages.Type.SESSION_RESUME_REJECT).count());
            r.request(replacement,PRIMARY,real);r.await(()->r.host.peerForTest(0).proven());assertFalse(r.pump.reconnectCoordinatorForTest().active());
            assertEquals(1,r.receive(replacement).stream().filter(m->m.type()==CoopMessages.Type.SESSION_RESUME_ACCEPT).count());
        }
    }
    @Test void fullRoomDoesNotEvictAnyProvenGuestBeforeExistingSilenceBound()throws Exception{
        try(var r=new Room(3)){
            var generations=IDS.stream().map(r::generation).toList();r.now.addAndGet(CoopNetService.HALF_OPEN_REPLACE_MILLIS-1);
            var candidate=r.candidate(PRIMARY);r.request(candidate,PRIMARY,r.lease(PRIMARY));r.step();
            assertEquals(generations,IDS.stream().map(r::generation).toList());assertFalse(r.pump.reconnectCoordinatorForTest().active());
            for(int i=0;i<3;i++)assertTrue(r.host.peerForTest(i).proven());
        }
    }

    @ParameterizedTest @ValueSource(ints = {0, 1})
    void lostAcceptCanBeReissuedOnTheProvenResumeSocketWithoutRotatingAgain(int seat) throws Exception {
        try (var room = new Room(2)) {
            String player = IDS.get(seat);
            String previousLease = room.lease(player);
            long owed = ++room.seq;
            room.host.sendTo(player, CoopMessages.creditsGrant(SID, owed, room.now.get(), "during-drop", 100, "fixture"));
            room.step();
            room.receive(room.guests.get(player)); // a reliable message was consumed without an acknowledgement
            var connection = room.candidate(player);
            room.request(connection, player, previousLease);
            room.await(() -> room.host.peerForTest(2).proven());
            var initial = room.receive(connection).stream()
                    .filter(m -> m.type() == CoopMessages.Type.SESSION_RESUME_ACCEPT).findFirst().orElseThrow();
            long generation = room.generation(player);
            String currentLease = room.lease(player);
            assertNotEquals(previousLease,currentLease);
            assertEquals(currentLease,CoopMessages.payload(initial).requiredString("peerSessionId"));

            // The original accept is discarded by the receiver before it can update its lease.
            connection.send(room.installed.get(connection));
            var replay = new ArrayList<CoopMessages.Message>();
            room.await(() -> {
                replay.addAll(room.receive(connection).stream().filter(m -> m.type() == CoopMessages.Type.SESSION_RESUME_ACCEPT
                        || m.type() == CoopMessages.Type.CREDITS_GRANT).toList());
                return replay.size() >= 2;
            });
            assertEquals(List.of(CoopMessages.Type.SESSION_RESUME_ACCEPT, CoopMessages.Type.CREDITS_GRANT),
                    replay.stream().map(CoopMessages.Message::type).toList());
            assertEquals(initial.payloadJson(), replay.get(0).payloadJson());
            assertEquals(owed, replay.get(1).seq());
            assertEquals(currentLease, room.lease(player));
            assertEquals(generation, room.generation(player));
            assertFalse(room.pump.reconnectCoordinatorForTest().active());
            {
                var unrelatedSocket = room.candidate(player);
                room.request(unrelatedSocket, player, previousLease);
                room.step();
                var rejected = room.receive(unrelatedSocket);
                assertTrue(rejected.stream().anyMatch(m -> m.type() == CoopMessages.Type.SESSION_RESUME_REJECT));
                assertTrue(rejected.stream().noneMatch(m -> m.type() == CoopMessages.Type.SESSION_RESUME_ACCEPT));
                assertTrue(room.host.isPeerConnectionProven(generation, player));
            }
        }
    }

    @Test void retryAfterALostChallengeKeepsTheSameNonceAndStillRequiresThePassword() throws Exception {
        try (var room = new Room(1)) {
            room.pump.setLobbyPasswordForTest("fixture-password");
            var connection = room.candidate(PRIMARY);
            String lease = room.lease(PRIMARY);
            room.request(connection, PRIMARY, lease);
            room.step();
            var lost = room.receive(connection).stream().filter(m -> m.type() == CoopMessages.Type.LOBBY_CHALLENGE)
                    .findFirst().orElseThrow();
            room.request(connection, PRIMARY, lease);
            room.step();
            var retry = room.receive(connection);
            var challenge = retry.stream().filter(m -> m.type() == CoopMessages.Type.LOBBY_CHALLENGE).findFirst().orElseThrow();
            String nonce = CoopMessages.parseLobbyChallengeNonce(challenge);
            assertEquals(CoopMessages.parseLobbyChallengeNonce(lost), nonce);
            assertTrue(retry.stream().noneMatch(m -> m.type() == CoopMessages.Type.SESSION_RESUME_ACCEPT));
            var answer = CoopMessages.sessionResumeRequest(SID, ++room.seq, room.now.get(), PRIMARY,
                    CoopMessages.passwordProof("fixture-password", nonce));
            connection.send(CoopMessages.withResumePeerLease(answer, lease));
            room.await(() -> room.host.peerForTest(1).proven());
            assertTrue(room.receive(connection).stream().anyMatch(m -> m.type() == CoopMessages.Type.SESSION_RESUME_ACCEPT));
        }
    }

    @ParameterizedTest @ValueSource(ints={0,1})
    void primaryAndSecondaryResumeReplayRetainedReliableOverTcpAfterAcceptAndConsumeRealAck(int index)throws Exception{
        try(var r=new Room(2)){
            String id=IDS.get(index);long first=++r.seq,second=++r.seq;
            r.host.sendTo(id,CoopMessages.creditsGrant(SID,first,r.now.get(),"gift-one",100,"gift"));
            r.host.sendTo(id,CoopMessages.creditsGrant(SID,second,r.now.get(),"gift-two",200,"gift"));r.step();
            assertEquals(2,r.receive(r.guests.get(id)).stream().filter(m->m.type()==CoopMessages.Type.CREDITS_GRANT).count());
            assertEquals(2,r.host.peerForTest(index).unackedCount());var replacement=r.candidate(id);r.request(replacement,id,r.lease(id));
            r.await(()->r.host.peerForTest(2).proven());
            var replies=r.receive(replacement).stream().filter(m->m.type()==CoopMessages.Type.SESSION_RESUME_ACCEPT||m.type()==CoopMessages.Type.CREDITS_GRANT).toList();
            assertEquals(List.of(CoopMessages.Type.SESSION_RESUME_ACCEPT,CoopMessages.Type.CREDITS_GRANT,CoopMessages.Type.CREDITS_GRANT),replies.stream().map(CoopMessages.Message::type).toList());
            assertEquals(List.of(first,second),replies.stream().skip(1).map(CoopMessages.Message::seq).toList());assertEquals(2,r.host.peerForTest(2).unackedCount());
            replacement.send(CoopMessages.reliableAck(SID,++r.seq,r.now.get(),List.of(first,second)));r.await(()->r.host.peerForTest(2).unackedCount()==0);r.step();
            assertTrue(r.receive(replacement).stream().noneMatch(m->m.type()==CoopMessages.Type.CREDITS_GRANT));
        }
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void duplicateHelloOrManifestCannotRejectOldPeerOrRotateItsLease(boolean helloFirst)throws Exception{
        try(var r=new Room(2)){
            long old=r.generation(PRIMARY);String lease=r.lease(PRIMARY);var fake=r.candidate(PRIMARY);
            if(helloFirst){fake.send(CoopMessages.lobbyHello(++r.seq,r.now.get(),new CoopPlayerInfo(PRIMARY,"Fake")));r.step();
                CoopCombatReconnectPriorityTest.campaignDrain(r.pump);r.host.flushOutbound();
                assertEquals(1,r.receive(fake).stream().filter(m->m.type()==CoopMessages.Type.LOBBY_REJECT).count());}
            fake.send(CoopMessages.handshakeManifest(++r.seq,r.now.get(),MANIFEST,false));r.step();CoopCombatReconnectPriorityTest.campaignDrain(r.pump);r.host.flushOutbound();
            assertEquals(lease,r.lease(PRIMARY));assertEquals(old,r.generation(PRIMARY));assertTrue(r.host.peerForTest(0).proven());assertFalse(r.host.peerForTest(2).proven());
            assertTrue(r.receive(fake).stream().noneMatch(m->m.type()==CoopMessages.Type.HANDSHAKE_RESULT));
            assertTrue(r.receive(r.guests.get(PRIMARY)).stream().noneMatch(m->m.type()==CoopMessages.Type.LOBBY_REJECT||m.type()==CoopMessages.Type.HANDSHAKE_RESULT));
            r.ping(r.guests.get(PRIMARY));r.step();assertTrue(r.receive(r.guests.get(PRIMARY)).stream().anyMatch(m->m.type()==CoopMessages.Type.PONG));
        }
    }
    @Test void originalAcceptedHelloKeepsItsHandshakePermissionWhenSameIdCandidateAppears()throws Exception{
        int port;try(var reserve=new ServerSocket(0)){port=reserve.getLocalPort();}
        var state=new CoopSessionState(TestSessions.sequencedIds("lobby-a","host-player",SID));state.startHost("Host");var host=new CoopNetService(3);
        try{
            host.setLocalSenderId("host-player");host.startHost(port);var pump=new CoopNetPump(host,state,System::currentTimeMillis,()->MANIFEST,()->false);
            try(var original=new WirePeer(port)){
                original.send(CoopMessages.lobbyHello(1,1,new CoopPlayerInfo(PRIMARY,"Real")).withSenderId(PRIMARY));campaignStep(host,pump);
                assertEquals(CoopMessages.Type.LOBBY_ACCEPT,original.read().type());assertFalse(state.peerRegistry().find(PRIMARY).orElseThrow().handshakeValidated());
                try(var fake=new WirePeer(port)){
                    fake.send(CoopMessages.lobbyHello(2,1,new CoopPlayerInfo(PRIMARY,"Fake")).withSenderId(PRIMARY));campaignStep(host,pump);
                    assertEquals(CoopMessages.Type.LOBBY_REJECT,fake.read().type());fake.send(CoopMessages.handshakeManifest(3,1,MANIFEST,false).withSenderId(PRIMARY));campaignStep(host,pump);
                    assertFalse(state.peerRegistry().find(PRIMARY).orElseThrow().handshakeValidated());assertFalse(host.peerForTest(1).proven());
                    original.send(CoopMessages.handshakeManifest(4,1,MANIFEST,false).withSenderId(PRIMARY));campaignStep(host,pump);
                    assertEquals(CoopMessages.Type.HANDSHAKE_RESULT,original.read().type());assertTrue(state.peerRegistry().find(PRIMARY).orElseThrow().handshakeValidated());
                    assertTrue(host.peerForTest(0).proven());assertFalse(host.peerForTest(1).proven());
                }
            }finally{pump.close();}
        }finally{host.shutdown();}
    }
    static void campaignStep(CoopNetService host,CoopNetPump pump)throws Exception{host.beginFrame();host.flushOutbound();CoopCombatReconnectPriorityTest.campaignDrain(pump);host.flushOutbound();}
    @Test void unboundSocketCannotReceiveIdentityProofOrPromotionFromBlankArguments()throws Exception{
        try(var r=new Room(2);var candidate=new WirePeer(r.port)){
            r.step();long generation=r.host.peerForTest(2).attachGeneration();assertTrue(generation>0);assertNull(r.host.peerForTest(2).senderId());
            assertFalse(r.host.markPeerProven(generation,null));assertFalse(r.host.markPeerProven(generation," "));assertFalse(r.host.isPeerConnectionProven(generation,null));
            assertFalse(r.host.hasOtherPeerConnection(generation,null));assertFalse(r.host.promoteResumeConnection(generation,null,SID));assertFalse(r.host.promoteResumeConnection(generation,PRIMARY,""));
            assertFalse(r.host.peerForTest(2).proven());assertTrue(r.host.peerForTest(0).proven());assertTrue(r.host.peerForTest(1).proven());
        }
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void duplicateWrongPasswordChallengeAndRejectionOnlyTouchThatGeneration(boolean hello)throws Exception{
        try(var r=new Room(2);var fake=new WirePeer(r.port)){
            r.pump.setLobbyPasswordForTest("secret");long old=r.generation(PRIMARY),other=r.generation("guest-two");
            var first=hello?CoopMessages.lobbyHello(++r.seq,r.now.get(),new CoopPlayerInfo(PRIMARY,"Fake")):
                    CoopMessages.withResumePeerLease(CoopMessages.sessionResumeRequest(SID,++r.seq,r.now.get(),PRIMARY),r.lease(PRIMARY));
            fake.send(first.withSenderId(PRIMARY));r.step();if(hello){CoopCombatReconnectPriorityTest.campaignDrain(r.pump);r.host.flushOutbound();}
            var challenge=fake.read();assertEquals(CoopMessages.Type.LOBBY_CHALLENGE,challenge.type());
            String proof=CoopMessages.passwordProof("wrong",CoopMessages.parseLobbyChallengeNonce(challenge));
            var second=hello?CoopMessages.lobbyHello(++r.seq,r.now.get(),new CoopPlayerInfo(PRIMARY,"Fake"),proof):
                    CoopMessages.withResumePeerLease(CoopMessages.sessionResumeRequest(SID,++r.seq,r.now.get(),PRIMARY,proof),r.lease(PRIMARY));
            fake.send(second.withSenderId(PRIMARY));r.step();if(hello){CoopCombatReconnectPriorityTest.campaignDrain(r.pump);r.host.flushOutbound();}
            assertEquals(hello?CoopMessages.Type.LOBBY_REJECT:CoopMessages.Type.SESSION_RESUME_REJECT,fake.read().type());assertNull(fake.reader.readLine());
            assertEquals(old,r.generation(PRIMARY));assertTrue(r.host.peerForTest(0).proven());assertEquals(other,r.generation("guest-two"));assertTrue(r.host.isPeerConnected("guest-two"));
            assertFalse(r.pump.reconnectCoordinatorForTest().active());
            assertTrue(r.receive(r.guests.get(PRIMARY)).stream().noneMatch(m->m.type()==CoopMessages.Type.LOBBY_CHALLENGE||m.type()==CoopMessages.Type.SESSION_RESUME_REJECT||m.type()==CoopMessages.Type.LOBBY_REJECT));
            assertEquals(0,r.host.peerForTest(2).attachGeneration());r.ping(r.guests.get(PRIMARY));r.step();
            assertTrue(r.receive(r.guests.get(PRIMARY)).stream().anyMatch(m->m.type()==CoopMessages.Type.PONG));
        }
    }
    @Test void provenAnnouncedLeaveBlocksEvenLeaseAuthenticatedSpareSeatTakeover()throws Exception{
        try(var r=new Room(2)){
            long old=r.generation(PRIMARY);var original=r.guests.get(PRIMARY);
            original.send(CoopMessages.sessionLeave(SID,++r.seq,r.now.get(),CoopMessages.LEAVE_REASON_MENU));original.flushOutbound();r.host.beginFrame();r.host.flushOutbound();
            assertTrue(r.host.hasPendingSessionLeave(PRIMARY,SID));var replacement=r.candidate(PRIMARY);r.request(replacement,PRIMARY,r.lease(PRIMARY));r.host.beginFrame();r.host.flushOutbound();
            long candidate=r.host.peerForTest(2).attachGeneration();assertFalse(r.host.promoteResumeConnection(candidate,PRIMARY,SID));assertEquals(old,r.generation(PRIMARY));
            assertTrue(r.host.peerForTest(0).proven());assertFalse(r.host.peerForTest(2).proven());CoopCombatReconnectPriorityTest.drain(r.pump);assertFalse(r.host.peerForTest(2).proven());
        }
    }
    @Test void spareSeatPromotionPreservesTheCandidatesPartialWireFrame()throws Exception{
        try(var r=new Room(2);var replacement=new WirePeer(r.port)){
            String next=CoopMessages.encode(CoopMessages.ping(SID,9999,r.now.get()).withSenderId(PRIMARY))+"\n";
            var resume=CoopMessages.withResumePeerLease(CoopMessages.sessionResumeRequest(SID,9998,r.now.get(),PRIMARY),r.lease(PRIMARY)).withSenderId(PRIMARY);
            int half=next.length()/2;replacement.bytes(CoopMessages.encode(resume)+"\n"+next.substring(0,half));r.step();
            assertEquals(CoopMessages.Type.SESSION_RESUME_ACCEPT,replacement.read().type());replacement.bytes(next.substring(half));r.step();
            var pong=replacement.read();assertEquals(CoopMessages.Type.PONG,pong.type());assertEquals(9999,CoopMessages.payload(pong).requiredLong("pingSeq"));assertEquals(0,r.host.datagramStats().invalidFrames());
        }
    }
    @Test void movingDeliveryRetainsPartialAndDeferredInputAndReplaysReliableOnceAfterAccept(){
        var old=new CoopPeerLink(0,1024);var candidate=new CoopPeerLink(2,1024);var discarded=new ArrayList<CoopMessages.Message>();
        old.setOutboundDiscardListener((m,c)->discarded.add(m));candidate.setOutboundDiscardListener((m,c)->discarded.add(m));
        var owed=CoopMessages.creditsGrant(SID,1,1,"owed",100,"gift");
        var partial=CoopMessages.creditsGrant(SID,2,1,"partial",100,"gift");
        var queued=CoopMessages.creditsGrant(SID,3,1,"queued",100,"gift");
        old.setPendingWrite(ByteBuffer.wrap(new byte[]{1}),owed);old.clearPendingWrite();old.setPendingWrite(ByteBuffer.wrap(new byte[]{1,2}),partial);old.enqueue(queued);
        old.enqueue(CoopMessages.sessionResumeReject(SID,4,1,"old verdict"));old.detach();candidate.enqueue(queued);
        var challenge=CoopMessages.lobbyChallenge(5,1,"nonce");ByteBuffer pending=ByteBuffer.wrap(new byte[]{1,2,3});pending.position(1);candidate.setPendingWrite(pending,challenge);
        var frames=new ArrayList<String>();for(byte b:"half-".getBytes(StandardCharsets.UTF_8))candidate.appendInboundByte(b,frames::add,()->fail("oversized"));
        candidate.deferInbound(ByteBuffer.wrap("deferred".getBytes(StandardCharsets.UTF_8)));ByteBuffer deferred=candidate.deferredInbound();
        candidate.inheritResumeDelivery(old);old.reset();assertSame(pending,candidate.pendingWrite());assertEquals(1,pending.position());assertSame(deferred,candidate.deferredInbound());
        for(byte b:"frame\n".getBytes(StandardCharsets.UTF_8))candidate.appendInboundByte(b,frames::add,()->fail("oversized"));assertEquals(List.of("half-frame"),frames);
        var accept=CoopMessages.sessionResumeAccept(SID,6,1);candidate.enqueueAheadOfSessionTraffic(accept);candidate.requeueUnackedForResend();
        assertEquals(List.of(accept,owed,partial,queued),candidate.outbound());assertTrue(discarded.isEmpty());assertEquals(0,old.unackedCount());assertEquals(0,old.outboundDepth());
    }
}
