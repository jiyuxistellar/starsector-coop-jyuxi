package coop.launcher;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;

/** Pure observation policy: explicit process identity/time and no process, filesystem or wall-clock use. */
public final class BrowserObservationPolicyTest {
    private static final long PID = 42;
    private static final String STARTED = "2026-11-11T00:00:00Z";
    private static final long NOW = 1_800_000_000_000L;
    private static int assertions;

    private static void check(boolean ok, String reason) {
        assertions++;
        if (!ok) throw new AssertionError(reason);
    }

    private static JSONObject sample() throws Exception {
        return new JSONObject().put("apiVersion", 1).put("pid", PID).put("startedAt", STARTED)
                .put("updatedAt", NOW).put("connectionStatus", "ACTIVE").put("role", "HOST").put("players", 3);
    }

    private static JSONObject evaluate(JSONObject data) throws Exception {
        return BrowserObservationPolicy.evaluate(data, PID, STARTED, NOW);
    }

    private static void rejected(JSONObject result, String reason) throws Exception {
        check(!result.getBoolean("verified") && result.isNull("players"), reason + " cannot claim a verified count");
        check(result.getString("connectionStatus").equals("UNKNOWN") && result.getString("role").equals("UNKNOWN"),
                reason + " does not pass through unverified connection fields");
        check(!result.getString("message").isBlank() && !result.has("pid") && !result.has("startedAt") && !result.has("updatedAt"),
                reason + " explains rejection without advertising a verified process or timestamp");
    }

    private static void knownSchemaAndUnknownCountRemainUsable() throws Exception {
        JSONObject valid = evaluate(sample());
        check(valid.getBoolean("verified") && valid.getLong("pid") == PID && valid.getString("startedAt").equals(STARTED),
                "matching explicit identity and fresh schema are accepted");
        check(valid.getLong("updatedAt") == NOW && valid.getInt("players") == 3,
                "verified output retains exact observed timestamp and player count");
        for (String connection : List.of("NONE", "WAITING", "CONNECTING", "HANDSHAKING", "LOBBY", "ACTIVE", "RECONNECTING", "REJECTED"))
            check(evaluate(sample().put("connectionStatus", connection)).getString("connectionStatus").equals(connection),
                    "existing connection vocabulary remains accepted");
        for (String role : List.of("NONE", "HOST", "GUEST")) {
            for (Object players : List.of(JSONObject.NULL, 1, 2, 3, 4)) {
                JSONObject result = evaluate(sample().put("role", role).put("players", players));
                check(result.getBoolean("verified") && result.getString("role").equals(role)
                        && (players == JSONObject.NULL ? result.isNull("players") : result.getInt("players") == (Integer)players),
                        "known role and bounded or explicitly unknown player count remain unchanged");
            }
        }
        check(evaluate(sample().put("apiVersion", (byte)1).put("pid", (short)PID).put("players", (byte)1)).getBoolean("verified"),
                "existing byte/short/integer/long integer acceptance is retained");
    }

    private static void exactFreshnessBoundariesUseOnlyPassedTime() throws Exception {
        check(evaluate(sample().put("updatedAt", NOW - 5000)).getBoolean("verified"), "exactly five-second-old heartbeat is accepted");
        rejected(evaluate(sample().put("updatedAt", NOW - 5001)), "heartbeat one millisecond beyond maximum age");
        check(evaluate(sample().put("updatedAt", NOW + 1000)).getBoolean("verified"), "exactly one-second future clock allowance is accepted");
        rejected(evaluate(sample().put("updatedAt", NOW + 1001)), "heartbeat beyond future clock allowance");
        rejected(evaluate(sample().put("updatedAt", -1L)), "negative heartbeat timestamp");
        JSONObject same = sample();
        check(BrowserObservationPolicy.evaluate(same, PID, STARTED, NOW + 5000).getBoolean("verified"),
                "explicit caller time controls the policy independently of host wall time");
        rejected(BrowserObservationPolicy.evaluate(same, PID, STARTED, NOW + 5001), "same observation evaluated after its expiry");
    }

    private static void processContextAndNumericTypesAreStrict() throws Exception {
        rejected(BrowserObservationPolicy.evaluate(sample(), PID + 1, STARTED, NOW), "wrong expected process id");
        rejected(BrowserObservationPolicy.evaluate(sample(), PID, "different-start", NOW), "reused PID with different process start");
        rejected(BrowserObservationPolicy.evaluate(sample().put("pid", 0), 0, STARTED, NOW), "invalid expected process context");
        rejected(BrowserObservationPolicy.evaluate(sample().put("startedAt", ""), PID, "", NOW), "empty process start context");
        rejected(BrowserObservationPolicy.evaluate(sample(), PID, null, NOW), "missing expected process start");
        rejected(BrowserObservationPolicy.evaluate(null, PID, STARTED, NOW), "missing observation");
        for (String key : List.of("apiVersion", "pid", "updatedAt")) {
            rejected(evaluate(sample().put(key, "1")), "numeric field encoded as string");
            rejected(evaluate(sample().put(key, true)), "numeric field encoded as boolean");
            rejected(evaluate(sample().put(key, JSONObject.NULL)), "numeric field explicitly null");
        }
        rejected(evaluate(sample().put("apiVersion", 1.0)), "floating-point schema version");
        rejected(evaluate(sample().put("apiVersion", 2)), "unknown schema version");
        rejected(evaluate(sample().put("pid", (double)PID)), "floating-point process id");
        rejected(evaluate(sample().put("pid", PID + 1)), "mismatched process id in observation");
        rejected(evaluate(sample().put("updatedAt", (double)NOW)), "floating-point heartbeat timestamp");
        rejected(evaluate(sample().put("startedAt", 123)), "process start encoded as numeric value");
        for (String required : List.of("apiVersion", "pid", "startedAt", "updatedAt", "connectionStatus", "role", "players")) {
            JSONObject missing = sample(); missing.remove(required);
            rejected(evaluate(missing), "missing required observation field");
        }
    }

    private static void roleAndCountRejectionsNeverBecomeSuccess() throws Exception {
        for (Object invalid : List.of("administrator", 1, true, JSONObject.NULL))
            rejected(evaluate(sample().put("role", invalid)), "invalid observation role");
        for (Object invalid : List.of("invented-success", 1, true, JSONObject.NULL))
            rejected(evaluate(sample().put("connectionStatus", invalid)), "invalid connection state");
        for (Object invalid : List.of(-1, 0, 5, "3", 3.0, true))
            rejected(evaluate(sample().put("players", invalid)), "invalid player count");
    }

    private static void policySanitizesWithoutMutatingOrSharingResults() throws Exception {
        JSONObject input = sample().put("password", "observation-fixture-secret").put("csrf", "observation-fixture-token")
                .put("html", "<script>fixture-only</script>").put("message", "untrusted-source-message")
                .put("extra", new JSONObject().put("nested", "must-not-pass-through"));
        String before = input.toString();
        JSONObject first = evaluate(input), second = evaluate(input);
        check(input.toString().equals(before), "evaluation never mutates the caller's JSONObject");
        check(first.toString().equals(second.toString()) && first != second, "same explicit inputs produce independent equal outputs");
        Set<String> fields = new HashSet<>();
        var keys = first.keys();
        while (keys.hasNext()) fields.add(String.valueOf(keys.next()));
        check(fields.equals(Set.of("verified", "apiVersion", "pid", "startedAt", "updatedAt", "connectionStatus", "role", "players", "message")),
                "only the bounded public observation schema is emitted");
        check(!first.toString().contains("observation-fixture-secret") && !first.toString().contains("observation-fixture-token")
                && !first.toString().contains("<script>") && !first.toString().contains("untrusted-source-message")
                && !first.toString().contains("must-not-pass-through"), "extra secrets, source messages and markup never pass through");
        first.put("role", "altered-by-consumer").put("extra", new JSONObject().put("consumer", true));
        check(input.toString().equals(before) && second.getString("role").equals("HOST") && !second.has("extra"),
                "mutating one response cannot change the input or another response");
        JSONObject stale = sample().put("updatedAt", NOW - 5001).put("password", "stale-fixture-secret");
        String staleBefore = stale.toString();
        JSONObject rejected = evaluate(stale);
        check(stale.toString().equals(staleBefore) && !rejected.toString().contains("stale-fixture-secret"),
                "rejection also preserves input and strips unrelated fields");
        JSONObject unknown = BrowserObservationPolicy.unknown();
        unknown.put("players", 4);
        check(BrowserObservationPolicy.unknown().isNull("players"), "unknown responses never share a mutable singleton");
    }

    public static void main(String[] args) throws Exception {
        knownSchemaAndUnknownCountRemainUsable();
        exactFreshnessBoundariesUseOnlyPassedTime();
        processContextAndNumericTypesAreStrict();
        roleAndCountRejectionsNeverBecomeSuccess();
        policySanitizesWithoutMutatingOrSharingResults();
        System.out.println("PASS " + assertions + " assertions (pure observation schema/freshness policy; explicit context and time)");
    }
}
