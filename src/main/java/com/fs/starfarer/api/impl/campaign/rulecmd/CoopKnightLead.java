package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;

import java.util.List;
import java.util.Map;

public final class CoopKnightLead extends BaseCommandPlugin {
    @Override public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> args, Map<String, MemoryAPI> scopes) {
        if (dialog == null) return false;
        if (!args.isEmpty()) return CoopCareerIntel.reservedJaspisSelection(Global.getSector(), args.get(0).getString(scopes));
        return CoopCareerIntel.guestJaspisSelection(Global.getSector(), dialog, scopes);
    }
}
