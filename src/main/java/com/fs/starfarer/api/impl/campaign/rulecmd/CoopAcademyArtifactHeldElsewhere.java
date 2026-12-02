package com.fs.starfarer.api.impl.campaign.rulecmd;

import java.util.List;
import java.util.Map;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopAcademyArtifactReturn;

/** Condition for the higher-scored, non-settling Academy greeting. */
public final class CoopAcademyArtifactHeldElsewhere extends BaseCommandPlugin {
    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params,
                           Map<String, MemoryAPI> memoryMap) {
        return CoopAcademyArtifactReturn.blocksLocalGreeting(Global.getSector());
    }
}
