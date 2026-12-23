package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;

import java.util.List;
import java.util.Map;

public final class CoopSpySatelliteDialog extends BaseCommandPlugin {
    @Override
    public boolean execute(String ruleId,InteractionDialogAPI dialog,List<Token> args,Map<String,MemoryAPI> memory) {
        return args.size()==1 && CoopCareerIntel.spySatelliteDialog(Global.getSector(),dialog,args.get(0).getString(memory));
    }
}
