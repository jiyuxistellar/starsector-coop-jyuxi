package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc;
import coop.career.CoopCoreGovernorCondition;

import java.util.List;
import java.util.Map;

/** Condition for the native governor picker's confirmation dialog. */
public final class CoopSharedCoreGovernor extends BaseCommandPlugin {
    @Override public boolean execute(String rule, InteractionDialogAPI dialog, List<Misc.Token> params,
                                     Map<String, MemoryAPI> scopes) {
        var target = dialog == null ? null : dialog.getInteractionTarget();
        return target != null && CoopCoreGovernorCondition.manages(target.getMarket());
    }
}
