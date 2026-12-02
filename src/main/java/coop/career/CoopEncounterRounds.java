package coop.career;

import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import java.util.*;

/** Campaign-thread journal. Only the successful native or relayed COMMIT supplies a roster. */
public final class CoopEncounterRounds {
    private static final String KEY = "coop.career.rounds.v1";
    private static final String DEFEATS = "coop.career.roundDefeats.v1";
    private static final String CASUALTIES = "coop.career.roundCasualties.v1";
    private static final int MAX_MEMBER_IDS = 512;
    private static final int MAX_DEFEATS = 32768;
    /** A fleet can require one entry in the existing 64-entry reliable wing-loss outbox. */
    public static final int MAX_SUPPORTING_FLEETS = 64;

    /** Pre-settlement victory fact. The room host supplies the campaign timestamp. */
    public record Defeat(String round, String authority, String target, long campaignTimestamp,
                         boolean returnSettled) {}
    public record Casualties(String round, String authority, String target, long campaignTimestamp,
                             boolean returnSettled, Set<String> memberIds) {
        public Casualties {
            memberIds = Set.copyOf(memberIds);
        }
    }

    public record Round(String encounter, String id, String parent, String initiator, String authority,
                        Set<String> players, Set<String> targets) {
        public Round {
            players = Set.copyOf(players);
            targets = Set.copyOf(targets);
        }
    }

    private CoopEncounterRounds() {}

    private static Map<String, String> records(Map<String, Object> data) {
        return table(data, KEY);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> table(Map<String, Object> data, String key) {
        return (Map<String, String>) data.computeIfAbsent(key, k -> new LinkedHashMap<String, String>());
    }

    public static Round get(Map<String, Object> data, String round) {
        if (data == null || round == null || !data.containsKey(KEY)) return null;
        String raw = records(data).get(round);
        if (raw == null) return null;
        var row = CoopJson.parseObject(raw);
        return new Round((String)row.get("encounter"), round, (String)row.get("parent"),
                (String)row.get("initiator"), (String)row.get("authority"),
                strings(row.get("players")), strings(row.get("targets")));
    }

    private static Set<String> strings(Object value) {
        Set<String> result = new LinkedHashSet<>();
        for (Object item : (List<?>)value) result.add((String)item);
        return Set.copyOf(result);
    }

    public static Round seal(Map<String, Object> data, String id, String parent, String initiator,
                             String authority, Set<String> players, Collection<String> targets) {
        if (id == null || id.isBlank() || initiator == null || initiator.isBlank() || authority == null
                || !players.contains(authority) || players.size() > 4 || players.stream().anyMatch(String::isBlank))
            throw new IllegalArgumentException("invalid committed battle");
        Round existing = get(data, id);
        if (existing != null) return existing;
        Round prior = get(data, parent);
        String root = prior == null ? (parent.isEmpty() ? id : parent) : prior.encounter();
        Round row = new Round(root, id, parent, prior == null ? initiator : prior.initiator(), authority,
                players, new LinkedHashSet<>(targets));
        storeRound(data, row);
        return row;
    }

    /** Called by the room host when the authority's first active frame identifies the original supporting enemy. */
    public static boolean includePursuitWing(Map<String, Object> data, String roundId, String authority,
                                            String primary, String wing) {
        return wing != null && includePursuitWings(data, roundId, authority, primary, Set.of(wing));
    }

    public static boolean includePursuitWings(Map<String, Object> data, String roundId, String authority,
                                             String primary, Set<String> supporting) {
        var old = get(data, roundId);
        if (old == null || !old.authority().equals(authority) || !old.initiator().equals(authority)
                || primary == null || supporting.isEmpty() || supporting.size() > MAX_SUPPORTING_FLEETS || supporting.contains(primary)
                || supporting.stream().anyMatch(id -> id == null || id.isBlank() || id.length() > 512)) return false;
        var targets = new LinkedHashSet<>(supporting);
        targets.add(primary);
        if (old.targets().equals(targets)) return true;
        if (!old.targets().equals(Set.of(primary)) || defeat(data, roundId, primary) != null
                || casualties(data, roundId, primary) != null) return false;
        storeRound(data, new Round(old.encounter(), old.id(), old.parent(), old.initiator(), old.authority(), old.players(), targets));
        return true;
    }

    private static void storeRound(Map<String, Object> data, Round row) {
        records(data).put(row.id(), CoopNexCommandLedger.json(Map.of("encounter", row.encounter(),
                "parent", row.parent(), "initiator", row.initiator(), "authority", row.authority(),
                "players", new ArrayList<>(new TreeSet<>(row.players())),
                "targets", new ArrayList<>(new TreeSet<>(row.targets())))));
    }

    public static Defeat defeat(Map<String, Object> data, String round, String target) {
        if (data == null || !data.containsKey(DEFEATS)) return null;
        String raw = table(data, DEFEATS).get(defeatKey(round, target));
        if (raw == null) return null;
        var row = CoopJson.parseObject(raw);
        return new Defeat(round, (String) row.get("authority"), target,
                ((Number) row.get("timestamp")).longValue(), ((Number) row.get("returned")).intValue() == 1);
    }

    public static Defeat confirmDefeat(Map<String, Object> data, String roundId, String authority,
                                      String target, long timestamp) {
        var round = get(data, roundId);
        if (round == null || !round.authority().equals(authority) || !round.targets().contains(target)) return null;
        var first = defeat(data, roundId, target);
        if (first != null) return first;
        if (table(data, DEFEATS).size() >= MAX_DEFEATS) throw new IllegalStateException("round defeat journal full");
        var proof = new Defeat(roundId, authority, target, timestamp, false);
        storeDefeat(data, proof);
        return proof;
    }

    public static Defeat settleDefeatReturn(Map<String, Object> data, String round, String authority, String target) {
        var proof = defeat(data, round, target);
        if (proof == null || !proof.authority().equals(authority)) return null;
        if (proof.returnSettled()) return proof;
        var settled = new Defeat(round, authority, target, proof.campaignTimestamp(), true);
        storeDefeat(data, settled);
        return settled;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, String>> casualtyIndex(Map<String, Object> data, boolean create) {
        if (data == null) return Map.of();
        if (!create && !data.containsKey(CASUALTIES)) return Map.of();
        return (Map<String, Map<String, String>>) data.computeIfAbsent(CASUALTIES,
                key -> new LinkedHashMap<String, Map<String, String>>());
    }

    public static Casualties casualties(Map<String, Object> data, String round, String target) {
        if (round == null || target == null) return null;
        String raw = casualtyIndex(data, false).getOrDefault(target, Map.of()).get(round);
        return raw == null ? null : readCasualties(round, target, raw);
    }

    public static List<Casualties> casualtiesForTarget(Map<String, Object> data, String target) {
        if (target == null || target.isBlank()) return List.of();
        return casualtyIndex(data, false).getOrDefault(target, Map.of()).entrySet().stream()
                .map(entry -> readCasualties(entry.getKey(), target, entry.getValue())).toList();
    }

    private static Casualties readCasualties(String round, String target, String raw) {
        var row = CoopJson.parseObject(raw);
        return new Casualties(round, (String) row.get("authority"), target,
                ((Number) row.get("timestamp")).longValue(), ((Number) row.get("returned")).intValue() == 1,
                strings(row.get("members")));
    }

    public static Casualties confirmCasualties(Map<String, Object> data, String roundId, String authority,
                                               String target, long timestamp, Set<String> memberIds) {
        var round = get(data, roundId);
        if (round == null || !round.authority().equals(authority) || !round.targets().contains(target)) return null;
        var first = casualties(data, roundId, target);
        if (first != null) return first;
        if (memberIds.isEmpty() || memberIds.size() > MAX_MEMBER_IDS
                || memberIds.stream().anyMatch(id -> id == null || id.isBlank() || id.length() > 256)) return null;
        var index = casualtyIndex(data, true);
        if (index.getOrDefault(target, Map.of()).size() >= 512
                || !index.containsKey(target) && index.size() >= MAX_DEFEATS)
            throw new IllegalStateException("round casualty journal full");
        var proof = new Casualties(roundId, authority, target, timestamp, false, memberIds);
        storeCasualties(data, proof);
        CoopRoundCommissionEligibility.confirmVictory(data, round, proof);
        return proof;
    }

    public static Casualties settleCasualtyReturn(Map<String, Object> data, String round, String authority,
                                                  String target) {
        var proof = casualties(data, round, target);
        if (proof == null || !proof.authority().equals(authority)) return null;
        CoopCommissionBattleRewards.queue(data, proof);
        if (proof.returnSettled()) return proof;
        var settled = new Casualties(round, authority, target, proof.campaignTimestamp(), true, proof.memberIds());
        storeCasualties(data, settled);
        return settled;
    }

    private static void storeCasualties(Map<String, Object> data, Casualties proof) {
        casualtyIndex(data, true).computeIfAbsent(proof.target(), key -> new LinkedHashMap<>())
                .put(proof.round(), CoopNexCommandLedger.json(Map.of(
                "authority", proof.authority(), "timestamp", proof.campaignTimestamp(), "returned", proof.returnSettled() ? 1 : 0,
                "members", new ArrayList<>(new TreeSet<>(proof.memberIds())))));
    }

    private static String defeatKey(String round, String target) {
        return CoopNexCommandLedger.json(List.of(round, target));
    }

    private static void storeDefeat(Map<String, Object> data, Defeat proof) {
        table(data, DEFEATS).put(defeatKey(proof.round(), proof.target()), CoopNexCommandLedger.json(Map.of(
                "authority", proof.authority(), "timestamp", proof.campaignTimestamp(), "returned", proof.returnSettled() ? 1 : 0)));
    }
}
