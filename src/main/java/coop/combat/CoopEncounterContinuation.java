package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import coop.net.*;
import coop.compat.CoopNativeOptionConfirmation;
import coop.session.CoopSessionState;
import java.util.*;

/** The encounter initiator chooses native encounter progress; the tactical authority executes it once. */
final class CoopEncounterContinuation {
    // Native victory events may stop on Continue before exposing the next encounter choices.
    private static final Map<OptionId,String> CHOICES;
    static {var m=new LinkedHashMap<OptionId,String>();m.put(OptionId.ENGAGE,"继续交战");m.put(OptionId.LEAVE,"暂不交战");m.put(OptionId.CONTINUE_FROM_VICTORY_TRIGGERS,"继续");m.put(OptionId.PURSUE,"亲自追击");m.put(OptionId.AUTORESOLVE_PURSUE,"命令舰队追击");m.put(OptionId.HARRY_PURSUE,"在撤退过程中骚扰他们");m.put(OptionId.LET_THEM_GO,"放他们离开，进入结算");m.put(OptionId.RECOVERY_CONTINUE,"整理回收舰船并继续");m.put(OptionId.CONTINUE_LOOT,"挑选战利品");m.put(OptionId.LOOT_THEN_LEAVE,"挑选战利品并离开");m.put(OptionId.CONTINUE_LEAVE,"完成结算并离开");CHOICES=Collections.unmodifiableMap(m);}

    static boolean isPursuitDecision(Object option) {
        if (!(option instanceof OptionId choice)) return false;
        return switch (choice) {
            case PURSUE, AUTORESOLVE_PURSUE, HARRY_PURSUE, LET_THEM_GO -> true;
            default -> false;
        };
    }

    private final CoopMessageTransport service;private final CoopSessionState session;
    private final java.util.function.Consumer<String> pursuing;
    private final java.util.function.Predicate<InteractionDialogAPI> returnedEncounter;
    private HeldOffer held;
    boolean needsOriginalMenu() { return held!=null || pendingSelection!=null; }
    private CoopHostPursuitWindow hostWindow=new CoopHostPursuitWindow(()->System.nanoTime()/1000000L,
            CoopHostPursuitWindow.configured());
    void hostClock(java.util.function.LongSupplier clock,long grace) {
        if (held!=null) throw new IllegalStateException("active native offer");
        hostWindow=new CoopHostPursuitWindow(clock,grace);
    }
    // A new connection is not a new right to pursue a round that the
    // authority has already retired. Do not touch the player's reward set.
    private String retiredRound="";
    private final Set<String> retiredOwners=new LinkedHashSet<>();
    void retireDecision(String round,String player) {
        if (round==null || round.isBlank() || player==null || player.isBlank()) return;
        if (!round.equals(retiredRound)) {retiredOwners.clear();retiredRound=round;}
        retiredOwners.add(player);
        if (held!=null && held.pursuit() && round.equals(held.round()) && player.equals(held.owner()))
            hostWindow.drop(held.handoff(),Long.MIN_VALUE);
    }
    private record Lost(String lease,long until) {}
    private final Map<String,Lost> beforeMenu=new LinkedHashMap<>();
    void observeDrop(String sourceSession,String owner,String lease,long until) {
        if (!session.sessionId().equals(sourceSession)) return;
        var offer=held;
        if (offer!=null && offer.pursuit() && offer.owner().equals(owner) && Objects.equals(lease,offer.lease())) {
            hostWindow.drop(offer.handoff(),until);
            return;
        }
        var peer=session.peerRegistry().find(owner).orElse(null);
        if (peer==null || !Objects.equals(lease,peer.peerSessionId())) return;
        beforeMenu.merge(owner,new Lost(lease,until),(a,b)->a.lease().equals(b.lease()) && a.until()<b.until()?a:b);
        while(beforeMenu.size()>16) beforeMenu.remove(beforeMenu.keySet().iterator().next());
    }
    private HeldOffer expiredMenu;
    private boolean expiredHere(InteractionDialogAPI dialog) {
        return expiredMenu!=null && expiredMenu.dialog()==dialog && expiredMenu.matchesNativeStage();
    }
    private record RetiredOffer(String owner, boolean dispatched) { }
    private final Map<String,RetiredOffer> closedHostTokens=new LinkedHashMap<>();
    private java.util.function.Function<InteractionDialogAPI,String> settlementRound = dialog -> "";
    void settlementRound(java.util.function.Function<InteractionDialogAPI,String> resolver) { settlementRound = resolver; }
    private InteractionDialogAPI acceptedInitialDialog;
    private DispatchedMenu dispatchedMenu;
    private record DispatchedMenu(InteractionDialogAPI dialog,NativeStage stage,Map<OptionId,Object> nativeOptions) {}
    private record NativeStage(Object context,BattleAPI battle,Object outcome) {
        boolean same(NativeStage other){return other!=null&&context==other.context&&battle==other.battle&&outcome==other.outcome;}
    }
    /** One native page, with its original choices and the recipient's current connection lease. */
    private record HeldOffer(InteractionDialogAPI dialog, InteractionDialogPlugin plugin,
                             SectorEntityToken target, NativeStage stage, List<?> savedOptions,
                             Map<OptionId, Object> choices, String owner, String token, String lease,
                             String handoff, String round, java.util.function.Consumer<OptionId> initialDecision) {
        boolean pursuit() {
            return !initial() && choices.keySet().stream().anyMatch(CoopEncounterContinuation::isPursuitDecision);
        }
        boolean initial() { return handoff.isEmpty(); }

        boolean matchesNativeStage() {
            var wrapper = gate(dialog);
            return wrapper != null && dialog.getPlugin() == plugin && dialog.getInteractionTarget() == target
                    && stage.same(nativeStage(wrapper));
        }

        HeldOffer committed(String id) {
            return new HeldOffer(dialog,plugin,target,stage,savedOptions,choices,owner,token,lease,handoff,id,initialDecision);
        }

        HeldOffer reconnect(String newLease) {
            return new HeldOffer(dialog, plugin, target, stage, savedOptions, choices, owner,
                    UUID.randomUUID().toString(), newLease, handoff, round, initialDecision);
        }
    }
    private static NativeStage nativeStage(coop.compat.CoopFleetInteractionDialogWrapper wrapper){
        Object context=wrapper.getContext();
        BattleAPI battle=context instanceof FleetEncounterContextPlugin encounter?coop.compat.CoopEncounterBattleIdentity.original(encounter.getBattle()):null;
        Object outcome=context instanceof com.fs.starfarer.api.impl.campaign.FleetEncounterContext nativeContext?nativeContext.getLastEngagementOutcome():null;
        return new NativeStage(context,battle,outcome);
    }
    private boolean alreadyDispatched(InteractionDialogAPI dialog,coop.compat.CoopFleetInteractionDialogWrapper wrapper,Map<OptionId,Object> options){
        return dispatchedMenu!=null&&dispatchedMenu.dialog()==dialog&&dispatchedMenu.nativeOptions().equals(options)
                &&nativeStage(wrapper).same(dispatchedMenu.stage());
    }
    private void rememberDispatch(InteractionDialogAPI dialog,coop.compat.CoopFleetInteractionDialogWrapper wrapper,Map<OptionId,Object> options){
        dispatchedMenu=new DispatchedMenu(dialog,nativeStage(wrapper),Map.copyOf(options));
    }
    private long nextOfferAt;
    private InteractionDialogAPI waitingStartDialog,localStartDialog;
    private List<?> waitingStartOptions,localStartOptions;
    private String localStartKey="";
    private java.util.function.Consumer<OptionId> localDecision;

    private final Set<String> completedGuestTokens=new LinkedHashSet<>();
    private final Set<String> returnedSceneGenerations=new LinkedHashSet<>();
    private static final String PENDING_CHOICE="coop.career.pendingContinuationChoice.v1";
    private record GuestOffer(String token, String target, String handoff, Set<OptionId> choices) {}
    private record Selection(String token, String handoff, OptionId choice) {}
    private GuestOffer incoming;
    private Selection pendingSelection;
    private long nextSelectionAt;

    private Map<String,Object> campaignData(){
        var sector=Global.getSector();
        return sector==null?null:sector.getPersistentData();
    }
    private void queueSelection(OptionId choice){
        var offer = incoming;
        if (offer == null || !offer.choices().contains(choice)) return;
        if(!offer.handoff().isEmpty()){
            var data=campaignData();
            if(data!=null){
                coop.career.CoopRecoveryOnly.select(data,recoveryOnlyStage(offer.handoff()),choice.name());
                data.put(PENDING_CHOICE,new org.json.JSONObject(Map.of(
                    "session",session.sessionId(),"host",session.remotePlayerId(),"player",session.localPlayerId(),
                    "handoff",offer.handoff(),"target",offer.target(),"choice",choice.name())).toString());
            }
        }
        acceptSelection(offer, choice);
    }
    private void acceptSelection(GuestOffer offer, OptionId choice) {
        sealGuestToken(offer.token());
        pendingSelection = new Selection(offer.token(), offer.handoff(), choice);
        nextSelectionAt = 0L;
        incoming = null;
    }
    private OptionId savedSelection(GuestOffer offer){
        if(offer.handoff().isBlank())return null;
        var data=campaignData();
        if(data==null||!(data.get(PENDING_CHOICE) instanceof String raw))return null;
        var saved=CoopJson.parseObject(raw);
        if(!session.sessionId().equals(saved.get("session"))||!session.remotePlayerId().equals(saved.get("host"))
                ||!session.localPlayerId().equals(saved.get("player"))||!offer.handoff().equals(saved.get("handoff"))
                ||!offer.target().equals(saved.get("target")))return null;
        return offer.choices().stream().filter(value -> value.name().equals(saved.get("choice"))).findFirst().orElse(null);
    }
    private void clearSelection(){
        pendingSelection=null;
        var data=campaignData();
        if(data!=null)data.remove(PENDING_CHOICE);
    }
    private coop.career.CoopRecoveryOnly.Stage recoveryOnlyStage(String id) {
        return new coop.career.CoopRecoveryOnly.Stage(session.sessionId(), session.remotePlayerId(),
                session.localPlayerId(), id);
    }
    private void sealGuestToken(String token){completedGuestTokens.add(token);while(completedGuestTokens.size()>4096)completedGuestTokens.remove(completedGuestTokens.iterator().next());}
    private void retrySelection(){
        var selection = pendingSelection;
        if(selection==null||service.role()!=CoopConnectionRole.GUEST||!service.isConnected()||System.nanoTime()<nextSelectionAt)return;
        send("","SELECT",selection.token(),selection.choice().name());nextSelectionAt=System.nanoTime()+2_000_000_000L;
    }
    private InteractionDialogAPI initialGuestDialog;private List<?> initialGuestOptions;private Object initialGuestLeave;
    private NativeCover cover;
    private final Set<InteractionDialogAPI> completedMarkets=Collections.newSetFromMap(new IdentityHashMap<>());
    private InteractionDialogAPI nativeCallDialog;
    private int nativeCallDepth;
    /** Presentation ownership outlives an individual decision token and a reconnecting lease. */
    private final class NativeCover {
        final String sessionId,initiator;final InteractionDialogAPI dialog;
        final coop.compat.CoopFleetInteractionDialogWrapper wrapper;
        final SectorEntityToken target;final Object context;
        List<?> options;boolean returned,terminalAccepted;
        NativeCover(InteractionDialogAPI dialog,String initiator){
            this.dialog=dialog;this.initiator=initiator;sessionId=session.sessionId();
            wrapper=gate(dialog);target=dialog.getInteractionTarget();context=wrapper.getContext();capture();
        }
        boolean owns(){
            if(!Objects.equals(sessionId,session.sessionId())||gate(dialog)!=wrapper
                    ||dialog.getInteractionTarget()!=target||wrapper.getContext()!=context)return false;
            return wrapper.ownsNativeDialog();
        }
        void capture(){var panel=dialog.getOptionPanel();if(owns()&&panel!=null&&!panel.hasOption("coop.awaitInitiator"))options=CoopNativeOptionConfirmation.saveOptions(panel);}
        void restore(){if(owns()&&options!=null){var panel=dialog.getOptionPanel();panel.clearOptions();CoopNativeOptionConfirmation.restoreSavedOptions(panel,options);}}
        void hide(){if(!owns()||dialog.getOptionPanel()==null)return;var panel=dialog.getOptionPanel();panel.clearOptions();panel.addOption(expiredHere(dialog)?"追击已到期，原遭遇待房主核对。":"等待战斗发起者 "+CoopBattlePlayerLabels.confirmed(session,initiator)+" 继续交战或结算……","coop.awaitInitiator");panel.setEnabled("coop.awaitInitiator",false);}
    }
    void presentRemoteOwner(InteractionDialogAPI dialog,String initiator,boolean returned){
        if(service.role()!=CoopConnectionRole.HOST||dialog==null||gate(dialog)!=null&&gate(dialog).settlementOnly()||initiator==null||initiator.isBlank()
                ||initiator.equals(session.localPlayerId())||gate(dialog)==null||!gate(dialog).ownsNativeDialog()||completedMarkets.contains(dialog))return;
        if(cover==null||cover.dialog!=dialog||!cover.initiator.equals(initiator)||!cover.owns()){
            if(held!=null&&(!holds(dialog)||!held.matchesNativeStage()))releaseHeld(false);
            cover=new NativeCover(dialog,initiator);
        }
        cover.returned|=returned;cover.capture();if(nativeCallDepth==0)cover.hide();
    }
    /** Native code sees its own panel only within this synchronous, reentrant callback. */
    void nativeCall(InteractionDialogAPI dialog,Runnable action){
        if(cover!=null&&cover.dialog==dialog&&!cover.owns())return;
        if(nativeCallDepth>0){if(nativeCallDialog!=dialog){action.run();return;}nativeCallDepth++;try{action.run();}finally{nativeCallDepth--;}return;}
        NativeCover source=covered(dialog)?cover:null;
        nativeCallDialog=dialog;nativeCallDepth=1;
        try{if(source!=null)source.restore();action.run();}
        finally{try{finishMarketReturn(dialog,source);if(cover!=null&&cover.dialog==dialog)cover.capture();}finally{nativeCallDepth=0;nativeCallDialog=null;if(cover!=null&&cover.dialog==dialog)cover.hide();}}
    }
    private void finishMarketReturn(InteractionDialogAPI dialog,NativeCover source){
        if(source==null||!source.terminalAccepted)return;
        var panel=dialog.getOptionPanel();var target=dialog.getInteractionTarget();
        if(target==null||target.getMarket()==null||panel==null||panel.getOptionDataBeingConfirmed()!=null
                ||panel.hasOption("mktGoBack")||panel.hasOption("mktEngage")||panel.hasOption(OptionId.ENGAGE)||hasPostBattleChoices(panel)
                ||!panel.hasOption("marketOpenCoreUI")&&!panel.hasOption("marketLeave"))return;
        var plugin=dialog.getPlugin();
        boolean returnedMarket=plugin instanceof coop.compat.CoopStationMarketDialog station&&station.hasBattleReturn();
        // Stock and Nex restore the original rules plugin before exposing the only exit after a wipe.
        boolean restoredExit=source.returned&&source.wrapper.nativeDelegate() instanceof FleetInteractionDialogPluginImpl
                &&plugin instanceof RuleBasedInteractionDialogPluginImpl&&panel.hasOption("marketLeave")
                &&panel.getSavedOptionList()!=null&&panel.getSavedOptionList().size()==1;
        if(!returnedMarket&&!restoredExit)return;
        if(completedMarkets.size()>=64)completedMarkets.clear();
        completedMarkets.add(dialog);
        if(cover!=null&&cover.dialog==dialog)cover=null;
    }
    private boolean nativeBoolean(InteractionDialogAPI dialog,java.util.function.BooleanSupplier action){var result=new boolean[1];nativeCall(dialog,()->result[0]=action.getAsBoolean());return result[0];}
    private boolean covered(InteractionDialogAPI dialog){return cover!=null&&cover.dialog==dialog&&cover.owns();}
    private boolean terminalLeave(InteractionDialogAPI dialog){var panel=dialog.getOptionPanel();return covered(dialog)&&cover.returned&&panel!=null&&panel.hasOption(OptionId.LEAVE)&&panel.getSavedOptionList()!=null&&panel.getSavedOptionList().size()==1;}
    private static coop.compat.CoopFleetInteractionDialogWrapper gate(InteractionDialogAPI dialog){
        if(dialog==null)return null;
        if(dialog.getPlugin() instanceof coop.compat.CoopFleetInteractionDialogWrapper w)return w;
        if(dialog.getPlugin() instanceof coop.compat.CoopStationMarketDialog station)return station.continuationGate();
        return null;
    }
    private boolean holds(InteractionDialogAPI dialog) { return held != null && held.dialog() == dialog; }
    private GuestContinuationDialog guestPrompt;
    private boolean executing;
    private String dispatchVersion="";
    String dispatchVersion() { return dispatchVersion; }
    private HeldOffer selectingPursuit;
    boolean authenticatedPursuit(InteractionDialogAPI dialog,String round,String owner) {
        var offer=selectingPursuit;
        return offer!=null && offer.dialog()==dialog && offer.owner().equals(owner)
                && !round.isBlank() && offer.round().equals(round) && !dispatchVersion.isBlank();
    }
    CoopEncounterContinuation(CoopMessageTransport service,CoopSessionState session){this(service,session,id->{});}
    CoopEncounterContinuation(CoopMessageTransport service,CoopSessionState session,java.util.function.Consumer<String> pursuing){this(service,session,pursuing,d->false);}
    CoopEncounterContinuation(CoopMessageTransport service,CoopSessionState session,java.util.function.Consumer<String> pursuing,java.util.function.Predicate<InteractionDialogAPI> returnedEncounter){this.service=service;this.session=session;this.pursuing=pursuing;this.returnedEncounter=returnedEncounter;}
    boolean executingRemoteChoice(){return executing;}
    boolean blocks(InteractionDialogAPI dialog){return !executing && (gate(dialog)==null||!gate(dialog).settlementOnly()) &&(holds(dialog)||waitingStartDialog==dialog||covered(dialog)||expiredHere(dialog));}
    boolean resumeAfterRewards(InteractionDialogAPI dialog,Runnable refresh){
        if(!covered(dialog))return false;
        if(holds(dialog)||waitingStartDialog==dialog){cover.hide();return true;}
        executing=true;try{nativeCall(dialog,refresh);}finally{executing=false;if(covered(dialog))cover.hide();}return true;
    }
    void offer(InteractionDialogAPI dialog,String initiator){offer(dialog,initiator,null);}
    static boolean hasPostBattleChoices(OptionPanelAPI panel){
        return panel!=null&&CHOICES.keySet().stream().anyMatch(id->!initialChoice(id)&&panel.hasOption(id));
    }
    /** Relay only choices present in the actual native post-battle menu. */
    boolean offerCopy(InteractionDialogAPI dialog,String initiator){
        if(nativeCallDepth==0&&covered(dialog))return nativeBoolean(dialog,()->offerCopy(dialog,initiator));
        if(service.role()!=CoopConnectionRole.HOST||dialog==null)return false;
        var wrapper=gate(dialog);if(wrapper==null||wrapper.settlementOnly())return false;
        var panel=dialog.getOptionPanel();
        if(hasAcceptedInitial(dialog)&&wrapper.hasDeferredEngage()&&wrapper.acceptedFleetEntryOption()==OptionId.PURSUE)return false;
        if(holds(dialog)&&!held.initial()&&!panel.hasOption("coop.awaitInitiator")
                &&(!held.matchesNativeStage()||held.choices().values().stream().anyMatch(id->!panel.hasOption(id)))){
            releaseHeld(false);
        }
        if(!hasPostBattleChoices(panel)&&!terminalLeave(dialog))return false;
        // Some native return paths replace options without invoking our engagement callback.
        // The visible post-battle menu ends only this dialog's stale initial-entry barrier.
        if(holds(dialog)&&held.initial()||waitingStartDialog==dialog||localStartDialog==dialog)onBattleReturned(dialog);
        if(!holds(dialog))offer(dialog,initiator);
        return holds(dialog);
    }

    /** After the original defeat is sealed there is no pursuit to delegate.
     * Leave the native, personal exit to the host. Never invent a LEAVE action. */
    boolean releaseDefeat(InteractionDialogAPI dialog) {
        if (!covered(dialog) || !cover.returned || executing || held!=null && !holds(dialog)) return false;
        var gate=gate(dialog);
        if (!gate.supportsRestoredPursuit()) return false;
        if (holds(dialog)) releaseHeld(false);
        cover.restore();
        cover=null;
        gate.restrictToSettlement();
        return true;
    }

    /** A wiped authority must reach its own native respawn after the shared return commits. */
    boolean finishWipedHostDefeat(InteractionDialogAPI dialog,boolean returnCommitted){
        if(!covered(dialog)||!cover.returned)return false;
        if(nativeCallDepth==0)return nativeBoolean(dialog,()->finishWipedHostDefeat(dialog,returnCommitted));
        var wrapper=gate(dialog);
        OptionId option=wrapper.terminalDefeatExit();
        if(option==null)return false;
        if(!returnCommitted||executing)return true;
        var mapping=Map.<OptionId,Object>of(OptionId.CONTINUE_LEAVE,option);
        if(alreadyDispatched(dialog,wrapper,mapping))return true;
        if(holds(dialog))releaseHeld(false);
        rememberDispatch(dialog,wrapper,mapping);
        NativeCover source=cover;
        executing=true;
        try{
            dialog.getPlugin().optionSelected("离开已结束的战斗",option);
            source.terminalAccepted=true;
            coop.util.CoopLog.info(getClass(),"Coop completed mandatory native defeat exit option="+option);
        }finally{executing=false;}
        return true;
    }
    private Object acceptedInitialOption(InteractionDialogAPI dialog, coop.compat.CoopFleetInteractionDialogWrapper wrapper){
        var panel=dialog.getOptionPanel();
        if(panel==null||wrapper==null)return null;
        if(dialog.getPlugin() instanceof coop.compat.CoopStationMarketDialog)
            return panel.hasOption("mktEngage")&&wrapper.canStageAcceptedEngage("mktEngage")?"mktEngage":null;
        return wrapper.acceptedFleetEntryOption();
    }
    /** Stage the native first option after both players choose the encounter. */
    boolean startAcceptedInitial(InteractionDialogAPI dialog,String initiator){
        if(nativeCallDepth==0&&covered(dialog))return nativeBoolean(dialog,()->startAcceptedInitial(dialog,initiator));
        if(service.role()!=CoopConnectionRole.HOST||!service.isConnected()||dialog==null
                ||initiator.isBlank()||initiator.equals(session.localPlayerId())||executing||held!=null||dialog==acceptedInitialDialog)return false;
        var peer=session.peerRegistry().find(initiator).orElse(null);
        if(peer==null||!peer.handshakeValidated()||!peer.seedLocked()||!service.isPeerConnected(initiator))return false;
        Object option=acceptedInitialOption(dialog,gate(dialog));
        if(option==null)return false;
        completedMarkets.remove(dialog);
        acceptedInitialDialog=dialog;executing=true;
        try{dialog.getPlugin().optionSelected("加入已确认的战斗",option);return true;}
        finally{executing=false;}
    }
    boolean hasAcceptedInitial(InteractionDialogAPI dialog) { return dialog != null && acceptedInitialDialog == dialog; }

    /** Dispatch the stock second step with the native option cover restored. */
    boolean continueApprovedInitial(InteractionDialogAPI dialog) {
        if (nativeCallDepth == 0 && covered(dialog))
            return nativeBoolean(dialog, () -> continueApprovedInitial(dialog));
        if (dialog == null || executing) return false;
        var wrapper = gate(dialog);
        if (wrapper == null || !wrapper.canContinueAcceptedEngage()) return false;
        executing = true;
        try {
            dialog.getPlugin().optionSelected("进入已确认的联机战斗", OptionId.CONTINUE_INTO_BATTLE);
            // The wrapper records dispatch immediately before the engine call. A denied
            // station preparation can retry on a later frame without consuming admission.
            return wrapper.hasRequestedNativeBattleEntry();
        } finally {
            executing = false;
        }
    }
    void waitForInitialParticipants(InteractionDialogAPI dialog){
        if(nativeCallDepth==0&&covered(dialog)){nativeCall(dialog,()->waitForInitialParticipants(dialog));return;}
        if(waitingStartDialog==dialog||holds(dialog)||dialog==null)return;
        waitingStartDialog=dialog;waitingStartOptions=CoopNativeOptionConfirmation.saveOptions(dialog.getOptionPanel());
        dialog.getOptionPanel().clearOptions();dialog.getOptionPanel().addOption("已加入，等待参战确认与发起者继续……","coop.awaitInitiator");dialog.getOptionPanel().setEnabled("coop.awaitInitiator",false);
    }
    boolean offerInitialStart(InteractionDialogAPI dialog,String initiator,java.util.function.Consumer<OptionId> decision){
        if(nativeCallDepth==0&&covered(dialog))return nativeBoolean(dialog,()->offerInitialStart(dialog,initiator,decision));
        if(holds(dialog))return true;
        if(waitingStartDialog==dialog){dialog.getOptionPanel().clearOptions();CoopNativeOptionConfirmation.restoreSavedOptions(dialog.getOptionPanel(),waitingStartOptions);waitingStartDialog=null;waitingStartOptions=null;}
        offer(dialog,initiator,decision);
        return holds(dialog);
    }
    void presentLocalStart(InteractionDialogAPI dialog,String key,java.util.function.Consumer<OptionId> decision){
        if(dialog==null||localStartDialog==dialog)return;
        localStartDialog=dialog;localStartKey=key;localDecision=decision;localStartOptions=CoopNativeOptionConfirmation.saveOptions(dialog.getOptionPanel());
        var panel=dialog.getOptionPanel();panel.clearOptions();panel.addOption("参战者已就绪，继续交战","coop.localInitialEngage:"+key);panel.addOption("暂不交战","coop.localInitialLeave:"+key);
    }
    private void restoreLocalStart(){
        if(localStartDialog!=null)try{localStartDialog.getOptionPanel().clearOptions();CoopNativeOptionConfirmation.restoreSavedOptions(localStartDialog.getOptionPanel(),localStartOptions);}catch(RuntimeException|LinkageError ignored){}
        localStartDialog=null;localStartOptions=null;localStartKey="";localDecision=null;
    }
    private static Object nativeChoice(OptionPanelAPI panel, OptionId choice, Object initialEntry,
                                       boolean market, boolean terminal) {
        if(choice==OptionId.ENGAGE)return initialEntry;
        if(terminal)return OptionId.LEAVE;
        if(market)return panel.hasOption("mktGoBack")?"mktGoBack":"marketLeave";
        if(choice==OptionId.LET_THEM_GO&&!panel.hasOption(choice)&&panel.hasOption(OptionId.LEAVE))return OptionId.LEAVE;
        return choice;
    }
    private void offer(InteractionDialogAPI dialog,String initiator,java.util.function.Consumer<OptionId> decision){
        if(nativeCallDepth==0&&covered(dialog)){nativeCall(dialog,()->offer(dialog,initiator,decision));return;}
        if(service.role()!=CoopConnectionRole.HOST||dialog==null||initiator.isBlank()||initiator.equals(session.localPlayerId())||executing||held!=null)return;
        var wrapper=gate(dialog);if(wrapper==null||!wrapper.ownsNativeDialog())return;
        boolean initial=decision!=null;
        boolean market=initial&&dialog.getPlugin() instanceof coop.compat.CoopStationMarketDialog;
        if(!market&&!(wrapper.getContext() instanceof FleetEncounterContextPlugin))return;
        var panel=dialog.getOptionPanel();if(panel==null)return;
        boolean terminal=!initial&&terminalLeave(dialog);
        Object initialOption=null;
        if(initial){
            initialOption=acceptedInitialOption(dialog,wrapper);
            if(initialOption==null||!panel.hasOption(initialOption))return;
        }else if(!terminal&&!hasPostBattleChoices(panel))return;
        var mapping=new LinkedHashMap<OptionId,Object>();
        for(var id:CHOICES.keySet()){
            if(terminal&&id!=OptionId.CONTINUE_LEAVE)continue;
            if(initial!=initialChoice(id))continue;
            Object nativeOption=nativeChoice(panel,id,initialOption,market,terminal);
            if(!panel.hasOption(nativeOption)||!(initial&&id==OptionId.ENGAGE)
                    &&!wrapper.canRelayContinuationOption(nativeOption,terminal))continue;
            if (!initial && isPursuitDecision(id) && !CoopNativeOptionConfirmation.canRelay(panel,nativeOption)) continue;
            mapping.put(id,nativeOption);
        }
        // LEAVE is relayed as CONTINUE_LEAVE and may expose a second, actual CONTINUE_LEAVE.
        if(mapping.isEmpty()||initial&&!mapping.containsKey(OptionId.ENGAGE)||alreadyDispatched(dialog,wrapper,mapping))return;
        String round=initial?"":settlementRound.apply(dialog);
        boolean pursuit=!initial && mapping.keySet().stream().anyMatch(CoopEncounterContinuation::isPursuitDecision);
        if (pursuit && (expiredHere(dialog)||hostWindow.closed(campaignData(),round)||CoopPursuitOrders.chosen(campaignData(),round))) return;
        var peer=session.peerRegistry().find(initiator).orElse(null);
        if (peer==null) return;
        boolean online=peer.status()==coop.session.CoopPeerSessionRegistry.Status.CONNECTED
                && peer.handshakeValidated() && peer.seedLocked() && service.isPeerConnected(initiator);
        if (!online && (!pursuit || round.isEmpty())) return;
        var current = new HeldOffer(dialog, dialog.getPlugin(), dialog.getInteractionTarget(), nativeStage(wrapper),
                CoopNativeOptionConfirmation.saveOptions(panel), Collections.unmodifiableMap(mapping), initiator,
                UUID.randomUUID().toString(), peer.peerSessionId(), initial ? "" : UUID.randomUUID().toString(), round, decision);
        held = current;
        if (pursuit) {
            hostWindow.bind(current.handoff());
            var lost=beforeMenu.remove(initiator);
            if (round.equals(retiredRound) && retiredOwners.contains(initiator))
                hostWindow.drop(current.handoff(),Long.MIN_VALUE);
            else if (lost!=null && Objects.equals(lost.lease(),current.lease()))
                hostWindow.drop(current.handoff(),lost.until());
            if (!online) hostWindow.drop(current.handoff(),Long.MAX_VALUE);
        }
        panel.clearOptions();
        panel.addOption(initial?"等待战斗发起者继续交战……":"等待战斗发起者选择追击或战利品结算……","coop.awaitInitiator");
        panel.setEnabled("coop.awaitInitiator",false);
        if (online && (!pursuit || !hostWindow.disconnected())) resendOffer(current);
        coop.util.CoopLog.info(getClass(),"Coop pursuit decision offered to encounter initiator copy=false player="+initiator+" token="+current.token());
    }
    private void resendOffer(HeldOffer offer) {
        var fields = messageFields("OFFER", offer.token(), CoopCombatEngineReplica.pack(offer.choices().keySet().stream().map(Enum::name).toList()));
        fields.put("target", targetId(offer.dialog()));
        if (!offer.initial()) {
            fields.put("handoff", offer.handoff());
            var round = offer.round();
            if (!round.isEmpty()) fields.put("round", round);
        }
        send(offer.owner(), fields);
        nextOfferAt=System.nanoTime()+2_000_000_000L;
    }
    /** Cancel only this stale handoff; never automatically choose pursuit or grant a reward. */
    private void restoreHeldOptions(HeldOffer offer) {
        InteractionDialogAPI dialog=offer.dialog();
        if(nativeCallDepth==0&&covered(dialog)){nativeCall(dialog,()->restoreHeldOptions(offer));return;}
        try {
            if(offer.matchesNativeStage()&&dialog.getOptionPanel().hasOption("coop.awaitInitiator")) {
                dialog.getOptionPanel().clearOptions();
                CoopNativeOptionConfirmation.restoreSavedOptions(dialog.getOptionPanel(),offer.savedOptions());
            }
        }catch(RuntimeException | LinkageError ex){
            coop.util.CoopLog.warn(getClass(),"Coop pursuit menu could not be restored after encounter disposal",ex);
        }
    }
    private void retireOffer(HeldOffer offer,boolean dispatched){
        closedHostTokens.put(offer.token(),new RetiredOffer(offer.owner(),dispatched));
        while(closedHostTokens.size()>512)closedHostTokens.remove(closedHostTokens.keySet().iterator().next());
        send(offer.owner(),"CANCEL",offer.token(),dispatched?"DISPATCHED":"");
    }
    private void releaseHeld(boolean restore) {
        var offer = held;
        if (restore) restoreHeldOptions(offer);
        held = null;
        retireOffer(offer, false);
    }
    private void expirePursuit(HeldOffer offer) {
        var dialog=offer.dialog();
        var data=campaignData();
        String target="";
        boolean recorded=false,called=false;
        expiredMenu=offer;
        try {
            target=targetId(dialog);
            recorded=hostWindow.retire(data,offer.round(),offer.owner(),offer.handoff(),target,"EXPIRED");
            if (!recorded || target.isEmpty() || offer.round().isEmpty() || !offer.matchesNativeStage()
                    || !offer.round().equals(settlementRound.apply(dialog))
                    || !gate(dialog).supportsOrdinaryRestoredPursuit()) return;
            var panel=dialog.getOptionPanel();
            if (panel==null || !panel.hasOption("coop.awaitInitiator") || panel.getOptionDataBeingConfirmed()!=null) return;
            var choice=new OptionId[1];
            nativeCall(dialog,()->{
                if (!covered(dialog)) restoreHeldOptions(offer);
                choice[0]=CoopHostPursuitWindow.freeExit(panel,offer.choices());
            });
            if (choice[0]==null || !offer.matchesNativeStage()) return;
            dispatch(offer,choice[0],offer.choices().get(choice[0]));
            called=true;
            hostWindow.retire(data,offer.round(),offer.owner(),offer.handoff(),target,"EXIT_CALLBACK_"+choice[0].name());
        } catch (RuntimeException|LinkageError uncertain) {
            coop.util.CoopLog.warn(getClass(),"Coop pursuit expired. Native exit needs verification",uncertain);
        } finally {
            if (held==offer) {
                releaseHeld(false);
                if (recorded) hostWindow.retire(data,offer.round(),offer.owner(),offer.handoff(),target,"REVIEW");
            }
            if (!called && recorded && !target.isBlank() && !offer.round().isBlank())
                CoopPursuitOrders.isolate(data,session.sessionId(),offer.round(),target,"NO_VERIFIED_EXIT");
            if (offer.matchesNativeStage() && gate(dialog).supportsRestoredPursuit()) {
                // Keep the authentic free exit (including a second native continue)
                // operable even if automatic dispatch was not safe in this config.
                if (covered(dialog)) {cover.restore();cover=null;}
                else if (!called) restoreHeldOptions(offer);
                gate(dialog).restrictToSettlement();
            } else if (!called && expiredHere(dialog) && !covered(dialog) && dialog.getOptionPanel()!=null) {
                var panel=dialog.getOptionPanel();
                for (var id:offer.choices().values()) if(panel.hasOption(id)) panel.removeOption(id);
                if(panel.hasOption("coop.awaitInitiator")) panel.removeOption("coop.awaitInitiator");
                if(dialog.getTextPanel()!=null) dialog.getTextPanel().addPara("追击已到期。请保留原遭遇，核对战后状态。");
            }
        }
    }

    private boolean pursuitReady(HeldOffer offer) {
        if (!offer.round().isBlank() && offer.round().equals(retiredRound) && retiredOwners.contains(offer.owner()))
            hostWindow.drop(offer.handoff(),Long.MIN_VALUE);
        var peer=session.peerRegistry().find(offer.owner()).orElse(null);
        boolean connected=peer!=null && peer.status()==coop.session.CoopPeerSessionRegistry.Status.CONNECTED
                && peer.handshakeValidated() && peer.seedLocked() && service.isPeerConnected(offer.owner());
        if (!connected) hostWindow.drop(offer.handoff(),Long.MAX_VALUE);
        if (hostWindow.expired()) {
            expirePursuit(offer);
            return false;
        }
        if (!connected) return false;
        boolean rotated=!Objects.equals(offer.lease(),peer.peerSessionId());
        if (hostWindow.disconnected() && (!rotated || offer.round().isEmpty())) return false;
        if (!offer.matchesNativeStage()) return false;
        if (!offer.round().isBlank() && !Objects.equals(offer.round(),settlementRound.apply(offer.dialog()))) {
            hostWindow.drop(offer.handoff(),Long.MAX_VALUE);
            return false;
        }
        if (rotated) {
            hostWindow.renewed();
            held=offer.reconnect(peer.peerSessionId());
            resendOffer(held);
            return false;
        }
        return true;
    }
    private void tickHostHandoff(SectorAPI sector) {
        if(held==null || service.role()!=CoopConnectionRole.HOST)return;
        var offer = held;
        var dialog = offer.dialog();
        if(sector!=null && sector.getCampaignUI()!=null && sector.getCampaignUI().getCurrentInteractionDialog()!=dialog){
            releaseHeld(false);return;
        }
        if(dialog.getPlugin() instanceof coop.compat.CoopRewardUiGuard.ProtectedRewardDialog)return;
        if(!offer.matchesNativeStage()){releaseHeld(true);return;}
        var peer=session.peerRegistry().find(offer.owner()).orElse(null);
        // The engine can show the menu before the final RETURN_COMMIT. Capture
        // the closed round once, without refreshing the original grace deadline.
        if (offer.pursuit() && offer.round().isEmpty() && offer.matchesNativeStage()) {
            String closed=settlementRound.apply(dialog);
            if (!closed.isBlank()) held=offer=offer.committed(closed);
        }
        if (offer.pursuit()) {
            if (pursuitReady(offer) && System.nanoTime()>=nextOfferAt) resendOffer(offer);
            return;
        }
        if(peer==null || peer.status()==coop.session.CoopPeerSessionRegistry.Status.DISCONNECTED){
            if(!offer.initial())rememberDispatch(dialog,gate(dialog),offer.choices());
            releaseHeld(true);
            return;
        }
        if(peer.status()==coop.session.CoopPeerSessionRegistry.Status.RECONNECTING)return;
        if(!peer.handshakeValidated()||!peer.seedLocked()||!service.isPeerConnected(offer.owner()))return;
        if(!Objects.equals(offer.lease(),peer.peerSessionId())) {
            held = offer.reconnect(peer.peerSessionId());
            resendOffer(held);
        }else if(System.nanoTime()>=nextOfferAt)resendOffer(offer);
    }
    private static Map<String, String> messageFields(String action, String token, String choices) {
        return new LinkedHashMap<>(Map.of("action", action, "token", token, "choices", choices, "target", ""));
    }
    private void send(String to,String action,String id,String choices){
        send(to, messageFields(action, id, choices));
    }
    private void send(String to, Map<String, String> fields) {
        var message=new CoopMessages.Message(CoopMessages.Type.ENCOUNTER_CONTINUATION,session.sessionId(),
                service.nextSeq(),System.currentTimeMillis(),new org.json.JSONObject(fields).toString());
        if(service.role()==CoopConnectionRole.HOST)service.sendToPeerIfConnected(to,message);else service.send(message);
    }
    void handle(CoopMessages.Message message){
        if(!service.isConnected()||!session.sessionId().equals(message.sessionId()))return;
        var p=CoopMessages.payload(message);String action=p.requiredString("action"),id=p.requiredString("token");
        if(id.length()>64)return;
        if(service.role()==CoopConnectionRole.GUEST){
            if(!session.remotePlayerId().equals(message.senderId()))return;
            if(action.equals("OFFER"))receiveOffer(id,p);
            else if(action.equals("CANCEL"))receiveReceipt(id,"DISPATCHED".equals(p.optionalString("choices","")));
            return;
        }
        if(action.equals("SELECT"))receiveSelection(message.senderId(),id,p);
    }

    private static boolean initialChoice(OptionId choice) { return choice == OptionId.ENGAGE || choice == OptionId.LEAVE; }

    private void receiveOffer(String id, CoopMessages.Payload p) {
        if(completedGuestTokens.contains(id)){
            if(pendingSelection!=null && id.equals(pendingSelection.token()))retrySelection();
            return;
        }
        if(incoming!=null && id.equals(incoming.token()))return;
        var names = CoopCombatEngineReplica.unpack(p.requiredString("choices"));
        if(names.isEmpty() || names.size()>CHOICES.size())return;
        var choices = new LinkedHashSet<OptionId>();
        for(String name:names){
            var choice=OptionId.valueOf(name);
            if(!CHOICES.containsKey(choice))return;
            choices.add(choice);
        }
        boolean initial = choices.stream().anyMatch(CoopEncounterContinuation::initialChoice);
        if(initial && !choices.stream().allMatch(CoopEncounterContinuation::initialChoice))return;
        String handoff = initial?"":p.optionalString("handoff","");
        if(handoff.length()>64)return;
        var offer = new GuestOffer(id,p.optionalString("target",""),handoff,Set.copyOf(choices));
        restoreInitial();
        if(incoming!=null)sealGuestToken(incoming.token());
        if(!handoff.isEmpty())coop.career.CoopRecoveryOnly.remember(campaignData(),recoveryOnlyStage(handoff),
                p.optionalString("round",""),choices.stream().map(Enum::name).toList());
        OptionId selected=savedSelection(offer);
        if(selected!=null){
            acceptSelection(offer,selected);
            retrySelection();
            return;
        }
        if(pendingSelection!=null)clearSelection();
        incoming=offer;
        coop.util.CoopLog.info(getClass(),"Coop continuation offer received token="+id+" choices="+choices);
    }

    private void receiveReceipt(String id, boolean dispatched) {
        sealGuestToken(id);
        if(incoming!=null && id.equals(incoming.token())){
            restoreInitial();
            incoming=null;
        }
        if(pendingSelection!=null && id.equals(pendingSelection.token())){
            if(dispatched)coop.career.CoopRecoveryOnly.finish(campaignData(),recoveryOnlyStage(pendingSelection.handoff()));
            clearSelection();
        }
    }

    private void receiveSelection(String sender, String id, CoopMessages.Payload p) {
        var retired=closedHostTokens.get(id);
        if(retired!=null&&retired.owner().equals(sender)){
            var closedPeer=session.peerRegistry().find(sender).orElse(null);
            if(closedPeer!=null&&closedPeer.status()==coop.session.CoopPeerSessionRegistry.Status.CONNECTED
                    &&closedPeer.handshakeValidated()&&closedPeer.seedLocked()&&service.isPeerConnected(sender))
                send(sender,"CANCEL",id,retired.dispatched()?"DISPATCHED":"");
            return;
        }
        var offer = held;
        if(offer==null||!offer.owner().equals(sender)||!offer.token().equals(id))return;
        var peer=session.peerRegistry().find(offer.owner()).orElse(null);
        if (offer.pursuit() && (offer.dialog().getPlugin() instanceof coop.compat.CoopRewardUiGuard.ProtectedRewardDialog
                || !pursuitReady(offer))) return;
        if(peer==null || peer.status()!=coop.session.CoopPeerSessionRegistry.Status.CONNECTED
                || !peer.handshakeValidated()||!peer.seedLocked()||!Objects.equals(offer.lease(),peer.peerSessionId())
                ||!service.isPeerConnected(offer.owner()))return;
        OptionId choice=OptionId.valueOf(p.requiredString("choices"));
        Object nativeOption = offer.choices().get(choice);
        if(nativeOption==null)return;
        InteractionDialogAPI dialog=offer.dialog();
        // A shared reward overlay temporarily owns this exact dialog. Keep the token alive;
        // the initiator retries SELECT after it closes instead of losing the native decision.
        if(dialog.getPlugin() instanceof coop.compat.CoopRewardUiGuard.ProtectedRewardDialog)return;
        var panel = dialog.getOptionPanel();
        if(!offer.matchesNativeStage()||panel==null||!panel.hasOption("coop.awaitInitiator")){
            releaseHeld(true);
            return;
        }
        panel.clearOptions();
        CoopNativeOptionConfirmation.restoreSavedOptions(panel,offer.savedOptions());
        if (offer.pursuit() && (!panel.hasOption(nativeOption)
                || !CoopNativeOptionConfirmation.canRelay(panel,nativeOption)
                || !gate(dialog).canRelayContinuationOption(nativeOption))) {
            releaseHeld(false);
            if (covered(dialog)) cover.hide();
            return;
        }
        dispatch(offer,choice,nativeOption);
    }

    private void dispatch(HeldOffer offer, OptionId choice, Object nativeOption) {
        var dialog = offer.dialog();
        var decision = offer.initialDecision();
        NativeCover source=covered(dialog)?cover:null;
        boolean dispatched = false;
        executing=true;
        try{
            dispatched = nativeBoolean(dialog,()->{
                if(held!=offer || !offer.matchesNativeStage())return false;
                var wrapper=gate(dialog);
                if(choice==OptionId.PURSUE && wrapper==null)return false;
                long accepted=choice==OptionId.PURSUE?wrapper.pursuitSelections():0;
                var previous=dispatchedMenu;
                held = null;
                if(choice==OptionId.PURSUE) {
                    dispatchVersion=offer.handoff()+"|"+offer.token()+"|"+offer.lease();
                    if(offer!=expiredMenu && offer.pursuit()) selectingPursuit=offer;
                    pursuing.accept(offer.owner());
                }
                if(!initialChoice(choice))rememberDispatch(dialog,gate(dialog),offer.choices());
                var current=dispatchedMenu;
                if(decision!=null)decision.accept(choice);
                if(decision==null||choice==OptionId.LEAVE)offer.plugin().optionSelected(CHOICES.get(choice),nativeOption);
                if(choice==OptionId.PURSUE && accepted==wrapper.pursuitSelections()) {
                    // Reject this token (including replays). A still-current menu can be
                    // offered afresh. Never erase a staged order, native fee or newer stage.
                    if(dispatchedMenu==current && gate(dialog)==wrapper && offer.matchesNativeStage())
                        dispatchedMenu=previous;
                    pursuing.accept("");
                    coop.util.CoopLog.warn(getClass(),"Coop pursuit not staged, no DISPATCHED receipt. round="+offer.round());
                    return false;
                }
                if(source!=null&&(choice==OptionId.CONTINUE_LEAVE||choice==OptionId.LOOT_THEN_LEAVE))source.terminalAccepted=true;
                return true;
            });
        }finally{
            if(held==offer)held=null;
            executing=false;
            selectingPursuit=null;
            dispatchVersion="";
            // A free expiry exit cannot acknowledge a late player selection.
            retireOffer(offer,dispatched && offer!=expiredMenu);
            if(covered(dialog))cover.hide();
        }
        if(dispatched)coop.util.CoopLog.info(getClass(),"Coop pursuit decision executed for initiator option="+choice+" token="+offer.token());
    }
    /** Keep the initiator's already-open encounter and its held native Engage. */
    void presentInitial(InteractionDialogAPI dialog){
        var offer = incoming;
        if(offer==null||!offer.choices().contains(OptionId.ENGAGE)||initialGuestDialog==dialog
                ||dialog==null||dialog.getOptionPanel()==null)return;
        initialGuestDialog=dialog;initialGuestOptions=CoopNativeOptionConfirmation.saveOptions(dialog.getOptionPanel());
        initialGuestLeave=dialog.getPlugin() instanceof coop.compat.CoopStationMarketDialog
                ?dialog.getOptionPanel().hasOption("mktGoBack")?"mktGoBack":dialog.getOptionPanel().hasOption("marketLeave")?"marketLeave":null
                :OptionId.LEAVE;
        dialog.getOptionPanel().clearOptions();
        dialog.getOptionPanel().addOption("继续交战（"+CoopBattlePlayerLabels.confirmed(session,session.remotePlayerId())+"）","coop.initialEngage:"+offer.token());
        if(initialGuestLeave!=null&&offer.choices().contains(OptionId.LEAVE))dialog.getOptionPanel().addOption("暂不交战","coop.initialLeave:"+offer.token());
    }
    boolean initialPresented(InteractionDialogAPI dialog){return initialGuestDialog==dialog&&incoming!=null;}
    boolean selectInitial(InteractionDialogAPI dialog,Object option){
        if(localStartDialog==dialog&&!localStartKey.isEmpty()){
            boolean go=Objects.equals(option,"coop.localInitialEngage:"+localStartKey),leave=Objects.equals(option,"coop.localInitialLeave:"+localStartKey);
            if(go||leave){var callback=localDecision;restoreLocalStart();callback.accept(go?OptionId.ENGAGE:OptionId.LEAVE);return true;}
        }
        var offer = incoming;
        if(initialGuestDialog!=dialog||offer==null)return false;
        if(!offer.choices().contains(OptionId.ENGAGE)){
            for(var choice:offer.choices())if(Objects.equals(option,"coop.continuation:"+offer.token()+":"+choice.name())){
                queueSelection(choice);
                restoreInitial();retrySelection();dialog.dismiss();return true;
            }
            return false;
        }
        boolean leave=offer.choices().contains(OptionId.LEAVE)&&Objects.equals(option,"coop.initialLeave:"+offer.token());
        if(!leave&&!Objects.equals(option,"coop.initialEngage:"+offer.token()))return false;
        queueSelection(leave?OptionId.LEAVE:OptionId.ENGAGE);
        Object localLeave=initialGuestLeave;
        restoreInitial();retrySelection();
        if(leave&&localLeave!=null&&gate(dialog)!=null)dialog.getPlugin().optionSelected("暂不交战",localLeave);
        return true;
    }
    private void restoreInitial(){
        try{if(initialGuestDialog!=null&&initialGuestOptions!=null){initialGuestDialog.getOptionPanel().clearOptions();CoopNativeOptionConfirmation.restoreSavedOptions(initialGuestDialog.getOptionPanel(),initialGuestOptions);}}
        catch(RuntimeException|LinkageError ex){coop.util.CoopLog.warn(getClass(),"Coop initial encounter disposed before option restoration",ex);}
        finally{initialGuestDialog=null;initialGuestOptions=null;initialGuestLeave=null;}
    }
    private static String targetId(InteractionDialogAPI dialog){
        var target=CoopStationFleetIdentity.encounterTarget(dialog);if(target==null)return "";
        if(target instanceof CampaignFleetAPI fleet){String station=CoopStationFleetIdentity.id(fleet);if(!station.isEmpty())return station;}
        var mem=target.getMemoryWithoutUpdate();if(mem!=null){String id=mem.getString(coop.fleet.CoopMirrorTags.NPC_MIRROR_TAG);if(id!=null&&!id.isBlank())return id;}
        return java.util.Objects.toString(target.getId(),"");
    }
    void tick(SectorAPI sector){
        tickHostHandoff(sector);retrySelection();
        var ui=sector==null?null:sector.getCampaignUI();
        if(ui==null)return;
        if(guestPrompt!=null){
            if(guestPrompt.owns(ui)&&guestPrompt.offer==incoming)return;
            releaseGuestPrompt();
        }
        var offer = incoming;
        if(offer==null||offer.choices().contains(OptionId.ENGAGE))return;
        var current=ui.getCurrentInteractionDialog();
        if(current!=null&&gate(current)!=null
                &&((!offer.target().isBlank()&&offer.target().equals(targetId(current)))||returnedEncounter.test(current))&&!coop.compat.CoopRewardUiGuard.active(current)){
            if(initialGuestDialog!=current){initialGuestDialog=current;initialGuestOptions=CoopNativeOptionConfirmation.saveOptions(current.getOptionPanel());
                var panel=current.getOptionPanel();panel.clearOptions();for(var choice:CHOICES.entrySet())if(offer.choices().contains(choice.getKey()))panel.addOption(choice.getValue(),"coop.continuation:"+offer.token()+":"+choice.getKey().name());
                if(current.getTextPanel()!=null)current.getTextPanel().addPara("由你决定追击及战利品结算，战斗权威端负责执行和同步；物品仍由共享结算池分配。");
                coop.util.CoopLog.info(getClass(),"Coop guest pursuit copy attached to returned encounter token="+offer.token());}
            return;
        }
        if(current!=null||ui.isShowingDialog())return;
        guestPrompt=new GuestContinuationDialog(ui,offer);
        if(!ui.showInteractionDialog(guestPrompt,null))guestPrompt=null;
    }

    private void releaseGuestPrompt(){
        var old=guestPrompt;guestPrompt=null;
        if(old!=null&&old.owns(old.ui))old.dialog.dismiss();
    }

    /** Native respawn and other native screens may replace this prompt before a selection. */
    private final class GuestContinuationDialog implements InteractionDialogPlugin {
        private final CampaignUIAPI ui;
        private final GuestOffer offer;
        private InteractionDialogAPI dialog;

        GuestContinuationDialog(CampaignUIAPI ui,GuestOffer offer){
            this.ui=ui;this.offer=offer;
        }

        boolean owns(CampaignUIAPI current){
            return ui==current&&dialog!=null&&current.getCurrentInteractionDialog()==dialog&&dialog.getPlugin()==this;
        }

        public void init(InteractionDialogAPI active){
            dialog=active;
            var panel=active.getOptionPanel();
            panel.clearOptions();
            active.getTextPanel().addPara("你是本次战斗的发起者，请选择如何继续。战斗权威端执行决定，奖励仍进入共享结算池。");
            for(var entry:CHOICES.entrySet())if(offer.choices().contains(entry.getKey()))panel.addOption(entry.getValue(),entry.getKey());
            coop.util.CoopLog.info(CoopEncounterContinuation.class,"Coop guest pursuit copy shown token="+offer.token());
        }

        public void optionSelected(String text,Object data){
            if(guestPrompt!=this||offer!=incoming||!owns(ui)||!(data instanceof OptionId choice)||!offer.choices().contains(choice))return;
            queueSelection(choice);
            retrySelection();releaseGuestPrompt();
        }

        public void advance(float amount){if(guestPrompt==this&&offer!=incoming)releaseGuestPrompt();}
        public void optionMousedOver(String text,Object data){}
        public void backFromEngagement(EngagementResultAPI result){}
        public Object getContext(){return null;}
        public Map<String,MemoryAPI> getMemoryMap(){return Map.of();}
    }
    void onBattleReturned(InteractionDialogAPI dialog){
        completedMarkets.remove(dialog);
        releaseInitialReturnBarrier(dialog);resetDispatchedStage(dialog);
    }
    void onBattleReturned(InteractionDialogAPI dialog,String scene){
        if(scene==null||scene.isBlank()||!returnedSceneGenerations.add(scene))return;
        while(returnedSceneGenerations.size()>4096)returnedSceneGenerations.remove(returnedSceneGenerations.iterator().next());
        completedMarkets.remove(dialog);
        releaseInitialReturnBarrier(dialog);resetDispatchedStage(dialog);
    }
    private void resetDispatchedStage(InteractionDialogAPI dialog){
        if(dispatchedMenu!=null&&dispatchedMenu.dialog()==dialog)dispatchedMenu=null;
    }
    private void releaseInitialReturnBarrier(InteractionDialogAPI dialog){
        // Combat return ends every initial-entry barrier for this dialog. Never restore its
        // pre-battle saved options over the native post-battle menu.
        if(waitingStartDialog==dialog){waitingStartDialog=null;waitingStartOptions=null;}
        if(localStartDialog==dialog){localStartDialog=null;localStartOptions=null;localStartKey="";localDecision=null;}
        if(initialGuestDialog==dialog){initialGuestDialog=null;initialGuestOptions=null;initialGuestLeave=null;}
        if(holds(dialog)&&held.initial())releaseHeld(false);
        if(acceptedInitialDialog==dialog){acceptedInitialDialog=null;}
    }
    void clear(){
        if(waitingStartDialog!=null&&(cover==null||cover.dialog!=waitingStartDialog||cover.owns()))try{waitingStartDialog.getOptionPanel().clearOptions();CoopNativeOptionConfirmation.restoreSavedOptions(waitingStartDialog.getOptionPanel(),waitingStartOptions);}catch(RuntimeException|LinkageError ignored){}
        waitingStartDialog=null;waitingStartOptions=null;restoreLocalStart();acceptedInitialDialog=null;restoreInitial();releaseGuestPrompt();completedGuestTokens.clear();closedHostTokens.clear();returnedSceneGenerations.clear();completedMarkets.clear();pendingSelection=null;nextSelectionAt=0;
        var offer=held;
        var terminal=offer!=null&&offer.pursuit()?offer:expiredMenu;
        if(offer!=null)restoreHeldOptions(offer);
        held=null;
        if(cover!=null)cover.restore();
        if(terminal!=null && terminal.matchesNativeStage()) {
            restoreHeldOptions(terminal);
            gate(terminal.dialog()).restrictToSettlement();
        }
        cover=null;dispatchedMenu=null;incoming=null;expiredMenu=null;beforeMenu.clear();retiredRound="";retiredOwners.clear();}
}
