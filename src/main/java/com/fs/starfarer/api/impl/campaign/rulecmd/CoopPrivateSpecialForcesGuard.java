package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc;

import java.util.List;
import java.util.Map;

public final class CoopPrivateSpecialForcesGuard extends BaseCommandPlugin {
    @Override public boolean execute(String rule, InteractionDialogAPI dialog, List<Misc.Token> args, Map<String, MemoryAPI> scopes) {
        if (dialog == null || !(dialog.getInteractionTarget() instanceof CampaignFleetAPI fleet)
                || !fleet.getMemoryWithoutUpdate().contains("$coopPersonalSpecialForcesOwner")) return false;
        if (args.isEmpty()) return true;
        String option = args.get(0).getString(scopes);
        return option != null && (option.startsWith("nex_configSF") || option.startsWith("nex_sf_") || option.startsWith("nex_psf"));
    }
}
