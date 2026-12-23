package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;

import java.util.List;
import java.util.Map;

/** Routes the Den's guest audience to the owner's campaign receipts. */
public final class CoopHamatsuKanta extends BaseCommandPlugin {
    private static final String PREFIX = "coopHamatsuKanta.";
    private static final Map<String, String> STOCK_CHOICES = Map.of(
            "kdKP_askAudience", "ASK", "kdKP_audienceAccept", "PAY", "kpHamatsu", "GIVE");

    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params, Map<String, MemoryAPI> scopes) {
        if (dialog == null || params.size() != 1 || dialog.getInteractionTarget() == null) return false;
        var market = dialog.getInteractionTarget().getMarket();
        if (market == null || !"kantas_den".equals(market.getId())) return false;
        String command = params.get(0).getString(scopes);
        if ("king".equals(command) || "show".equals(command))
            return CoopCareerIntel.hamatsuKantaMenu(Global.getSector(), dialog, "", "king".equals(command));
        var local = scopes.get(MemKeys.LOCAL);
        String option = local == null ? null : local.getString("$option");
        if (option == null) return false;
        String action = option.startsWith(PREFIX) ? option.substring(PREFIX.length()) : STOCK_CHOICES.get(option);
        if (action == null) return false;
        if ("REFRESH".equals(action))
            return "matches".equals(command) || "select".equals(command)
                    && CoopCareerIntel.hamatsuKantaMenu(Global.getSector(), dialog, "", false);
        return "matches".equals(command) || "select".equals(command)
                && CoopCareerIntel.hamatsuKantaMenu(Global.getSector(), dialog, action, false);
    }
}
