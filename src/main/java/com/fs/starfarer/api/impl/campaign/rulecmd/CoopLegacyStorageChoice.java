package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.net.CoopNetPump;
import java.util.List;
import java.util.Map;

public class CoopLegacyStorageChoice extends BaseCommandPlugin {
    @Override public boolean execute(String rule, InteractionDialogAPI dialog,List<Token> params,Map<String,MemoryAPI> scopes) {
        var sector=Global.getSector();
        if(sector==null || dialog==null || dialog.getInteractionTarget()==null || params.isEmpty())return false;
        var market=dialog.getInteractionTarget().getMarket();
        if(market==null || sector.getCampaignUI()==null || sector.getCampaignUI().getCurrentInteractionDialog()!=dialog)return false;
        boolean confirm="confirm".equals(params.get(0).getString(scopes));
        for(var script:sector.getTransientScripts())if(script instanceof CoopNetPump pump){
            var runtime=pump.campaignReplicatorForBridge();
            if(runtime==null || !runtime.chooseLegacyStorage(market,confirm))return false;
            if(confirm)dialog.dismiss();
            return true;
        }
        return false;
    }
}
