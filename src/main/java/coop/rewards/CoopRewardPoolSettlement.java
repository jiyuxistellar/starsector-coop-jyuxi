package coop.rewards;

import coop.rewards.CoopRewardJson.ArrayValue;
import coop.rewards.CoopRewardJson.ObjectValue;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntUnaryOperator;

/** Shared rules for a pool's sealed roster, selectable assets and result. */
final class CoopRewardPoolSettlement {
    private static final List<String> IDENTITY_FIELDS = List.of("authority", "producer", "permit");

    private CoopRewardPoolSettlement() { }

    static Set<String> strings(ArrayValue values) {
        var result = new LinkedHashSet<String>();
        for (int i = 0; i < values.length(); i++) result.add(values.getString(i));
        return result;
    }

    static Set<String> itemIds(ArrayValue items) {
        var ids = new LinkedHashSet<String>();
        for (int i = 0; i < items.length(); i++) ids.add(items.getJSONObject(i).getString("id"));
        return ids;
    }

    static boolean recoveryChoice(ObjectValue row) {
        return row.has("fixedOwner") && row.has("recoveryChoice") && row.getBoolean("recoveryChoice");
    }

    static boolean hasRecoveryChoice(ObjectValue pool) {
        var items = pool.getJSONArray("items");
        for (int i = 0; i < items.length(); i++) if (recoveryChoice(items.getJSONObject(i))) return true;
        return false;
    }

    static ArrayValue selectable(ObjectValue pool, String player) {
        var selectable = new ArrayValue();
        var items = pool.getJSONArray("items");
        for (int i = 0; i < items.length(); i++) {
            var row = items.getJSONObject(i);
            if (!row.has("fixedOwner") || recoveryChoice(row) && (player == null || player.equals(row.getString("fixedOwner")))) {
                selectable.put(row);
            }
        }
        if(coop.presence.Flight.on())coop.presence.Flight.log("REWARD","SELECTABLE","CHANGE","INFO","CHOICE_ONLY","","",player,"","pool",coop.presence.Flight.ref(pool),"countBefore",items.length(),"countAfter",selectable.length());
        return selectable;
    }

    static boolean staleState(ObjectValue prior, ObjectValue incoming) {
        if (prior == null) return false;
        if (!strings(prior.getJSONArray("players")).equals(strings(incoming.getJSONArray("players")))) return true;
        for (String field : IDENTITY_FIELDS) {
            // Old journals can omit a field. An established identity cannot be replaced or omitted.
            if (prior.has(field) && (!incoming.has(field) || !prior.getString(field).equals(incoming.getString(field)))) return true;
        }
        if (prior.getBoolean("resolved") && !incoming.getBoolean("resolved")) return true;
        if ("READY".equals(prior.getString("escrow")) && !"READY".equals(incoming.getString("escrow"))) return true;
        var oldClaims = prior.getJSONObject("claims");
        var newClaims = incoming.getJSONObject("claims");
        for (var keys = oldClaims.keys(); keys.hasNext();) {
            String player = (String) keys.next();
            if (!newClaims.has(player) || !strings(oldClaims.getJSONArray(player)).equals(strings(newClaims.getJSONArray(player)))) return true;
        }
        return prior.getBoolean("resolved") && !prior.getJSONArray("awards").toString().equals(incoming.getJSONArray("awards").toString());
    }

    static CoopSharedRewardPool resume(Set<String> players, ObjectValue pool) {
        var model = new CoopSharedRewardPool(players, itemIds(selectable(pool, null)));
        var claims = pool.getJSONObject("claims");
        for (String player : players) {
            if (claims.has(player)) model.submit(player, strings(claims.getJSONArray(player)));
        }
        return model;
    }

    static ArrayValue awards(ObjectValue pool, CoopSharedRewardPool model, IntUnaryOperator random) {
        var awards = new ArrayValue();
        for (var award : model.resolve(random)) {
            var rolls = new ObjectValue();
            award.rolls().forEach(rolls::put);
            awards.put(new ObjectValue().put("item", award.itemId()).put("winner", award.winner()).put("rolls", rolls));
        }
        var items = pool.getJSONArray("items");
        for (int i = 0; i < items.length(); i++) {
            var row = items.getJSONObject(i);
            if (row.has("fixedOwner") && !recoveryChoice(row)) {
                awards.put(new ObjectValue().put("item", row.getString("id"))
                        .put("winner", row.getString("fixedOwner")).put("rolls", new ObjectValue()));
            }
        }
        return awards;
    }
}
