package coop.diagnostics;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Objects;

/** Pure report basename policy shared by the in-game and standalone desktop exporters. */
public final class CoopReportNames {
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.ROOT);

    private CoopReportNames() { }

    public static String role(String value) {
        if (value == null) return "unknown";
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "host", "h-host" -> "host";
            case "guest", "g-guest" -> "guest";
            default -> "unknown";
        };
    }

    public static String filename(String role, String version, Instant at, ZoneId zone,
                                  String unique) {
        Objects.requireNonNull(at, "at");
        Objects.requireNonNull(zone, "zone");
        if (unique == null || !unique.matches("[a-f0-9]{8,32}"))
            throw new IllegalArgumentException("Invalid diagnostic report identifier");
        String normalized = role(role);
        String prefix = switch (normalized) {
            case "host" -> "H-host";
            case "guest" -> "G-guest";
            default -> "U-unknown";
        };
        String safeVersion = version != null && version.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
                ? version : "unknown";
        return prefix + "_" + STAMP.format(at.atZone(zone)) + "_v" + safeVersion + "_" + unique + ".zip";
    }
}
