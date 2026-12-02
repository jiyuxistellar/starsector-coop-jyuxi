package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;

import java.util.List;
import java.util.Map;

/** The guest chooses the original offer locally and confirms the room's actual quote in Intel. */
public class CoopGuestMilitaryBountyAcceptance extends BaseCommandPlugin {
    @Override public boolean execute(String rule, InteractionDialogAPI dialog, List<Token> params, Map<String, MemoryAPI> memory) {
        if (dialog == null || params.size() != 2) return false;
        String mode = params.get(0).getString(memory);
        boolean bar = "bar".equals(params.get(1).getString(memory));
        if ("eligible".equals(mode)) return CoopCareerIntel.isGuestMilitaryBountySelection(dialog, memory, bar);
        if (!"request".equals(mode)) return false;
        boolean sent = CoopCareerIntel.requestGuestMilitaryBounty(Global.getSector(), dialog, memory, bar);
        dialog.getTextPanel().addPara(sent ? "已向房主核对报价。请在生涯情报确认接取。"
                : "暂无法联系房主核对这份赏金。请保持联机并在当前市场重试。");
        return true;
    }
}
