package coop.net;

import coop.session.CoopPeerReconnectGraceRegistry;
import coop.session.CoopPeerRecoveryRuntime;
import coop.session.CoopPeerSessionRegistry;
import coop.session.CoopSessionState;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Applies secondary connection events to the room associated with their authenticated attachment. */
final class CoopPeerConnectionLifecycle {
    private final CoopNetService transport;
    private final CoopSessionState session;
    private final BooleanSupplier gameplayActive;
    private final CoopPeerRecoveryRuntime peerRecovery;

    CoopPeerConnectionLifecycle(CoopNetService transport, CoopSessionState session,
                                BooleanSupplier gameplayActive, long graceMillis) {
        this.transport = transport;
        this.session = session;
        this.gameplayActive = gameplayActive;
        this.peerRecovery = new CoopPeerRecoveryRuntime(graceMillis);
    }

    void observeDisconnects(Consumer<CoopPeerReconnectGraceRegistry.Window> disconnected) {
        for (var event : transport.drainPeerDisconnectEvents()) {
            if (transport.hasLaterProvenAttachment(event)) continue;
            var window = peerRecovery.disconnected(context(), event.playerId(), this::peer,
                    event.disconnectedAtMillis(), event.attachGeneration());
            if (window == null) continue;
            session.peerRegistry().markReconnecting(window.playerId());
            disconnected.accept(window);
        }
    }

    void expire(long now, Consumer<CoopPeerReconnectGraceRegistry.Window> expired) {
        peerRecovery.expire(this::context, now, this::peer, expired);
    }

    boolean provesTail(CoopMessages.Message message, long generation, LongSupplier now) {
        return peerRecovery.provesTail(context(), message.sessionId(), message.senderId(), generation, this::peer, now);
    }

    CoopPeerReconnectGraceRegistry registry() { return peerRecovery.registry(); }

    void clear() { peerRecovery.clear(); }

    private CoopPeerSessionRegistry.PeerSnapshot peer(String playerId) {
        return session.peerRegistry().find(playerId).orElse(null);
    }

    private CoopPeerRecoveryRuntime.Context context() {
        return new CoopPeerRecoveryRuntime.Context(transport.role() == CoopConnectionRole.HOST,
                gameplayActive.getAsBoolean(), session.independentGuestRecovery() ? null : session.remotePlayerId(),
                session.sessionId());
    }
}
