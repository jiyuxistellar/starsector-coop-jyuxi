package coop.launcher;

import java.util.Set;
import org.json.JSONObject;

/** Pure schema and freshness policy over an already-read native-game observation. */
final class BrowserObservationPolicy {
    private static final Set<String> CONNECTIONS = Set.of(
            "NONE", "WAITING", "CONNECTING", "HANDSHAKING", "LOBBY", "ACTIVE", "RECONNECTING", "REJECTED");
    private static final Set<String> ROLES = Set.of("NONE", "HOST", "GUEST");

    private BrowserObservationPolicy() { }

    /** Returns only known fields in a fresh object; never reads files, processes, clocks or globals. */
    static JSONObject evaluate(JSONObject data, long expectedPid, String expectedStartedAt, long now) throws Exception {
        JSONObject unknown = unknown();
        if (data == null || expectedPid < 1 || expectedStartedAt == null || expectedStartedAt.isBlank()
                || !integer(data.opt("apiVersion")) || ((Number)data.opt("apiVersion")).longValue() != 1
                || !integer(data.opt("pid")) || ((Number)data.opt("pid")).longValue() != expectedPid
                || !(data.opt("startedAt") instanceof String) || !expectedStartedAt.equals(data.opt("startedAt"))
                || !integer(data.opt("updatedAt")))
            return unknown.put("message", "游戏状态版本、字段类型或进程身份不匹配");

        long updated = ((Number)data.opt("updatedAt")).longValue();
        if (updated < 0 || updated > now + 1000 || now - updated > 5000)
            return unknown.put("message", "游戏状态尚未刷新或时间无效");
        if (!(data.opt("connectionStatus") instanceof String connection) || !CONNECTIONS.contains(connection)
                || !(data.opt("role") instanceof String role) || !ROLES.contains(role))
            return unknown.put("message", "游戏状态连接类型或角色无效");
        if (!data.has("players")) return unknown.put("message", "游戏状态缺少玩家数量字段");
        Object players = data.opt("players");
        if (players != JSONObject.NULL && (!integer(players) || ((Number)players).longValue() < 1 || ((Number)players).longValue() > 4))
            return unknown.put("message", "游戏状态玩家数量无效");
        return new JSONObject().put("verified", true).put("apiVersion", 1).put("pid", expectedPid)
                .put("startedAt", expectedStartedAt).put("updatedAt", updated).put("connectionStatus", connection)
                .put("role", role).put("players", players)
                .put("message", "来自当前游戏进程的实时观察；不代表跨平台联机验收完成");
    }

    static JSONObject unknown() throws Exception {
        return new JSONObject().put("verified", false).put("apiVersion", 1).put("players", JSONObject.NULL)
                .put("connectionStatus", "UNKNOWN").put("role", "UNKNOWN");
    }

    private static boolean integer(Object value) {
        return value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long;
    }
}
