package coop.time;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.JumpPointInteractionDialogPluginImpl;

/** Stock jump-point UI only; custom gates/story dialogs keep their existing pause rules. */
public final class CoopJumpUiPolicy {
    private CoopJumpUiPolicy() { }

    public static boolean nativeJumpDialog(InteractionDialogAPI dialog) {
        try {
            return dialog != null && dialog.getInteractionTarget() instanceof JumpPointAPI
                    && dialog.getPlugin() != null
                    && (dialog.getPlugin().getClass() == JumpPointInteractionDialogPluginImpl.class
                        || dialog.getPlugin() instanceof coop.interaction.CoopWormholeJumpDialog);
        } catch (RuntimeException | LinkageError unavailable) { return false; }
    }

    public static boolean continuesWorld(CampaignUIAPI ui) {
        try {
            if (ui == null || ui.isShowingMenu() || ui.getCurrentCoreTab() != null) return false;
            var dialog = ui.getCurrentInteractionDialog();
            return (nativeJumpDialog(dialog) || coop.interaction.CoopJumpInteractionHold.activeDeniedDialog(dialog))
                    && dialog.getOptionPanel() != null
                    && dialog.getOptionPanel().getOptionDataBeingConfirmed() == null;
        } catch (RuntimeException | LinkageError unavailable) { return false; }
    }
}
