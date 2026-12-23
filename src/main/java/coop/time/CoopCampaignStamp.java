package coop.time;

import com.fs.starfarer.api.campaign.CampaignClockAPI;

/** RC8 uses signed calendar milliseconds. Cycle 206 predates the Unix epoch.
 * An uninitialized MonthlyReport has a zero stamp. Never use an absolute value
 * or the computer's wall clock for campaign deadlines or report ordering. */
public final class CoopCampaignStamp {
    private CoopCampaignStamp() {}

    public static boolean valid(long value) {
        return value != 0 && value != -1 && value != Long.MIN_VALUE && value != Long.MAX_VALUE;
    }

    public static boolean integral(Number value) {
        return (value instanceof Long || value instanceof Integer) && valid(value.longValue());
    }

    public static boolean seen(CampaignClockAPI clock, long value) {
        if (clock == null || !valid(value)) return false;
        long now = clock.getTimestamp();
        if (!valid(now) || value > now) return false;
        float age = clock.getElapsedDaysSince(value);
        return Float.isFinite(age) && age >= 0f;
    }
}
