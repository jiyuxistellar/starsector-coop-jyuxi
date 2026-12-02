package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;

import java.util.List;
import java.util.Map;

/** Direct native input stays available to the local executor or solo campaign. */
public final class CoopSideStoryChoiceGuard extends BaseCommandPlugin {
    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params,
                           Map<String, MemoryAPI> memoryMap) {
        String option = params.get(0).getString(memoryMap);
        var sector = Global.getSector();
        if ("COOP_EVENTIDE_MARKET_RETURN".equals(option)) {
            CoopCareerIntel.observeEventideOutcome(sector, dialog, option, true);
            return false;
        }
        if (CoopGuestEventide.runsStock(dialog) && option != null && option.startsWith("soe_")) return false;
        boolean blocked = CoopCareerIntel.blocksNativeStoryChoice(sector, dialog, memoryMap, option);
        if (!blocked) CoopCareerIntel.observeEventideOutcome(sector, dialog, option, false);
        return blocked;
    }
}
