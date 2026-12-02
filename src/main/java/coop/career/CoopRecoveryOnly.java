package coop.career;

import coop.compat.CoopNexCommandLedger;
import coop.combat.CoopBattleIdentity;
import coop.combat.CoopEncounterTargetHolds;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** An original initiator's last open native stage. The saved row grants no items or native actions. */
public final class CoopRecoveryOnly {
    private static final String KEY = "coop.career.closedBattleFollowup.v1";
    private static final String JOURNAL = "coop.career.closedBattleFollowups.v2";
    private static final int LIMIT = 256;

    private CoopRecoveryOnly() {}

    public record Stage(String session, String host, String player, String scene) {
        private boolean valid() {
            return validId(session) && validId(host) && validId(player) && validId(scene) && !host.equals(player);
        }
    }

    record Followup(Stage stage, String round, List<String> offered, String selected, String pursuitTarget,
                    String pursuitDamage, List<CoopEncounterTargetHolds.PursuitWing> wings,
                    Map<String, String> allies, String singletonState) {
        String primaryState() {
            if (!wings.isEmpty()) return wings.get(0).primaryState();
            return singletonState.isEmpty() ? pursuitDamage : singletonState;
        }
    }

    public static void remember(Map<String, Object> data, Stage stage) { remember(data, stage, "", List.of()); }

    public static void remember(Map<String, Object> data, Stage stage, String round, List<String> offered) {
        if (data == null || !stage.valid()) return;
        if (round == null || !round.isEmpty() && !validId(round) || offered.size() > 12
                || offered.stream().anyMatch(choice -> !validId(choice) || choice.length() > 64)) return;
        var rows = journal(data);
        if (rows.containsKey(key(stage)) || rows.size() >= LIMIT) return;
        rows.put(key(stage), encode(data, new Followup(stage, round, List.copyOf(offered), "", "", "", List.of(), Map.of(), "")));
        data.put(JOURNAL, rows);
        var legacy = read(data, data.get(KEY));
        if (legacy != null && stage.equals(legacy.stage())) data.remove(KEY);
    }

    public static void select(Map<String, Object> data, Stage stage, String choice) {
        if (data == null || !stage.valid()) return;
        var rows = journal(data);
        var entry = read(data, rows.get(key(stage)));
        if (entry == null || !entry.selected().isEmpty() || !entry.offered().contains(choice)) return;
        rows.put(key(stage), encode(data, new Followup(stage, entry.round(), entry.offered(), choice,
                entry.pursuitTarget(), entry.pursuitDamage(), entry.wings(), entry.allies(), entry.singletonState())));
        data.put(JOURNAL, rows);
    }

    /** A locally authenticated authority selected an actual stock pursuit before it was sent. */
    public static void selectNativePursuit(Map<String, Object> data, Stage stage, String target) {
        if (data == null || !stage.valid() || !validId(target)
                || !CoopBattleIdentity.belongsTo(stage.scene(), stage.session(), stage.player())) return;
        var rows = journal(data);
        var entry = read(data, rows.get(key(stage)));
        if (entry != null && !entry.selected().isEmpty() || entry == null && rows.size() >= LIMIT) return;
        boolean sameTarget = entry != null && target.equals(entry.pursuitTarget());
        String damage = sameTarget ? entry.pursuitDamage() : "";
        rows.put(key(stage), encode(data, new Followup(stage, stage.scene(), List.of("PURSUE"), "PURSUE", target, damage,
                sameTarget ? entry.wings() : List.of(), sameTarget ? entry.allies() : Map.of(),
                sameTarget ? entry.singletonState() : "")));
        data.put(JOURNAL, rows);
        var legacy = read(data, data.get(KEY));
        if (legacy != null && stage.equals(legacy.stage())) data.remove(KEY);
    }

    /** Record that the original native victory menu was already offering this live target. */
    public static void offerNativePursuit(Map<String, Object> data, Stage stage, String target) {
        offerNativePursuit(data, stage, target, "");
    }

    public static void offerNativePursuit(Map<String, Object> data, Stage stage, String target, String damage) {
        offerNativePursuit(data, stage, target, damage, null);
    }

    public static void offerNativePursuit(Map<String, Object> data, Stage stage, String target, String damage,
                                          CoopEncounterTargetHolds.PursuitWing wing) {
        offerNativeGroup(data, stage, target, damage, wing == null ? List.of() : List.of(wing));
    }

    public static void offerNativeGroup(Map<String, Object> data, Stage stage, String target, String damage,
                                        List<CoopEncounterTargetHolds.PursuitWing> wings) {
        offerNativeGroup(data, stage, target, damage, wings, Map.of());
    }

    public static void offerNativeGroup(Map<String, Object> data, Stage stage, String target, String damage,
                                        List<CoopEncounterTargetHolds.PursuitWing> wings,
                                        Map<String, String> originalAllies) {
        offerNativeGroup(data, stage, target, damage, wings, originalAllies, "");
    }

    public static void offerNativeGroup(Map<String, Object> data, Stage stage, String target, String damage,
                                        List<CoopEncounterTargetHolds.PursuitWing> wings,
                                        Map<String, String> originalAllies, String singletonState) {
        var allies = CoopEncounterTargetHolds.decodeAllies(originalAllies, target, wings);
        if (data == null || !stage.valid() || !validId(target) || !validDamage(damage)
                || !validPursuitGroup(target, damage, wings, allies, singletonState)
                || !CoopBattleIdentity.belongsTo(stage.scene(), stage.session(), stage.player())) return;
        var rows = journal(data);
        var entry = read(data, rows.get(key(stage)));
        if (entry == null && rows.size() >= LIMIT) return;
        if (entry != null && (!entry.selected().isEmpty() || !entry.pursuitTarget().isEmpty())) return;
        var offered = new ArrayList<>(entry == null ? List.<String>of() : entry.offered());
        if (!offered.contains("PURSUE")) {
            if (offered.size() >= 12) return;
            offered.add("PURSUE");
        }
        rows.put(key(stage), encode(data, new Followup(stage, stage.scene(), List.copyOf(offered), "", target, damage,
                List.copyOf(wings), allies, singletonState)));
        data.put(JOURNAL, rows);
    }

    public static String pursuitDamage(Map<String, Object> data, Stage stage, String target) {
        if (data == null || stage == null || !stage.valid() || !validId(target)) return "";
        var entry = read(data, journal(data).get(key(stage)));
        return entry != null && target.equals(entry.pursuitTarget()) ? entry.pursuitDamage() : "";
    }

    public static CoopEncounterTargetHolds.PursuitWing pursuitWing(Map<String, Object> data, Stage stage, String target) {
        var wings = pursuitWings(data, stage, target);
        return wings.size() == 1 ? wings.get(0) : null;
    }

    public static List<CoopEncounterTargetHolds.PursuitWing> pursuitWings(Map<String, Object> data, Stage stage, String target) {
        if (data == null || stage == null || !stage.valid() || !validId(target)) return List.of();
        var entry = read(data, journal(data).get(key(stage)));
        return entry != null && target.equals(entry.pursuitTarget()) ? entry.wings() : List.of();
    }

    public static Map<String, String> pursuitAllies(Map<String, Object> data, Stage stage, String target) {
        if (data == null || stage == null || !stage.valid() || !validId(target)) return Map.of();
        var entry = read(data, journal(data).get(key(stage)));
        return entry != null && target.equals(entry.pursuitTarget()) ? entry.allies() : Map.of();
    }

    public static String pursuitPrimaryState(Map<String, Object> data, Stage stage, String target) {
        if (data == null || stage == null || !stage.valid() || !validId(target)) return "";
        var entry = read(data, journal(data).get(key(stage)));
        return entry != null && target.equals(entry.pursuitTarget()) ? entry.primaryState() : "";
    }

    /** A successor can retire only its exact recorded parent target. */
    public static void committedNativePursuit(Map<String, Object> data, Stage parent, String target, String successor) {
        if (data == null || !parent.valid() || parent.scene().equals(successor)
                || !CoopBattleIdentity.belongsTo(successor, parent.session(), parent.player())) return;
        var entry = read(data, journal(data).get(key(parent)));
        if (entry != null && validId(target) && target.equals(entry.pursuitTarget())) finish(data, parent);
    }

    static Stage previous(Map<String, Object> data, String session, String host, String player) {
        var entries = previousFollowups(data, session, host, player);
        return entries.isEmpty() ? null : entries.get(entries.size()-1).stage();
    }

    static List<Followup> previousFollowups(Map<String, Object> data, String session, String host, String player) {
        if (data == null || !validId(session)) return List.of();
        var result = new ArrayList<Followup>();
        addPrevious(result, read(data, data.get(KEY)), session, host, player);
        for (String raw : journal(data).values()) addPrevious(result, read(data, raw), session, host, player);
        return List.copyOf(result);
    }

    public static Stage restoredPursuit(Map<String,Object> data,String session,String host,String player,
                                        String proof,String target) {
        if(!validId(target))return null;
        for(var entry:previousFollowups(data,session,host,player)){
            var stage=entry.stage();
            if(!stage.scene().equals(entry.round())||!CoopBattleIdentity.belongsTo(stage.scene(),stage.session(),player)
                    ||!entry.offered().contains("PURSUE")
                    ||!(entry.selected().isEmpty()||"PURSUE".equals(entry.selected()))
                    ||!target.equals(entry.pursuitTarget())
                    ||!CoopEncounterTargetHolds.pursuitId(stage.scene(),target,entry.pursuitDamage()).equals(proof))continue;
            return stage;
        }
        return null;
    }

    private static void addPrevious(List<Followup> result, Followup entry, String session, String host, String player) {
        if (entry != null && !entry.stage().session().equals(session)
                && entry.stage().host().equals(host) && entry.stage().player().equals(player)) result.add(entry);
    }

    /** A late completion from a preceding round cannot clear a newer stage. */
    public static void finish(Map<String, Object> data, Stage stage) {
        if (data == null || !stage.valid()) return;
        var rows = journal(data);
        var entry = read(data, rows.get(key(stage)));
        if (entry != null && stage.equals(entry.stage())) {
            rows.remove(key(stage));
            if (rows.isEmpty()) data.remove(JOURNAL);
            else data.put(JOURNAL, rows);
        }
        var legacy = read(data, data.get(KEY));
        if (legacy != null && stage.equals(legacy.stage())) data.remove(KEY);
    }

    private static Map<String, String> journal(Map<String, Object> data) {
        var rows = new LinkedHashMap<String, String>();
        if (data.get(JOURNAL) instanceof Map<?, ?> saved && saved.size() <= LIMIT) {
            saved.forEach((key, value) -> { if (key instanceof String id && value instanceof String raw) rows.put(id, raw); });
        }
        return rows;
    }

    private static String key(Stage stage) {
        return CareerBoard.hash(CoopNexCommandLedger.json(List.of(stage.session(), stage.host(), stage.player(), stage.scene())));
    }

    private static String encode(Map<String, Object> data, Followup entry) {
        var stage = entry.stage();
        return CoopNexCommandLedger.json(Map.ofEntries(Map.entry("session", stage.session()), Map.entry("host", stage.host()),
                Map.entry("player", stage.player()), Map.entry("scene", stage.scene()), Map.entry("campaign", campaign(data)),
                Map.entry("round", entry.round()), Map.entry("offered", entry.offered()), Map.entry("selected", entry.selected()),
                Map.entry("pursuitTarget", entry.pursuitTarget()), Map.entry("pursuitDamage", entry.pursuitDamage()),
                Map.entry("wings", CoopEncounterTargetHolds.encodeWings(entry.wings())), Map.entry("allies", entry.allies()),
                Map.entry("singletonState", entry.singletonState())));
    }

    private static Followup read(Map<String, Object> data, Object value) {
        if (!(value instanceof String raw) || raw.length() > 80_000) return null;
        try {
            var row = CoopJson.parseObject(raw);
            if (!campaign(data).equals(row.get("campaign"))) return null;
            var stage = new Stage((String) row.get("session"), (String) row.get("host"),
                    (String) row.get("player"), (String) row.get("scene"));
            if (!stage.valid()) return null;
            var offered = ((List<?>) row.getOrDefault("offered", List.of())).stream().map(String.class::cast).toList();
            var round = (String) row.getOrDefault("round", "");
            var selected = (String) row.getOrDefault("selected", "");
            var target = (String) row.getOrDefault("pursuitTarget", "");
            var damage = (String) row.getOrDefault("pursuitDamage", "");
            var wings = CoopEncounterTargetHolds.decodeWings(row.getOrDefault("wings", List.of()),
                    row.getOrDefault("wing", List.of()));
            var allies = CoopEncounterTargetHolds.decodeAllies(row.getOrDefault("allies", Map.of()), target, wings);
            var singletonState = (String) row.getOrDefault("singletonState", "");
            if (!validDamage(damage) || !validPursuitGroup(target, damage, wings, allies, singletonState)
                    || target != null && target.isEmpty() && !damage.isEmpty()
                    || round == null || !round.isEmpty() && !validId(round) || offered.size() > 12
                    || offered.stream().anyMatch(choice -> !validId(choice) || choice.length() > 64)
                    || selected == null || !selected.isEmpty() && !offered.contains(selected)
                    || target == null || !target.isEmpty() && (!validId(target) || !offered.contains("PURSUE")
                        || !selected.isEmpty()&&!"PURSUE".equals(selected)
                        || !stage.scene().equals(round) || !CoopBattleIdentity.belongsTo(round, stage.session(), stage.player()))) return null;
            return new Followup(stage, round, offered, selected, target, damage, wings, allies, singletonState);
        } catch (IllegalArgumentException | ClassCastException | NullPointerException malformedSave) {
            return null;
        }
    }

    private static boolean validPursuitGroup(String target, String damage,
                                              List<CoopEncounterTargetHolds.PursuitWing> wings,
                                              Map<String, String> allies, String singletonState) {
        if (!CoopEncounterTargetHolds.validSingletonState(wings, allies, singletonState)
                || wings.stream().anyMatch(wing -> wing.target().equals(target))) return false;
        return wings.isEmpty() && allies.isEmpty()
                || damage.equals(CoopEncounterTargetHolds.groupFingerprint(wings, allies, singletonState));
    }

    private static String campaign(Map<String, Object> data) {
        return data.get(CoopSeedSync.PERSISTENT_CAMPAIGN_ID) instanceof String id ? id : "";
    }

    private static boolean validDamage(String value) {
        return value != null && (value.isEmpty() || value.matches("[0-9a-f-]{36}"));
    }

    private static boolean validId(String value) {
        return value != null && !value.isBlank() && value.length() <= 512;
    }
}
