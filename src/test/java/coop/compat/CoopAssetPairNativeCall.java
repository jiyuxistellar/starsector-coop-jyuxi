package coop.compat;

import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.rewards.CoopSharedRewardService;
import java.util.Set;

public final class CoopAssetPairNativeCall {
    private CoopAssetPairNativeCall(){}
    public static void continueVictory(InteractionDialogPlugin plugin,CoopSharedRewardService rewards,Set<String> players,Runnable action){
        CoopNativeRewardHooks.run(plugin,null,rewards,players,OptionId.CONTINUE_FROM_VICTORY_TRIGGERS,"",action);
    }
}
