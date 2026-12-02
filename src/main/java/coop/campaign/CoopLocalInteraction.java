package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CoreUITabId;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import coop.combat.CoopBattleBridge;
import coop.compat.CoopFleetInteractionDialogWrapper;
import coop.interaction.CoopJumpInteractionHold;
import coop.time.CoopMarketTradePolicy;
import coop.util.CoopLog;

import java.util.Objects;
import java.util.function.Predicate;

/** Reads the campaign UI once and retains it only for the current pump callback. */
public final class CoopLocalInteraction {
    public static final String COLONY_MANAGEMENT_ID = "coop:colony-management";
    public static final String COLONY_MANAGEMENT_NAME = "colony management";
    private static final Target NONE = new Target(null, null);
    private static final Target COLONY_MANAGEMENT = new Target(COLONY_MANAGEMENT_ID, COLONY_MANAGEMENT_NAME);

    public record Target(String id, String name) {}

    private final CampaignUIAPI ui;
    private final InteractionDialogAPI dialog;
    private final SectorEntityToken entity;
    private final Target visible;
    private final Target claim;
    private final CoopJumpInteractionHold.Target transit;
    private final boolean battleOwned;

    private CoopLocalInteraction(CampaignUIAPI ui, InteractionDialogAPI dialog, SectorEntityToken entity,
                                 Target visible, Target claim, CoopJumpInteractionHold.Target transit, boolean battleOwned) {
        this.ui = ui;
        this.dialog = dialog;
        this.entity = entity;
        this.visible = visible;
        this.claim = claim;
        this.transit = transit;
        this.battleOwned = battleOwned;
    }

    public static CoopLocalInteraction observe(SectorAPI sector, boolean guest, CoopJumpInteractionHold hold,
                                               Predicate<InteractionDialogAPI> battleOwnsDialog) {
        CampaignUIAPI ui = sector.getCampaignUI();
        if (guest) CoopCommissionSync.gateGuestOptions(ui);
        else CoopCommissionSync.ensureIssuerExit(ui);
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        var entity = dialog != null && !CoopJumpInteractionHold.deniedDialog(dialog) ? dialog.getInteractionTarget() : null;
        var target = entity == null ? NONE : new Target(CoopMarketTradePolicy.interactionEntityId(entity), entity.getName());

        var jump = hold.current(sector, dialog);
        boolean jumping = hold.inNativeTransition(sector);
        var held = jump == null ? null : new Target(jump.entityId(), jump.entityName());
        if (held != null && !jumping) target = held;
        if (!jumping && ui != null && ui.getCurrentCoreTab() == null && battleOwnsDialog.test(dialog)) {
            return new CoopLocalInteraction(ui, dialog, entity, target, target, jump, true);
        }
        if (colonyManagementOpen(ui)) target = COLONY_MANAGEMENT;
        var claim = jumping && held != null ? held : target;
        return new CoopLocalInteraction(ui, dialog, entity, target, claim, jump, false);
    }

    public Target visible() { return visible; }
    public Target claim() { return claim; }
    public boolean battleOwned() { return battleOwned; }

    public boolean clearTransitAfterRejection() {
        return transit == null || Objects.equals(visible.id(), transit.entityId());
    }

    public String battleRequestTarget() {
        return entity != null && Objects.equals(claim.id(), CoopMarketTradePolicy.interactionEntityId(entity))
                ? CoopBattleBridge.guestFleetInteractionTarget(dialog) : "";
    }

    public void dismissRejected(String banner) {
        dismissRejected(ui, dialog, visible.id(), banner);
    }

    public static void dismissRejected(CampaignUIAPI ui, InteractionDialogAPI dialog, String entityId, String banner) {
        if (banner != null) {
            if (ui != null) ui.addMessage(banner);
            CoopLog.info(CoopLocalInteraction.class, "Coop force-closing rejected interaction dialog entityId=" + entityId);
            if (dialog != null && ui != null && ui.getCurrentCoreTab() != null) {
                CoopLog.warn(CoopLocalInteraction.class, "Coop force-closing a rejected dialog while core tab "
                        + ui.getCurrentCoreTab() + " is open entityId=" + entityId);
            }
        }
        if (dialog != null) {
            var sector = Global.getSector();
            if (CoopFleetInteractionDialogWrapper.prepareRejectedDismissal(dialog,
                    sector == null ? null : sector.getPlayerFleet())) dialog.dismiss();
        } else if (COLONY_MANAGEMENT_ID.equals(entityId) && colonyManagementOpen(ui)) {
            ui.showCoreUITab(CoreUITabId.INTEL);
        }
    }

    private static boolean colonyManagementOpen(CampaignUIAPI ui) {
        return ui != null && ui.getCurrentCoreTab() == CoreUITabId.OUTPOSTS;
    }
}
