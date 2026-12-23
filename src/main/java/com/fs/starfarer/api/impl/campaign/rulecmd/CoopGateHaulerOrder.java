package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CareerGateHauler;
import coop.career.CoopCareerIntel;

import java.util.List;
import java.util.Map;

public final class CoopGateHaulerOrder extends BaseCommandPlugin {
    @Override public boolean execute(String rule, InteractionDialogAPI dialog, List<Token> params, Map<String, MemoryAPI> scopes) {
        return dialog != null && CareerGateHauler.nativeHauler(dialog.getInteractionTarget())
                && CoopCareerIntel.activeLocalPlayer(Global.getSector()) != null;
    }
}
