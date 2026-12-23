package coop.compat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.impl.campaign.rulecmd.SetStoryOption;
import com.fs.starfarer.api.ui.TooltipMakerAPI;

/** Observe RC8's native confirmation. The engine alone spends the point between these callbacks. */
public final class CoopStoryConfirmation implements StoryPointActionDelegate {
    public interface Observer {
        boolean allowed();
        String before();
        void after(String operation);
    }
    private final StoryPointActionDelegate delegate;
    private final Observer observer;
    private String operation;
    private final HeldChoice held=new HeldChoice();
    // Only the same, previously enabled native button can be released. Never
    // manufacture a story option, enable a native refusal or revive a paid row.
    static final class HeldChoice {
        private com.fs.starfarer.api.ui.ButtonAPI blocked;
        void update(com.fs.starfarer.api.ui.ButtonAPI button,boolean eligible,boolean terminal,
                    java.util.function.Consumer<Boolean> set){
            if(blocked!=button)blocked=null;
            if(terminal){blocked=null;if(button==null||button.isEnabled())set.accept(false);return;}
            if(!eligible){
                if(button==null){set.accept(false);return;}
                if(button.isEnabled()){blocked=button;set.accept(false);}
            }else if(blocked!=null){
                blocked=null;
                if(!button.isEnabled())set.accept(true);
            }
        }
    }
    private void refresh(OptionPanelAPI panel,Observer current){
        boolean terminal=operation!=null||finished;
        boolean enabled=!terminal && observer.allowed() && (observer==current || current.allowed());
        if(enabled && held.blocked==null)return;
        held.update(CoopNativeOptionConfirmation.nativeButton(panel,OptionId.FORCE_ENGAGE),
                enabled,terminal,v->panel.setEnabled(OptionId.FORCE_ENGAGE,v));
    }
    private boolean finished, denied;
    // RC8 dismiss queries the cost *after* preConfirm, then unconditionally invokes confirm.
    private void deny(String reason) {
        denied=true;
        coop.util.CoopLog.warn(CoopStoryConfirmation.class,"Coop force denied before spend: "+reason);
        var text=delegate.getTextPanel();
        if(text!=null)text.addPara("联机追击未登记，本次不扣故事点。请核对目标、连接和原单后重试。");
    }
    private CoopStoryConfirmation(StoryPointActionDelegate delegate,Observer observer) {
        this.delegate=delegate;this.observer=observer;
    }
    static void install(OptionPanelAPI panel,Observer observer) {
        if (observer==null || panel==null || !panel.hasOption(OptionId.FORCE_ENGAGE)
                || panel.getOptionDataBeingConfirmed()!=null) return;
        var original=CoopNativeOptionConfirmation.currentStory(panel,OptionId.FORCE_ENGAGE);
        if (original instanceof CoopStoryConfirmation prior) {
            prior.refresh(panel,observer);
            return;
        }
        if (original==null || original.getClass()!=SetStoryOption.BaseOptionStoryPointActionDelegate.class
                || original.getRequiredStoryPoints()!=1) { panel.setEnabled(OptionId.FORCE_ENGAGE,false);return; }
        var wrapped=new CoopStoryConfirmation(original,observer);
        panel.addOptionConfirmation(OptionId.FORCE_ENGAGE,wrapped);
        if (CoopNativeOptionConfirmation.currentStory(panel,OptionId.FORCE_ENGAGE)!=wrapped)
            panel.setEnabled(OptionId.FORCE_ENGAGE,false);
        else wrapped.refresh(panel,observer);
    }
    @Override public void preConfirm() {
        if(operation!=null || finished){ deny("duplicate");return; }
        denied=false;
        try {
            if(!observer.allowed() || delegate.getRequiredStoryPoints()!=1) { deny("stale");return; }
            String id=observer.before();
            if(id==null || id.isBlank()) {deny("missing witness");return;}
            operation=id;
            delegate.preConfirm();
        } catch(RuntimeException | LinkageError failure) {
            deny("registration "+failure.getClass().getSimpleName());
        }
    }
    @Override public void confirm() {
        if (denied || operation==null || finished) return;
        finished=true;
        try { observer.after(operation); }
        catch(RuntimeException | LinkageError failure) {
            coop.util.CoopLog.warn(CoopStoryConfirmation.class,"Coop force payment pending original receipt",failure);
            return;
        }
        delegate.confirm();
    }
    @Override public String getTitle(){return delegate.getTitle();}
    @Override public boolean withDescription(){return delegate.withDescription();}
    @Override public boolean withSPInfo(){return delegate.withSPInfo();}
    @Override public void createDescription(TooltipMakerAPI info){delegate.createDescription(info);}
    @Override public float getBonusXPFraction(){return denied || finished ? 0f : delegate.getBonusXPFraction();}
    @Override public TextPanelAPI getTextPanel(){return denied || finished ? null : delegate.getTextPanel();}
    @Override public String getConfirmSoundId(){return delegate.getConfirmSoundId();}
    @Override public int getRequiredStoryPoints(){return denied || finished ? 0 : delegate.getRequiredStoryPoints();}
    @Override public String getLogText(){return delegate.getLogText();}
}
