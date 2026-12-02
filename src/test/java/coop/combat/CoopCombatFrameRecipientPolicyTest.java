package coop.combat;

import coop.session.CoopPeerSessionRegistry;
import coop.session.CoopPlayerInfo;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CoopCombatFrameRecipientPolicyTest {
    @Test
    void fourReadyVisitorsReceiveIndependentlyAddressedAuthorityFrames() {
        CoopPeerSessionRegistry peers = new CoopPeerSessionRegistry(4);
        for (int i = 1; i <= 4; i++) {
            String id = "guest-" + i;
            assertTrue(peers.register(new CoopPlayerInfo(id, "Guest " + i)));
            peers.markHandshakeValidated(id, "campaign-session");
            peers.recordSeedLock(id, 42L, "seed", "fingerprint");
        }

        List<String> recipients = CoopCombatFrameRecipientPolicy.readyRecipients(peers, "campaign-session")
                .stream().map(CoopPeerSessionRegistry.PeerSnapshot::playerId).toList();
        List<String> leases = CoopCombatFrameRecipientPolicy.readyRecipients(peers, "campaign-session")
                .stream().map(CoopPeerSessionRegistry.PeerSnapshot::peerSessionId).toList();

        assertEquals(List.of("guest-1", "guest-2", "guest-3", "guest-4"), recipients);
        assertEquals(4, leases.stream().distinct().count(), "peer connection leases must never be shared");
    }

    @Test
    void authorityFramesExcludeUnhandshakenUnseedlockedStaleAndDisconnectedVisitors() {
        CoopPeerSessionRegistry peers = new CoopPeerSessionRegistry(4);
        for (int i = 1; i <= 4; i++) {
            String id = "guest-" + i;
            peers.register(new CoopPlayerInfo(id, "Guest " + i));
            peers.markHandshakeValidated(id, i == 3 ? "other-session" : "campaign-session");
            if (i != 2) peers.recordSeedLock(id, 42L, "seed", "fingerprint");
        }
        peers.markDisconnected("guest-4");

        List<String> recipients = CoopCombatFrameRecipientPolicy.readyRecipients(peers, "campaign-session")
                .stream().map(CoopPeerSessionRegistry.PeerSnapshot::playerId).toList();

        assertEquals(List.of("guest-1"), recipients);
    }

    @Test
    void recipientPolicyRejectsBlankCanonicalSession() {
        assertThrows(IllegalArgumentException.class,
                () -> CoopCombatFrameRecipientPolicy.readyRecipients(new CoopPeerSessionRegistry(4), " "));
    }
}
