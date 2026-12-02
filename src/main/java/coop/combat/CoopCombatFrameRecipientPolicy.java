package coop.combat;

import coop.session.CoopPeerSessionRegistry;

import java.util.List;
import java.util.Objects;

/**
 * Pure admission policy for host-to-guest authority-frame unicast recipients.
 *
 * <p>This policy does not enable multi-guest runtime mode by itself. It ensures that once the
 * transport has independently authenticated several peers, only peers in the canonical campaign
 * session whose own handshake and seed lock are complete receive authoritative combat frames.
 * Callers must still unicast to each returned {@code playerId}; never fall back to broadcast when a
 * selected peer's channel disappears.
 */
public final class CoopCombatFrameRecipientPolicy {
    private CoopCombatFrameRecipientPolicy() { }

    public static List<CoopPeerSessionRegistry.PeerSnapshot> readyRecipients(
            CoopPeerSessionRegistry registry, String canonicalSessionId) {
        Objects.requireNonNull(registry, "registry");
        String sessionId = requireText(canonicalSessionId, "canonicalSessionId");
        return registry.snapshot().stream()
                .filter(peer -> peer.status() == CoopPeerSessionRegistry.Status.CONNECTED)
                .filter(CoopPeerSessionRegistry.PeerSnapshot::handshakeValidated)
                .filter(CoopPeerSessionRegistry.PeerSnapshot::seedLocked)
                .filter(peer -> sessionId.equals(peer.sessionId()))
                .filter(peer -> peer.peerSessionId() != null && !peer.peerSessionId().isBlank())
                .toList();
    }

    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field);
        String text = value.trim();
        if (text.isEmpty()) throw new IllegalArgumentException(field + " must not be blank");
        return text;
    }
}
