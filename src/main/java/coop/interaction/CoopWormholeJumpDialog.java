package coop.interaction;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.impl.campaign.JumpPointInteractionDialogPluginImpl;
import coop.career.CoopCareerIntel;

/** Keeps native transit and substitutes the room's owner-checked anchor recovery. */
public final class CoopWormholeJumpDialog extends JumpPointInteractionDialogPluginImpl {
    private InteractionDialogAPI dialog;

    @Override public void init(InteractionDialogAPI current) {
        dialog = current;
        super.init(current);
    }

    @Override public void optionSelected(String text,Object option) {
        if (dialog != null && option instanceof Enum<?> key && "RETRIEVE_ANCHOR_CONFIRM".equals(key.name())) {
            if (!CoopCareerIntel.recoverManagedWormhole(Global.getSector(),dialog) && dialog.getTextPanel() != null)
                dialog.getTextPanel().addPara("请由原部署人在房间的生涯情报中回收虫洞锚。");
            return;
        }
        super.optionSelected(text,option);
    }
}
