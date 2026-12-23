package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;
import java.util.List;
import java.util.Map;

/** Leaves stock mining available whenever the connected D campaign adapter is absent. */
public final class CoopNexMiningStart extends BaseCommandPlugin {
    @Override public boolean execute(String id,InteractionDialogAPI dialog,List<Token> args,Map<String,MemoryAPI> scopes) {
        boolean perform="record".equals(args.get(0).getString(scopes));
        return CoopCareerIntel.roomMining(Global.getSector(),dialog,scopes,perform);
    }
}
