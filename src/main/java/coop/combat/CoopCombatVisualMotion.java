package coop.combat;

/** Bounded visual error correction for isolated guest ships; never a damage or input authority. */
final class CoopCombatVisualMotion {
    static final long CORRECTION_MILLIS = 80;
    static final long RESET_GAP_MILLIS = 250;
    static final float SNAP_DISTANCE = 64f;
    record Pose(float x, float y, float facing) { }
    private CoopCombatAuthorityFrame.EntityState previous;
    private long tick, receivedAt, correctionAt, lastSample;
    private float errorX, errorY, errorAngle;
    private boolean smoothing;

    Pose sample(CoopCombatAuthorityFrame.EntityState state, long nextTick, long nextReceivedAt,
                long now, boolean allowSmoothing) {
        Pose target = target(state, nextReceivedAt, now);
        boolean usable = allowSmoothing && nextReceivedAt >= 0 && now >= nextReceivedAt && state.alive();
        if (previous == null || tick != nextTick || !state.entityId().equals(previous.entityId())
                || usable != smoothing || now < lastSample) {
            Pose before = previous == null ? null : corrected(now);
            boolean continuous = usable && smoothing && previous != null && previous.alive()
                    && state.entityId().equals(previous.entityId()) && state.kind() == previous.kind()
                    && state.ownerPlayerId().equals(previous.ownerPlayerId())
                    && nextTick > tick && nextReceivedAt >= receivedAt
                    && nextReceivedAt - receivedAt <= RESET_GAP_MILLIS
                    && now >= lastSample && now - lastSample <= RESET_GAP_MILLIS
                    && now - nextReceivedAt <= RESET_GAP_MILLIS;
            errorX = errorY = errorAngle = 0;
            if (continuous) {
                float dx = before.x() - target.x(), dy = before.y() - target.y();
                if (Math.hypot(dx, dy) <= SNAP_DISTANCE) {
                    errorX = dx; errorY = dy;
                    float angle = shortest(target.facing(), before.facing());
                    if (Math.abs(angle) <= 90f) errorAngle = angle;
                }
            }
            previous = state; tick = nextTick; receivedAt = nextReceivedAt;
            correctionAt = now; smoothing = usable;
        }
        lastSample = now;
        return corrected(now);
    }

    private Pose corrected(long now) {
        Pose base = target(previous, receivedAt, now);
        float remaining = smoothing ? Math.max(0f, 1f - Math.max(0L, now - correctionAt) / (float) CORRECTION_MILLIS) : 0;
        return new Pose(base.x() + errorX * remaining, base.y() + errorY * remaining,
                normalize(base.facing() + errorAngle * remaining));
    }

    static Pose target(CoopCombatAuthorityFrame.EntityState state, long receivedAt, long now) {
        float dt = receivedAt < 0 ? 0f : Math.min(100L, Math.max(0L, now - receivedAt)) / 1000f;
        return new Pose(state.x() + state.velocityX() * dt, state.y() + state.velocityY() * dt,
                normalize(state.facing() + state.angularVelocity() * dt));
    }
    private static float shortest(float from, float to) { return ((to - from + 540f) % 360f) - 180f; }
    private static float normalize(float angle) { float n = angle % 360f; return n < 0 ? n + 360f : n; }
}
