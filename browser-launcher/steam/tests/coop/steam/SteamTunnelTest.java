package coop.steam;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Real loopback sockets behind a composed in-memory transport; no native Steam success claim. */
public final class SteamTunnelTest {
    private static final String HOST = "76561198000000000";
    private static final String[] GUESTS = {"76561198000000001", "76561198000000002", "76561198000000003"};
    private static final String KEY = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFG";
    private static int assertions;

    public static void main(String[] args) throws Exception {
        threePeerTcpUdpReconnect();
        halfClosePreservesFinalBinaryResponse();
        receiveQueueOverloadClosesOnlyThatPeer();
        rejectWrongRoomAndIdentity();
        releaseListenerAndDatagram();
        System.out.println("SteamTunnelTest: " + assertions + " assertions passed; nativeSteamAccepted=false");
    }

    private static void halfClosePreservesFinalBinaryResponse() throws Exception {
        try (Fixture f = new Fixture();
             var client = SocketChannel.open(new InetSocketAddress("127.0.0.1", f.guests[0].localPort()))) {
            client.configureBlocking(false);
            // Model asynchronous native delivery: closing a Steam session may discard
            // packets accepted by send() that the receiving application has not polled.
            f.broker.emulateNativeDiscardOnClose = true;
            byte[] finalReply = bytes("game-final-response-after-input-eof\n");
            f.game.eofResponse = finalReply;
            byte[] binary = new byte[256 * 1024]; new Random(278480).nextBytes(binary);
            var outgoing = ByteBuffer.wrap(binary);
            f.await(() -> { client.write(outgoing); return !outgoing.hasRemaining(); }, "write binary before half-close");
            client.shutdownOutput();
            var reply = ByteBuffer.allocate(binary.length + finalReply.length);
            f.await(() -> {
                if (client.read(reply) < 0) throw new AssertionError("half-close truncated the final response");
                return !reply.hasRemaining();
            }, "read complete binary and game final response after half-close");
            check(Arrays.equals(binary, Arrays.copyOfRange(reply.array(), 0, binary.length)), "half-close preserves every binary byte accepted before EOF");
            check(Arrays.equals(finalReply, Arrays.copyOfRange(reply.array(), binary.length, reply.array().length)), "game can send its final response after receiving input EOF");
            var extra = ByteBuffer.allocate(1);
            f.await(() -> { int n = client.read(extra); if (n > 0) throw new AssertionError("unexpected trailing response bytes"); return n < 0; }, "receive output EOF after the complete response");
            check(f.game.connections.get(0).eof, "remote EOF is propagated after the game finishes writing");
        }
    }

    private static void receiveQueueOverloadClosesOnlyThatPeer() throws Exception {
        try (Fixture f = new Fixture();
             var flooded = SocketChannel.open(new InetSocketAddress("127.0.0.1", f.guests[2].localPort()))) {
            flooded.configureBlocking(false);
            String initial = "x".repeat(32768);
            writeAll(f, flooded, initial);
            equal(initial, readText(f, flooded, initial.length()), "queue overload fixture establishes a real stream");
            Sent data = f.broker.history.stream().filter(s -> s.from.equals(GUESTS[2]) && s.to.equals(HOST) && s.channel == 0 && s.data.length > 16000).findFirst().orElseThrow(() -> new AssertionError("missing large data envelope"));
            for (int i = 0; i < 1200; i++) f.broker.inject(HOST, new SteamTransport.Packet(data.from, data.channel, data.data));
            var sink = ByteBuffer.allocate(65536);
            f.await(() -> {
                try { sink.clear(); return flooded.read(sink) < 0; }
                catch (IOException expectedReset) { return true; }
            }, "bounded receive queue closes flooded stream");
            try (var healthy = SocketChannel.open(new InetSocketAddress("127.0.0.1", f.guests[1].localPort()))) {
                healthy.configureBlocking(false); writeAll(f, healthy, "other-peer-still-runs\n");
                equal("other-peer-still-runs\n", readText(f, healthy, 22), "one peer's queue overflow leaves another peer usable");
            }
        }
    }

    private static void threePeerTcpUdpReconnect() throws Exception {
        try (Fixture f = new Fixture()) {
            var sockets = new ArrayList<SocketChannel>();
            var datagrams = new ArrayList<DatagramChannel>();
            try {
                for (int i = 0; i < 3; i++) {
                    var client = SocketChannel.open(new InetSocketAddress("127.0.0.1", f.guests[i].localPort()));
                    client.configureBlocking(false); sockets.add(client);
                    writeAll(f, client, "tcp-" + i + "\n");
                }
                for (int i = 0; i < 3; i++) {
                    String expected = "tcp-" + i + "\n";
                    equal(expected, readText(f, sockets.get(i), expected.length()), "TCP echo is routed to its peer");
                }
                f.await(() -> f.game.connections.size() == 3, "three host connections");
                var addresses = new TreeSet<String>();
                for (var c : f.game.connections) addresses.add(((InetSocketAddress) c.channel.getRemoteAddress()).getAddress().getHostAddress());
                equal(Set.of("127.0.0.2", "127.0.0.3", "127.0.0.4"), addresses, "host peers keep distinct loopback identities");

                byte[] binary = new byte[192 * 1024];
                new Random(278).nextBytes(binary);
                var outbound = ByteBuffer.wrap(binary);
                f.await(() -> { sockets.get(2).write(outbound); return !outbound.hasRemaining(); }, "write multi-chunk binary stream");
                var inbound = ByteBuffer.allocate(binary.length);
                f.await(() -> { if (sockets.get(2).read(inbound) < 0) throw new AssertionError("unexpected binary EOF"); return !inbound.hasRemaining(); }, "read multi-chunk binary stream");
                check(Arrays.equals(binary, inbound.array()), "binary stream crosses packet boundaries without corruption or loss");

                for (int i = 0; i < 3; i++) {
                    var udp = DatagramChannel.open(); udp.bind(new InetSocketAddress("127.0.0.1", 0)); udp.configureBlocking(false); datagrams.add(udp);
                    String text = "udp-" + i;
                    udp.send(ByteBuffer.wrap(bytes(text)), new InetSocketAddress("127.0.0.1", f.guests[i].localPort()));
                }
                for (int i = 0; i < 3; i++) equal("udp-" + i, readDatagram(f, datagrams.get(i)), "UDP echo is routed to its peer");
                equal(3, f.game.datagramSources.size(), "three distinct host UDP peers");
                var udpAddresses = new TreeSet<String>();
                for (var a : f.game.datagramSources) udpAddresses.add(a.getAddress().getHostAddress());
                equal(addresses, udpAddresses, "UDP source aliases match the TCP peer identities");
                check(f.broker.history.stream().filter(s -> s.channel == 0).allMatch(Sent::reliable), "control and TCP bytes use reliable Steam delivery");
                check(f.broker.history.stream().filter(s -> s.channel == 1).noneMatch(Sent::reliable), "UDP state preserves unreliable Steam delivery");

                byte[] fragmented = new byte[5000]; new Random(480).nextBytes(fragmented);
                f.broker.holdFrom.add(GUESTS[0]); f.broker.held.clear();
                datagrams.get(0).send(ByteBuffer.wrap(fragmented), new InetSocketAddress("127.0.0.1", f.guests[0].localPort()));
                f.await(() -> f.broker.held.size() > 1, "capture fragmented datagram");
                for (int i = 0; i < 20; i++) f.step();
                var reversed = new ArrayList<>(f.broker.held); Collections.reverse(reversed);
                f.broker.holdFrom.remove(GUESTS[0]);
                for (var s : reversed) f.broker.inject(s.to, new SteamTransport.Packet(s.from, s.channel, s.data));
                check(Arrays.equals(fragmented, readDatagramBytes(f, datagrams.get(0))), "reordered UDP fragments reassemble into exactly one intact datagram");
                int beforeIncomplete = f.game.datagramsReceived;
                f.broker.holdFrom.add(GUESTS[0]); f.broker.held.clear();
                datagrams.get(0).send(ByteBuffer.wrap(fragmented), new InetSocketAddress("127.0.0.1", f.guests[0].localPort()));
                f.await(() -> f.broker.held.size() > 1, "capture incomplete datagram");
                for (int i = 0; i < 20; i++) f.step();
                var missing = f.broker.held.get(0);
                for (int i = 1; i < f.broker.held.size(); i++) { var s = f.broker.held.get(i); f.broker.inject(s.to, new SteamTransport.Packet(s.from, s.channel, s.data)); }
                f.broker.holdFrom.remove(GUESTS[0]);
                for (int i = 0; i < 30; i++) f.step();
                equal(beforeIncomplete, f.game.datagramsReceived, "incomplete UDP datagram never reaches the game");
                f.offsetMillis += 1500; f.step();
                f.broker.inject(missing.to, new SteamTransport.Packet(missing.from, missing.channel, missing.data));
                for (int i = 0; i < 30; i++) f.step();
                equal(beforeIncomplete, f.game.datagramsReceived, "late fragment cannot revive an expired incomplete datagram");
                datagrams.get(0).send(ByteBuffer.wrap(fragmented), new InetSocketAddress("127.0.0.1", f.guests[0].localPort()));
                check(Arrays.equals(fragmented, readDatagramBytes(f, datagrams.get(0))), "fresh UDP datagram succeeds after a fragment loss");

                f.broker.endpoints.get(GUESTS[1]).rejectSends = 3;
                writeAll(f, sockets.get(1), "retry-without-data-loss\n");
                equal("retry-without-data-loss\n", readText(f, sockets.get(1), 24), "temporary native send backpressure retries reliable bytes intact");

                // Capture a real production-generated data envelope, then replay it after the
                // same Steam peer has opened a new local stream with a fresh generation.
                String marker = "old-generation-data-7b0f\n";
                writeAll(f, sockets.get(0), marker);
                equal(marker, readText(f, sockets.get(0), marker.length()), "old stream carries original data");
                Sent captured = f.broker.history.stream().filter(s -> s.from.equals(GUESTS[0]) && s.to.equals(HOST) && s.channel == 0 && contains(s.data, bytes(marker))).findFirst().orElseThrow(() -> new AssertionError("could not capture original data packet"));
                sockets.get(0).close();
                f.await(() -> f.game.connections.get(0).eof, "remote EOF after guest closes");
                var reconnect = SocketChannel.open(new InetSocketAddress("127.0.0.1", f.guests[0].localPort())); reconnect.configureBlocking(false); sockets.set(0, reconnect);
                String fresh = "new-generation-data\n";
                writeAll(f, reconnect, fresh);
                equal(fresh, readText(f, reconnect, fresh.length()), "same peer reconnects with a new stream");
                int before = f.game.totalReceived();
                f.broker.inject(HOST, new SteamTransport.Packet(captured.from, captured.channel, captured.data.clone()));
                for (int i = 0; i < 100; i++) f.step();
                equal(before, f.game.totalReceived(), "late data from a previous generation is ignored");
                writeAll(f, sockets.get(1), "unaffected-peer\n");
                equal("unaffected-peer\n", readText(f, sockets.get(1), 16), "peer reconnect does not disturb another peer");
            } finally {
                for (var s : sockets) s.close();
                for (var d : datagrams) d.close();
            }
        }
    }

    private static void rejectWrongRoomAndIdentity() throws Exception {
        var broker = new Broker();
        try (var game = new EchoGame();
             var host = new SteamTunnel(true, game.port(), "", Set.of(GUESTS[0]), KEY, broker.endpoint(HOST));
             var wrongKey = new SteamTunnel(false, 0, HOST, Set.of(), KEY + "wrong", broker.endpoint(GUESTS[0]));
             var intruder = new SteamTunnel(false, 0, HOST, Set.of(), KEY, broker.endpoint("76561198000000009"));
             var a = SocketChannel.open(new InetSocketAddress("127.0.0.1", wrongKey.localPort()));
             var b = SocketChannel.open(new InetSocketAddress("127.0.0.1", intruder.localPort()))) {
            a.write(ByteBuffer.wrap(bytes("wrong-room"))); b.write(ByteBuffer.wrap(bytes("wrong-identity")));
            broker.inject(HOST, new SteamTransport.Packet(GUESTS[0], 0, new byte[]{0, 1, 2}));
            for (int i = 0; i < 200; i++) {
                long now = System.nanoTime() / 1_000_000;
                wrongKey.step(now); intruder.step(now); host.step(now); game.pump();
            }
            equal(0, game.connections.size(), "wrong room key and unauthorized identity cannot open a game connection");
            equal(0, game.totalReceived(), "rejected peers cannot inject game bytes");
        }
    }

    private static void releaseListenerAndDatagram() throws Exception {
        var broker = new Broker();
        var tunnel = new SteamTunnel(false, 0, HOST, Set.of(), KEY, broker.endpoint(GUESTS[0]));
        int port = tunnel.localPort(); tunnel.close(); tunnel.close();
        try (var tcp = ServerSocketChannel.open(); var udp = DatagramChannel.open()) {
            tcp.bind(new InetSocketAddress("127.0.0.1", port));
            udp.bind(new InetSocketAddress("127.0.0.1", port));
            check(tcp.isOpen() && udp.isOpen(), "close is idempotent and releases both TCP and UDP listeners");
        }
    }

    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private static boolean contains(byte[] input, byte[] needle) {
        outer: for (int i = 0; i <= input.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) if (input[i + j] != needle[j]) continue outer;
            return true;
        }
        return false;
    }
    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); assertions++; }
    private static void equal(Object expected, Object actual, String message) { check(Objects.equals(expected, actual), message + "; expected=" + expected + ", actual=" + actual); }
    private static void writeAll(Fixture f, SocketChannel channel, String value) throws Exception {
        ByteBuffer b = ByteBuffer.wrap(bytes(value));
        f.await(() -> { channel.write(b); return !b.hasRemaining(); }, "write local client");
    }
    private static String readText(Fixture f, SocketChannel channel, int length) throws Exception {
        var buffer = ByteBuffer.allocate(length);
        f.await(() -> { if (channel.read(buffer) < 0) throw new AssertionError("unexpected TCP EOF"); return !buffer.hasRemaining(); }, "read expected TCP echo");
        return new String(buffer.array(), StandardCharsets.UTF_8);
    }
    private static String readDatagram(Fixture f, DatagramChannel channel) throws Exception {
        return new String(readDatagramBytes(f, channel), StandardCharsets.UTF_8);
    }
    private static byte[] readDatagramBytes(Fixture f, DatagramChannel channel) throws Exception {
        var buffer = ByteBuffer.allocate(65536);
        f.await(() -> channel.receive(buffer) != null, "read expected UDP echo");
        return Arrays.copyOf(buffer.array(), buffer.position());
    }
    @FunctionalInterface private interface Condition { boolean get() throws Exception; }

    private static final class Fixture implements AutoCloseable {
        final Broker broker = new Broker(); final EchoGame game = new EchoGame();
        final SteamTunnel host = new SteamTunnel(true, game.port(), "", Set.of(GUESTS), KEY, broker.endpoint(HOST));
        final SteamTunnel[] guests = new SteamTunnel[3];
        long offsetMillis;
        Fixture() throws Exception { for (int i = 0; i < 3; i++) guests[i] = new SteamTunnel(false, 0, HOST, Set.of(), KEY, broker.endpoint(GUESTS[i])); }
        void step() throws Exception {
            long now = System.nanoTime() / 1_000_000 + offsetMillis;
            for (var g : guests) g.step(now);
            host.step(now); game.pump(); host.step(now);
            for (var g : guests) g.step(now);
        }
        void await(Condition condition, String description) throws Exception {
            long limit = System.nanoTime() + 5_000_000_000L;
            do { step(); if (condition.get()) return; Thread.sleep(1); } while (System.nanoTime() < limit);
            throw new AssertionError("Timed out: " + description);
        }
        public void close() throws Exception { for (var g : guests) if (g != null) g.close(); host.close(); game.close(); }
    }

    private record Sent(String from, String to, int channel, byte[] data, boolean reliable) {}
    private static final class Broker {
        final Map<String, FakeTransport> endpoints = new HashMap<>(); final List<Sent> history = new ArrayList<>();
        final Set<String> holdFrom = new HashSet<>(); final List<Sent> held = new ArrayList<>();
        boolean emulateNativeDiscardOnClose;
        FakeTransport endpoint(String id) { var e = new FakeTransport(this, id); if (endpoints.putIfAbsent(id, e) != null) throw new AssertionError("duplicate fake identity"); return e; }
        void inject(String destination, SteamTransport.Packet packet) { endpoints.get(destination).inbound.addLast(packet); }
    }
    private static final class FakeTransport implements SteamTransport {
        final Broker broker; final String id; final Deque<Packet> inbound = new ArrayDeque<>(); boolean closed; int rejectSends;
        FakeTransport(Broker broker, String id) { this.broker = broker; this.id = id; }
        public String localId() { return id; }
        public boolean send(String peer, int channel, byte[] data, boolean reliable) {
            if (closed) return false;
            if (rejectSends > 0) { rejectSends--; return false; }
            var sent = new Sent(id, peer, channel, data.clone(), reliable); broker.history.add(sent);
            if (channel == 1 && broker.holdFrom.contains(id)) { broker.held.add(sent); return true; }
            var target = broker.endpoints.get(peer);
            if (target != null && !target.closed) target.inbound.addLast(new Packet(id, channel, data.clone()));
            return true;
        }
        public List<Packet> receive(int max) { var list = new ArrayList<Packet>(); while (list.size() < max && !inbound.isEmpty()) list.add(inbound.removeFirst()); return list; }
        public void callbacks() {}
        public void closePeer(String peer) {
            if (broker.emulateNativeDiscardOnClose) {
                var target = broker.endpoints.get(peer);
                if (target != null) target.inbound.removeIf(packet -> packet.peer().equals(id));
            }
        }
        public boolean healthy(String peer) { return true; }
        public void close() { closed = true; inbound.clear(); }
    }

    private static final class EchoGame implements AutoCloseable {
        final ServerSocketChannel tcp = ServerSocketChannel.open(); final DatagramChannel udp = DatagramChannel.open();
        final List<Connection> connections = new ArrayList<>(); final Set<InetSocketAddress> datagramSources = new HashSet<>();
        int datagramsReceived;
        byte[] eofResponse = new byte[0];
        EchoGame() throws IOException {
            tcp.bind(new InetSocketAddress("127.0.0.1", 0)); tcp.configureBlocking(false);
            udp.bind(new InetSocketAddress("127.0.0.1", port())); udp.configureBlocking(false);
        }
        int port() throws IOException { return ((InetSocketAddress) tcp.getLocalAddress()).getPort(); }
        int totalReceived() { return connections.stream().mapToInt(c -> c.received.size()).sum(); }
        void pump() throws IOException {
            for (SocketChannel c; (c = tcp.accept()) != null;) { c.configureBlocking(false); connections.add(new Connection(c)); }
            for (var c : connections) {
                try {
                if (!c.eof && !c.inputEnded) {
                    ByteBuffer b = ByteBuffer.allocate(65536); int read = c.channel.read(b);
                    if (read < 0) { c.inputEnded = true; if (eofResponse.length > 0) c.pending.add(ByteBuffer.wrap(eofResponse.clone())); }
                    else if (read > 0) { c.received.write(b.array(), 0, read); b.flip(); c.pending.add(b); }
                }
                while (!c.eof && !c.pending.isEmpty()) { var b = c.pending.peek(); c.channel.write(b); if (b.hasRemaining()) break; c.pending.remove(); }
                if (c.inputEnded && c.pending.isEmpty() && !c.eof) { c.eof = true; c.channel.shutdownOutput(); c.channel.close(); }
                } catch (IOException expectedClosedPeer) { c.eof = true; c.pending.clear(); c.channel.close(); }
            }
            for (int i = 0; i < 64; i++) {
                var b = ByteBuffer.allocate(65536); var source = udp.receive(b); if (source == null) break;
                datagramsReceived++; datagramSources.add((InetSocketAddress) source); b.flip(); udp.send(b, source);
            }
        }
        public void close() throws IOException { for (var c : connections) c.channel.close(); tcp.close(); udp.close(); }
    }
    private static final class Connection {
        final SocketChannel channel; final ByteArrayOutputStream received = new ByteArrayOutputStream(); final Deque<ByteBuffer> pending = new ArrayDeque<>(); boolean eof, inputEnded;
        Connection(SocketChannel channel) { this.channel = channel; }
    }
}
