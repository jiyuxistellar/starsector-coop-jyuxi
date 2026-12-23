package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.campaign.CoopPersonalBarOffer;

import java.util.List;
import java.util.Map;

public final class CoopScientistSalvage extends BaseCommandPlugin {
    @Override public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params,
                                     Map<String, MemoryAPI> memories) {
        if (dialog == null || params.size() != 1) return false;
        boolean keepCore = "keep".equals(params.get(0).getString(memories));
        if (CoopPersonalBarOffer.salvageScientistCache(dialog, memories, keepCore)) return true;
        dialog.getTextPanel().addPara("这份科研缓存没有可供本人领取的回执，或已处理。");
        return false;
    }
}
