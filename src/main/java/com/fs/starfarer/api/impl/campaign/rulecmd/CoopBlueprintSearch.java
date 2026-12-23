package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc;
import coop.career.CoopCareerIntel;

import java.util.List;
import java.util.Map;

public final class CoopBlueprintSearch extends BaseCommandPlugin {
    @Override
    public boolean execute(String rule, InteractionDialogAPI dialog, List<Misc.Token> args, Map<String, MemoryAPI> scopes) {
        if (args.size() != 1) return false;
        String event = args.get(0).getString(scopes);
        if ("found".equals(event) || "visit".equals(event)) {
            CoopCareerIntel.blueprintSearch(Global.getSector(), dialog, "found".equals(event));
            return true;
        }
        return false;
    }
}
