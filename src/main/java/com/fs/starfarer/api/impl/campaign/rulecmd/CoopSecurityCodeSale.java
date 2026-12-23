package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.PersonalSecurityCode;
import java.util.List;
import java.util.Map;

public final class CoopSecurityCodeSale extends BaseCommandPlugin {
    @Override public boolean execute(String rule, InteractionDialogAPI dialog, List<Token> args, Map<String, MemoryAPI> memory) {
        if (args.size() != 1) return false;
        String action = args.get(0).getString(memory);
        return ("matches".equals(action) || "buy".equals(action)) && PersonalSecurityCode.checkout(dialog, memory, "matches".equals(action));
    }
}
