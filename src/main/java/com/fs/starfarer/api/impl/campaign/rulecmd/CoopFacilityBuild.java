package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;

import java.util.List;
import java.util.Map;

public final class CoopFacilityBuild extends BaseCommandPlugin {
    @Override public boolean execute(String rule, InteractionDialogAPI dialog, List<Token> params, Map<String,MemoryAPI> scopes) {
        if (params.isEmpty()) return false;
        boolean confirm = "confirm".equals(params.get(0).getString(scopes));
        String type = confirm && params.size() == 2 ? params.get(1).getString(scopes) : "";
        return CoopCareerIntel.facilityBuild(Global.getSector(),dialog,type,confirm);
    }
}
