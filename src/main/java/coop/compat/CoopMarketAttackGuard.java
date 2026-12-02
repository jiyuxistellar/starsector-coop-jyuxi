package coop.compat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import coop.util.CoopLog;

/** Validate both the click and deferred execution; a menu snapshot is not a live defense target. */
final class CoopMarketAttackGuard {
    static boolean allow(InteractionDialogPlugin plugin,InteractionDialogAPI dialog,Object option){
        if(!"mktEngage".equals(option)||!(plugin instanceof RuleBasedInteractionDialogPluginImpl nativeMarket)
                ||dialog==null||dialog.getInteractionTarget()==null||dialog.getInteractionTarget().getMarket()==null)return true;
        try{
            if(CoopMarketDefenseQuery.target(dialog.getInteractionTarget())!=null)return true;
            CoopLog.info(CoopMarketAttackGuard.class,"Coop rejected stale market attack: no live native defense target; rebuilding military menu");
            nativeMarket.optionSelected(null,"marketConsiderHostile");
        }catch(RuntimeException|LinkageError ex){
            CoopLog.warn(CoopMarketAttackGuard.class,"Coop market defense validation failed; no native engagement was started",ex);
        }
        var panel=dialog.getOptionPanel();
        if(panel!=null&&panel.hasOption(option)){
            panel.setEnabled(option,false);panel.setTooltip(option,"当前没有有效的防御舰队目标，请返回后重新查看军事行动。");
        }
        return false;
    }
}
