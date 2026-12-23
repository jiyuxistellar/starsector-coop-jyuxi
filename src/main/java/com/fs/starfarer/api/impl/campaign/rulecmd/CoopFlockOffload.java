package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc;
import coop.career.CoopCareerIntel;

import java.util.List;
import java.util.Map;

public final class CoopFlockOffload extends BaseCommandPlugin {
    @Override public boolean execute(String ruleId,InteractionDialogAPI dialog,List<Misc.Token> params,Map<String,MemoryAPI> scopes) {
        if (params.size()!=1) return false;
        return switch (params.get(0).getString(scopes)) {
            case "available" -> CoopCareerIntel.disembarkFlock(Global.getSector(),dialog,false);
            case "offload" -> CoopCareerIntel.disembarkFlock(Global.getSector(),dialog,true);
            case "refugeAvailable" -> CoopCareerIntel.shelterFlock(Global.getSector(),dialog,false);
            case "refuge" -> CoopCareerIntel.shelterFlock(Global.getSector(),dialog,true);
            default -> false;
        };
    }
}
