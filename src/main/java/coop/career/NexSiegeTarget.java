package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import exerelin.campaign.intel.groundbattle.*;
import exerelin.campaign.intel.groundbattle.plugins.FireSupportAbilityPlugin;

/** Selects the industry in the same order as D's siege ability, keeping the funding fleet fixed. */
final class NexSiegeTarget {
    static String industry(IntelInfoPlugin intel,CampaignFleetAPI fleet){
        if(!(intel instanceof GroundBattleIntel battle) || battle.getOutcome()!=null || fleet.getCommander()==null)return null;
        if(!(battle.getSide(true).getAbilityById("fireSupport") instanceof FireSupportAbilityPlugin fire)
                || fire.getDisabledReason(fleet.getCommander())!=null)return null;
        var ai=new GroundBattleAI(battle,true,true,false);
        ai.getInfo();
        var valid=fire.getTargetIndustries();
        if(valid.isEmpty() || ai.getIndustriesWithEnemySorted().stream().noneMatch(c->valid.contains(c.industry)))return null;
        return valid.get(0).getIndustry().getId();
    }
    private NexSiegeTarget(){}
}
