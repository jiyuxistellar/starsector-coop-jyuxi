package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc;
import coop.career.CoopCareerIntel;
import java.util.List;
import java.util.Map;

public final class CoopBaseRumorDialog extends BaseCommandPlugin {
    @Override public boolean execute(String rule,InteractionDialogAPI dialog,List<Misc.Token> params,Map<String,MemoryAPI> scopes) {
        if(params.isEmpty())return false;
        return CoopCareerIntel.baseRumors(Global.getSector(),dialog,params.get(0).getString(scopes),
                params.size()>1?params.get(1).getString(scopes):"");
    }
}
