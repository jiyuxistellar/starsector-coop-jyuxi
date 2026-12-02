package coop.time;

import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CoreUITabId;

/** Screen pause only. The native UI still owns all input and its normal actions. */
public final class CoopCoreUiPolicy {
    private CoopCoreUiPolicy(){}
    public static boolean continuesWorld(CampaignUIAPI ui){
        try{
            if(ui==null||ui.isShowingMenu()||ui.getCurrentInteractionDialog()!=null)return false;
            CoreUITabId tab=ui.getCurrentCoreTab();
            return tab==CoreUITabId.CHARACTER||tab==CoreUITabId.FLEET||tab==CoreUITabId.REFIT
                    ||tab==CoreUITabId.CARGO||tab==CoreUITabId.OUTPOSTS;
        }catch(RuntimeException|LinkageError ex){return false;}
    }
}
