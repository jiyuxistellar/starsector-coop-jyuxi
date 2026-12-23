package com.fs.starfarer.api.impl.campaign.rulecmd;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;
import java.util.*;

public final class CoopSharedWreck extends BaseCommandPlugin {
    @Override public boolean execute(String rule,InteractionDialogAPI dialog,List<Token> args,Map<String,MemoryAPI> scopes){
        return args.size()==2 && CoopCareerIntel.wreck(Global.getSector(),dialog,scopes,args.get(1).getString(scopes),"run".equals(args.get(0).getString(scopes)));
    }
}
