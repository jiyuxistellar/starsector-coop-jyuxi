package coop.net;

import coop.session.CoopPeerSessionRegistry;
import coop.session.CoopPlayerInfo;
import coop.testing.TestSessions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class CoopNetServicePeerDisconnectEventTest {
    @Test
    void previouslyProvenHostPeerProducesAnIdentityStampedDropEdge() throws Exception {
        AtomicLong clock = new AtomicLong(10_000L);
        CoopNetService service = new CoopNetService(clock::get, 2);
        service.setLocalSenderId("host-a");
        service.startHost(freePort());
        try {
            CoopPeerLink link = service.peerForTest(0);
            long generation = service.connectionGeneration();
            link.attach(SocketChannel.open(), InetAddress.getLoopbackAddress(), clock.get(), true,
                    generation, false);
            link.learnSenderId("guest-a");
            link.markProven();

            clock.set(12_345L);
            assertTrue(service.dropActiveConnection("test peer edge"));
            List<CoopNetService.PeerDisconnectEvent> events = service.drainPeerDisconnectEvents();
            assertEquals(1, events.size());
            assertEquals("guest-a", events.get(0).playerId());
            assertEquals(generation, events.get(0).attachGeneration());
            assertEquals(12_345L, events.get(0).disconnectedAtMillis());
            assertTrue(service.drainPeerDisconnectEvents().isEmpty());
        } finally {
            service.shutdown();
        }
    }

    @Test
    void unprovenAndExplicitlyLeavingLinksDoNotReceiveReconnectEntitlement() throws Exception {
        AtomicLong clock = new AtomicLong(20_000L);
        CoopNetService service = new CoopNetService(clock::get, 2);
        service.setLocalSenderId("host-a");
        service.startHost(freePort());
        try {
            CoopPeerLink unproven = service.peerForTest(0);
            unproven.attach(SocketChannel.open(), InetAddress.getLoopbackAddress(), clock.get(), true,
                    service.connectionGeneration(), false);
            unproven.learnSenderId("guest-unproven");
            assertTrue(service.dropActiveConnection("unproven peer"));
            assertTrue(service.drainPeerDisconnectEvents().isEmpty());

            CoopPeerLink leaving = service.peerForTest(0);
            leaving.attach(SocketChannel.open(), InetAddress.getLoopbackAddress(), clock.get(), true,
                    service.connectionGeneration() + 1L, false);
            leaving.learnSenderId("guest-leaving");
            leaving.markProven();
            leaving.notePeerAnnouncedLeave();
            assertTrue(service.dropActiveConnection("explicit leave"));
            assertTrue(service.drainPeerDisconnectEvents().isEmpty());
        } finally {
            service.shutdown();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void secondaryDropAppliesOnlyWhenNoProvenReplacementHasAttached(boolean replaced) throws Exception {
        AtomicLong clock = new AtomicLong(30_000L);
        CoopNetService service = new CoopNetService(clock::get, 2);
        var session = TestSessions.activeHostSession();
        String secondary = "guest-b";
        session.hostAcceptGuest(new CoopPlayerInfo(secondary, "B"), 2);
        session.hostAcceptHandshakeForPeer(secondary);
        session.peerRegistry().recordSeedLock(secondary, TestSessions.SEED, "seed-a", "fingerprint-a");
        service.setLocalSenderId(session.localPlayerId());
        service.startHost(freePort());
        try (var pump = new CoopNetPump(service, session, clock::get);
             var listener = ServerSocketChannel.open()) {
            listener.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            long previousGeneration = service.connectionGeneration() + 1L;
            try (var previousRemote = SocketChannel.open(listener.getLocalAddress());
                 var previousLocal = listener.accept()) {
                attach(service, 0, secondary, previousLocal, clock.get(), previousGeneration);
                assertTrue(service.dropActiveConnection("disposable secondary transport"));
            }

            try (var replacementRemote = replaced ? SocketChannel.open(listener.getLocalAddress()) : null;
                 var replacementLocal = replaced ? listener.accept() : null) {
                if (replaced) attach(service, 1, secondary, replacementLocal, clock.get(), previousGeneration + 1L);
                var observe = CoopNetPump.class.getDeclaredMethod("processPeerDisconnectEvents", long.class);
                observe.setAccessible(true);
                observe.invoke(pump, clock.get());

                var peer = session.peerRegistry().find(secondary).orElseThrow();
                var primary = session.peerRegistry().find("guest-player").orElseThrow();
                assertEquals(CoopPeerSessionRegistry.Status.CONNECTED, primary.status());
                assertEquals(replaced ? CoopPeerSessionRegistry.Status.CONNECTED
                        : CoopPeerSessionRegistry.Status.RECONNECTING, peer.status());
                assertEquals(!replaced, pump.peerReconnectGraceForTest().active(secondary, clock.get()));
                if (!replaced) assertEquals(previousGeneration,
                        pump.peerReconnectGraceForTest().find(secondary).orElseThrow().attachGeneration());
            }
        } finally {
            service.shutdown();
        }
    }

    private static void attach(CoopNetService service, int slot, String id, SocketChannel channel, long now, long generation) {
        var link = service.peerForTest(slot);
        link.attach(channel, InetAddress.getLoopbackAddress(), now, true, generation, false);
        link.learnSenderId(id);
        link.markProven();
    }

    private static int freePort() throws Exception {
        try (ServerSocketChannel socket = ServerSocketChannel.open()) {
            socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            return ((InetSocketAddress) socket.getLocalAddress()).getPort();
        }
    }
}
