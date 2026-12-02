package com.fs.starfarer.api.impl.campaign.rulecmd;

import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopAcademyResearchAuthority;

public final class CoopRuinsDataHeldElsewhere extends BaseCommandPlugin {
    private static final Set<String> PIRATE_TERMS = Set.of("gaData_transmitCoords", "gaData_transmitData",
            "gaData_sellCoords", "gaData_sellData", "gaData_acceptOffer", "gaData_bluff", "gaData_bluff1");

    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params,
                           Map<String, MemoryAPI> memoryMap) {
        if (!params.isEmpty()) {
            String option = params.get(0).getString(memoryMap);
            if (option == null || !PIRATE_TERMS.contains(option)) return false;
        }
        return CoopAcademyResearchAuthority.blocksRuinsLocalOperation(Global.getSector());
    }
}
