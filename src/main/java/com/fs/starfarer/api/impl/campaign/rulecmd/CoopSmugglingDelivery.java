package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc;
import coop.career.CoopCareerIntel;

import java.util.List;
import java.util.Map;

public final class CoopSmugglingDelivery extends BaseCommandPlugin {
    @Override public boolean execute(String ruleId,InteractionDialogAPI dialog,List<Misc.Token> params,Map<String,MemoryAPI> scopes) {
        return params.size()==1 && CoopCareerIntel.deliverSmuggledCargo(Global.getSector(),dialog,
                "deliver".equals(params.get(0).getString(scopes)));
    }
}
