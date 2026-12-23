package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopAcademyResearchAuthority;

import java.util.List;
import java.util.Map;
import java.util.Set;

public final class CoopAcademyRansomReserved extends BaseCommandPlugin {
    private static final Set<String> OPTIONS = Set.of("gaRR_pirateAsk", "gaRR_churchAsk", "gaRR_churchCont1",
            "gaRR_acceptPirate", "gaRR_acceptPirate2", "gaRR_acceptChurch", "gaRR_bluffPirate", "gaRR_bluffPirate3a",
            "gaRR_bluffPirate3b", "gaRR_bluffPirate3c", "gaRR_negotiateChurch", "gaRR_negotiateChurch3", "gaRR_preRaidPirate");

    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params, Map<String, MemoryAPI> memoryMap) {
        String option = params.isEmpty() ? null : params.get(0).getString(memoryMap);
        if (!params.isEmpty() && (option == null || !OPTIONS.contains(option))) return false;
        return CoopAcademyResearchAuthority.blocksRansomLocalOperation(Global.getSector());
    }
}
