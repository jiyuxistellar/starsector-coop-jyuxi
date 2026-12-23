package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;
import java.util.*;

public final class CoopProductionPicker extends BaseCommandPlugin {
    @Override public boolean execute(String rule,InteractionDialogAPI dialog,List<Token> args,Map<String,MemoryAPI> memory) {
        if(args.size()!=1)return false;
        return CoopCareerIntel.productionPicker(Global.getSector(),dialog,memory,args.get(0).getString(memory));
    }
}
