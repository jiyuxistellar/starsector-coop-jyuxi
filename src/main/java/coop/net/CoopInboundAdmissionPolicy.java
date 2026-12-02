package coop.net;

import coop.session.CoopPeerSessionRegistry;

/** Pure admission decisions. A refused reliable event must never enter the receipt ledger. */
final class CoopInboundAdmissionPolicy {
    enum GraceDecision { DISPATCH, APPLY_PROVEN_TAIL, DISCARD_PROVEN_TAIL, BUFFER_RELIABLE, DROP_UNPROVEN }

    record ReliableEvidence(CoopConnectionRole role, boolean gameplayActive, String canonicalSession,
            String envelopeSession, String hostId, String senderId, boolean preDropProven,
            boolean liveSenderAuthenticated, int peerCount, String primaryPlayerId,
            CoopPeerSessionRegistry.PeerSnapshot peer) { }

    private CoopInboundAdmissionPolicy() { }

    static GraceDecision duringGrace(boolean graceActive, boolean allowedControl,
            boolean preDropProven, boolean survivesDrop, boolean reliable) {
        if (!graceActive || allowedControl) return GraceDecision.DISPATCH;
        if (preDropProven) return survivesDrop ? GraceDecision.APPLY_PROVEN_TAIL : GraceDecision.DISCARD_PROVEN_TAIL;
        return reliable ? GraceDecision.BUFFER_RELIABLE : GraceDecision.DROP_UNPROVEN;
    }

    static boolean admitsReliable(ReliableEvidence e) {
        if (!e.gameplayActive() || e.canonicalSession() == null
                || !e.canonicalSession().equals(e.envelopeSession())) return false;
        if (e.role() == CoopConnectionRole.GUEST) {
            return e.hostId() != null && !e.hostId().isBlank()
                    && (e.senderId() == null || e.senderId().isBlank() || e.hostId().equals(e.senderId()));
        }
        if (e.role() != CoopConnectionRole.HOST) return false;
        if (!e.preDropProven()) return e.liveSenderAuthenticated();
        String sender = e.senderId();
        if (sender == null || sender.isBlank()) {
            if (e.peerCount() != 1) return false;
            sender = e.primaryPlayerId();
        }
        if (sender == null || sender.isBlank()) return false;
        var peer = e.peer();
        return peer != null
                && (peer.status() == CoopPeerSessionRegistry.Status.CONNECTED
                    || peer.status() == CoopPeerSessionRegistry.Status.RECONNECTING)
                && peer.handshakeValidated() && peer.seedLocked()
                && e.canonicalSession().equals(peer.sessionId());
    }
}
