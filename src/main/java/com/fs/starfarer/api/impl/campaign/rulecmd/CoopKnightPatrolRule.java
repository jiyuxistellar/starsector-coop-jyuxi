package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc;
import coop.career.CoopCareerIntel;

import java.util.List;
import java.util.Map;

public final class CoopKnightPatrolRule extends BaseCommandPlugin {
    @Override public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Misc.Token> params, Map<String,MemoryAPI> scopes) {
        if (params.isEmpty() || params.size() > 3) return false;
        boolean pirateMercenary = "pirate".equals(params.get(0).getString(scopes));
        int start = pirateMercenary ? 1 : 0;
        if (params.size() <= start || params.size() > start + 2) return false;
        return CoopCareerIntel.careerFleetHail(Global.getSector(),dialog,pirateMercenary,params.get(start).getString(scopes),
                params.size() == start + 2 ? params.get(start + 1).getString(scopes) : null);
    }
}
