package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopAcademyResearchAuthority;

import java.util.List;
import java.util.Map;
import java.util.Set;

public final class CoopAcademyPurchaseReserved extends BaseCommandPlugin {
    private static final Set<String> OPTIONS = Set.of("gaBA_pirateAsk", "gaBA_patherAsk", "gaBA_acceptPirate",
            "gaBA_acceptPirate2", "gaBA_acceptPather", "gaBA_acceptPather2", "gaBA_bluffPirate",
            "gaBA_bluffPirate3a", "gaBA_bluffPirate3b", "gaBA_bluffPirate3c", "gaBA_bluffPather", "gaBA_bluffPather3",
            "gaBA_preRaidPirate", "gaBA_preRaid");

    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params, Map<String, MemoryAPI> memoryMap) {
        String option = params.isEmpty() ? null : params.get(0).getString(memoryMap);
        if (!params.isEmpty() && (option == null || !OPTIONS.contains(option))) return false;
        return CoopAcademyResearchAuthority.blocksPurchaseLocalOperation(Global.getSector());
    }
}
