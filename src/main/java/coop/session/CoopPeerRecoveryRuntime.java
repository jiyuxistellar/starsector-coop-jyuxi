package coop.session;

import java.util.Objects;
import java.util.function.Function;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.LongSupplier;

/** Secondary-peer recovery admission, expiration and proved-tail rules; primary recovery stays separate. */
public final class CoopPeerRecoveryRuntime {
    public record Context(boolean host, boolean gameplayActive, String primaryPlayerId, String sessionId) { }
    private final CoopPeerReconnectGraceRegistry registry;

    public CoopPeerRecoveryRuntime(long graceMillis) { registry = new CoopPeerReconnectGraceRegistry(graceMillis); }
    public CoopPeerReconnectGraceRegistry registry() { return registry; }
    public void clear() { registry.clear(); }

    public CoopPeerReconnectGraceRegistry.Window disconnected(Context context, String playerId,
            Function<String, CoopPeerSessionRegistry.PeerSnapshot> peers, long disconnectedAt, long generation) {
        if (!context.host() || playerId.isEmpty() || playerId.equals(context.primaryPlayerId())
                || !context.gameplayActive()) return null;
        var peer = peers.apply(playerId);
        if (peer == null
                || peer.status() != CoopPeerSessionRegistry.Status.CONNECTED
                || !peer.handshakeValidated() || !peer.seedLocked() || context.sessionId() == null
                || !context.sessionId().equals(peer.sessionId())
                || peer.peerSessionId() == null || peer.peerSessionId().isBlank()) return null;
        return registry.begin(playerId, context.sessionId(), peer.peerSessionId(), disconnectedAt, generation).orElse(null);
    }

    public void expire(Supplier<Context> contexts, long now,
            Function<String, CoopPeerSessionRegistry.PeerSnapshot> peers,
            Consumer<CoopPeerReconnectGraceRegistry.Window> onExpired) {
        for (var window : registry.expire(now)) {
            Context context = contexts.get();
            if (!context.host() || window.playerId().equals(context.primaryPlayerId())
                    || !Objects.equals(window.sessionId(), context.sessionId())) continue;
            var peer = peers.apply(window.playerId());
            if (peer != null && peer.status() == CoopPeerSessionRegistry.Status.RECONNECTING
                    && Objects.equals(peer.sessionId(), window.sessionId())
                    && Objects.equals(peer.peerSessionId(), window.peerSessionId())) onExpired.accept(window);
        }
    }

    public boolean provesTail(Context context, String envelopeSession, String playerId, long generation,
            Function<String, CoopPeerSessionRegistry.PeerSnapshot> peers, LongSupplier now) {
        if (!context.host() || playerId == null || playerId.isBlank() || context.sessionId() == null
                || !context.sessionId().equals(envelopeSession)) return false;
        var peer = peers.apply(playerId);
        var window = registry.find(playerId).orElse(null);
        return peer != null && window != null && peer.status() == CoopPeerSessionRegistry.Status.RECONNECTING
                && peer.handshakeValidated() && peer.seedLocked()
                && context.sessionId().equals(peer.sessionId()) && context.sessionId().equals(window.sessionId())
                && Objects.equals(peer.peerSessionId(), window.peerSessionId())
                && window.attachGeneration() == generation && window.remainingMillis(now.getAsLong()) > 0L;
    }
}
