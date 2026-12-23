package coop.career;

import java.util.Map;

final class SalvageReservations {
    private static final long GRACE_MILLIS = 120_000L;

    private SalvageReservations() {}

    static long expiresAt(long now) {
        return now + GRACE_MILLIS;
    }

    static boolean expired(Map<String, Object> row, long now) {
        return "HELD".equals(row.get("state")) && row.get("until") instanceof Number until
                && now >= until.longValue();
    }
}
