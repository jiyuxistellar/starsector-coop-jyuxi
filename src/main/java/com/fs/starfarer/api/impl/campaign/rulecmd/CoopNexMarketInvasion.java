package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;
import java.util.List;
import java.util.Map;

public final class CoopNexMarketInvasion extends BaseCommandPlugin {
    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params, Map<String, MemoryAPI> scopes) {
        var sector = Global.getSector();
        String action = params.isEmpty() ? "invade" : params.get(0).getString(scopes);
        return switch (action) {
            case "tutorial" -> CoopCareerIntel.acceptNexGroundTutorial(sector, dialog);
            case "tutorialGuard" -> CoopCareerIntel.blocksStockGroundTutorial(sector);
            case "tutorialMenu" -> CoopCareerIntel.nexGroundTutorialContact(sector, dialog, "");
            case "start", "finish", "help" -> {
                if (CoopCareerIntel.nexGroundTutorialContact(sector, dialog, action)) yield true;
                if (dialog != null) dialog.getTextPanel().addPara("请由登记的舰队在伊尔姆完成本次教程。");
                yield false;
            }
            case "invade" -> CoopCareerIntel.confirmNexMarketInvasion(sector, dialog);
            default -> false;
        };
    }
}
