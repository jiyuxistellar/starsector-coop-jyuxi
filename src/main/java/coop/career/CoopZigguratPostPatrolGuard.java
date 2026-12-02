package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.rulecmd.BaseCommandPlugin;
import com.fs.starfarer.api.util.Misc.Token;

import java.util.List;
import java.util.Map;

/** A guest-bound native patrol cannot run the local host's player-facing stock dialogue. */
public final class CoopZigguratPostPatrolGuard extends BaseCommandPlugin {
    @Override
    public boolean execute(String rule, InteractionDialogAPI dialog, List<Token> tokens, Map<String, MemoryAPI> memory) {
        if (dialog == null || !(dialog.getInteractionTarget() instanceof CampaignFleetAPI fleet)) return false;
        return NativeZigguratPostPatrol.bound(fleet);
    }
}
