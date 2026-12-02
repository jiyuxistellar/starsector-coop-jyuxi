package coop.career;

import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Freezes the career contract of each participant when the room host confirms native casualties. */
public final class CoopRoundCommissionEligibility {
    private static final String ACTIVE = "coop.career.commissions.v1";
    private static final String HISTORY = "coop.career.commissionHistory.v1";
    private static final String VICTORIES = "commissionVictoryContracts";

    private CoopRoundCommissionEligibility() { }

    public record Contract(String id, String player, String faction, long started, Long ended) { }

    public record Victory(String round, String authority, String target, long timestamp, Map<String, Contract> contracts) {
        public Victory {
            contracts = Map.copyOf(contracts);
        }
    }

    /** Read-only history lookup. Archived legacy records lacking an owner remain unassigned. */
    public static Contract activeAt(Map<String, Object> data, String player, long timestamp) {
        if (data == null || player == null || player.isBlank()) return null;
        var current = current(data, player, timestamp);
        if (current != null) return current;
        Contract found = null;
        for (var raw : table(data, HISTORY).values()) {
            if (!(raw instanceof String row)) continue;
            var contract = parse(player, row, true);
            if (contract == null || contract.started > timestamp || timestamp >= contract.ended) continue;
            if (found != null) return null;
            found = contract;
        }
        return found;
    }

    /** Reads the exact casualty confirmation. Later commission commands cannot amend this view. */
    public static Victory atVictory(Map<String, Object> data, String round, String target) {
        if (data == null || round == null || target == null) return null;
        var raw = table(data, "coop.career." + VICTORIES + ".v1").get(key(round, target));
        if (!(raw instanceof String json)) return null;
        var entry = CoopJson.parseObject(json);
        var active = new TreeMap<String, Contract>();
        for (var item : (List<?>) entry.get("contracts")) {
            var contract = CoopNexCommandLedger.map(item);
            String player = (String) contract.get("player");
            active.put(player, new Contract((String) contract.get("id"), player, (String) contract.get("faction"),
                    ((Number) contract.get("started")).longValue(), null));
        }
        return new Victory(round, (String) entry.get("authority"), target,
                ((Number) entry.get("timestamp")).longValue(), active);
    }

    static void confirmVictory(Map<String, Object> data, CoopEncounterRounds.Round round,
                               CoopEncounterRounds.Casualties proof) {
        var contracts = new ArrayList<Map<String, Object>>();
        for (var player : round.players().stream().sorted().toList()) {
            // The confirmation and commission commands run on the same host campaign thread.
            // Only this exact active state resolves a change occurring at the same campaign timestamp.
            var contract = current(data, player, proof.campaignTimestamp());
            if (contract != null) contracts.add(Map.of("id", contract.id, "player", player,
                    "faction", contract.faction, "started", contract.started));
        }
        CareerBoard.table(data, VICTORIES).putIfAbsent(key(round.id(), proof.target()),
                CoopNexCommandLedger.json(Map.of("authority", round.authority(), "timestamp", proof.campaignTimestamp(),
                        "contracts", contracts)));
    }

    private static Contract current(Map<String, Object> data, String player, long timestamp) {
        if (!(table(data, ACTIVE).get(player) instanceof String raw)) return null;
        var contract = parse(player, raw, false);
        return contract == null || contract.started > timestamp ? null : contract;
    }

    private static Contract parse(String player, String raw, boolean archive) {
        Map<String, Object> row;
        try {
            row = CoopJson.parseObject(raw);
        } catch (IllegalArgumentException invalidRecord) {
            return null;
        }
        var owner = row.get("player");
        if ((archive || owner != null) && !Objects.equals(owner, player)) return null;
        if (!(row.get("id") instanceof String id) || id.isBlank()
                || !(row.get("faction") instanceof String faction) || faction.isBlank()
                || !(row.get("started") instanceof Number started)) return null;
        Long end = null;
        if (archive) {
            if (!(row.get("ended") instanceof Number ended) || ended.longValue() < started.longValue()) return null;
            end = ended.longValue();
        } else if (row.containsKey("ended")) {
            return null;
        }
        return new Contract(id, player, faction, started.longValue(), end);
    }

    private static Map<?, ?> table(Map<String, Object> data, String key) {
        return data.get(key) instanceof Map<?, ?> rows ? rows : Map.of();
    }

    private static String key(String round, String target) {
        return CoopNexCommandLedger.json(List.of(round, target));
    }
}
