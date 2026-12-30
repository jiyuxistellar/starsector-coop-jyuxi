package coop.net;

import coop.newgame.CoopWorldSetupExchange;
import coop.session.CoopPlayerInfo;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** Finite real loopback transport checks. Explicit transport proof below is a fixture for an
 * already authenticated socket; no native world creation, campaign or battle is simulated. */
class CoopWorldSetupSockets302Test {
    private static final String TICKET="a".repeat(64);
    private static final String PAYLOAD="{\"ready\":true,\"seed\":\"MN-302\",\"sectorSize\":\"normal\",\"starAge\":\"mixed\",\"campaignId\":\"fixture302\"}";
    private static String nonce(int i) {return String.format("%064x",i);}
    private static byte[] bytes(String value) {return value.getBytes(StandardCharsets.UTF_8);}
    private static String query(int i) {return CoopWorldSetupExchange.request(TICKET,nonce(i));}
    @FunctionalInterface private interface Step {void run() throws Exception;}
    private static void until(BooleanSupplier ready,Step step) throws Exception {
        long deadline=System.nanoTime()+2_000_000_000L;
        while(!ready.getAsBoolean()) {
            step.run();
            if(System.nanoTime()>deadline)fail("finite loopback condition timed out");
            Thread.yield();
        }
    }
    private static final class Client implements AutoCloseable {
        final SocketChannel channel;
        final ByteBuffer received=ByteBuffer.allocate(65536);
        String line;boolean eof;
        Client(int port) throws Exception {
            channel=SocketChannel.open(new InetSocketAddress("127.0.0.1",port));
            channel.configureBlocking(false);
        }
        void send(byte[] value) throws Exception {
            ByteBuffer out=ByteBuffer.wrap(value);
            until(()->!out.hasRemaining(),()->channel.write(out));
        }
        void send(String value) throws Exception {send(bytes(value));}
        void read() throws Exception {
            if(eof)return;
            int read=channel.read(received);if(read<0){eof=true;return;}
            if(line==null)for(int i=0;i<received.position();i++)if(received.get(i)=='\n') {
                line=new String(received.array(),0,i,StandardCharsets.UTF_8);break;
            }
        }
        @Override public void close() throws Exception {channel.close();}
    }
    private record Handoff(SocketChannel channel,byte[] prefix) { }
    private static final class Classifier implements AutoCloseable {
        final AtomicLong time=new AtomicLong();
        final ServerSocketChannel server=ServerSocketChannel.open();
        final List<Client> clients=new ArrayList<>();
        final List<Handoff> ordinary=new ArrayList<>();
        final CoopWorldSetupSockets sockets;
        final int port;
        Classifier() throws Exception {this(PAYLOAD);}
        Classifier(String payload) throws Exception {
            server.bind(new InetSocketAddress("127.0.0.1",0));server.configureBlocking(false);
            port=((InetSocketAddress)server.getLocalAddress()).getPort();
            sockets=new CoopWorldSetupSockets(new CoopWorldSetupExchange(TICKET,payload)::respond,
                    (channel,prefix)->ordinary.add(new Handoff(channel,prefix)),time::get);
        }
        Client open() throws Exception {var c=new Client(port);clients.add(c);return c;}
        void step() throws Exception {
            SocketChannel accepted=server.accept();if(accepted!=null)sockets.accept(accepted);
            sockets.poll();for(var c:clients)c.read();
        }
        @Override public void close() throws Exception {
            sockets.close();for(var h:ordinary)h.channel().close();
            for(var c:clients)c.close();server.close();
        }
    }
    private static java.util.Set<String> sockets() throws Exception {
        var all=new java.util.HashSet<String>();
        var directory=java.nio.file.Path.of("/proc/self/fd");
        if(!java.nio.file.Files.isDirectory(directory))return all;
        try(var files=java.nio.file.Files.list(directory)){
            for(var file:files.toList()){
                try{
                    String entry=java.nio.file.Files.readSymbolicLink(file).toString();
                    if(entry.startsWith("socket:["))all.add(entry);
                }catch(java.nio.file.NoSuchFileException alreadyClosed){ /* simultaneous close */ }
            }
        }
        return all;
    }

    @ParameterizedTest @ValueSource(strings={"tcp","udp"})
    void occupiedLocalPortDoesNotLeakOrPoisonTheNextRoom(String protocol) throws Exception {
        var server=new CoopNetService(()->1000L,2);
        boolean tcp=protocol.equals("tcp");
        try {
            server.startHost(0);server.shutdown();
            try(java.nio.channels.NetworkChannel reserved=tcp?ServerSocketChannel.open():java.nio.channels.DatagramChannel.open()){
                reserved.setOption(java.net.StandardSocketOptions.SO_REUSEADDR,false);
                reserved.bind(new InetSocketAddress(0));
                int port=((InetSocketAddress)reserved.getLocalAddress()).getPort();
                var before=sockets();
                for(int i=0;i<5;i++){
                    if(tcp){
                        var failure=assertThrows(IllegalStateException.class,()->server.startHost(port));
                        assertInstanceOf(java.net.BindException.class,failure.getCause());
                        assertFalse(server.isConnected());
                    }else{
                        server.startHost(port);
                        try(var peer=new Client(port)){assertTrue(peer.channel.isConnected());}
                    }
                    server.shutdown();
                }
                var after=sockets();after.removeAll(before);
                System.out.println("BIND_LIFECYCLE "+protocol+" attempts=5 newDescriptors="+after.size());
                assertTrue(after.isEmpty(),()->"orphaned sockets after five shutdowns="+after.size());
            }
            server.startHost(0);
            assertEquals(CoopConnectionRole.HOST,server.role());
            try(var peer=new Client(server.localTcpPortForTest())){
                assertTrue(peer.channel.isConnected());
            }
        }finally{server.shutdown();}
    }

    private static final class Host implements AutoCloseable {
        final AtomicLong time=new AtomicLong(1000);
        final CoopNetService service;
        final List<Client> clients=new ArrayList<>();
        final List<CoopMessages.Message> ordinary=new ArrayList<>();
        final int port;
        Host(int capacity) throws Exception {
            service=new CoopNetService(time::get,capacity);
            service.startHost(0);
            port=service.localTcpPortForTest();
            assertTrue(port>0);
            service.setWorldSetupExchange(new CoopWorldSetupExchange(TICKET,PAYLOAD));
        }
        Client open() throws Exception {var c=new Client(port);clients.add(c);return c;}
        void step() throws Exception {
            service.beginFrame();service.flushOutbound();
            for(int i=0;i<16;i++) {
                var message=service.pollInbound();if(message==null)break;ordinary.add(message);
            }
            for(var c:clients)c.read();
        }
        void queryAndVerify(int i) throws Exception {
            var c=open();c.send(query(i)+"\n");
            until(()->c.eof, this::step);
            assertNotNull(c.line);assertEquals(PAYLOAD,CoopWorldSetupExchange.verify(TICKET,nonce(i),c.line));
        }
        @Override public void close() throws Exception {
            for(var c:clients)c.close();service.shutdown();
        }
    }

    @ParameterizedTest @ValueSource(ints={2,3,4})
    void signedQueriesForTwoThroughFourPlayersNeverBecomeGamePeersOrTripOrdinaryThrottle(int players) throws Exception {
        try(var host=new Host(players-1)) {
            long generation=host.service.connectionGeneration();
            for(int round=0;round<3;round++) {
                List<Client> batch=new ArrayList<>();
                for(int guest=1;guest<players;guest++) {
                    int id=round*3+guest;var c=host.open();c.send(query(id)+"\n");batch.add(c);
                }
                until(()->batch.stream().allMatch(c->c.eof),host::step);
                for(int guest=1;guest<players;guest++) {
                    int id=round*3+guest;
                    assertEquals(PAYLOAD,CoopWorldSetupExchange.verify(TICKET,nonce(id),batch.get(guest-1).line));
                }
                assertFalse(host.service.isConnected());assertEquals(generation,host.service.connectionGeneration());
                for(int i=0;i<players-1;i++)assertFalse(host.service.peerForTest(i).occupied());
                assertTrue(host.service.drainPeerDisconnectEvents().isEmpty());assertTrue(host.ordinary.isEmpty());
            }
            // Same loopback source, unchanged 1s test clock: nine 4-player queries cannot spend
            // ordinary lobby's five-attempt quota or make the IP a proved/known game peer.
            assertEquals(0,host.service.datagramStats().connectionAttempts());
            assertEquals(0,host.service.datagramStats().connectionsThrottled());
            assertEquals(0,host.service.datagramStats().proofThrottled());
        }
    }

    @ParameterizedTest @ValueSource(ints={1,2,3})
    void queriesAtFullSeatsNeverReplaceSilentAuthenticatedGameSockets(int seats) throws Exception {
        try(var host=new Host(seats)) {
            for(int i=0;i<seats;i++) {
                var c=host.open();String id="game-"+i;
                c.send(CoopMessages.encode(CoopMessages.lobbyHello(i+1,1000,new CoopPlayerInfo(id,id)).withSenderId(id))+"\n");
            }
            until(()->host.ordinary.size()==seats,host::step);
            List<SocketChannel> channels=new ArrayList<>();List<Long> generations=new ArrayList<>();
            for(int i=0;i<seats;i++) {
                assertTrue(host.service.markPeerProven("game-"+i));
                channels.add(host.service.peerForTest(i).channel());generations.add(host.service.peerForTest(i).attachGeneration());
            }
            long generation=host.service.connectionGeneration();host.ordinary.clear();
            // Existing normal half-open replacement remains allowed for a real returning game
            // connection; an authenticated SETUP query must never enter that path.
            host.time.addAndGet(CoopNetService.HALF_OPEN_REPLACE_MILLIS+1);
            host.queryAndVerify(20+seats);
            assertTrue(host.service.isConnected());assertEquals(generation,host.service.connectionGeneration());
            for(int i=0;i<seats;i++) {
                assertSame(channels.get(i),host.service.peerForTest(i).channel());
                assertEquals(generations.get(i).longValue(),host.service.peerForTest(i).attachGeneration());
                assertTrue(host.service.peerForTest(i).proven());assertTrue(host.service.isPeerConnected("game-"+i));
            }
            assertTrue(host.ordinary.isEmpty());assertTrue(host.service.drainPeerDisconnectEvents().isEmpty());
            assertEquals(seats,host.service.datagramStats().connectionAttempts());
        }
    }

    @Test void fragmentedSignedFirstFrameIsNotReadAsGameTraffic() throws Exception {
        try(var f=new Classifier()) {
            var c=f.open();byte[] request=bytes(query(30)+"\n");int split=request.length/2;
            c.send(Arrays.copyOfRange(request,0,split));
            until(()->f.sockets.pendingCount()==1,f::step);f.step();
            assertNull(c.line);assertTrue(f.ordinary.isEmpty());
            c.send(Arrays.copyOfRange(request,split,request.length));
            until(()->c.eof,f::step);
            assertEquals(PAYLOAD,CoopWorldSetupExchange.verify(TICKET,nonce(30),c.line));
            assertEquals(0,f.sockets.pendingCount());assertTrue(f.ordinary.isEmpty());
        }
    }

    @Test void normalFragmentedFirstFrameAndAlreadyReadTailPreserveEveryByteExactlyOnce() throws Exception {
        try(var f=new Classifier()) {
            var c=f.open();byte[] first=bytes("{\"type\":\"LOBBY_HELLO\",\"payload\":\"中文\"}");
            byte[] tail=bytes("\n{\"type\":\"PING\"}\npartial-next-frame");
            c.send(first);until(()->f.sockets.pendingCount()==1,f::step);f.step();
            assertTrue(f.ordinary.isEmpty());c.send(tail);
            until(()->f.ordinary.size()==1,f::step);
            var handed=f.ordinary.get(0);ByteBuffer consumed=ByteBuffer.allocate(first.length+tail.length);
            consumed.put(handed.prefix());
            until(()->!consumed.hasRemaining(),()->handed.channel().read(consumed));
            byte[] expected=new byte[first.length+tail.length];System.arraycopy(first,0,expected,0,first.length);System.arraycopy(tail,0,expected,first.length,tail.length);
            assertArrayEquals(expected,consumed.array());assertEquals(0,f.sockets.pendingCount());
            f.step();assertEquals(1,f.ordinary.size(),"handoff must happen only once");
        }
    }

    @Test void invalidSignedRequestClosesWithoutReplyOrGameHandoff() throws Exception {
        try(var f=new Classifier()) {
            var c=f.open();c.send(CoopWorldSetupExchange.request("b".repeat(64),nonce(40))+"\n");
            until(()->c.eof,f::step);assertNull(c.line);assertEquals(0,c.received.position());
            assertTrue(f.ordinary.isEmpty());assertEquals(0,f.sockets.pendingCount());
        }
    }

    @Test void incompleteOrOversizedFirstFramesExpireWithoutHoldingGameSeats() throws Exception {
        try(var f=new Classifier()) {
            var waiting=f.open();waiting.send("{\"coopWorldSetup\":1");
            until(()->f.sockets.pendingCount()==1,f::step);
            f.time.set(CoopWorldSetupSockets.TIMEOUT_MILLIS-1);f.step();assertFalse(waiting.eof);
            f.time.incrementAndGet();until(()->waiting.eof,f::step);assertEquals(0,f.sockets.pendingCount());
            var large=f.open();large.send("x".repeat(CoopWorldSetupSockets.MAX_FIRST_FRAME_BYTES+1));
            until(()->large.eof,f::step);assertTrue(f.ordinary.isEmpty());assertEquals(0,f.sockets.pendingCount());
        }
    }

    @Test void pendingChannelLimitAndCloseAreBoundedAndIdempotent() throws Exception {
        try(var f=new Classifier()) {
            for(int i=0;i<CoopWorldSetupSockets.MAX_PENDING;i++) {
                f.open();int expected=i+1;until(()->f.sockets.pendingCount()==expected,f::step);
            }
            var overflow=f.open();until(()->overflow.eof,f::step);
            assertEquals(CoopWorldSetupSockets.MAX_PENDING,f.sockets.pendingCount());
            f.sockets.close();f.sockets.close();until(()->f.clients.stream().allMatch(c->c.eof),f::step);
            assertEquals(0,f.sockets.pendingCount());assertTrue(f.ordinary.isEmpty());
            var late=f.open();until(()->late.eof,f::step);assertEquals(0,f.sockets.pendingCount());
        }
    }

    @Test void largeReplyIsFullyDrainedBeforeServerCloses() throws Exception {
        String payload="{\"bulk\":\""+"x".repeat(50_000)+"\"}";
        try(var f=new Classifier(payload)) {
            var c=f.open();c.send(query(50)+"\n");until(()->c.eof,f::step);
            assertEquals(payload,CoopWorldSetupExchange.verify(TICKET,nonce(50),c.line));
            assertTrue(f.ordinary.isEmpty());assertEquals(0,f.sockets.pendingCount());
        }
    }

    @Test void ordinaryGarbageStillPassesThroughTheExistingAbuseChecks() throws Exception {
        try(var host=new Host(3)) {
            var c=host.open();c.send("invalid-game-json\n".repeat(CoopNetService.PRE_SESSION_INVALID_FRAME_LIMIT));
            until(()->host.service.datagramStats().connectionsDroppedForGarbage()==1,host::step);
            assertEquals(CoopNetService.PRE_SESSION_INVALID_FRAME_LIMIT,host.service.datagramStats().invalidFrames());
            assertEquals(1,host.service.datagramStats().connectionAttempts());assertFalse(host.service.isConnected());
            assertTrue(host.service.drainPeerDisconnectEvents().isEmpty());
        }
    }

    @Test void shutdownClosesUnfinishedServiceQueryWithoutGameDisconnectReceipt() throws Exception {
        try(var host=new Host(3)) {
            var c=host.open();c.send("{\"coopWorldSetup\":1");host.step();host.step();
            long generation=host.service.connectionGeneration();host.service.shutdown();
            until(()->c.eof,c::read);assertFalse(host.service.isConnected());
            assertEquals(generation,host.service.connectionGeneration());assertTrue(host.service.drainPeerDisconnectEvents().isEmpty());
        }
    }
}
