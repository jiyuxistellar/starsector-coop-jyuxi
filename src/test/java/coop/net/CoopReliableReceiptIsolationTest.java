package coop.net;

import coop.session.CoopPlayerInfo;
import coop.testing.OwnedState;
import coop.testing.TestSessions;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One host and two distinct guest delivery ledgers, both carrying the same sequence. */
class CoopReliableReceiptIsolationTest {
    private static final String A = "guest-player";
    private static final String B = "guest-b";
    private static final long NOW = 10_000L;
    private static final long SEQ = 50L;

    @Test
    void onlyTheProvenCurrentSocketForTheMatchingSessionCanSettleItsReceipt() throws Exception {
        try (var rig = new Rig()) {
            rig.attach(1, B, 2L, false);
            for (int slot = 0; slot < 2; slot++) {
                var event = CoopMessages.worldDelta(rig.sessionId, SEQ, NOW, "target", "CONSUME", true, "", "host-player");
                var peer = rig.service.peerForTest(slot);
                peer.setPendingWrite(java.nio.ByteBuffer.wrap(new byte[]{1}), event);
                peer.clearPendingWrite();
                assertEquals(1, rig.service.peerForTest(slot).unackedCount());
            }
            rig.deliverAck(rig.sessionId, 2L);
            assertEquals(1, rig.service.peerForTest(1).unackedCount());

            rig.service.peerForTest(1).markProven();
            rig.deliverAck(rig.sessionId, 1L);
            rig.deliverAck("earlier-session", 2L);
            assertEquals(1, rig.service.peerForTest(1).unackedCount());

            rig.deliverAck(rig.sessionId, 2L);
            assertEquals(0, rig.service.peerForTest(1).unackedCount());
            assertEquals(1, rig.service.peerForTest(0).unackedCount());
        }
    }

    @Test
    void aReceiptForAnAbsentGuestIsNeverQueuedForTheOtherGuest() throws Exception {
        try (var rig = new Rig()) {
            assertTrue(rig.service.isPeerConnected(A));
            var tail = CoopMessages.worldDelta(rig.sessionId, SEQ, NOW, "secondary-target", "CONSUME",
                    true, "", B).withSenderId(B);
            OwnedState.invokeChecked(rig.pump, "dispatchInbound",
                    new Class<?>[]{CoopMessages.Message.class, boolean.class, long.class, Boolean.class},
                    tail, true, 2L, null);
            flush(rig.pump);
            assertEquals(1, rig.pump.appliedReliableSeqCount(B));
            assertTrue(rig.queuedAcks(0).isEmpty());

            rig.attach(1, B, 3L, true);
            OwnedState.invokeChecked(rig.pump, "dispatchOneInbound",
                    new Class<?>[]{CoopMessages.Message.class, long.class}, tail, 3L);
            flush(rig.pump);
            assertEquals(1, rig.pump.reliableDuplicatesDropped());
            assertEquals(List.of(List.of(SEQ)), rig.queuedAcks(1));
            assertTrue(rig.queuedAcks(0).isEmpty());
        }
    }

    private static void flush(CoopNetPump pump) throws Exception {
        OwnedState.invokeChecked(pump, "flushReliableAcks", new Class<?>[0]);
    }

    private static final class Rig implements AutoCloseable {
        private final CoopNetService service = new CoopNetService(() -> NOW, 2);
        private final ServerSocketChannel listener;
        private final SocketChannel[] remotes = new SocketChannel[2];
        private final String sessionId;
        private final CoopNetPump pump;

        Rig() throws Exception {
            var session = TestSessions.activeHostSession();
            session.hostAcceptGuest(new CoopPlayerInfo(B, "B"), 2);
            session.hostAcceptHandshakeForPeer(B);
            session.peerRegistry().recordSeedLock(B, TestSessions.SEED, "seed-a", "fingerprint-a");
            sessionId = session.sessionId();
            service.setLocalSenderId(session.localPlayerId());
            var address = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
            try (var port = ServerSocketChannel.open()) {
                port.bind(address);
                int number = ((InetSocketAddress) port.getLocalAddress()).getPort();
                port.close();
                service.startHost(number);
            }
            listener = ServerSocketChannel.open().bind(address);
            attach(0, A, 1L, true);
            pump = new CoopNetPump(service, session, () -> NOW);
        }

        void attach(int slot, String id, long generation, boolean proven) throws Exception {
            remotes[slot] = SocketChannel.open(listener.getLocalAddress());
            var link = service.peerForTest(slot);
            link.attach(listener.accept(), InetAddress.getLoopbackAddress(), NOW, true, generation, false);
            link.learnSenderId(id);
            if (proven) link.markProven();
        }

        void deliverAck(String receiptSession, long generation) throws Exception {
            var receipt = CoopMessages.reliableAck(receiptSession, 70L, NOW, List.of(SEQ)).withSenderId(B);
            OwnedState.invokeChecked(pump, "dispatchOneInbound",
                    new Class<?>[]{CoopMessages.Message.class, long.class}, receipt, generation);
        }

        List<List<Long>> queuedAcks(int slot) {
            return service.peerForTest(slot).outbound().stream()
                    .filter(message -> message.type() == CoopMessages.Type.RELIABLE_ACK)
                    .map(CoopMessages::parseReliableAckSeqs).toList();
        }

        @Override public void close() throws Exception {
            pump.close();
            service.shutdown();
            for (var remote : remotes) if (remote != null) remote.close();
            listener.close();
        }
    }
}
