package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;
import coop.career.CoopScavengerCharts;
import coop.fleet.CoopMirrorTags;

import java.util.List;
import java.util.Map;

/** A stale stock confirmation cannot sell a chart already held for a player. */
public final class CoopScavengerChartGuard extends BaseCommandPlugin {
    private static final String CONFIRM = "coopScavengerChartBuy.";

    @Override public boolean execute(String rule, InteractionDialogAPI dialog, List<Token> params,
                                     Map<String, MemoryAPI> memoryMap) {
        if (dialog == null || !(dialog.getInteractionTarget() instanceof CampaignFleetAPI fleet)) return false;
        var fleetMemory = fleet.getMemoryWithoutUpdate();
        if (params.isEmpty()) return CoopScavengerCharts.saleHeld(fleet)
                || fleetMemory != null && fleetMemory.contains(CoopMirrorTags.NPC_MIRROR_TAG);
        String mode = params.get(0).getString(memoryMap);
        if ("confirm".equals(mode) || "buy".equals(mode)) {
            if (params.size() != 2) return false;
            String option = params.get(1).getString(memoryMap);
            if (option == null || !option.startsWith(CONFIRM)) return false;
            if ("buy".equals(mode)) dialog.getTextPanel().addPara(CoopCareerIntel.buyScavengerChart(dialog, option.substring(CONFIRM.length())));
            return true;
        }
        var offer = CoopCareerIntel.scavengerChart(dialog);
        if ("available".equals(mode)) return offer != null;
        if (!"quote".equals(mode)) return false;
        if (offer == null) {
            dialog.getTextPanel().addPara("航图报价已变化，请重新查看。");
            return false;
        }
        dialog.getTextPanel().addPara(offer.detail());
        var panel = dialog.getOptionPanel();
        panel.clearOptions();
        panel.addOption("支付报价并领取航图", CONFIRM + offer.revision());
        panel.addOption("暂不交易", "buyHTDataNeverMind");
        return true;
    }
}
