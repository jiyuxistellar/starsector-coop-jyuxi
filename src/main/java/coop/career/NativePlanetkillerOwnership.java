package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import coop.net.CoopJson;

import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Provenance for a newly delivered stock artifact, sealed before invoking its native handover. */
final class NativePlanetkillerOwnership {
    private static final String KEY = "coop.career.recoveredPlanetkiller.v1.";
    private final Map<String, Object> save;
    private final String key;

    NativePlanetkillerOwnership(Map<String, Object> save, String scope) {
        this.save = save;
        key = KEY + CareerBoard.hash(scope);
    }

    static boolean recoveredAward(CareerTransfers.Effect effect) {
        return effect.id().startsWith(CareerEntitlements.CARD_PREFIX) && effect.kind().equals("SPECIAL")
                && Items.PLANETKILLER.equals(effect.item()) && effect.payload().isEmpty() && effect.quantity() == 1;
    }

    void record(CareerTransfers.Effect effect, CampaignFleetAPI owner) {
        if (!recoveredAward(effect) || save.containsKey(key) || owner == null) return;
        CargoStackAPI stack = originalStack(owner.getCargo());
        if (stack != null) save.put(key, List.of(effect.player(), effect.id(), stack, "READY"));
    }

    boolean turnIn(String player, CampaignFleetAPI fleet, int payment,
                   BooleanSupplier nativeTurnIn, BooleanSupplier nativeCompletion) {
        return turnIn(player, fleet, payment, null, nativeTurnIn, nativeCompletion);
    }

    boolean turnIn(String player, CampaignFleetAPI fleet, int payment, NativePatherPlanetkiller.Handoff pather,
                   BooleanSupplier nativeTurnIn, BooleanSupplier nativeCompletion) {
        if (payment < 0) return false;
        var seal = ready(player, fleet);
        if (seal == null || (pather != null && !pather.effect().equals(seal.get(1)))) return false;
        var cargo = fleet.getCargo();
        if (cargo.getCredits() == null || nativeCompletion.getAsBoolean()) return false;
        float before = cargo.getCredits().get();
        float expected = before + payment;
        if (!Float.isFinite(before) || !Float.isFinite(expected)
                || Math.round((double) expected) - Math.round((double) before) != payment) return false;

        save.put(key, List.of(player, seal.get(1), seal.get(2), "STARTED"));
        boolean executed;
        boolean completed;
        try {
            executed = nativeTurnIn.getAsBoolean();
        } finally {
            completed = false;
            try {
                completed = nativeCompletion.getAsBoolean()
                        && cargo.getQuantity(CargoAPI.CargoItemType.SPECIAL, new SpecialItemData(Items.PLANETKILLER, null)) == 0f
                        && cargo.getCredits().get() == expected;
            } finally {
                // The stock rule can have applied one effect before another fails. Never run it twice.
                if (completed && pather != null) {
                    save.put(key, List.of(player, seal.get(1), "COMPLETE", "SEALED", pather.saved()));
                } else {
                    save.put(key, List.of(player, seal.get(1), completed ? "COMPLETE" : "REVIEW", "SEALED"));
                }
            }
        }
        return executed && completed;
    }

    String readyAward(String player, CampaignFleetAPI fleet) {
        var seal = ready(player, fleet);
        return seal == null ? null : (String) seal.get(1);
    }

    private List<?> ready(String player, CampaignFleetAPI fleet) {
        if (!(save.get(key) instanceof List<?> seal) || seal.size() != 4 || !player.equals(seal.get(0))
                || !"READY".equals(seal.get(3)) || fleet == null || !fleet.isAlive() || fleet.getBattle() != null) return null;
        var cargo = fleet.getCargo();
        return cargo != null && originalStack(cargo) == seal.get(2) ? seal : null;
    }

    NativePatherPlanetkiller.Handoff pendingPather(String player) {
        if (!(save.get(key) instanceof List<?> seal) || seal.size() != 5 || !player.equals(seal.get(0))
                || !"COMPLETE".equals(seal.get(2)) || !"SEALED".equals(seal.get(3))) return null;
        return NativePatherPlanetkiller.Handoff.read(CoopJson.parseObject((String) seal.get(4)));
    }

    void finishPather(String player, NativePatherPlanetkiller.Handoff handoff) {
        if (handoff.equals(pendingPather(player))) save.put(key, List.of(player, handoff.effect(), "COMPLETE", "SEALED"));
    }

    private static CargoStackAPI originalStack(CargoAPI cargo) {
        if (cargo == null
                || cargo.getQuantity(CargoAPI.CargoItemType.SPECIAL, new SpecialItemData(Items.PLANETKILLER, null)) != 1f) return null;
        var stacks = cargo.getStacksCopy();
        if (stacks == null) return null;
        CargoStackAPI stock = null;
        for (var stack : stacks) {
            var item = stack.isSpecialStack() ? stack.getSpecialDataIfSpecial() : null;
            if (item == null || !Items.PLANETKILLER.equals(item.getId()) || item.getData() != null) continue;
            if (stock != null || stack.getSize() != 1f || stack.getCargo() != cargo) return null;
            stock = stack;
        }
        return stock;
    }
}
