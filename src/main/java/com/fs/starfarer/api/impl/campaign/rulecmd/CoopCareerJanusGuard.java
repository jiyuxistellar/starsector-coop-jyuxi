package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc;
import coop.career.CoopCareerIntel;
import coop.career.NativeJanusConclusion;

import java.util.List;
import java.util.Map;

/** True for the native Baird selection only while the player must use their personal Intel choice. */
public final class CoopCareerJanusGuard extends BaseCommandPlugin {
    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog,
                           List<Misc.Token> params, Map<String, MemoryAPI> memoryMap) {
        var sector = Global.getSector();
        if (params.isEmpty()) return NativeJanusConclusion.blocksNativeSelection(sector);
        if (dialog == null || !"relay".equals(params.get(0).getString(memoryMap))) return false;
        if (CoopCareerIntel.academyContactMenu(sector, dialog, "CONCLUDE")) return true;
        dialog.getTextPanel().addPara("这次会谈已登记给获授权的舰队，可在生涯情报查看。");
        return true;
    }
}
