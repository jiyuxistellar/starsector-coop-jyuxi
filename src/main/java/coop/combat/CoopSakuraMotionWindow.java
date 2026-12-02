package coop.combat;

/** A short correction allowance after an unusually late accepted authority frame. */
final class CoopSakuraMotionWindow {
    private long previous = -1, started = -1;
    private double cadence;
    private float allowance;

    void reset() {
        previous = started = -1;
        cadence = allowance = 0;
    }

    void observe(long at) {
        if (at < 0 || (previous >= 0 && at < previous)) {
            reset();
            return;
        }
        if (at == previous) return;
        long gap = previous < 0 ? 0 : at - previous;
        previous = at;
        if (gap == 0) return;
        if (gap >= CoopCombatStreamHealth.STALL_MILLIS) {
            reset();
            previous = at;
            return;
        }
        if (cadence > 0 && gap > Math.max(90, 2 * cadence)) {
            allowance = (float)Math.min(0.12, (gap - cadence) / 1000);
            started = at;
        }
        cadence = cadence == 0 ? gap : cadence + 0.125 * (gap - cadence);
    }

    float seconds(long now) {
        if (started < 0 || now < started || now - started >= 250) return 0;
        return allowance * (1 - (now - started) / 250f);
    }
}
