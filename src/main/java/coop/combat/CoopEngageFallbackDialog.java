package coop.combat;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import coop.util.CoopLog;

import java.util.Map;
import java.util.function.Consumer;

/**
 * Fail-safe choice shown only when the vanilla fleet encounter dialog could not be opened.
 *
 * <p>The important invariant is that failure to open the vanilla encounter must not silently start a
 * battle. The former fallback called {@code CampaignUIAPI.startBattle()} immediately, bypassing the
 * player's choice and restoring the exact AI/forced-combat failure that the handoff is meant to
 * prevent. This dialog keeps the campaign interaction modal and makes the user explicitly choose to
 * start combat, retry the normal vanilla encounter, or leave the handoff without starting combat.
 * It does not pretend to reproduce vanilla's full disengage rules; retrying returns to the normal
 * encounter path and declining only cancels this handoff.
 */
final class CoopEngageFallbackDialog implements InteractionDialogPlugin {

    static final String ENGAGE_TEXT = "与敌对舰队交战";
    static final String RETRY_TEXT = "重试原版交战选项";
    static final String DECLINE_TEXT = "暂不交战，返回战役（尚未开战）";
    static final String HEADLINE = "无法打开原版交战选项。";

    static final Object OPTION_ENGAGE = new Object();
    static final Object OPTION_RETRY = new Object();
    static final Object OPTION_DECLINE = new Object();

    private final String fleetName;
    private final Consumer<InteractionDialogAPI> onEngage;
    private final Runnable onRetry;
    private final Runnable onDecline;
    private InteractionDialogAPI dialog;
    private boolean handled;
    private boolean waitingForHost;
    private Consumer<InteractionDialogAPI> requestConsent;
    private java.util.function.Function<InteractionDialogAPI,coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState> consentGate;
    private Runnable cancelConsent;
    void setConsentGate(Consumer<InteractionDialogAPI> request,
            java.util.function.Function<InteractionDialogAPI,coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState> gate,
            Runnable cancel) {requestConsent=request;consentGate=gate;cancelConsent=cancel;}


    CoopEngageFallbackDialog(String fleetName, Consumer<InteractionDialogAPI> onEngage,
                             Runnable onRetry, Runnable onDecline) {
        this.fleetName = fleetName == null || fleetName.isBlank() ? "敌对舰队" : fleetName;
        this.onEngage = onEngage == null ? ignored -> { } : onEngage;
        this.onRetry = onRetry == null ? () -> { } : onRetry;
        this.onDecline = onDecline == null ? () -> { } : onDecline;
    }

    @Override
    public void init(InteractionDialogAPI dialog) {
        this.dialog = dialog;
        try {
            TextPanelAPI text = dialog == null ? null : dialog.getTextPanel();
            if (text != null) {
                text.addPara(HEADLINE);
                text.addPara("目标舰队：" + fleetName);
                text.addPara("尚未开始战斗。你可以明确选择交战、重试原版遭遇界面，或不交战并返回战役。");
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopEngageFallbackDialog.class, "Could not render the safe encounter fallback text", ex);
        }
        renderOptions();
        // Escape is deliberately a no-battle choice. It must never auto-start a battle and should
        // not loop the player back into a dialog that may be unavailable on this frame.
        try {
            if (dialog != null) {
                dialog.setOptionOnEscape(DECLINE_TEXT, OPTION_DECLINE);
        }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopEngageFallbackDialog.class, "Could not bind Escape to decline encounter", ex);
        }
    }

    @Override
    public void optionSelected(String optionText, Object optionData) {
        if (handled) {
            return;
        }
        if (optionData == OPTION_ENGAGE) {
            if(waitingForHost)return;
            if(consentGate!=null){
                coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState gate;
                try {requestConsent.accept(dialog);gate=consentGate.apply(dialog);}
                catch(RuntimeException|LinkageError ex){CoopLog.warn(CoopEngageFallbackDialog.class,"Battle consent gate failed; no battle started",ex);return;}
                if(gate==coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING){
                    waitingForHost=true;
                    if(dialog!=null&&dialog.getTextPanel()!=null)dialog.getTextPanel().addPara("已向主机发送参战邀请，等待主机选择加入或留在大地图。尚未开战。");
                    return;
                }
                if(gate!=coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.READY)return;
            }
            handled = true;
            try {
                onEngage.accept(dialog);
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopEngageFallbackDialog.class, "Explicit engage selection failed", ex);
                keepOpenAfterFailure();
            }
            return;
        }
        if (optionData == OPTION_RETRY) {
            cancelWaitingConsent();
            handled = true;
            dismissCurrent("retry");
            try {
                onRetry.run();
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopEngageFallbackDialog.class, "Could not retry normal encounter", ex);
            }
            return;
        }
        if (optionData == OPTION_DECLINE) {
            cancelWaitingConsent();
            handled = true;
            dismissCurrent("decline");
            try {
                onDecline.run();
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopEngageFallbackDialog.class, "Could not decline fallback encounter", ex);
            }
        }
    }

    @Override
    public void optionMousedOver(String optionText, Object optionData) {
    }

    @Override
    public void advance(float amount) {
        if(!waitingForHost||handled||consentGate==null)return;
        coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState state;
        try{state=consentGate.apply(dialog);}catch(RuntimeException|LinkageError ex){cancelWaitingConsent();CoopLog.warn(CoopEngageFallbackDialog.class,"Battle consent poll failed; no battle started",ex);return;}
        if(state==coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING)return;
        waitingForHost=false;
        if(state==coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.READY){
            handled=true;
            try{onEngage.accept(dialog);}catch(RuntimeException|LinkageError ex){keepOpenAfterFailure();}
        }else if(dialog!=null&&dialog.getTextPanel()!=null)dialog.getTextPanel().addPara("邀请已取消或超时，未开始战斗。可以重试或返回战役。");
    }
    private void cancelWaitingConsent(){if(waitingForHost&&cancelConsent!=null)cancelConsent.run();waitingForHost=false;}


    @Override
    public void backFromEngagement(EngagementResultAPI battleResult) {
    }

    @Override
    public Object getContext() {
        return null;
    }

    @Override
    public Map<String, MemoryAPI> getMemoryMap() {
        return Map.of();
    }

    void close() {
        cancelWaitingConsent();
        InteractionDialogAPI current = dialog;
        dialog = null;
        handled = true;
        if (current == null) {
            return;
        }
        try {
            current.dismiss();
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopEngageFallbackDialog.class, "Could not close fallback encounter dialog", ex);
        }
    }

    private void dismissCurrent(String reason) {
        InteractionDialogAPI current = dialog;
        dialog = null;
        try {
            if (current != null) {
                current.dismiss();
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopEngageFallbackDialog.class,
                    "Could not dismiss fallback before " + reason, ex);
        }
    }

    private void renderOptions() {
        try {
            OptionPanelAPI options = dialog == null ? null : dialog.getOptionPanel();
            if (options == null) {
                return;
            }
            options.clearOptions();
            options.addOption(ENGAGE_TEXT, OPTION_ENGAGE,
                    "明确选择后立即开始联机战斗；不会自动开战。");
            options.addOption(RETRY_TEXT, OPTION_RETRY,
                    "尝试重新打开游戏原版遭遇选项。选择此项不会开始战斗。");
            options.addOption(DECLINE_TEXT, OPTION_DECLINE,
                    "关闭本次交接并返回战役，不会开始战斗；之后可能再次出现该敌对舰队的遭遇选项。");
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopEngageFallbackDialog.class, "Could not render safe encounter options", ex);
        }
    }

    private void keepOpenAfterFailure() {
        handled = false;
        renderOptions();
        try {
            if (dialog != null) {
                dialog.setOptionOnEscape(DECLINE_TEXT, OPTION_DECLINE);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // The options remain the primary path out.
        }
    }
}
