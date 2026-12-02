package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.campaign.CoopStockDerelictWake;
import java.util.List;
import java.util.Map;

public final class CoopStockDerelictExplore extends BaseCommandPlugin {
    @Override public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params, Map<String, MemoryAPI> memory) {
        return params.size() == 1 && CoopStockDerelictWake.choose(params.get(0).getString(memory), dialog, memory);
    }
}
