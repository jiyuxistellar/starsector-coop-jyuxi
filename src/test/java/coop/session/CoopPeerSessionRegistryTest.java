package coop.session;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoopPeerSessionRegistryTest {
    @Test
    void supportsFourIndependentRemotePeerRecordsInStableJoinOrder() {
        CoopPeerSessionRegistry peers = new CoopPeerSessionRegistry(4);

        assertTrue(peers.register(new CoopPlayerInfo("p2", "Player 2")));
        assertTrue(peers.register(new CoopPlayerInfo("p3", "Player 3")));
        assertTrue(peers.register(new CoopPlayerInfo("p4", "Player 4")));
        assertTrue(peers.register(new CoopPlayerInfo("p5", "Player 5")));
        assertFalse(peers.register(new CoopPlayerInfo("p6", "Player 6")));

        assertEquals(4, peers.size());
        assertTrue(peers.isFull());
        assertEquals(List.of("p2", "p3", "p4", "p5"),
                peers.snapshot().stream().map(CoopPeerSessionRegistry.PeerSnapshot::playerId).toList());
    }

    @Test
    void handshakeAndSeedLockBelongToThePeerThatCompletedThem() {
        CoopPeerSessionRegistry peers = new CoopPeerSessionRegistry(4);
        peers.register(new CoopPlayerInfo("p2", "Player 2"));
        peers.register(new CoopPlayerInfo("p3", "Player 3"));

        peers.markHandshakeValidated("p2", "session-p2");
        peers.recordSeedLock("p2", 42L, "MN-42", "sector-a");
        peers.markHandshakeValidated("p3", "session-p3");

        CoopPeerSessionRegistry.PeerSnapshot p2 = peers.find("p2").orElseThrow();
        CoopPeerSessionRegistry.PeerSnapshot p3 = peers.find("p3").orElseThrow();
        assertTrue(p2.handshakeValidated());
        assertTrue(p2.seedLocked());
        assertEquals("session-p2", p2.sessionId());
        assertEquals(42L, p2.seedLong());
        assertEquals("sector-a", p2.sectorFingerprint());
        assertTrue(p3.handshakeValidated());
        assertFalse(p3.seedLocked(), "one peer's seed lock must not leak to another peer");
        assertEquals("session-p3", p3.sessionId());
        assertNotNull(p2.peerSessionId());
        assertNotNull(p3.peerSessionId());
        assertNotEquals(p2.peerSessionId(), p3.peerSessionId(),
                "peer leases must be independent even if all visitors share one campaign session");
    }

    @Test
    void newHandshakeSessionClearsOnlyThatPeersOldSeedLock() {
        CoopPeerSessionRegistry peers = new CoopPeerSessionRegistry(4);
        peers.register(new CoopPlayerInfo("p2", "Player 2"));
        peers.register(new CoopPlayerInfo("p3", "Player 3"));
        peers.markHandshakeValidated("p2", "old-session");
        peers.recordSeedLock("p2", 42L, "MN-42", "sector-a");
        peers.markHandshakeValidated("p3", "other-session");

        peers.markHandshakeValidated("p2", "new-session");

        assertFalse(peers.find("p2").orElseThrow().seedLocked());
        assertEquals("other-session", peers.find("p3").orElseThrow().sessionId());
        assertFalse(peers.find("p3").orElseThrow().seedLocked());
    }

    @Test
    void acceptedReconnectHandshakeRotatesOnlyThatPeersConnectionLease() {
        CoopPeerSessionRegistry peers = new CoopPeerSessionRegistry(4);
        peers.register(new CoopPlayerInfo("p2", "Player 2"));
        peers.register(new CoopPlayerInfo("p3", "Player 3"));
        peers.markHandshakeValidated("p2", "shared-campaign");
        peers.markHandshakeValidated("p3", "shared-campaign");
        String oldP2Lease = peers.peerSessionId("p2");
        String p3Lease = peers.peerSessionId("p3");

        peers.markReconnecting("p2");
        peers.markHandshakeValidated("p2", "shared-campaign");

        assertNotEquals(oldP2Lease, peers.peerSessionId("p2"));
        assertEquals(p3Lease, peers.peerSessionId("p3"), "one visitor reconnecting must not rotate another visitor's lease");
    }

    @Test
    void seedLockOfferIsNotReadyUntilThePeerAckArrives() {
        CoopPeerSessionRegistry peers = new CoopPeerSessionRegistry(4);
        peers.register(new CoopPlayerInfo("p2", "Player 2"));
        peers.markHandshakeValidated("p2", "session-shared");

        peers.recordSeedLockOffer("p2", 42L, "MN-42", "sector-a");
        CoopPeerSessionRegistry.PeerSnapshot offered = peers.find("p2").orElseThrow();
        assertTrue(offered.hasSeedLockOffer());
        assertFalse(offered.seedLocked(), "sending the lock must not count as peer readiness");

        assertTrue(peers.confirmSeedLock("p2"));
        assertTrue(peers.find("p2").orElseThrow().seedLocked());
    }

    @Test
    void retransmittingSameOfferPreservesConfirmationButDifferentOfferResetsIt() {
        CoopPeerSessionRegistry peers = new CoopPeerSessionRegistry(1);
        peers.register(new CoopPlayerInfo("p2", "Player 2"));
        peers.markHandshakeValidated("p2", "session-shared");
        peers.recordSeedLock("p2", 42L, "MN-42", "sector-a");

        peers.recordSeedLockOffer("p2", 42L, "MN-42", "sector-a");
        assertTrue(peers.find("p2").orElseThrow().seedLocked(),
                "a retransmitted identical offer must not demote an already accepted peer");

        peers.recordSeedLockOffer("p2", 43L, "MN-43", "sector-b");
        assertFalse(peers.find("p2").orElseThrow().seedLocked(),
                "a changed offer must require a fresh ACK");
    }

    @Test
    void reconnectKeepsPeerStateAndDoesNotConsumeAnotherSlot() {
        CoopPeerSessionRegistry peers = new CoopPeerSessionRegistry(1);
        peers.register(new CoopPlayerInfo("p2", "Old Name"));
        peers.markHandshakeValidated("p2", "session-p2");
        peers.recordSeedLock("p2", 42L, "MN-42", "sector-a");
        assertTrue(peers.markDisconnected("p2"));

        assertTrue(peers.register(new CoopPlayerInfo("p2", "New Name")));

        CoopPeerSessionRegistry.PeerSnapshot p2 = peers.find("p2").orElseThrow();
        assertEquals(1, peers.size());
        assertEquals("New Name", p2.name());
        assertEquals(CoopPeerSessionRegistry.Status.CONNECTED, p2.status());
        assertTrue(p2.handshakeValidated());
        assertTrue(p2.seedLocked());
    }

    @Test
    void reconnectAndDisconnectStatesAreIndependent() {
        CoopPeerSessionRegistry peers = new CoopPeerSessionRegistry(4);
        peers.register(new CoopPlayerInfo("p2", "Player 2"));
        peers.register(new CoopPlayerInfo("p3", "Player 3"));

        assertTrue(peers.markReconnecting("p2"));
        assertTrue(peers.markDisconnected("p3"));

        assertEquals(CoopPeerSessionRegistry.Status.RECONNECTING,
                peers.find("p2").orElseThrow().status());
        assertEquals(CoopPeerSessionRegistry.Status.DISCONNECTED,
                peers.find("p3").orElseThrow().status());
        assertEquals(0, peers.connectedCount());
        assertEquals(2, peers.size(), "disconnected players reserve their slot until removed");
    }

    @Test
    void expiredPeerCanBeRemovedAndItsSlotReused() {
        CoopPeerSessionRegistry peers = new CoopPeerSessionRegistry(1);
        peers.register(new CoopPlayerInfo("p2", "Player 2"));
        peers.markDisconnected("p2");

        assertTrue(peers.remove("p2"));
        assertTrue(peers.register(new CoopPlayerInfo("p3", "Player 3")));
        assertFalse(peers.remove("unknown"));
    }

    @Test
    void seedLockCannotBeRecordedBeforeHandshake() {
        CoopPeerSessionRegistry peers = new CoopPeerSessionRegistry(1);
        peers.register(new CoopPlayerInfo("p2", "Player 2"));

        assertThrows(IllegalStateException.class,
                () -> peers.recordSeedLock("p2", 42L, "MN-42", "sector-a"));
    }

    @Test
    void snapshotsAreImmutableAndUnknownPeersAreRejectedForTransitions() {
        CoopPeerSessionRegistry peers = new CoopPeerSessionRegistry(1);
        peers.register(new CoopPlayerInfo("p2", "Player 2"));

        assertThrows(UnsupportedOperationException.class,
                () -> peers.snapshot().add(new CoopPeerSessionRegistry.PeerSnapshot(
                        "p3", "Player 3", CoopPeerSessionRegistry.Status.CONNECTED,
                        false, null, null, null, null, null, false)));
        assertThrows(IllegalArgumentException.class,
                () -> peers.markHandshakeValidated("missing", "session"));
        assertThrows(IllegalArgumentException.class,
                () -> new CoopPeerSessionRegistry(5));
    }
}
