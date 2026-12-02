package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopAcademyRuinsGroundRaid;

import java.util.List;
import java.util.Map;

public final class CoopDecivGroundRaid extends BaseCommandPlugin {
    @Override public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params, Map<String, MemoryAPI> memoryMap) {
        return params.size() == 1 && CoopAcademyRuinsGroundRaid.rule(params.get(0).getString(memoryMap), dialog, memoryMap);
    }
}
