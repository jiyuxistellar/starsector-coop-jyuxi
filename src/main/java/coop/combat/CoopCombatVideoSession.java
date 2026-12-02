package coop.combat;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Optional video negotiation and battle-scoped state; transport, capture and presentation are injected. */
final class CoopCombatVideoSession<V> {
    record Context(boolean sessionActive, String sessionId, String localPlayerId,
                   String remotePlayerId, boolean localBattleActive, String localBattleId,
                   boolean sawCombatFrame, boolean remoteBattleActive, String remoteBattleId) { }

    interface Transport {
        boolean connected();
        void control(String sessionId, long nowMillis, boolean enabled);
        void frame(String sessionId, long nowMillis, CoopCombatVideoFrame frame);
    }
    interface Capture extends AutoCloseable {
        boolean capture(String sessionId, String battleId, String playerId, long nowMillis);
        CoopCombatVideoFrame pollEncoded();
        void reset();
        @Override void close();
    }
    interface Presentation<V> {
        V currentScope();
        void install(V scope);
        void showBattle(String battleId);
        void offer(CoopCombatVideoFrame frame, long receivedAtMillis);
        void clear();
    }

    private static final long CONTROL_INTERVAL_MILLIS = 2000L;
    private static final long SEND_INTERVAL_MILLIS = 400L;
    private final BooleanSupplier enabled;
    private final LongSupplier clock;
    private final Transport transport;
    private final Capture capture;
    private final Presentation<V> presentation;
    private final Consumer<String> diagnostics;
    private boolean remoteEnabled;
    private Boolean lastAdvertised;
    private long nextControlAt, nextFrameAt, latestRemoteSequence, lastRemoteReceivedAt;
    private boolean viewInstalled, closed;
    private V viewScope;

    CoopCombatVideoSession(BooleanSupplier enabled, LongSupplier clock, Transport transport,
                          Capture capture, Presentation<V> presentation, Consumer<String> diagnostics) {
        this.enabled = Objects.requireNonNull(enabled);
        this.clock = Objects.requireNonNull(clock);
        this.transport = Objects.requireNonNull(transport);
        this.capture = Objects.requireNonNull(capture);
        this.presentation = Objects.requireNonNull(presentation);
        this.diagnostics = Objects.requireNonNull(diagnostics);
    }

    private boolean localEnabled() {
        try { return enabled.getAsBoolean(); }
        catch (RuntimeException | LinkageError ex) { return false; }
    }

    void updateControl(Context context, long nowMillis) {
        if (closed || !context.sessionActive() || !transport.connected()) return;
        boolean localEnabled = localEnabled();
        boolean changed = lastAdvertised == null ? localEnabled : lastAdvertised != localEnabled;
        // Disabled by default: only explicit opt-in and true-to-false changes announce anything.
        if (!changed && (!localEnabled || nowMillis < nextControlAt)) return;
        try {
            transport.control(context.sessionId(), nowMillis, localEnabled);
            lastAdvertised = localEnabled;
            nextControlAt = nowMillis + CONTROL_INTERVAL_MILLIS;
        } catch (RuntimeException | LinkageError ex) {
            diagnostics.accept("Video opt-in advertisement failed: " + ex.getMessage());
        }
    }

    void handleControl(Context context, String envelopeSession, String sender, BooleanSupplier decode) {
        if (closed || !context.sessionActive() || !context.sessionId().equals(envelopeSession)
                || !clean(sender).equals(clean(context.remotePlayerId()))) return;
        try {
            remoteEnabled = decode.getAsBoolean();
            if (!remoteEnabled) presentation.clear();
        } catch (RuntimeException ex) {
            diagnostics.accept("Rejected malformed video control: " + ex.getMessage());
        }
    }

    void handleFrame(Context context, String envelopeSession, String sender, Supplier<CoopCombatVideoFrame> decode) {
        if (closed || !context.sessionActive() || !context.sessionId().equals(envelopeSession)
                || !localEnabled() || !remoteEnabled || !context.remoteBattleActive()
                || context.localBattleActive()) return;
        try {
            CoopCombatVideoFrame frame = decode.get();
            String player = clean(sender);
            if (!player.equals(clean(context.remotePlayerId())) || !frame.playerId().equals(player)
                    || !frame.sessionId().equals(context.sessionId())
                    || !frame.battleId().equals(context.remoteBattleId()) || frame.sequence() <= latestRemoteSequence) return;
            latestRemoteSequence = frame.sequence();
            lastRemoteReceivedAt = Math.max(0L, clock.getAsLong());
            ensureViewInstalled(presentation.currentScope());
            presentation.showBattle(context.remoteBattleId());
            presentation.offer(frame, lastRemoteReceivedAt);
        } catch (RuntimeException | LinkageError ex) {
            diagnostics.accept("Discarded invalid optional video frame: " + ex.getMessage());
        }
    }

    void driveCapture(Context context, long nowMillis) {
        if (closed || !localEnabled() || !remoteEnabled || !context.localBattleActive() || !context.sawCombatFrame()
                || !transport.connected() || nowMillis < nextFrameAt) return;
        nextFrameAt = nowMillis + SEND_INTERVAL_MILLIS;
        capture.capture(context.sessionId(), context.localBattleId(), context.localPlayerId(), nowMillis);
        CoopCombatVideoFrame frame = capture.pollEncoded();
        if (frame != null) {
            try { transport.frame(context.sessionId(), nowMillis, frame); }
            catch (RuntimeException | LinkageError ex) {
                diagnostics.accept("Optional video frame dropped: " + ex.getMessage());
            }
        }
    }

    void ensureViewInstalled(V scope) {
        if (closed || scope == null || (viewInstalled && viewScope == scope)) return;
        presentation.install(scope);
        viewScope = scope;
        viewInstalled = true;
    }

    void updateView(Context context) {
        if (closed) return;
        if (context.remoteBattleActive() && !context.localBattleActive() && localEnabled() && remoteEnabled) {
            presentation.showBattle(context.remoteBattleId());
        } else presentation.clear();
    }

    void presentRemoteBattle(String battleId) {
        if (closed) return;
        ensureViewInstalled(presentation.currentScope());
        presentation.showBattle(battleId);
    }

    void resetRemoteSequence() { if (!closed) latestRemoteSequence = 0L; }
    void clearView() { if (!closed) presentation.clear(); }

    void reset() {
        if (closed) return;
        remoteEnabled = false;
        lastAdvertised = null;
        latestRemoteSequence = lastRemoteReceivedAt = nextFrameAt = 0L;
        // The control deadline and installed view identity intentionally survive an ordinary reset.
        capture.reset();
    }

    void close(boolean ownsPresentation) {
        if (closed) return;
        closed = true;
        try { capture.close(); }
        finally { if (ownsPresentation) presentation.clear(); }
    }

    private static String clean(String player) { return player == null ? "" : player.trim(); }
}
