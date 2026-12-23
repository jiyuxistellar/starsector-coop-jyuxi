package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopGalatiaReport;

import java.util.List;
import java.util.Map;

public final class CoopGalatiaCourier extends BaseCommandPlugin {
    @Override public boolean execute(String id,InteractionDialogAPI dialog,List<Token> params,Map<String,MemoryAPI> scopes) {
        return params.size()==1 && CoopGalatiaReport.rule(dialog,scopes,"deliver".equals(params.get(0).getString(scopes)));
    }
}
