package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;

import java.util.List;
import java.util.Map;

public final class CoopFalseIdolsOpening extends BaseCommandPlugin {
    @Override public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> args, Map<String, MemoryAPI> scopes) {
        if (dialog == null || args.isEmpty()) return false;
        var sector = Global.getSector();
        return switch (args.get(0).getString(scopes)) {
            case "call" -> CoopCareerIntel.rememberFalseIdolsCall(sector, dialog, scopes);
            case "decide" -> CoopCareerIntel.guestFalseIdolsDecision(sector, dialog, scopes);
            case "reserved" -> args.size() == 2 && CoopCareerIntel.reservedFalseIdolsOffer(sector, args.get(1).getString(scopes));
            default -> false;
        };
    }
}
