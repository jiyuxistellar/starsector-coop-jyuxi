package coop.career;

import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Durable guest-side ground spoil manifests. Native host spoils continue through Nex. */
final class NexGroundLoot {
    static final String PREFIX = "nex-ground-loot.";
    private static final int LIMIT = 4096;
    private final Map<String, String> settlements;
    private final CareerTransfers transfers;
    private boolean recoverPending = true;

    record Contribution(String source, String actor, double strength) { }
    record Spoil(String commodity, int quantity) { }
    record Share(String actor, int amount, double remainder) { }

    NexGroundLoot(Map<String, Object> data, CareerTransfers transfers) {
        settlements = CareerBoard.table(data, "nexGroundLoot");
        this.transfers = transfers;
    }

    void settle(String battle, String market, List<Contribution> contributions, List<Spoil> loot) {
        if (settlements.containsKey(battle) || settlements.size() >= LIMIT || contributions.isEmpty()) return;
        var weights = new TreeMap<String, Double>();
        for (var unit : contributions) weights.merge(unit.actor(), unit.strength(), Double::sum);
        var quantities = new TreeMap<String, Integer>();
        for (var item : loot) quantities.merge(item.commodity(), item.quantity(), Math::addExact);
        var effects = new ArrayList<Map<String, Object>>();
        for (var item : quantities.entrySet()) {
            for (var share : split(item.getValue(), weights).entrySet()) {
                var effect = new CareerTransfers.Effect(PREFIX + CareerBoard.hash(CoopNexCommandLedger.json(
                        List.of(battle, share.getKey(), item.getKey()))), share.getKey(),
                        item.getKey().isEmpty() ? "CREDITS" : "COMMODITY", item.getKey(), "", share.getValue());
                effects.add(effect.wire());
            }
        }
        if (effects.isEmpty()) return;
        settlements.put(battle, CoopNexCommandLedger.json(Map.of("market", market, "effects", effects,
                "sources", contributions.stream().map(Contribution::source).distinct().sorted().toList())));
        try {
            queue(effects);
        } catch (RuntimeException ex) {
            recoverPending = true;
            throw ex;
        }
    }

    static Map<String, Integer> split(int quantity, Map<String, Double> weights) {
        if (quantity <= 0 || quantity > 100_000_000 || weights.isEmpty()) throw new IllegalArgumentException("loot quantity");
        double total = weights.values().stream().mapToDouble(Double::doubleValue).sum();
        if (!Double.isFinite(total) || total <= 0) throw new IllegalArgumentException("loot strength");
        var shares = new ArrayList<Share>();
        int assigned = 0;
        for (var entry : weights.entrySet()) {
            double weight = entry.getValue();
            if (!Double.isFinite(weight) || weight <= 0) throw new IllegalArgumentException("loot strength");
            double proportional = quantity * weight / total;
            int whole = (int) proportional;
            shares.add(new Share(entry.getKey(), whole, proportional - whole));
            assigned += whole;
        }
        shares.sort(Comparator.comparingDouble(Share::remainder).reversed().thenComparing(Share::actor));
        int remaining = quantity - assigned;
        if (remaining < 0 || remaining > shares.size()) throw new IllegalStateException("ground loot allocation");
        var result = new LinkedHashMap<String, Integer>();
        for (var share : shares) {
            int amount = share.amount() + (remaining-- > 0 ? 1 : 0);
            if (amount > 0) result.put(share.actor(), amount);
        }
        return result;
    }

    void advance() {
        if (!recoverPending) return;
        recoverPending = false;
        for (var entry : settlements.entrySet()) {
            try {
                queue(effects(CoopJson.parseObject(entry.getValue())));
            } catch (RuntimeException ex) {
                CoopLog.warn(getClass(), "Ground spoil settlement requires review " + entry.getKey(), ex);
            }
        }
    }

    List<CareerBoard.Card> cards(String actor) {
        var rows = new ArrayList<CareerBoard.Card>();
        var newest = new ArrayList<>(settlements.entrySet());
        java.util.Collections.reverse(newest);
        for (var entry : newest) {
            var settlement = CoopJson.parseObject(entry.getValue());
            var owned = effects(settlement).stream().map(CareerTransfers.Effect::parse)
                    .filter(effect -> actor.equals(effect.player())).toList();
            if (owned.isEmpty()) continue;
            var status = owned.stream().map(effect -> transfers.status(effect.id())).toList();
            String state = status.contains("REVIEW") || status.contains("REFUSED") ? "需核对"
                    : status.contains("PENDING") ? "等待领取" : "已领取";
            String description = String.join(" · ", owned.stream().map(effect -> effect.quantity() + " "
                    + (effect.item().isEmpty() ? "信用点" : commodityLabel(effect.item()))).toList());
            rows.add(CareerBoard.Card.of(PREFIX + entry.getKey(), 10, "地面战战利品", description, actor,
                    (String) settlement.get("market"), state, "", List.of()));
            if (rows.size() >= 16) break;
        }
        return rows;
    }

    private static String commodityLabel(String id) {
        var settings = com.fs.starfarer.api.Global.getSettings();
        if (settings == null) return id;
        var commodity = settings.getCommoditySpec(id);
        return commodity == null ? id : commodity.getName();
    }

    private void queue(List<Map<String, Object>> recorded) {
        for (var row : recorded) {
            var effect = CareerTransfers.Effect.parse(row);
            if (!transfers.isQueued(effect.id())) transfers.queue(effect);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> effects(Map<String, Object> settlement) {
        return (List<Map<String, Object>>) settlement.get("effects");
    }
}
