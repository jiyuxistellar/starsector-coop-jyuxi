package coop.career;

import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import coop.net.CoopNetStartupConfig;
import java.util.*;

/** Campaign-thread journal. Only the successful native or relayed COMMIT supplies a roster. */
public final class CoopEncounterRounds {
    private static final String KEY = "coop.career.rounds.v1";
    private static final String DEFEATS = "coop.career.roundDefeats.v1";
    private static final String CASUALTIES = "coop.career.roundCasualties.v1";
    private static final String RETURN_OUTCOMES = "coop.career.encounterReturnOutcomes.v1";
    /** A fleet can require one entry in the existing 64-entry reliable wing-loss outbox. */
    public static final int MAX_SUPPORTING_FLEETS = 128;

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

    public static void recordReturnOutcome(Map<String, Object> data, String id, String authority, boolean victory) {
        var round = get(data, id);
        if (round == null || !round.authority().equals(authority)) {
            coop.presence.Flight.log("BATTLE","RETURN_RESULT","CHECK","SKIP",round==null?"NO_ROUND":"OTHER_AUTHORITY","",id,authority,"");return;}
        var previous=table(data, RETURN_OUTCOMES).putIfAbsent(id, victory ? "WIN" : "LOSS");
        coop.presence.Flight.log("BATTLE","RETURN_RESULT","WRITE","INFO",previous==null?"FIRST":"EXISTING","",id,authority,"","prior",coop.presence.Flight.code(previous),"outcome",victory?"WIN":"LOSS");
    }

    public static boolean confirmedReturn(Map<String,Object> data,String id,String authority,boolean victory) {
        var round=get(data,id);
        return round!=null && round.authority().equals(authority)
                && (victory?returnedVictorious(data,id):returnedDefeated(data,id));
    }

    static boolean returnedVictorious(Map<String, Object> data, String id) {
        return data.get(RETURN_OUTCOMES) instanceof Map<?, ?> receipts && "WIN".equals(receipts.get(id));
    }

    static boolean returnedDefeated(Map<String, Object> data, String id) {
        return data.get(RETURN_OUTCOMES) instanceof Map<?, ?> receipts && "LOSS".equals(receipts.get(id));
    }

    private static Set<String> strings(Object value) {
        Set<String> result = new LinkedHashSet<>();
        for (Object item : (List<?>)value) result.add((String)item);
        return Set.copyOf(result);
    }

    public static Round seal(Map<String, Object> data, String id, String parent, String initiator,
                             String authority, Set<String> players, Collection<String> targets) {
        if (id == null || id.isBlank() || initiator == null || initiator.isBlank() || authority == null
                || !players.contains(authority) || players.size() > CoopNetStartupConfig.MAX_BATTLE_PARTICIPANTS
                || players.stream().anyMatch(String::isBlank))
            throw new IllegalArgumentException("invalid committed battle");
        Round existing = get(data, id);
        if (existing != null) {
            coop.presence.Flight.log("BATTLE","ROUND_SEAL","READ","SKIP","EXISTING",existing.encounter(),id,existing.authority(),"");return existing;}
        Round prior = get(data, parent);
        String root = prior == null ? (parent.isEmpty() ? id : parent) : prior.encounter();
        Round row = new Round(root, id, parent, prior == null ? initiator : prior.initiator(), authority,
                players, new LinkedHashSet<>(targets));
        storeRound(data, row);
        if(coop.presence.Flight.on()){
            coop.presence.Flight.log("BATTLE","ROUND_SEAL","WRITE","OK",prior==null?"FIRST":"CHILD",root,id,authority,"","prior",coop.presence.Flight.hash("round",parent));
            for(String target:row.targets())coop.presence.Flight.log("BATTLE","ROUND_OPPONENT","WRITE","INFO","SEALED",target,id,authority,"");
        }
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

    static List<Defeat> settledDefeats(Map<String,Object> data,String target) {
        if (data==null || target==null || target.isBlank() || !data.containsKey(DEFEATS)) return List.of();
        String suffix=","+CoopNexCommandLedger.json(List.of(target)).substring(1);
        return table(data,DEFEATS).keySet().stream().filter(key -> key.endsWith(suffix)).map(key -> {
            var pair=(List<?>)CoopJson.parse(key);
            return defeat(data,(String)pair.get(0),target);
        }).filter(fact -> fact!=null && fact.returnSettled()).toList();
    }

    public static Defeat confirmDefeat(Map<String, Object> data, String roundId, String authority,
                                      String target, long timestamp) {
        var round = get(data, roundId);
        if (round == null || !round.authority().equals(authority) || !round.targets().contains(target)) return null;
        var first = defeat(data, roundId, target);
        if (first != null) return first;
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
        if (memberIds.isEmpty()
                || memberIds.stream().anyMatch(id -> id == null || id.isBlank() || id.length() > 256)) return null;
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
        CoopRegionalBounties.queue(data, proof);
        CoopCommerceRetaliation.settle(data, proof);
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
