package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** A local receipt for a stock guest contract. It never runs or replaces the native reward callback. */
public final class CoopGuestRemnantBounty {
    private static final String ENTRIES = "remnantGuestReceipts";
    private static final String REFS = "coop.career.remnantGuestOriginalIntels.v1";
    private static final int MAX_RECEIPTS = 128;

    private CoopGuestRemnantBounty() {}

    public static boolean nativeContract(BaseCustomBounty bounty) {
        return bounty != null && NexRemnantBountyTarget.CLASS.equals(bounty.getClass().getName())
                && "nex_remcb".equals(bounty.getMissionId());
    }

    public static void accepted(Map<String, Object> save, String host, String player, BaseCustomBounty bounty,
                                long timestamp) {
        String scope = scope(save, host, player);
        if (scope.isEmpty() || !nativeContract(bounty) || bounty.getCurrentStage() != BaseCustomBounty.Stage.BOUNTY) return;
        var entries = CareerBoard.table(save, ENTRIES);
        var refs = refs(save, true);
        if (entries.size() >= MAX_RECEIPTS || refs.values().stream().anyMatch(old -> old == bounty)) return;
        var fleet = NexRemnantBountyTarget.exactFleet(bounty);
        if (fleet == null || !fleet.isStationMode()) return;
        String mission = "guest-remnant." + UUID.randomUUID();
        var target = new NexRemnantBountyTarget(save).forIntel(mission, bounty, timestamp);
        if (target == null || target.flagship().isEmpty() || !target.commander().isEmpty()) return;
        entries.put(mission, CoopNexCommandLedger.json(Map.of("scope", scope, "target", target.fleet(),
                "member", target.flagship(), "battle", "", "pursuit", 0, "returned", 0, "paid", 0)));
        refs.put(mission, bounty);
    }

    public static void confirmStationLoss(Map<String, Object> save, String host, String player, String battle,
                                          String target, boolean pursuit, CampaignFleetAPI fleet,
                                          Collection<FleetMemberAPI> nativeCasualties) {
        String scope = scope(save, host, player);
        if (scope.isEmpty() || fleet == null || !fleet.isStationMode() || battle == null || battle.isBlank()) return;
        var flagship = fleet.getFlagship();
        if (flagship == null || flagship.getId() == null || nativeCasualties.stream().noneMatch(member -> member == flagship)) return;
        var refs = refs(save, false);
        if (refs.isEmpty()) return;
        var entries = CareerBoard.table(save, ENTRIES);
        for (var witness : refs.entrySet()) {
            if (!(witness.getValue() instanceof BaseCustomBounty bounty)
                    || bounty.getCurrentStage() != BaseCustomBounty.Stage.BOUNTY
                    || NexRemnantBountyTarget.exactFleet(bounty) != fleet) continue;
            var row = row(entries.get(witness.getKey()), scope);
            if (row == null || !target.equals(row.get("target")) || !flagship.getId().equals(row.get("member"))
                    || !"".equals(row.get("battle"))) continue;
            row.put("battle", battle);
            row.put("pursuit", pursuit ? 1 : 0);
            entries.put(witness.getKey(), CoopNexCommandLedger.json(row));
        }
    }

    public static void returned(Map<String, Object> save, String host, String player, String battle) {
        String scope = scope(save, host, player);
        if (scope.isEmpty() || refs(save, false).isEmpty() || battle == null || battle.isBlank()) return;
        var entries = CareerBoard.table(save, ENTRIES);
        entries.replaceAll((key, raw) -> {
            var row = row(raw, scope);
            if (row == null || !battle.equals(row.get("battle")) || set(row, "returned")) return raw;
            row.put("returned", 1);
            return CoopNexCommandLedger.json(row);
        });
    }

    static void reconcilePayouts(Map<String, Object> save, String host, String player) {
        String scope = scope(save, host, player);
        if (scope.isEmpty() || !save.containsKey("coop.career." + ENTRIES + ".v1")) return;
        var entries = CareerBoard.table(save, ENTRIES);
        var refs = refs(save, false);
        for (var witness : List.copyOf(refs.entrySet())) {
            var row = row(entries.get(witness.getKey()), scope);
            if (row == null || !set(row, "returned") || ((Number) row.get("paid")).intValue() != 0) continue;
            int paid = confirmedNativePayout(witness.getValue());
            if (paid == 0) continue;
            row.put("paid", paid);
            entries.put(witness.getKey(), CoopNexCommandLedger.json(row));
            refs.remove(witness.getKey());
        }
    }

    static List<CareerBoard.Card> cards(Map<String, Object> save, String host, String player) {
        String scope = scope(save, host, player);
        if (scope.isEmpty() || !save.containsKey("coop.career." + ENTRIES + ".v1")) return List.of();
        var entries = CareerBoard.table(save, ENTRIES);
        var refs = refs(save, false);
        var result = new ArrayList<CareerBoard.Card>();
        for (var entry : entries.entrySet()) {
            var row = row(entry.getValue(), scope);
            if (row == null || !set(row, "returned")) continue;
            int paid = ((Number) row.get("paid")).intValue();
            if (paid == 0) paid = confirmedNativePayout(refs.get(entry.getKey()));
            if (paid <= 0) continue;
            String stage = set(row, "pursuit") ? "追击回合" : "交战回合";
            result.add(CareerBoard.Card.of(entry.getKey(), 11, "余晖空间站赏金到账回执",
                    stage + "已确认击毁。原生任务已向你的舰队支付 " + paid + " 信用点。", player,
                    (String) row.get("target"), "已处理", (String) row.get("battle"), List.of()));
        }
        return result;
    }

    private static int confirmedNativePayout(Object witness) {
        if (!(witness instanceof BaseCustomBounty bounty) || !nativeContract(bounty)
                || !NexRemnantBattleProof.nativeSuccess(bounty)) return 0;
        int paid = bounty.getResult().reward;
        return paid > 0 && paid <= 100_000_000 ? paid : 0;
    }

    private static boolean set(Map<String, Object> row, String key) {
        return row.get(key) instanceof Number value && value.intValue() == 1;
    }

    private static Map<String, Object> row(String raw, String scope) {
        if (raw == null) return null;
        var values = new LinkedHashMap<>(CoopJson.parseObject(raw));
        return scope.equals(values.get("scope")) ? values : null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> refs(Map<String, Object> save, boolean create) {
        if (!create && !save.containsKey(REFS)) return Map.of();
        return (Map<String, Object>) save.computeIfAbsent(REFS, ignored -> new LinkedHashMap<String, Object>());
    }

    private static String scope(Map<String, Object> save, String host, String player) {
        if (save == null || host == null || host.isBlank() || player == null || player.isBlank() || host.equals(player)
                || !(save.get(CoopSeedSync.PERSISTENT_CAMPAIGN_ID) instanceof String campaign) || campaign.isBlank()) return "";
        return CareerBoard.hash(CoopNexCommandLedger.json(List.of(campaign, host, player)));
    }
}
