package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc;
import coop.career.CoopCareerIntel;
import coop.career.PersonalCommissions;
import java.util.List;
import java.util.Map;

/** Guest decisions use the same validated player-owned contract as the career Intel. */
public final class CoopPersonalCommissionContact extends BaseCommandPlugin {
    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Misc.Token> params,
                           Map<String, MemoryAPI> scopes) {
        if (dialog == null || params.isEmpty()) return false;
        String action = params.get(0).getString(scopes);
        boolean issuer = PersonalCommissions.isIssuerContact(dialog) && scopes != null
                && scopes.get(MemKeys.LOCAL) == dialog.getInteractionTarget().getActivePerson().getMemoryWithoutUpdate();
        if ("issuer".equals(action)) return issuer;
        var panel = dialog.getOptionPanel();
        if ("back".equals(action) && issuer) {
            PersonalCommissions.returnToContact(dialog);
            return true;
        }
        String message = "请联系签发委任的行政官或驻军指挥官，也可在情报的个人势力委任中办理。";
        if (issuer && ("sign".equals(action) || "resign".equals(action)))
            message = CoopCareerIntel.requestContactCommission(Global.getSector(), dialog, "resign".equals(action));
        dialog.getTextPanel().addPara(message);
        panel.clearOptions();
        if (issuer) panel.addOption("返回联系人", PersonalCommissions.BACK);
        String leave = dialog.getInteractionTarget() != null && dialog.getInteractionTarget().getActivePerson() != null
                ? "cutCommLink" : "marketLeave";
        panel.addOption("cutCommLink".equals(leave) ? "切断通讯链接" : "离开", leave);
        panel.setShortcut(leave, 1, false, false, false, true);
        return true;
    }
}
