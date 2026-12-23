package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.campaign.CoopNexPrisonerDisposition;

import java.util.List;
import java.util.Map;

public final class CoopNexPrisonerAction extends BaseCommandPlugin {
    @Override public boolean execute(String rule, InteractionDialogAPI dialog, List<Token> params, Map<String,MemoryAPI> scopes) {
        if (params.size() != 2) return false;
        String option = params.get(1).getString(scopes);
        var sector = Global.getSector();
        return "matches".equals(params.get(0).getString(scopes)) ? CoopNexPrisonerDisposition.handles(sector,option)
                : CoopNexPrisonerDisposition.perform(sector,dialog,scopes,option);
    }
}
