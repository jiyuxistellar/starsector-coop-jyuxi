package coop.compat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;

/** A stale pursuit menu must not construct BattleCreationContext with null combined fleets. */
final class CoopPursuitContextGuard {
    static boolean pursuit(Object option){return option instanceof FleetInteractionDialogPluginImpl.OptionId id&&id==FleetInteractionDialogPluginImpl.OptionId.PURSUE;}
    static boolean valid(BattleAPI battle){
        if(battle==null||battle.isDone()||!battle.isPlayerInvolved())return false;
        battle.genCombined();
        var player=battle.getPlayerCombined();var other=battle.getNonPlayerCombined();
        return player!=null&&other!=null&&player.getFleetData()!=null&&other.getFleetData()!=null
            &&player.getFleetData().getNumMembers()>0&&other.getFleetData().getNumMembers()>0;
    }
    static boolean allow(InteractionDialogPlugin delegate,InteractionDialogAPI dialog,Object option){
        if(option==FleetInteractionDialogPluginImpl.OptionId.ENGAGE&&delegate.getContext() instanceof FleetEncounterContextPlugin c
                &&c.getBattle()!=null&&c.getBattle().isDone()){
            if(dialog!=null){if(dialog.getTextPanel()!=null)dialog.getTextPanel().addPara("本次遭遇已结束，请关闭交互后重新接触目标。");dialog.dismiss();}
            return false;
        }
        if((CoopEncounterSideView.settlement(option)||option==FleetInteractionDialogPluginImpl.OptionId.CUT_COMM) && delegate instanceof FleetInteractionDialogPluginImpl nativeSettlement) {
            try {
                if(nativeSettlement.getContext() instanceof FleetEncounterContextPlugin context) {
                    BattleAPI battle=context.getBattle();
                    // A spectator has no player side by design. Leaving/refreshing an unjoined
                    // NPC fight is not player victory settlement and needs no reward snapshot.
                    if(battle!=null&&(option==FleetInteractionDialogPluginImpl.OptionId.LEAVE
                            ||option==FleetInteractionDialogPluginImpl.OptionId.CONTINUE_ONGOING_BATTLE)
                            &&!battle.isPlayerInvolved()&&battle.getPlayerSide()==null
                            &&battle.getPlayerSideSnapshot()==null)return true;
                    if(battle==null)return true;
                    var view=CoopEncounterSideView.view(battle);
                    if(view.getPlayerSide()!=null&&view.getNonPlayerSide()!=null)return true;
                    if(dialog!=null && dialog.getTextPanel()!=null)dialog.getTextPanel().addPara("当前战后上下文已失效，缺少原生结算快照；本次操作已停止，请保留日志。");
                    if(dialog!=null)dialog.dismiss();
                    return false;
                }
            }catch(RuntimeException|LinkageError ex){return false;}
        }
        if(!(pursuit(option)||option==FleetInteractionDialogPluginImpl.OptionId.CONTINUE_INTO_BATTLE)||!(delegate instanceof FleetInteractionDialogPluginImpl nativePlugin))return true;
        try{
            Object context=nativePlugin.getContext();
            if(context instanceof FleetEncounterContextPlugin encounter&&valid(encounter.getBattle()))return true;
        }catch(RuntimeException|LinkageError ex){ /* stale native state must not reach startBattle */ }
        if(dialog!=null){
            if(dialog.getTextPanel()!=null)dialog.getTextPanel().addPara("战后舰队状态已变化，当前没有可用的追击双方。请结束本次交互后重新接触敌人。");
            if(dialog.getOptionPanel()!=null)dialog.getOptionPanel().setEnabled(option,false);
        }
        return false;
    }
}
