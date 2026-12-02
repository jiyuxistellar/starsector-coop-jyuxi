package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc;
import coop.career.CoopCareerIntel;
import coop.util.CoopLog;

import java.util.List;
import java.util.Map;

/** Dispatches the authorised guest's original Kanta conversation and outcome rules. */
public final class CoopKantaParley extends BaseCommandPlugin {
    private static final ThreadLocal<InteractionDialogAPI> active = new ThreadLocal<>();

    @Override public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Misc.Token> params,
                                     Map<String, MemoryAPI> scopes) {
        if (ruleId == null || dialog == null || scopes == null || params.isEmpty()) return false;
        String action = params.get(0).getString(scopes);
        if ("enter".equals(action)) return active.get() != dialog;
        if (active.get() != null) return false;
        var sector = Global.getSector();
        if (sector == null || sector.getRules() == null) return false;
        boolean open = "open".equals(action);
        String option = params.size() == 2 ? params.get(1).getString(scopes) : "";
        String expected = open ? "gaVIPRevengeOpenComm" : switch (option) {
            case "gaVIP_revTrick" -> "gaVIPRevengeTrick";
            case "gaVIP_revTrick3" -> "gaVIPRevengeTrick3a";
            default -> "";
        };
        if (expected.isEmpty() || !open && !"select".equals(action)) return false;
        String trigger = open ? "OpenCommLink" : "DialogOptionSelected";
        active.set(dialog);
        try {
            return CoopCareerIntel.runGuestKantaParley(sector, dialog, scopes, open ? "" : option, () -> {
                var stock = sector.getRules().getBestMatching(ruleId, trigger, dialog, scopes);
                String original = "gaVIPRevengeTrick3a".equals(expected)
                        && scopes.get(MemKeys.ENTITY).getFloat("$relativeStrength") <= 0f
                        ? "gaVIPRevengeTrick3b" : expected;
                return stock != null && original.equals(stock.getId()) && FireBest.fire(ruleId, dialog, scopes, trigger);
            });
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(getClass(), "Could not verify the native Kanta retaliation conversation", ex);
            return false;
        } finally {
            active.remove();
        }
    }
}
