package coop.compat;

import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.career.CoopEncounterRounds;
import coop.util.CoopLog;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A thin, optional observer around the stock/Nexerelin fleet interaction plugin.
 * For a coordinated encounter it holds each client's selected native Engage option until the
 * authority signals START; the native plugin still owns local encounter setup and battle start.
 */
public final class CoopFleetInteractionDialogWrapper implements InteractionDialogPlugin {
    public enum DeferredEngageState {
        /** The authority START was received; it is now safe to pass the original Engage option through. */
        READY,
        /** Still waiting for the remote participant's decision. */
        WAITING,
        /** The offer was aborted, timed out, or no longer matches the staged encounter. */
        CANCELLED
    }

    @FunctionalInterface
    public interface EngageOptionListener {
        /** @return true when a pre-battle action was emitted or already staged for this encounter. */
        boolean onEngage(InteractionDialogAPI dialog, String optionId, Object optionData,
                         String delegatePluginClassName);

        default CoopStoryConfirmation.Observer paidChoice(InteractionDialogAPI dialog) { return null; }
        default boolean dispatchForce(InteractionDialogAPI dialog,Runnable nativeCall) {nativeCall.run();return true;}
        default boolean dispatchPursuit(InteractionDialogAPI dialog,Runnable nativeCall) {
            nativeCall.run();return true;
        }
        /** Whether this selected option must be held until the authority releases it with START. */
        default boolean shouldDeferNativeEngage(InteractionDialogAPI dialog, String optionId,
                                                Object optionData, String delegatePluginClassName) {
            return false;
        }

        /** Polled from advance() while an original Engage option is held. */
        default DeferredEngageState deferredEngageState(InteractionDialogAPI dialog, String optionId,
                                                        Object optionData, String delegatePluginClassName) {
            return DeferredEngageState.READY;
        }

        /** Used to reject a stale guest-side Engage after the matching transition was aborted. */
        default boolean shouldBlockNativeEngage(InteractionDialogAPI dialog, String optionId,
                                                Object optionData, String delegatePluginClassName) {
            return false;
        }

        /** Notification only; the wrapper never replaces the native plugin's option implementation. */
        default void onPreBattleCancellation(InteractionDialogAPI dialog, String optionId,
                                             Object optionData, String delegatePluginClassName) {
        }

        /** True only when the shared authority handles this guest's return instead of native loot. */
        default coop.rewards.CoopSharedRewardService sharedRewards(InteractionDialogAPI dialog){return null;}
        default String rewardPermit(InteractionDialogAPI dialog){return "";}
        default java.util.Set<String> rewardPlayers(InteractionDialogAPI dialog){return java.util.Set.of();}
        default boolean onBackFromEngagement(InteractionDialogAPI dialog, EngagementResultAPI result) { return false; }
        default void afterNativeEngagement(InteractionDialogAPI dialog, EngagementResultAPI result) { }

        /** True when a shared guest must not use an independent pursuit/loot option. */
        default boolean guaranteedCampaignEscape(){return false;}
        /** An exceptional coordination failure must not start an independent native combat. */
        default boolean requiresBattleCoordination(InteractionDialogAPI dialog) { return false; }

        default void refreshContinuation(InteractionDialogAPI dialog) { }
        default boolean relayContinuationChoice(InteractionDialogAPI dialog,Object option){return false;}
        default void afterNativeOption(InteractionDialogAPI dialog) { }
        default DeferredEngageState prepareEncounterInitialization(InteractionDialogAPI dialog) { return DeferredEngageState.READY; }
        default void abandonEncounterInitialization(InteractionDialogAPI dialog) { }
        default boolean allowsNativeBattleEntry(InteractionDialogAPI dialog) { return true; }
        default void beforeNativeBattleEntry(InteractionDialogAPI dialog) { }
        /** One synchronous native view, including internal reward-page refreshes. */
        default void runNativeCall(InteractionDialogAPI dialog,boolean rewardResume,Runnable call){call.run();}
        default void onUnavailableMarketTarget(InteractionDialogAPI dialog) { }

        default boolean blockPostBattleOption(InteractionDialogAPI dialog, Object optionData) { return false; }

        /** Called when a previously held Engage was cancelled before it reached the native plugin. */
        default void onDeferredEngageCancelled(InteractionDialogAPI dialog, String optionId,
                                               Object optionData, String delegatePluginClassName) {
        }
    }

    private record DeferredOption(String optionId, Object optionData) { }

    private final InteractionDialogPlugin delegate;
    private final EngageOptionListener engageListener;
    private boolean engageHookAccepted;
    // A void native callback also returns normally after a protected refusal.
    // Count only a staged deferred selection or an accepted native invocation.
    // Only the live native onEngage callback may originate a menu witness. The
    // deferred call must still address the same panel, native button and owner.
    private boolean readingPursue;
    public record PursueMenu(CoopFleetInteractionDialogWrapper owner,
                             com.fs.starfarer.api.campaign.OptionPanelAPI panel,
                             com.fs.starfarer.api.ui.ButtonAPI button, String revision) {
        public boolean current(InteractionDialogAPI dialog) {
            return owner.dialog==dialog && dialog.getPlugin()==owner && panel==dialog.getOptionPanel()
                    && owner.supportsOrdinaryRestoredPursuit() && panel.hasOption(OptionId.PURSUE)
                    && button==CoopNativeOptionConfirmation.nativeButton(panel,OptionId.PURSUE)
                    && (button!=null ? button.isEnabled() : !CoopNativeOptionConfirmation.nativePanel(panel))
                    && CoopNativeOptionConfirmation.canRelay(panel,OptionId.PURSUE)
                    && owner.canRelayContinuationOption(OptionId.PURSUE);
        }
    }
    public PursueMenu captureFreePursue() {
        if (!readingPursue || dialog==null || dialog.getOptionPanel()==null) return null;
        var panel=dialog.getOptionPanel();
        var menu=new PursueMenu(this,panel,CoopNativeOptionConfirmation.nativeButton(panel,OptionId.PURSUE),
                java.util.UUID.randomUUID().toString());
        return menu.current(dialog)?menu:null;
    }
    private long pursuitSelections;
    public long pursuitSelections(){return pursuitSelections;}
    private DeferredOption deferredEngage;
    private InteractionDialogAPI dialog;
    private boolean battleReturned;
    private boolean nativeBattleEntryRequested;
    public boolean hasRequestedNativeBattleEntry(){return nativeBattleEntryRequested;}
    private boolean initializing;
    private boolean waitingForPatrol;
    private boolean cancelledPatrolContact;
    private static final String CANCEL_PATROL_CONTACT = "coop_cancel_patrol_contact";

    public CoopFleetInteractionDialogWrapper(InteractionDialogPlugin delegate,
                                             EngageOptionListener engageListener) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.engageListener = engageListener == null ? (d, id, data, plugin) -> false : engageListener;
    }

    /** Explicit Join supplies consent for the stock hostility warning only. */
    public boolean hasDeferredEngage(){return deferredEngage!=null;}

    /** Retire only this guest contact's unexecuted choice before dismissing its campaign desk. */
    public boolean releaseRemoteEntry(InteractionDialogAPI original) {
        if (original == null || original != dialog || !ownsNativeDialog()
                || nativeBattleEntryRequested || battleReturned) return false;
        var abandoned = deferredEngage;
        deferredEngage = null;
        inheritedPursuit = false;
        engageHookAccepted = false;
        if (abandoned != null) notifyDeferredCancelled(abandoned);
        return true;
    }

    private static final String SOLO_CHOICE="coop.soloAfterDecline:";
    private String soloKey;
    private java.util.function.BooleanSupplier soloApproval;

    // A declined invitation retires the deferred click. A fresh, distinct
    // selection may request ordinary solo Engage on this exact native page.
    public void offerSoloAfterDecline(InteractionDialogAPI original,java.util.function.BooleanSupplier approve){
        if(original==null || dialog!=original || !ownsNativeDialog() || nativeBattleEntryRequested
                || battleReturned || settlementOnly || parentValid!=null || waitingForPatrol
                || deferredEngage==null || deferredEngage.optionData()!=OptionId.ENGAGE)return;
        if(!releaseRemoteEntry(original) || !ownsNativeDialog() || dialog!=original
                || acceptedFleetEntryOption()!=OptionId.ENGAGE)return;
        var panel=dialog.getOptionPanel();
        var context=delegate.getContext();
        var button=CoopNativeOptionConfirmation.nativeButton(panel,OptionId.ENGAGE);
        boolean relay=CoopNativeOptionConfirmation.canRelay(panel,OptionId.ENGAGE);
        soloKey=SOLO_CHOICE+java.util.UUID.randomUUID();
        soloApproval=()->dialog==original && ownsNativeDialog() && !nativeBattleEntryRequested && !battleReturned
                && !settlementOnly && parentValid==null && !waitingForPatrol && deferredEngage==null
                && dialog.getOptionPanel()==panel && delegate.getContext()==context
                && acceptedFleetEntryOption()==OptionId.ENGAGE
                && button==CoopNativeOptionConfirmation.nativeButton(panel,OptionId.ENGAGE)
                && (button!=null?button.isEnabled():!CoopNativeOptionConfirmation.nativePanel(panel))
                && relay==CoopNativeOptionConfirmation.canRelay(panel,OptionId.ENGAGE) && approve.getAsBoolean();
        panel.addOption(relay?"队友已拒绝，仅我参战":"仅我参战（需再点原生交战并确认）",soloKey);
    }

    public boolean canStageAcceptedEngage(Object option) {
        if(option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE
                &&CoopOptionalFleetDialogs.stockOptions(delegate))return true;
        return canRelayContinuationOption(option);
    }

    /** A fresh encounter with a retreating fleet can offer Pursue instead of Engage. */
    public OptionId acceptedFleetEntryOption() {
        if (!ownsNativeDialog() || dialog.getOptionPanel() == null) return null;
        var panel = dialog.getOptionPanel();
        if (panel.hasOption(OptionId.ENGAGE))
            return canStageAcceptedEngage(OptionId.ENGAGE) ? OptionId.ENGAGE : null;
        if (!CoopOptionalFleetDialogs.stockFleetOptions(delegate) || !panel.hasOption(OptionId.PURSUE)
                || !(delegate.getContext() instanceof FleetEncounterContext context)
                || context.getLastEngagementOutcome() != null) return null;
        return CoopNativeOptionConfirmation.canRelay(panel, OptionId.PURSUE)
                && canRelayContinuationOption(OptionId.PURSUE) ? OptionId.PURSUE : null;
    }

    /** Stock dialogs apply native losses before presenting the next pursuit choice. */
    public boolean supportsRestoredPursuit() {
        return ownsNativeDialog() && CoopOptionalFleetDialogs.stockFleetOptions(delegate);
    }

    /** The last guest may expire while combat hides the host's stock FID. Mark only
     * the original wrapper; the inactive panel still belongs to the native engine. */
    public boolean fenceSuspendedReturn(InteractionDialogAPI original,BattleAPI battle) {
        if (dialog==null || original!=dialog || battle==null || parentValid!=null || cancelledPatrolContact
                || deferredEngage!=null || !CoopOptionalFleetDialogs.stockFleetOptions(delegate)
                || !(delegate.getContext() instanceof FleetEncounterContext context)
                || CoopEncounterBattleIdentity.original(context.getBattle())!=battle) return false;
        var sector=com.fs.starfarer.api.Global.getSector();
        var ui=sector==null?null:sector.getCampaignUI();
        if(ui==null || ui.getCurrentInteractionDialog()!=null)return false;
        settlementOnly=true;
        return true;
    }

    public boolean supportsOrdinaryRestoredPursuit() {
        return ownsNativeDialog() && CoopOptionalFleetDialogs.ordinaryPursuitOptions(delegate);
    }

    /** Reopen the real native pursuit command after the old encounter dialog was lost. */
    public boolean prepareRestoredPursuit(CampaignFleetAPI player, CampaignFleetAPI fleeing) {
        return prepareRestoredGroupPursuit(player, fleeing, List.of());
    }

    public boolean prepareRestoredPursuit(CampaignFleetAPI player, CampaignFleetAPI fleeing, CampaignFleetAPI wing) {
        return prepareRestoredGroupPursuit(player, fleeing, wing == null ? List.of() : List.of(wing));
    }

    public boolean prepareRestoredGroupPursuit(CampaignFleetAPI player, CampaignFleetAPI fleeing,
                                               List<CampaignFleetAPI> supporting) {
        return prepareRestoredGroupPursuit(player, fleeing, supporting, List.of());
    }

    public boolean prepareRestoredGroupPursuit(CampaignFleetAPI player, CampaignFleetAPI fleeing,
                                               List<CampaignFleetAPI> supporting, List<CampaignFleetAPI> allied) {
        if (player == null || fleeing == null || player == fleeing || supporting.size() > CoopEncounterRounds.MAX_SUPPORTING_FLEETS
                || allied.size() > CoopEncounterRounds.MAX_SUPPORTING_FLEETS
                || !supportsOrdinaryRestoredPursuit() || dialog.getOptionPanel() == null
                || !(delegate.getContext() instanceof FleetEncounterContext context)
                || context.getLastEngagementOutcome() != null) return false;
        var expected = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<CampaignFleetAPI, Boolean>());
        expected.add(fleeing);
        for (var wing : supporting) {
            if (wing == null || wing == player || !expected.add(wing)) return false;
        }
        var friends = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<CampaignFleetAPI, Boolean>());
        friends.add(player);
        for (var ally : allied) {
            if (ally == null || expected.contains(ally) || !friends.add(ally)) return false;
        }
        var battle = context.getBattle();
        if (battle == null || battle.isDone() || !battle.isPlayerInvolved()
                || !exactSide(battle.getPlayerSide(), friends) || !canRelayContinuationOption(OptionId.PURSUE)) return false;
        var panel = dialog.getOptionPanel();
        if (panel.hasOption(OptionId.PURSUE) && !CoopNativeOptionConfirmation.canRelay(panel, OptionId.PURSUE)) return false;
        if (!exactSide(battle.getNonPlayerSide(), expected)
                && !joinOriginalWings(battle, fleeing, supporting, expected, friends)) return false;
        panel.removeOption(OptionId.ENGAGE);
        if (!panel.hasOption(OptionId.PURSUE)) panel.addOption("接续上一轮追击", OptionId.PURSUE);
        return true;
    }

    private static boolean joinOriginalWings(BattleAPI battle, CampaignFleetAPI fleeing, List<CampaignFleetAPI> supporting,
                                             java.util.Set<CampaignFleetAPI> expected, java.util.Set<CampaignFleetAPI> friends) {
        var enemies = battle.getNonPlayerSide();
        if (enemies == null || enemies.stream().noneMatch(fleet -> fleet == fleeing)
                || !expected.containsAll(enemies)) return false;
        var added = new java.util.ArrayList<CampaignFleetAPI>();
        boolean complete = false;
        try {
            for (var wing : supporting) {
                if (battle.getNonPlayerSide().stream().anyMatch(fleet -> fleet == wing)) continue;
                if (wing.getBattle() != null || !battle.canJoin(wing)) return false;
                var side = battle.pickSide(wing);
                if (side == null || side == BattleAPI.BattleSide.NO_JOIN) return false;
                var destination = battle.getSide(side);
                if (destination == null || destination.stream().noneMatch(fleet -> fleet == fleeing)) return false;
                added.add(wing);
                if (!battle.join(wing, side)) return false;
            }
            if (!added.isEmpty()) battle.genCombined();
            complete = exactSide(battle.getPlayerSide(), friends) && exactSide(battle.getNonPlayerSide(), expected);
            return complete;
        } finally {
            if (!complete && !added.isEmpty()) {
                for (var wing : added) {
                    if (battle.isInvolved(wing)) battle.leave(wing, false);
                }
                battle.genCombined();
            }
        }
    }

    private static boolean exactSide(List<CampaignFleetAPI> actual, java.util.Set<CampaignFleetAPI> expected) {
        return actual != null && actual.size() == expected.size()
                && expected.stream().allMatch(original -> actual.stream().anyMatch(fleet -> fleet == original));
    }

    /** Only a sole and unconfirmed native exit can release a destroyed authority fleet. */
    public OptionId terminalDefeatExit() {
        if (dialog == null || !ownsNativeDialog() || !CoopOptionalFleetDialogs.stockFleetOptions(delegate)) return null;
        var panel = dialog.getOptionPanel();
        if (panel == null) return null;
        var options = panel.getSavedOptionList();
        if (options == null || options.size() != 1) return null;
        if (panel.hasOption(OptionId.LEAVE) && CoopNativeOptionConfirmation.canRelay(panel, OptionId.LEAVE)) return OptionId.LEAVE;
        if (panel.hasOption(OptionId.CONTINUE_LEAVE) && CoopNativeOptionConfirmation.canRelay(panel, OptionId.CONTINUE_LEAVE)) return OptionId.CONTINUE_LEAVE;
        return null;
    }

    /** An accepted support entry may finish the audited native pre-combat page. */
    public boolean canContinueAcceptedEngage() {
        return !nativeBattleEntryRequested && CoopOptionalFleetDialogs.stockOptions(delegate) && canContinueNativeBattleEntry();
    }

    private boolean canContinueNativeBattleEntry() {
        var next = com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.CONTINUE_INTO_BATTLE;
        return ownsOptionCallbacks()
                && dialog != null && dialog.getOptionPanel() != null
                && dialog.getOptionPanel().hasOption(next)
                && CoopNativeOptionConfirmation.canRelay(dialog.getOptionPanel(), next)
                && CoopPursuitContextGuard.allow(delegate, dialog, next);
    }

    public boolean canRelayContinuationOption(Object option) {
        return canRelayContinuationOption(option,false);
    }
    public boolean canRelayContinuationOption(Object option,boolean completedLeave) {
        if(completedLeave&&option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.LEAVE&&!CoopOptionalFleetDialogs.stockOptions(delegate))return false;
        // Supplied 0.98a OptionPanel implements optionHasConfirmDelegate as an option
        // lookup, returning true even without a confirmation delegate. Known free vanilla
        // continuation options are explicit player decisions; custom/story options stay guarded.
        boolean nativeFree=CoopOptionalFleetDialogs.stockOptions(delegate)
                &&(completedLeave&&option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.LEAVE
                ||option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.CONTINUE_FROM_VICTORY_TRIGGERS
                ||option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.PURSUE
                ||option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.AUTORESOLVE_PURSUE
                ||option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.HARRY_PURSUE
                ||option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.LET_THEM_GO
                ||option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.RECOVERY_CONTINUE
                ||option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.CONTINUE_LOOT
                ||option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.LOOT_THEN_LEAVE
                ||option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.CONTINUE_LEAVE);
        if(!nativeFree&&dialog!=null&&dialog.getOptionPanel()!=null
                &&!CoopNativeOptionConfirmation.canRelay(dialog.getOptionPanel(),option))return false;
        if(option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.PURSUE
                ||option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.AUTORESOLVE_PURSUE){
            if(delegate instanceof com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl nativePlugin){
                if(!(nativePlugin.getContext() instanceof com.fs.starfarer.api.campaign.FleetEncounterContextPlugin context)||context.getBattle()==null)return false;
                var ships=nativePlugin.getPursuitCapablePlayerShips();return ships!=null&&!ships.isEmpty();
            }
        }
        return true;
    }

    public void resetMarketEngage(){if(deferredEngage==null)engageHookAccepted=false;}

    public InteractionDialogPlugin nativeDelegate() { return delegate; }

    /** Native rules receive the same bound reward delegate for this displayed interaction. */
    public static boolean matchesNativeCallback(InteractionDialogAPI displayed, InteractionDialogAPI callback) {
        if (displayed == null || callback == null) return false;
        return displayed == callback || displayed.getPlugin() instanceof CoopFleetInteractionDialogWrapper wrapper
                && wrapper.dialog == displayed && CoopNativeRewardHooks.isNativeCallback(wrapper.delegate, callback);
    }

    public String delegatePluginClassName() {
        return delegate.getClass().getName();
    }

    /** Attach to an already initialized native dialog without resetting its battle/menu context. */
    public void attachExisting(InteractionDialogAPI dialog) { this.dialog=Objects.requireNonNull(dialog); rememberBattle(); }

    public void runNativeCall(boolean rewardResume,Runnable call){if(ownsOptionCallbacks()){restoreWrapper();engageListener.runNativeCall(dialog,rewardResume,call);}}
    public void runNativeInitialization(Runnable call) {
        boolean prior = initializing;
        initializing = true;
        try {
            runNativeCall(false, () -> CoopNexIdleMirror.initialize(delegatePluginClassName(), call));
        } finally {
            initializing = prior;
        }
    }
    public boolean ownsNativeDialog(){return ownsOptionCallbacks();}
    // An outstanding remote loot decision is replayable. An invitation,
    // pursuit, repair or unrecognized wait is not a licence to cover it.
    private java.util.function.BooleanSupplier heldLoot;
    public void observeHeldLoot(java.util.function.BooleanSupplier current){heldLoot=current;}
    boolean allowsHeldLoot(){return ownsNativeDialog() && heldLoot!=null && heldLoot.getAsBoolean();}

    /**
     * Stock contact initialization temporarily moves ships into the combined battle fleets.
     * Its native cleanup puts them back before a rejected spectator dialog disappears.
     * The stock plugin also remembers whether it joined an existing NPC battle.
     */
    public static boolean prepareRejectedDismissal(InteractionDialogAPI dialog, CampaignFleetAPI player) {
        if (!(dialog.getInteractionTarget() instanceof CampaignFleetAPI target)) return true;
        InteractionDialogPlugin plugin = dialog.getPlugin();
        if (plugin instanceof CoopFleetInteractionDialogWrapper wrapper) {
            if (wrapper.nativeBattleEntryRequested || wrapper.battleReturned) return false;
            plugin = wrapper.nativeDelegate();
        }
        if (!(plugin instanceof FleetInteractionDialogPluginImpl nativeDialog)
                || !(nativeDialog.getContext() instanceof FleetEncounterContext context)) return true;
        if (context.getLastEngagementOutcome() != null || context.isEngagedInActualBattle()
                || context.isEngagedInHostilities() || context.isOtherFleetHarriedPlayer()) return false;
        BattleAPI battle = CoopEncounterBattleIdentity.original(context.getBattle());
        if (battle == null || battle.isDone() || player == null
                || battle != CoopEncounterBattleIdentity.original(player.getBattle())) return true;
        if (battle != CoopEncounterBattleIdentity.original(target.getBattle())
                || !battle.isInvolved(player) || !battle.isInvolved(target)) return false;
        nativeDialog.cleanUpBattle();
        return true;
    }

    /** A fleet already in the local player's dialog may still be waiting at its first native menu. */
    public static boolean unstartedContact(com.fs.starfarer.api.campaign.SectorAPI sector, CampaignFleetAPI target) {
        if (sector == null || target == null || target.getBattle() == null || sector.getCampaignUI() == null) return false;
        var dialog = sector.getCampaignUI().getCurrentInteractionDialog();
        if (dialog == null || dialog.getInteractionTarget() != target
                || !(dialog.getPlugin() instanceof CoopFleetInteractionDialogWrapper wrapper)
                || wrapper.nativeBattleEntryRequested || wrapper.battleReturned || !wrapper.ownsNativeDialog()
                || !(wrapper.nativeDelegate() instanceof com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl)
                || !(wrapper.getContext() instanceof FleetEncounterContext context) || context.getLastEngagementOutcome() != null) return false;
        var battle = CoopEncounterBattleIdentity.original(context.getBattle());
        var player = sector.getPlayerFleet();
        return battle != null && battle == CoopEncounterBattleIdentity.original(target.getBattle())
                && player != null && battle == CoopEncounterBattleIdentity.original(player.getBattle())
                && !battle.isDone() && battle.isPlayerInvolved()
                && battle.getPlayerSide() != null && battle.getPlayerSide().stream().anyMatch(f -> f == player)
                && battle.getNonPlayerSide() != null && battle.getNonPlayerSide().stream().anyMatch(f -> f == target);
    }
    public boolean blocksNativeInput(Object option){
        if(option instanceof CoopRewardUiGuard.ProtectedRewardOption||!ownsOptionCallbacks())return true;
        restoreWrapper();return engageListener.blockPostBattleOption(dialog,option);
    }
    public void resumeAfterRewards(){runNativeCall(true,()->optionSelected("继续",com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.REINIT_CONTINUE));}

    private void rememberBattle() {
        if(delegate.getContext() instanceof com.fs.starfarer.api.campaign.FleetEncounterContextPlugin c)CoopEncounterSideView.remember(c.getBattle());
    }

    @Override
    public void init(InteractionDialogAPI dialog) {
        this.dialog = dialog;
        initializeWhenPrepared();
    }

    // RC8 chooses join vs create inside init. A wrapper attached to an already
    // initialized dialog cannot reconstruct that choice from the current sides.
    private CampaignFleetAPI initTarget;
    private BattleAPI initBattle;
    private Boolean joinedExisting;
    public Boolean originalOngoing(CampaignFleetAPI target,BattleAPI battle){
        return initTarget==target && initBattle==battle ? joinedExisting : null;
    }
    private void initializeNative(){
        var bound=CoopNativeRewardHooks.bind(delegate,dialog);
        initTarget=null;
        initBattle=null;
        joinedExisting=null;
        BattleAPI previous=null;
        boolean fresh=false;
        try{
            if(delegate instanceof FleetInteractionDialogPluginImpl
                    && delegate.getContext() instanceof FleetEncounterContext context && context.getBattle()==null
                    && dialog.getInteractionTarget() instanceof CampaignFleetAPI target){
                previous=CoopEncounterBattleIdentity.original(target.getBattle());
                fresh=previous==null || previous.isDone();
                initTarget=target;
            }
        }catch(RuntimeException | LinkageError unavailable){initTarget=null;}
        delegate.init(bound);
        if(initTarget==null)return;
        try{
            var current=CoopEncounterBattleIdentity.original(initTarget.getBattle());
            if(current!=null && dialog.getInteractionTarget()==initTarget
                    && delegate.getContext() instanceof FleetEncounterContext context
                    && CoopEncounterBattleIdentity.original(context.getBattle())==current
                    && (fresh?current!=previous:current==previous)){
                initBattle=current;
                joinedExisting=!fresh;
            }
        }catch(RuntimeException | LinkageError unavailable){initTarget=null;}
    }

    private void initializeWhenPrepared() {
        if (cancelledPatrolContact) return;
        var state = engageListener.prepareEncounterInitialization(dialog);
        if (state == DeferredEngageState.CANCELLED) {
            cancelPatrolContact();
            return;
        }
        if (state == DeferredEngageState.WAITING) {
            if (!waitingForPatrol) {
                waitingForPatrol = true;
                dialog.getTextPanel().addPara("正在向舰主核对狮卫的舰船和舰长。");
                dialog.getOptionPanel().clearOptions();
                dialog.getOptionPanel().addOption("离开", CANCEL_PATROL_CONTACT);
            }
            return;
        }
        if (waitingForPatrol) dialog.getOptionPanel().clearOptions();
        waitingForPatrol = false;
        runNativeInitialization(()->{try{CoopNativeRemnantSalvage.initialize(dialog,
                this::initializeNative);rememberBattle();}finally{restoreWrapper();}});
    }

    private void cancelPatrolContact() {
        if (cancelledPatrolContact) return;
        cancelledPatrolContact = true;
        waitingForPatrol = false;
        try { engageListener.abandonEncounterInitialization(dialog); }
        finally { dialog.dismiss(); }
    }

    // Scoped to this native dialog. A session teardown cannot hand a remote
    // player's pursuit back to the host through the original panel or a shortcut.
    private java.util.function.BooleanSupplier parentValid;
    private Runnable parentClosed;
    private boolean parentReleased;
    private Object firstTerminal;
    private boolean parentStep(Object data) {
        return (data==OptionId.CONTINUE_FROM_VICTORY_TRIGGERS || data==OptionId.RECOVERY_CONTINUE
                || data==OptionId.CONTINUE_LOOT) && dialog.getOptionPanel().hasOption(data)
                && CoopNativeOptionConfirmation.canRelay(dialog.getOptionPanel(),data);
    }
    /** The uncommitted scene has no result. Resume the still-live stock victory path only. */
    public boolean resumeParentSettlement(java.util.function.BooleanSupplier valid, Runnable closed) {
        if (parentValid!=null || !supportsRestoredPursuit() || dialog.getOptionPanel()==null
                || !(delegate.getContext() instanceof FleetEncounterContext context)
                || !context.didPlayerWinMostRecentBattleOfEncounter() || !valid.getAsBoolean()) return false;
        // Never create a choice, bypass a confirmation or change a committed pursuit to release.
        if (deferredEngage!=null || waitingForPatrol || !ownsNativeDialog()) return false;
        Object sole=null;
        for (var id:OptionId.values()) if (parentStep(id)) {
            if (sole!=null) return false;
            sole=id;
        }
        if (sole==null || dialog.getOptionPanel().hasOption(OptionId.LET_THEM_GO)) return false;
        firstTerminal=sole;
        restrictToSettlement();
        parentValid=valid;
        parentClosed=closed;
        nativeBattleEntryRequested=false;
        battleReturned=true;
        return true;
    }

    private java.util.function.BooleanSupplier verifyExpiredMenu;
    private Runnable witnessedFreeExit;
    public void watchExpiredFreeExit(java.util.function.BooleanSupplier valid, Runnable witnessed) {
        if (!settlementOnly || parentValid!=null || !supportsRestoredPursuit() || verifyExpiredMenu!=null) return;
        verifyExpiredMenu=valid;
        witnessedFreeExit=witnessed;
    }

    private boolean heldDecisionFinal;
    /** The original option was selected but never called. Preserve an existing settlement
     * path only. LET_THEM_GO would replace the decision and cannot be used here. */
    public boolean preserveHeldSettlement() {
        if (deferredEngage==null || nativeBattleEntryRequested || dialog==null || dialog.getOptionPanel()==null
                || (deferredEngage.optionData()!=OptionId.PURSUE && deferredEngage.optionData()!=OptionId.FORCE_ENGAGE))
            return false;
        for (var id : List.of(OptionId.CONTINUE_FROM_VICTORY_TRIGGERS,OptionId.RECOVERY_CONTINUE,OptionId.CONTINUE_LOOT,
                OptionId.LOOT_THEN_LEAVE,OptionId.CONTINUE_LEAVE,OptionId.LEAVE)) {
            if (!dialog.getOptionPanel().hasOption(id) || !CoopNativeOptionConfirmation.canRelay(dialog.getOptionPanel(),id)) continue;
            heldDecisionFinal=true;
            restrictToSettlement();
            return true;
        }
        return false;
    }
    private boolean blockedRoundOption(Object id) {
        return startsAnotherRound(id) || heldDecisionFinal && id==OptionId.LET_THEM_GO;
    }

    private boolean settlementOnly;
    public boolean settlementOnly(){return settlementOnly;}
    private static boolean startsAnotherRound(Object option) {
        return option==OptionId.PURSUE || option==OptionId.AUTORESOLVE_PURSUE
                || option==OptionId.HARRY_PURSUE || option==OptionId.FORCE_ENGAGE || option==OptionId.ENGAGE
                || option==OptionId.CONTINUE_INTO_BATTLE;
    }
    public void restrictToSettlement() {
        settlementOnly=true;
        if (dialog==null || !ownsNativeDialog() || dialog.getOptionPanel()==null) return;
        var panel=dialog.getOptionPanel();
        for (var id:OptionId.values()) if(blockedRoundOption(id) && panel.hasOption(id)) {
            panel.setEnabled(id,false);
            panel.removeOption(id);
        }
    }

    @Override
    public void optionSelected(String optionId, Object optionData) {
        if(coop.presence.Flight.on())coop.presence.Flight.log("INPUT","NATIVE_OPTION","CALLBACK","INFO","CALLBACK_ONLY","","","","","dialog",coop.presence.Flight.ref(dialog),"button",optionData instanceof OptionId code?code.name():"OTHER","callbackOnly",true);
        if (parentValid!=null) {
            if (optionData==OptionId.LET_THEM_GO || parentReleased && optionData==firstTerminal) return;
            if (!parentReleased && (optionData!=firstTerminal || !parentValid.getAsBoolean()
                    || !parentStep(optionData))) return;
        }
        if (settlementOnly && blockedRoundOption(optionData)) return;
        // RC8 can re-run reputation adjustments even when it has already generated loot.
        // A terminal callback from an earlier page carries no authority on this one.
        if (settlementOnly && (optionData==OptionId.CONTINUE_FROM_VICTORY_TRIGGERS
                || optionData==OptionId.CONTINUE_LOOT || optionData==OptionId.LOOT_THEN_LEAVE
                || optionData==OptionId.RECOVERY_CONTINUE || optionData==OptionId.CONTINUE_LEAVE
                || optionData==OptionId.LET_THEM_GO || optionData==OptionId.LEAVE)
                && (dialog==null || dialog.getOptionPanel()==null || !dialog.getOptionPanel().hasOption(optionData)))return;
        if (optionData instanceof CoopRewardUiGuard.ProtectedRewardOption || !ownsOptionCallbacks()) return;
        if (waitingForPatrol) {
            if (CANCEL_PATROL_CONTACT.equals(optionData)) cancelPatrolContact();
            return;
        }
        restoreWrapper();
        if(optionData==OptionId.ENGAGE && soloKey!=null || optionData instanceof String k && k.startsWith(SOLO_CHOICE)){
            String key=optionData==OptionId.ENGAGE ? soloKey : (String)optionData;
            var approve=soloApproval;
            var panel=dialog.getOptionPanel();
            if(!key.equals(soloKey) || approve==null || panel==null || !panel.hasOption(key))return;
            // Never relay a synthetic choice past a native confirmation. The
            // actual ENGAGE callback runs only after RC8 accepts its own warning.
            if (optionData!=OptionId.ENGAGE && !CoopNativeOptionConfirmation.canRelay(panel,OptionId.ENGAGE))return;
            soloKey=null;soloApproval=null;
            panel.removeOption(key);
            if(!CoopMarketAttackGuard.allow(delegate,dialog,OptionId.ENGAGE)
                    || engageListener.blockPostBattleOption(dialog,OptionId.ENGAGE)
                    || !CoopPursuitContextGuard.allow(delegate,dialog,OptionId.ENGAGE)
                    || shouldBlockNativeEngage(optionId,OptionId.ENGAGE) || !approve.getAsBoolean())return;
            rememberBattle();
            dispatchNativeOption(optionId,OptionId.ENGAGE);
            return;
        }
        if(soloKey!=null){
            var old=soloKey;soloKey=null;soloApproval=null;
            var panel=dialog.getOptionPanel();
            if(panel!=null && panel.hasOption(old))panel.removeOption(old);
        }
        if(engageListener.relayContinuationChoice(dialog,optionData))return;
        if(!CoopMarketAttackGuard.allow(delegate,dialog,optionData))return;
        if (coop.career.CoopCareerIntel.nearbyDistressOption(dialog, optionData)) return;
        if("marketConsiderHostile".equals(optionData))resetMarketEngage();
        rememberBattle(); // Capture before invitation hooks or native cleanup change either side.
        if (engageListener.blockPostBattleOption(dialog,optionData)) return;
        if (deferredEngage != null) {
            handleOptionWhileEngageDeferred(optionId, optionData);
            return;
        }

        if (!CoopPursuitContextGuard.allow(delegate,dialog,optionData)) return;
        boolean pursuit=CoopPursuitContextGuard.pursuit(optionData);
        if(pursuit || optionData==OptionId.FORCE_ENGAGE && battleReturned)engageHookAccepted=false; // Fresh scene barrier; participants inherit encounter consent.
        if (CoopNexerelinCompat.isPrimaryEngageOption(optionData) || pursuit) {
            if (!engageHookAccepted) {
                try {
                    readingPursue=optionData==OptionId.PURSUE;
                    try {
                        engageHookAccepted = engageListener.onEngage(dialog, optionId, optionData,
                                delegatePluginClassName());
                    } finally { readingPursue=false; }
                } catch (RuntimeException | LinkageError ex) {
                    CoopLog.warn(CoopFleetInteractionDialogWrapper.class,
                            "Coop pre-battle hook failed", ex);
                    if (pursuit || requiresBattleCoordination()) return;
                }
            }
            if (!engageHookAccepted && shouldBlockNativeEngage(optionId, optionData)) {
                CoopLog.warn(CoopFleetInteractionDialogWrapper.class,
                        "Coop blocked stale guest Engage for an aborted transition; native plugin was not invoked");
                return;
            }
            if (engageHookAccepted && shouldDeferNativeEngage(optionId, optionData)) {
                deferredEngage = new DeferredOption(optionId, optionData);
                if(optionData==OptionId.PURSUE)pursuitSelections++;
                CoopLog.info(CoopFleetInteractionDialogWrapper.class,
                        "Coop holding native Engage until authority START releases the staged battle after remote acceptance");
                return;
            }
            dispatchNativeOption(optionId, optionData);
            return;
        }

        if (parentValid!=null && optionData==firstTerminal) {
            parentReleased=true;
            dispatchNativeOption(optionId,optionData);
            return;
        }
        if (CoopNexerelinCompat.isPreBattleCancellationOption(optionData)) {
            inheritedPursuit=false;
            notifyPreBattleCancellation(optionId, optionData);
            if("mktGoBack".equals(optionData)||"marketLeave".equals(optionData))engageHookAccepted=false;
        }
        dispatchNativeOption(optionId, optionData);
    }

    private void handleOptionWhileEngageDeferred(String optionId, Object optionData) {
        if (!CoopNexerelinCompat.isPreBattleCancellationOption(optionData)) {
            // There must be only one outstanding native Engage decision. Ignore any other UI option
            // until authority START releases the staged decision or the transaction is cancelled.
            return;
        }
        DeferredEngageState state = getDeferredEngageState(deferredEngage);
        if (state == DeferredEngageState.READY) {
            // Acceptance won the race. Execute the original Engage rather than allowing a late Leave
            // click to start one client and strand the other in campaign.
            dispatchDeferredEngage();
            return;
        }
        DeferredOption abandoned = deferredEngage;
        notifyPreBattleCancellation(optionId, optionData);
        if(deferredEngage!=abandoned)return;
        deferredEngage = null;
        engageHookAccepted = false;
        notifyDeferredCancelled(abandoned);
        if(ownsNativeDialog() && !nativeBattleEntryRequested)dispatchNativeOption(optionId, optionData);
    }

    @Override
    public void optionMousedOver(String optionId, Object optionData) {
        if (waitingForPatrol) return;
        if (optionData instanceof CoopRewardUiGuard.ProtectedRewardOption || !ownsOptionCallbacks()) return;
        if(optionData!=null&&dialog!=null&&dialog.getOptionPanel()!=null&&dialog.getOptionPanel().hasOption("coop.awaitInitiator"))return;
        // A queued hover may outlive the option page that produced it. Null still clears native
        // tooltips. Selection is intentionally not subject to this lookup: native REINIT_CONTINUE
        // is a programmatic restore action, not necessarily a visible option.
        if (dialog != null && optionData != null && (dialog.getOptionPanel() == null
                || !dialog.getOptionPanel().hasOption(optionData))) return;
        if (deferredEngage == null) delegate.optionMousedOver(optionId, optionData);
    }

    private boolean ownsOptionCallbacks() {
        if (cancelledPatrolContact) return false;
        if (dialog == null) return true; // Preserve the existing pre-init staging API.
        var current = dialog.getPlugin();
        if(!(current == this || current == delegate
                || current instanceof CoopStationMarketDialog station && station.continuationGate() == this))return false;
        var sector=com.fs.starfarer.api.Global.getSector();var ui=sector==null?null:sector.getCampaignUI();
        return ui==null||ui.getCurrentInteractionDialog()==dialog||initializing&&ui.getCurrentInteractionDialog()==null;
    }

    @Override
    public void advance(float amount) {
        if(!ownsOptionCallbacks())return;
        if (waitingForPatrol) { initializeWhenPrepared(); return; }
        restoreWrapper();
        engageListener.refreshContinuation(dialog);
        runNativeCall(false,()->advanceNative(amount));
    }
    private void advanceNative(float amount) {
        if (deferredEngage != null) {
            DeferredEngageState state = getDeferredEngageState(deferredEngage);
            if (state == DeferredEngageState.WAITING) {
                // Keep the native encounter at its pre-Engage options while the peer decides.
                return;
            }
            if (state == DeferredEngageState.READY) {
                dispatchDeferredEngage();
            } else {
                DeferredOption abandoned = deferredEngage;
                deferredEngage = null;
                engageHookAccepted = false;
                notifyDeferredCancelled(abandoned);
            }
        }
        delegate.advance(amount);
        CoopLateRewardCapture.poll(delegate);
        restoreWrapper();
        engageListener.refreshContinuation(dialog);
    }

    private boolean inheritedPursuit;
    public void prepareInheritedPursuit(){inheritedPursuit=true;}
    private void dispatchNativeOption(String text,Object data){
        if(inheritedPursuit&&data==OptionId.ENGAGE&&delegate instanceof com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl nativePlugin){coop.presence.CoopPursuitAccess.prepare(nativePlugin);inheritedPursuit=false;data=com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.CONTINUE_INTO_BATTLE;if(!CoopPursuitContextGuard.allow(delegate,dialog,data))return;}
        dispatchNativeResolved(text,data);
    }
    private void dispatchNativeResolved(String text,Object data) {
        runNativeCall(false,()->dispatchNativeInside(text,data));
    }
    private void dispatchNativeInside(String text,Object data) {
        if(!CoopMarketAttackGuard.allow(delegate,dialog,data)){
            engageHookAccepted=false;
            engageListener.onUnavailableMarketTarget(dialog);
            return;
        }
        boolean freeExit = verifyExpiredMenu!=null
                && (data==OptionId.LET_THEM_GO || data==OptionId.CONTINUE_LEAVE || data==OptionId.LEAVE)
                && ownsNativeDialog() && dialog.getOptionPanel()!=null && dialog.getOptionPanel().hasOption(data)
                && CoopNativeOptionConfirmation.canRelay(dialog.getOptionPanel(),data)
                && verifyExpiredMenu.getAsBoolean();
        // Resolve identity-keyed reward membership BEFORE the temporary side view changes
        // context.getBattle(); otherwise a valid shared battle appears to have no participants.
        var rewards=engageListener.sharedRewards(dialog);
        var players=engageListener.rewardPlayers(dialog);
        var permit=engageListener.rewardPermit(dialog);
        if (data==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.CONTINUE_INTO_BATTLE) {
            if (nativeBattleEntryRequested || !engageListener.allowsNativeBattleEntry(dialog)) return;
            engageListener.beforeNativeBattleEntry(dialog);
            nativeBattleEntryRequested=true;
        }
        try {
            Runnable original=()->CoopEncounterSideView.run(delegate,data,()->CoopNativeRewardHooks.run(delegate,dialog,rewards,players,data,permit,
                ()->coop.campaign.CoopDistressAid.observeOption(dialog == null ? null : dialog.getInteractionTarget(),
                        ()->CoopGuaranteedEscape.dispatch(delegate,text,data,engageListener.guaranteedCampaignEscape()))));
            if (data==OptionId.PURSUE) {
                if (!engageListener.dispatchPursuit(dialog,original)) return;
                pursuitSelections++;
            } else if (data==OptionId.FORCE_ENGAGE && battleReturned) {
                if (!engageListener.dispatchForce(dialog,original)) return;
            } else original.run();
            if (CoopPursuitContextGuard.pursuit(data) && engageHookAccepted
                    && CoopOptionalFleetDialogs.stockFleetOptions(delegate) && canContinueNativeBattleEntry()) {
                dispatchNativeResolved("继续已确认的追击",
                        com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.CONTINUE_INTO_BATTLE);
            }
        }
        finally { restoreWrapper(); engageListener.afterNativeOption(dialog); }
        if (freeExit && witnessedFreeExit!=null) {
            var done=witnessedFreeExit;
            witnessedFreeExit=null;
            verifyExpiredMenu=null;
            done.run();
        }
        if (parentReleased && parentClosed!=null &&
                (data==OptionId.LEAVE || data==OptionId.CONTINUE_LEAVE || data==OptionId.LOOT_THEN_LEAVE))
            parentClosed.run();
    }
    /** The native return can replace the wrapper which received backFromEngagement.
     * Rebind the existing row only. Never reinitialize a delegate or replay a callback. */
    public void observeReturnedForce(InteractionDialogAPI current) {
        if (current==null || current!=dialog || current.getPlugin()!=this
                || current.getOptionPanel()==null || !current.getOptionPanel().hasOption(OptionId.FORCE_ENGAGE)) return;
        if (!battleReturned) {
            battleReturned=true;
            nativeBattleEntryRequested=false;
            coop.util.CoopLog.info(CoopFleetInteractionDialogWrapper.class,"Coop returned force gate rebound on "+delegatePluginClassName());
        }
        observePaidChoice();
    }
    private void observePaidChoice() {
        if (!battleReturned || dialog==null || dialog.getOptionPanel()==null
                || !dialog.getOptionPanel().hasOption(OptionId.FORCE_ENGAGE)) return;
        var observer=engageListener.paidChoice(dialog);
        if (observer==null) return;
        if (!CoopOptionalFleetDialogs.stockFleetOptions(delegate)) {
            dialog.getOptionPanel().setEnabled(OptionId.FORCE_ENGAGE,false);return;
        }
        CoopStoryConfirmation.install(dialog.getOptionPanel(),observer);
    }
    private void restoreWrapper() {
        // Native victory triggers temporarily switch plugins and then restore the raw delegate.
        // Preserve an unrelated rule/loot plugin, but reclaim our own delegate without init().
        try {if(dialog!=null){
            if(dialog.getPlugin()==delegate)dialog.setPlugin(this);
            if(dialog.getPlugin()==this)observePaidChoice();
            else if(battleReturned && dialog.getPlugin() instanceof CoopStationMarketDialog station)station.markBattleReturn();
        }}
        catch(RuntimeException|LinkageError ex){CoopLog.warn(CoopFleetInteractionDialogWrapper.class,"Coop could not retain encounter wrapper",ex);}
    }

    private void dispatchDeferredEngage() {
        DeferredOption ready = deferredEngage;
        if (ready == null) return;
        deferredEngage = null;
        if(!CoopPursuitContextGuard.allow(delegate,dialog,ready.optionData())){
            engageHookAccepted=false;notifyDeferredCancelled(ready);return;
        }
        // Keep engageHookAccepted=true: subsequent explicit leave/disengage choices still notify Coop.
        dispatchNativeOption(ready.optionId(), ready.optionData());
    }

    private boolean shouldDeferNativeEngage(String optionId, Object optionData) {
        try {
            return engageListener.shouldDeferNativeEngage(dialog, optionId, optionData,
                    delegatePluginClassName());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopFleetInteractionDialogWrapper.class,
                    "Coop could not evaluate deferred Engage state", ex);
            return requiresBattleCoordination();
        }
    }

    private DeferredEngageState getDeferredEngageState(DeferredOption option) {
        try {
            DeferredEngageState state = engageListener.deferredEngageState(dialog, option.optionId(),
                    option.optionData(), delegatePluginClassName());
            return state == null ? DeferredEngageState.CANCELLED : state;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopFleetInteractionDialogWrapper.class,
                    "Coop could not read deferred Engage state; cancelling the staged native action", ex);
            return DeferredEngageState.CANCELLED;
        }
    }

    private boolean shouldBlockNativeEngage(String optionId, Object optionData) {
        try {
            return engageListener.shouldBlockNativeEngage(dialog, optionId, optionData,
                    delegatePluginClassName());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopFleetInteractionDialogWrapper.class,
                    "Coop stale-Engage guard failed", ex);
            return requiresBattleCoordination();
        }
    }

    private boolean requiresBattleCoordination() {
        try { return engageListener.requiresBattleCoordination(dialog); }
        catch (RuntimeException | LinkageError unavailable) { return true; }
    }

    private void notifyPreBattleCancellation(String optionId, Object optionData) {
        try {
            engageListener.onPreBattleCancellation(dialog, optionId, optionData, delegatePluginClassName());
        } catch (RuntimeException | LinkageError ex) {
            // Cleanup/diagnostics only; a failed observer must not block the native choice.
            CoopLog.warn(CoopFleetInteractionDialogWrapper.class,
                    "Coop pre-battle cancellation observer failed; forwarding the native option", ex);
        }
    }

    private void notifyDeferredCancelled(DeferredOption option) {
        inheritedPursuit=false;
        if (option == null) return;
        try {
            engageListener.onDeferredEngageCancelled(dialog, option.optionId(), option.optionData(),
                    delegatePluginClassName());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopFleetInteractionDialogWrapper.class,
                    "Coop deferred Engage cleanup failed; native option processing remains available", ex);
        }
    }

    @Override
    public void backFromEngagement(EngagementResultAPI battleResult) {
        if(coop.presence.Flight.on())coop.presence.Flight.log("BATTLE","NATIVE_RETURN","CALLBACK","INFO","BEFORE_OWNER_GUARD","","","","","dialog",coop.presence.Flight.ref(dialog),"observed",coop.presence.Flight.ref(battleResult));
        if(!ownsOptionCallbacks()){CoopLog.info(getClass(),"Coop CR callback skipped=NOT_OWNER");return;}
        CoopLog.info(getClass(),"Coop CR callback enter");
        try(var audit=coop.rewards.CoopReturnAudit.begin(dialog,battleResult)) {
            runNativeCall(false,()->backFromNativeEngagement(battleResult));
        }
    }
    private void backFromNativeEngagement(EngagementResultAPI battleResult) {
        battleReturned=true;nativeBattleEntryRequested=false;
        if(engageListener.onBackFromEngagement(dialog,battleResult)){CoopLog.info(getClass(),"Coop CR callback skipped=LISTENER");return;}
        if(delegate.getContext() instanceof com.fs.starfarer.api.campaign.FleetEncounterContextPlugin c) {
            var observed=c.getBattle();
            coop.rewards.CoopReturnAudit.context(c,observed);
            CoopEncounterSideView.remember(observed);
        }
        if(!CoopPursuitContextGuard.allow(delegate,dialog,com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.REINIT_CONTINUE)){
            CoopLog.info(getClass(),"Coop CR callback skipped=PURSUIT");return;
        }
        var rewards=engageListener.sharedRewards(dialog);var players=engageListener.rewardPlayers(dialog);var permit=engageListener.rewardPermit(dialog);
        try {
            CoopEncounterSideView.run(delegate,com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.REINIT_CONTINUE,
                    ()->CoopNativeRewardHooks.run(delegate,dialog,rewards,players,null,permit,()->{
                        // A held/failed hook is not a native CR calculation. Pair only the callback it executed.
                        if(coop.presence.Flight.on())coop.presence.Flight.log("CR","NATIVE_PRE","BEFORE","INFO","RETURN_SCOPE","","","","","observed",coop.presence.Flight.ref(battleResult),"participants",players==null?null:players.size(),"held",rewards==null);
        if(rewards!=null)rewards.auditNativeReadiness(battleResult,false);
                        try {
                            delegate.backFromEngagement(battleResult);
                            if(coop.presence.Flight.on())coop.presence.Flight.log("CR","NATIVE_CALL","RETURN","OK","ORIGINAL_RETURNED","","","","","observed",coop.presence.Flight.ref(battleResult));
                        }
                        catch(RuntimeException | Error failure) {
                            coop.presence.Flight.caught("NATIVE_FAILURE","ABORT_SAMPLE",failure);
        if(rewards!=null)try { rewards.abortNativeReadiness(battleResult); }
                            catch(RuntimeException | LinkageError ledgerFailure){ failure.addSuppressed(ledgerFailure); }
                            throw failure;
                        }
                        if(rewards!=null)rewards.auditNativeReadiness(battleResult,true);
        if(coop.presence.Flight.on())coop.presence.Flight.log("CR","NATIVE_POST","RETURN","INFO","AUDIT_SCOPE","","","","","observed",coop.presence.Flight.ref(battleResult),"held",rewards==null);
                    }));
            CoopLog.info(getClass(),"Coop CR callback hook returned rewards="+(rewards!=null));
            engageListener.afterNativeEngagement(dialog, battleResult);
        if(coop.presence.Flight.on())coop.presence.Flight.log("BATTLE","NATIVE_HANDOFF","RETURN","INFO","HANDLER_RETURNED","","","","","dialog",coop.presence.Flight.ref(dialog));
        }
        finally { restoreWrapper(); engageListener.refreshContinuation(dialog); }
    }

    @Override
    public Object getContext() {
        return waitingForPatrol || cancelledPatrolContact ? null : delegate.getContext();
    }

    @Override
    public Map<String, MemoryAPI> getMemoryMap() {
        return delegate.getMemoryMap();
    }
}
