package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;

import java.util.List;
import java.util.Map;

public final class CoopDebrisTransmitter extends BaseCommandPlugin {
    @Override public boolean execute(String rule, InteractionDialogAPI dialog, List<Token> args, Map<String, MemoryAPI> scopes) {
        if (!"coopDebrisTransmitter33".equals(rule) || args.size() != 1) return false;
        String mode=args.get(0).getString(scopes);
        if (!"matches".equals(mode) && !"run".equals(mode)) return false;
        return CoopCareerIntel.transmitter(Global.getSector(), dialog, "run".equals(mode));
    }
}
