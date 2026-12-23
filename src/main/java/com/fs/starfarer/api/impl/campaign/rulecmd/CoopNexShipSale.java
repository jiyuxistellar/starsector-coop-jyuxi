package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;
import coop.career.NexPersonalShipSale;

import java.util.List;
import java.util.Map;

public final class CoopNexShipSale extends BaseCommandPlugin {
    @Override public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params, Map<String, MemoryAPI> memory) {
        if (params.size() != 1) return false;
        var sector = Global.getSector();
        var player = CoopCareerIntel.activeLocalPlayer(sector);
        if (player == null) return false;
        return switch (params.get(0).getString(memory)) {
            case "active" -> true;
            case "invalid" -> !NexPersonalShipSale.currentQuote(sector, player, dialog, memory);
            case "settle" -> NexPersonalShipSale.settle(sector, player, dialog, memory);
            default -> false;
        };
    }
}
