package coop.combat;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Bounded receive-time interpolation buffer for remote combat entities (Phase 34B).
 *
 * <p>This is a presentation helper, not a combat authority. It deliberately smooths only remote
 * visual transforms. Local player input stays immediate; damage, collisions, projectiles and hit
 * validation must be decided by the authoritative combat path and must never be inferred from an
 * interpolated render position.
 *
 * <p>Frames must belong to one session, logical battle and authenticated source player. They are
 * latest-wins by sequence; delayed/reordered frames are dropped. Sampling renders slightly behind
 * receipt time to absorb jitter. Extrapolation is velocity-based and strictly bounded; after that
 * the entity is marked stale and held still instead of drifting indefinitely.
 */
public final class CoopCombatInterpolationBuffer {

    public static final int DEFAULT_CAPACITY = 8;
    public static final long DEFAULT_INTERPOLATION_DELAY_MILLIS = 150L;
    public static final long MIN_INTERPOLATION_DELAY_MILLIS = 50L;
    public static final long MAX_INTERPOLATION_DELAY_MILLIS = 500L;
    public static final long DEFAULT_MAX_EXTRAPOLATION_MILLIS = 100L;

    public record RenderedEntity(String wireEntityId, String sourcePlayerId,
                                 CoopSharedCombatFrame.EntityState state,
                                 boolean extrapolated, boolean stale) {
        public RenderedEntity {
            Objects.requireNonNull(wireEntityId, "wireEntityId");
            Objects.requireNonNull(sourcePlayerId, "sourcePlayerId");
            Objects.requireNonNull(state, "state");
        }
    }

    public record RenderedFrame(long renderAtMillis, long sourceFrameSequence,
                                boolean stale, Map<String, RenderedEntity> entities) {
        public RenderedFrame {
            entities = Collections.unmodifiableMap(new LinkedHashMap<>(entities == null ? Map.of() : entities));
        }
    }

    private record ReceivedFrame(CoopSharedCombatFrame frame, long receivedAtMillis) { }

    private final String sessionId;
    private final String battleId;
    private final String expectedSourcePlayerId;
    private final long interpolationDelayMillis;
    private final long maxExtrapolationMillis;
    private final int capacity;
    private final ArrayDeque<ReceivedFrame> frames = new ArrayDeque<>();

    public CoopCombatInterpolationBuffer(String sessionId, String battleId, String expectedSourcePlayerId) {
        this(sessionId, battleId, expectedSourcePlayerId,
                DEFAULT_INTERPOLATION_DELAY_MILLIS, DEFAULT_MAX_EXTRAPOLATION_MILLIS, DEFAULT_CAPACITY);
    }

    public CoopCombatInterpolationBuffer(String sessionId, String battleId, String expectedSourcePlayerId,
                                         long interpolationDelayMillis, long maxExtrapolationMillis,
                                         int capacity) {
        this.sessionId = requireText(sessionId, "sessionId");
        this.battleId = requireText(battleId, "battleId");
        this.expectedSourcePlayerId = requireText(expectedSourcePlayerId, "expectedSourcePlayerId");
        if (interpolationDelayMillis < MIN_INTERPOLATION_DELAY_MILLIS
                || interpolationDelayMillis > MAX_INTERPOLATION_DELAY_MILLIS) {
            throw new IllegalArgumentException("interpolation delay out of safe bounds: " + interpolationDelayMillis);
        }
        if (maxExtrapolationMillis < 0L || maxExtrapolationMillis > 250L) {
            throw new IllegalArgumentException("max extrapolation out of safe bounds: " + maxExtrapolationMillis);
        }
        if (capacity < 2 || capacity > 32) {
            throw new IllegalArgumentException("buffer capacity must be 2..32");
        }
        this.interpolationDelayMillis = interpolationDelayMillis;
        this.maxExtrapolationMillis = maxExtrapolationMillis;
        this.capacity = capacity;
    }

    /** Recommended buffer delay from the measured link. The local player's own input is not delayed. */
    public static long recommendedDelayMillis(long p95RttMillis, long jitterMillis) {
        long rtt = Math.max(0L, p95RttMillis);
        long jitter = Math.max(0L, jitterMillis);
        long candidate;
        try {
            candidate = Math.addExact(rtt / 2L, Math.multiplyExact(jitter, 2L));
        } catch (ArithmeticException overflow) {
            candidate = MAX_INTERPOLATION_DELAY_MILLIS;
        }
        return Math.max(MIN_INTERPOLATION_DELAY_MILLIS,
                Math.min(MAX_INTERPOLATION_DELAY_MILLIS, candidate));
    }

    /** Returns false for an unauthenticated, wrong-battle, stale or reordered frame. */
    public synchronized boolean offer(CoopSharedCombatFrame frame, String authenticatedSenderId,
                                      long receivedAtMillis) {
        Objects.requireNonNull(frame, "frame");
        if (receivedAtMillis < 0L || !frame.belongsTo(sessionId, battleId, authenticatedSenderId)
                || !expectedSourcePlayerId.equals(authenticatedSenderId)) {
            return false;
        }
        ReceivedFrame newest = frames.peekLast();
        if (newest != null) {
            if (receivedAtMillis < newest.receivedAtMillis()
                    || frame.frameSequence() <= newest.frame().frameSequence()
                    || frame.simulationMillis() < newest.frame().simulationMillis()) {
                return false;
            }
        }
        frames.addLast(new ReceivedFrame(frame, receivedAtMillis));
        while (frames.size() > capacity) {
            frames.removeFirst();
        }
        return true;
    }

    public synchronized int size() { return frames.size(); }

    public synchronized void clear() { frames.clear(); }

    /** Samples a render-time snapshot. Empty means no validated state has arrived yet. */
    public synchronized RenderedFrame sample(long nowMillis) {
        if (nowMillis < 0L) {
            throw new IllegalArgumentException("nowMillis must be non-negative");
        }
        if (frames.isEmpty()) {
            return new RenderedFrame(Math.max(0L, nowMillis - interpolationDelayMillis), -1L, true, Map.of());
        }
        long renderAt = Math.max(0L, nowMillis - interpolationDelayMillis);
        List<ReceivedFrame> list = new ArrayList<>(frames);
        ReceivedFrame first = list.get(0);
        if (renderAt <= first.receivedAtMillis()) {
            return renderExact(first, renderAt, false, false);
        }
        for (int i = 1; i < list.size(); i++) {
            ReceivedFrame right = list.get(i);
            if (renderAt <= right.receivedAtMillis()) {
                ReceivedFrame left = list.get(i - 1);
                double alpha = ratio(renderAt, left.receivedAtMillis(), right.receivedAtMillis());
                return interpolate(left, right, renderAt, alpha);
            }
        }
        ReceivedFrame latest = list.get(list.size() - 1);
        long beyondLatest = renderAt - latest.receivedAtMillis();
        boolean canExtrapolate = beyondLatest > 0L && beyondLatest <= maxExtrapolationMillis;
        boolean stale = beyondLatest > maxExtrapolationMillis;
        return renderExact(latest, renderAt, canExtrapolate, stale);
    }

    private RenderedFrame renderExact(ReceivedFrame received, long renderAt,
                                      boolean extrapolate, boolean stale) {
        Map<String, RenderedEntity> out = new LinkedHashMap<>();
        long delta = extrapolate ? Math.max(0L, renderAt - received.receivedAtMillis()) : 0L;
        double seconds = delta / 1000.0;
        for (CoopSharedCombatFrame.EntityState state : received.frame().entities()) {
            CoopSharedCombatFrame.EntityState rendered = extrapolate ? move(state, seconds) : state;
            String key = state.wireEntityId(received.frame().sourcePlayerId());
            out.put(key, new RenderedEntity(key, received.frame().sourcePlayerId(), rendered,
                    extrapolate, stale));
        }
        return new RenderedFrame(renderAt, received.frame().frameSequence(), stale, out);
    }

    private RenderedFrame interpolate(ReceivedFrame left, ReceivedFrame right,
                                      long renderAt, double alpha) {
        Map<String, CoopSharedCombatFrame.EntityState> a = byWireKey(left.frame());
        Map<String, CoopSharedCombatFrame.EntityState> b = byWireKey(right.frame());
        Map<String, RenderedEntity> out = new LinkedHashMap<>();
        for (Map.Entry<String, CoopSharedCombatFrame.EntityState> entry : b.entrySet()) {
            String key = entry.getKey();
            CoopSharedCombatFrame.EntityState newer = entry.getValue();
            CoopSharedCombatFrame.EntityState older = a.get(key);
            CoopSharedCombatFrame.EntityState rendered = older == null
                    ? newer : interpolateState(older, newer, alpha);
            out.put(key, new RenderedEntity(key, right.frame().sourcePlayerId(), rendered, false, false));
        }
        // Preserve entities that disappeared in the newer sample until the render cursor reaches it.
        if (alpha < 1.0) {
            for (Map.Entry<String, CoopSharedCombatFrame.EntityState> entry : a.entrySet()) {
                if (!b.containsKey(entry.getKey())) {
                    out.put(entry.getKey(), new RenderedEntity(entry.getKey(), left.frame().sourcePlayerId(),
                            entry.getValue(), false, false));
                }
            }
        }
        return new RenderedFrame(renderAt, right.frame().frameSequence(), false, out);
    }

    private static Map<String, CoopSharedCombatFrame.EntityState> byWireKey(CoopSharedCombatFrame frame) {
        Map<String, CoopSharedCombatFrame.EntityState> out = new LinkedHashMap<>();
        for (CoopSharedCombatFrame.EntityState state : frame.entities()) {
            out.put(state.wireEntityId(frame.sourcePlayerId()), state);
        }
        return out;
    }

    private static CoopSharedCombatFrame.EntityState interpolateState(
            CoopSharedCombatFrame.EntityState a, CoopSharedCombatFrame.EntityState b, double t) {
        // Metadata and discrete life state move at the later sample; transforms interpolate only for display.
        CoopSharedCombatFrame.EntityState discrete = t >= 1.0 ? b : a;
        return new CoopSharedCombatFrame.EntityState(
                discrete.localEntityId(), discrete.kind(), discrete.side(), discrete.specId(), discrete.displayName(),
                lerp(a.x(), b.x(), t), lerp(a.y(), b.y(), t),
                lerp(a.velocityX(), b.velocityX(), t), lerp(a.velocityY(), b.velocityY(), t),
                angleLerp(a.facing(), b.facing(), t), lerp(a.angularVelocity(), b.angularVelocity(), t),
                lerp(a.hullFraction(), b.hullFraction(), t), lerp(a.fluxLevel(), b.fluxLevel(), t),
                discrete.shieldPresent(), discrete.shieldActive(), discrete.shieldType(),
                discrete.shieldFacing(), discrete.shieldRadius(), discrete.shieldArc(), discrete.alive());
    }

    private static CoopSharedCombatFrame.EntityState move(CoopSharedCombatFrame.EntityState state,
                                                           double seconds) {
        return new CoopSharedCombatFrame.EntityState(state.localEntityId(), state.kind(), state.side(),
                state.specId(), state.displayName(),
                (float) (state.x() + state.velocityX() * seconds),
                (float) (state.y() + state.velocityY() * seconds),
                state.velocityX(), state.velocityY(),
                normalizeAngle(state.facing() + state.angularVelocity() * (float) seconds),
                state.angularVelocity(), state.hullFraction(), state.fluxLevel(),
                state.shieldPresent(), state.shieldActive(), state.shieldType(),
                state.shieldFacing(), state.shieldRadius(), state.shieldArc(), state.alive());
    }

    private static double ratio(long value, long start, long end) {
        if (end <= start) return 1.0;
        return Math.max(0.0, Math.min(1.0, (double) (value - start) / (double) (end - start)));
    }

    private static float lerp(float a, float b, double t) {
        return (float) (a + (b - a) * t);
    }

    /** Shortest-path interpolation so 359 degrees -> 1 degree moves through 0, not 180. */
    static float angleLerp(float from, float to, double t) {
        float delta = ((to - from + 540f) % 360f) - 180f;
        return normalizeAngle(from + delta * (float) t);
    }

    private static float normalizeAngle(float angle) {
        float value = angle % 360f;
        return value < 0f ? value + 360f : value;
    }

    private static String requireText(String value, String name) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value.trim();
    }
}
