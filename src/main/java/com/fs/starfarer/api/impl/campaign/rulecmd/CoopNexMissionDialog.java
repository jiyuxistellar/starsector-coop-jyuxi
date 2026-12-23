package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc;
import coop.career.CoopCareerIntel;
import java.util.List;
import java.util.Map;

/** Routes an owned contract's stock button through the same career transaction as the Intel screen. */
public final class CoopNexMissionDialog extends BaseCommandPlugin {
    @Override public boolean execute(String ruleId,InteractionDialogAPI dialog,List<Misc.Token> params,Map<String,MemoryAPI> scopes) {
        if (params.size()!=2 || dialog==null) return false;
        String mode = params.get(0).getString(scopes), option = params.get(1).getString(scopes);
        if ("matchRemnantMerit".equals(mode) || "runRemnantMerit".equals(mode))
            return CoopCareerIntel.personalNexRemnantEnding(Global.getSector(), dialog, scopes, option, "runRemnantMerit".equals(mode));
        if ("matchAdminSelection".equals(mode) && (option == null || !option.startsWith("nex_donateAdmin_select_"))) return false;
        return CoopCareerIntel.personalNexDialog(Global.getSector(),dialog,scopes,option,"open".equals(mode));
    }
}
