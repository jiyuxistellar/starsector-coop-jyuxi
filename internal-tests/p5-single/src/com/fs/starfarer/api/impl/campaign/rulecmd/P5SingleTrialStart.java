package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.CharacterCreationData;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopNetStartupConfig;
import internal.p5.start.SingleTrial;
import java.util.List;
import java.util.Map;

/** The only entry that can allocate the starting ships. The back option never invokes this command. */
public final class P5SingleTrialStart extends BaseCommandPlugin {
    @Override public boolean execute(String rule, InteractionDialogAPI dialog, List<Misc.Token> params,
                                    Map<String, MemoryAPI> memory) {
        var local = memory.get("local");
        coop.presence.Flight.log("INPUT","TRIAL_ENTRY","CALLBACK","INFO","CONTROL_ONLY","","","","","control","SINGLE_TRIAL");
        if (local == null || !(local.get("$characterData") instanceof CharacterCreationData data)) return false;
        if (data.isDone() || SingleTrial.claimed(data)) return false;
        var cfg = CoopNetStartupConfig.fromSystemProperties();
        if (!SingleTrial.available(data, cfg)) {
        coop.presence.Flight.log("START","TRIAL_REFUSED","CHECK","HOLD","NOT_AVAILABLE","","","","");
            dialog.getTextPanel().addPara("单敌试航未启用。请核对原版 RC8、配套模组、房主或客席角色、普通模式、种子 MN-987654321、标准大小和混合星龄。");
            FireAll.fire(null, dialog, memory, "InitNewGameChoices");
            return false;
        }
        SingleTrial.choose(data, cfg.role(), () -> FireAll.fire(null, dialog, memory, "NGCDifficultyOptions"));
        return true;
    }
}
