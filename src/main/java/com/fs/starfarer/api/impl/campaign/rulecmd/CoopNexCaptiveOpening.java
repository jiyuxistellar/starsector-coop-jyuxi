package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;

import java.util.List;
import java.util.Map;

public final class CoopNexCaptiveOpening extends BaseCommandPlugin {
    @Override public boolean execute(String id, InteractionDialogAPI dialog, List<Token> args, Map<String,MemoryAPI> scopes) {
        if (dialog == null || args.size() != 1) return false;
        return switch (args.get(0).getString(scopes)) {
            case "remember" -> CoopCareerIntel.guestCaptiveOpening(Global.getSector(),dialog,scopes,true);
            case "decide" -> {
                if (!CoopCareerIntel.guestCaptiveOpening(Global.getSector(),dialog,scopes,false))
                    dialog.getTextPanel().addPara("暂时无法登记这份答复。请重连房主后回到酒馆继续。");
                yield true;
            }
            default -> false;
        };
    }
}
