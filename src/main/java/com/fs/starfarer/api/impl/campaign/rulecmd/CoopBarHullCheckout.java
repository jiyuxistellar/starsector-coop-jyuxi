package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;

import java.util.List;
import java.util.Map;

public final class CoopBarHullCheckout extends BaseCommandPlugin {
    @Override public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params, Map<String, MemoryAPI> memory) {
        return params.size() == 2 && CoopCareerIntel.barHullCheckout(Global.getSector(), dialog, memory,
                params.get(1).getString(memory), "open".equals(params.get(0).getString(memory)));
    }
}
