package com.fs.starfarer.api.impl.campaign.rulecmd;

import java.util.List;
import java.util.Map;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopAcademyVipDelivery;

public final class CoopAcademyVipHeldElsewhere extends BaseCommandPlugin {
    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params,
                           Map<String, MemoryAPI> memoryMap) {
        return params.isEmpty() ? CoopAcademyVipDelivery.blocksLocalCompletion(Global.getSector())
                : CoopAcademyVipDelivery.blocksLocalSurrender(Global.getSector(), dialog, params.get(0).getString(memoryMap));
    }
}
