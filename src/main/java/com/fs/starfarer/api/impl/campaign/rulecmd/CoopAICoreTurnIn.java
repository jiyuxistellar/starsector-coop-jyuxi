package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.CommandPlugin;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.AICores;
import com.fs.starfarer.api.util.Misc;
import coop.compat.CoopAICoreTurnInDialog;
import coop.compat.CoopNexPublicAccess;
import coop.util.CoopLog;

import java.util.List;
import java.util.Map;

/** Selects the same native AI core command as the engine's enabled mod. */
public final class CoopAICoreTurnIn extends BaseCommandPlugin {
    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Misc.Token> params,
                           Map<String, MemoryAPI> memoryMap) {
        return nativeCommand().execute(ruleId, CoopAICoreTurnInDialog.wrap(dialog), params, memoryMap);
    }

    private static CommandPlugin nativeCommand() {
        var settings = Global.getSettings();
        if (settings != null && settings.getModManager() != null && settings.getModManager().isModEnabled("nexerelin")) {
            try {
                Class<?> type = Class.forName("com.fs.starfarer.api.impl.campaign.rulecmd.Nex_AICores",
                        false, CoopAICoreTurnIn.class.getClassLoader());
                return (CommandPlugin) CoopNexPublicAccess.construct(type);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                CoopLog.warn(CoopAICoreTurnIn.class, "Could not load Nexerelin AI core picker", failure);
            }
        }
        return new AICores();
    }
}
