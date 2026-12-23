package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;
import coop.career.NexPersonalMercenaries;

import java.util.List;
import java.util.Map;

public final class CoopNexMercenaryDeal extends BaseCommandPlugin {
    @Override public boolean execute(String rule, InteractionDialogAPI dialog, List<Token> params, Map<String, MemoryAPI> scopes) {
        if (!CoopMercenaryCommand.enabled()) return false;
        var sector = Global.getSector();
        var owner = CoopCareerIntel.activeLocalPlayer(sector);
        if (owner == null || dialog == null || params.size() != 1) return false;
        return NexPersonalMercenaries.dialog(sector, owner, dialog, scopes, params.get(0).getString(scopes));
    }
}
