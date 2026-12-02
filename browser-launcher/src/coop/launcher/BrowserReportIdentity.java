package coop.launcher;

import java.time.Instant;
import java.time.ZoneId;
import coop.diagnostics.CoopReportNames;
import java.util.Locale;
import org.json.JSONObject;

/** Pure, bounded identity and basename policy for diagnostics saved by the local bridge. */
final class BrowserReportIdentity {
    record Role(String role, String source, boolean liveVerified) {
        String prefix() { return switch(role) { case "HOST" -> "H-host"; case "GUEST" -> "G-guest"; default -> "U-unknown"; }; }
    }
    private BrowserReportIdentity() { }

    static Role role(JSONObject observed, JSONObject lastLaunch, JSONObject options, String expectedRoot) {
        String live = knownRole(observed.optString("role", ""));
        if (Boolean.TRUE.equals(observed.opt("verified")) && !live.equals("UNKNOWN"))
            return new Role(live, "live-game-observation", true);
        String launched = knownRole(lastLaunch.optString("role", ""));
        if (!launched.equals("UNKNOWN") && expectedRoot.equals(lastLaunch.optString("root", ""))
                && integer(lastLaunch.opt("pid")) && ((Number)lastLaunch.opt("pid")).longValue() > 0)
            return new Role(launched, "last-bridge-launch", false);
        return savedRole(options);
    }

    static Role savedRole(JSONObject options) {
        Object rawHost=options.opt(CoopLauncherConfig.CONNECT_HOST);
        if(rawHost!=null && rawHost!=JSONObject.NULL && !(rawHost instanceof String))return new Role("UNKNOWN","unknown",false);
        for(String key:new String[]{CoopLauncherConfig.HOST_PORT,CoopLauncherConfig.CONNECT_PORT}) {
            Object value=options.opt(key);
            if(value!=null && value!=JSONObject.NULL && !(value instanceof String) && !integer(value))return new Role("UNKNOWN","unknown",false);
        }
        String hostPort = options.optString(CoopLauncherConfig.HOST_PORT, "").trim();
        String guestHost = options.optString(CoopLauncherConfig.CONNECT_HOST, "").trim();
        String guestPort = options.optString(CoopLauncherConfig.CONNECT_PORT, "").trim();
        if (!hostPort.isEmpty() && guestHost.isEmpty() && port(hostPort))
            return new Role("HOST", "saved-launch-configuration", false);
        if (hostPort.isEmpty() && !guestHost.isEmpty() && (guestPort.isEmpty() || port(guestPort)))
            return new Role("GUEST", "saved-launch-configuration", false);
        return new Role("UNKNOWN", "unknown", false);
    }

    private static boolean port(String value) {
        try { int port = Integer.parseInt(value); return port > 0 && port <= 65535; }
        catch (NumberFormatException ignored) { return false; }
    }
    private static boolean integer(Object value) {
        return value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long;
    }
    private static String knownRole(String value) {
        return value.equals("HOST") || value.equals("GUEST") ? value : "UNKNOWN";
    }
    static String version(String value) {
        return value != null && value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}") ? value : "unknown";
    }
    static String filename(Role role, String coreVersion, long now, ZoneId zone, String unique) {
        return CoopReportNames.filename(role.role(),coreVersion,Instant.ofEpochMilli(now),zone,unique);
    }
    static boolean allowedFilename(String name) {
        return name != null && name.length() <= 160 && (name.matches("coop-browser-diagnostics-[a-f0-9-]{36}\\.zip")
                || name.matches("(?:H-host|G-guest|U-unknown)_[0-9]{8}-[0-9]{6}-[0-9]{3}_v[A-Za-z0-9][A-Za-z0-9._-]{0,63}_[a-f0-9]{8,32}\\.zip"));
    }
}
