package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;
import java.util.List;
import java.util.Map;

public final class CoopRepairHypershunt extends BaseCommandPlugin {
    @Override public boolean execute(String rule, InteractionDialogAPI dialog,List<Token> args,Map<String,MemoryAPI> scopes) {
        return dialog != null && args.size() == 1 && CoopCareerIntel.repairHypershunt(Global.getSector(), dialog, "run".equals(args.get(0).getString(scopes)));
    }
}
