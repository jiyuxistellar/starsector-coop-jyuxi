package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CheapCommodityTrade;
import java.util.*;

public final class CoopCheapCommodity extends BaseCommandPlugin {
    @Override public boolean execute(String rule,InteractionDialogAPI dialog,List<Token> args,Map<String,MemoryAPI> scopes){
        return args.size()==1 && CheapCommodityTrade.checkout(dialog,scopes,"matches".equals(args.get(0).getString(scopes)));
    }
}
