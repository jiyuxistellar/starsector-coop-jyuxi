package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import java.util.List;
import java.util.Map;

/** RC8 resolves command names while loading rules, before it evaluates any conditions. */
public final class CoopMercenaryCommand extends BaseCommandPlugin {
    static boolean enabled() {
        var settings = Global.getSettings();
        return settings != null && settings.getModManager() != null
                && settings.getModManager().isModEnabled("nexerelin");
    }

    @Override public boolean execute(String rule, InteractionDialogAPI dialog, List<Token> tokens,
                                     Map<String,MemoryAPI> scopes) {
        if (!enabled() || dialog == null || tokens.isEmpty()) return false;
        return OptionalCommands.execute(rule, dialog, tokens, scopes);
    }

    // No Nex type in the class resolved by the vanilla rule parser.
    private static final class OptionalCommands {
        static boolean execute(String rule, InteractionDialogAPI dialog, List<Token> params,
                               Map<String,MemoryAPI> scopes) {
            String action = params.get(0).getString(scopes);
            if ("clear".equals(action) && params.size()==1)
                return new Nex_VisualCustomPanel().execute(rule, dialog, params, scopes);
            if (("displayCommander".equals(action) || "processPayment".equals(action)
                    || "reportInsult".equals(action)) && params.size()==1
                    || "reportNonPayment".equals(action) && params.size()==2)
                return new Nex_MercHire().execute(rule, dialog, params, scopes);
            throw new IllegalArgumentException("Unknown co-op mercenary rule action: " + action);
        }
    }
}
