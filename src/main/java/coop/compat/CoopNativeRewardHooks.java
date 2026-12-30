package coop.compat;
import com.fs.starfarer.api.campaign.*;
import coop.rewards.CoopSharedRewardService;
import java.util.*;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
/** Reward interception is installed before native init caches the dialog and visual panel. */
final class CoopNativeRewardHooks {
 record Scope(CoopSharedRewardService rewards,Set<String> players,java.util.function.LongConsumer delayedXP){
  Scope(CoopSharedRewardService rewards,Set<String> players){this(rewards,players,null);}
 }
 private static final Map<InteractionDialogPlugin,java.lang.ref.WeakReference<CoopRewardDialog>> bindings=new WeakHashMap<>();
 static InteractionDialogAPI bind(InteractionDialogPlugin plugin,InteractionDialogAPI real){if(real==null)return null;var wrapped=new CoopRewardDialog(real);bindings.put(plugin,new java.lang.ref.WeakReference<>(wrapped));return wrapped;}
 static boolean isNativeCallback(InteractionDialogPlugin plugin, InteractionDialogAPI callback) {
  var binding = bindings.get(plugin);
  return binding != null && binding.get() == callback;
 }
 private static String capturePermit="";
 private static boolean capturesRepairs(Object option,Set<String> players){
  if(!(option instanceof OptionId id))return false;
  return switch(id){
   // Shared RECOVERY_CONTINUE can consume native loot and leave the dialog before a later loot click.
   case RECOVERY_CONTINUE -> players.size()>1;
   case HARRY_PURSUE,LET_THEM_GO,AUTORESOLVE_PURSUE,CONTINUE_LOOT,LOOT_THEN_LEAVE,CONTINUE_LEAVE,LEAVE -> true;
   default -> false;
  };
 }
 static void run(InteractionDialogPlugin plugin,InteractionDialogAPI real,CoopSharedRewardService rewards,Set<String> players,Object option,String permit,Runnable action){
  if(rewards==null){action.run();return;}
  if(rewards.awaitingNativeSettlement(permit,option)){
        coop.presence.Flight.log("REWARD","NATIVE_BLOCK","CHECK","HOLD","RETURN_OR_LOSS",permit,"","","");
   coop.util.CoopLog.warn(CoopNativeRewardHooks.class,"Coop native settlement held for host return/loss receipt option="+option+" permit="+permit);
   return;
  }
  String prior=capturePermit;capturePermit=permit;
  String encounter=experienceEncounter(plugin,real);long before=characterXP();
  boolean completedEncounter=plugin.getContext() instanceof FleetEncounterContext beforeContext&&beforeContext.getLastEngagementOutcome()!=null;
  boolean captureRepairs=capturesRepairs(option,players);
        if(coop.presence.Flight.on())coop.presence.Flight.log("REWARD","NATIVE_SCOPE","BEFORE","INFO","EXISTING_CAPTURE",permit,encounter,"","","xp",before,"participants",players==null?null:players.size(),"repair",captureRepairs,"complete",completedEncounter);
  final boolean[] repairCaptureFailed={false},release={false};
  var recoveryBattle=plugin.getContext() instanceof FleetEncounterContext c?c.getBattle():null;
  try{rewards.inNativeEncounter(recoveryBattle,permit,()->{
   rewards.finishRecoveryRound(recoveryBattle);
   // Native settlement may repair/remove the authority's live roster while advancing
   // the dialog. Capture the owner's choice before that transition, then collect any
   // late-arriving participant outcomes below using the existing encounter dedup ledger.
   if(completedEncounter&&captureRepairs)
    try{rewards.captureDamagedFleetRepairs(players,encounter);}catch(RuntimeException|LinkageError ex){repairCaptureFailed[0]=true;failed(real,ex);}
   var stockDropReadback = prepareStockDropReadback(plugin, real, rewards);
   boolean nativeSucceeded=false;
   try {
    rewards.auditNativeOption(recoveryBattle,option,false);
    nativeSucceeded=runTracked(plugin,real,rewards,players,option,()->coop.career.CoopCommissionBattleRewards.withNativeRegionalAwards(
            com.fs.starfarer.api.Global.getSector(),recoveryBattle,action));
    if(nativeSucceeded)rewards.auditNativeOption(recoveryBattle,option,true);
   } finally {
    stockDropReadback.accept(nativeSucceeded);
   }
   if(plugin.getContext() instanceof FleetEncounterContext ended&&ended.getLastEngagementOutcome()!=null)rewards.finishRecoveryRound(recoveryBattle);
   if(!repairCaptureFailed[0]&&captureRepairs
      &&plugin.getContext() instanceof FleetEncounterContext context&&(completedEncounter||context.getLastEngagementOutcome()!=null))
    try{rewards.captureDamagedFleetRepairs(players,encounter);}catch(RuntimeException|LinkageError ex){repairCaptureFailed[0]=true;failed(real,ex);}
   release[0]=nativeSucceeded&&!repairCaptureFailed[0]&&finishedLeave(option,real,plugin);
  });}catch(RuntimeException|LinkageError ex){failed(real,ex);}
  finally{capturePermit=prior;
   if(rewards!=null&&!players.isEmpty())try{CoopFullShipRecovery.remember(plugin);
    if(option instanceof com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId id
       &&java.util.Set.of("HARRY_PURSUE","LET_THEM_GO","RECOVERY_SELECT","RECOVERY_CONTINUE","CONTINUE_LOOT").contains(id.name())
       &&plugin instanceof com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl nativePlugin){
      var candidates=coop.presence.CoopRecoveryAccess.initializedCandidates(nativePlugin);
      long friendly=candidates==null?-1:candidates.stream().filter(m->{var owner=rewards.recoveryOwnerFor(m);return owner!=null&&players.contains(owner.playerId());}).count();
      coop.util.CoopLog.info(CoopNativeRewardHooks.class,"Coop recovery eligibility option="+id+" candidates="+(candidates==null?-1:candidates.size())+" friendlyEligible="+friendly+" participants="+players.size()+" (-1 means native check not initialized)");
    }
   }
   catch(RuntimeException|LinkageError ex){coop.util.CoopLog.warn(CoopNativeRewardHooks.class,"Coop encounter casualty journal incomplete; retain save and logs",ex);}
   long after=characterXP();
   if(!encounter.isEmpty()&&before>=0&&after>before)try{rewards.captureBattleExperience(recoveryBattle,encounter,permit,players,after-before);}
   catch(RuntimeException|LinkageError ex){release[0]=false;coop.util.CoopLog.warn(CoopNativeRewardHooks.class,"Coop battle XP capture incomplete; retain save and logs",ex);}
   if(release[0])rewards.releaseRecoveryEncounter(recoveryBattle);
  }
 }
 // RC8 LEAVE may apply reputation and stop at CONTINUE_LEAVE. XP is
 // awarded by the second callback, after the pursuit roster has narrowed.
 // LOOT_THEN_LEAVE opens winningPath (victory triggers, recovery or loot).
 // Neither intermediate step retires the original battle or its loss weights.
 private static boolean finishedLeave(Object option, InteractionDialogAPI dialog, InteractionDialogPlugin plugin) {
  // A late installation bypasses winningPath only when the direct transfer
  // has consumed the native cargo and completed its own leave callback.
  if(option==OptionId.LOOT_THEN_LEAVE)return CoopLateRewardCapture.consumedCargoOption(plugin,option);
  if(option==OptionId.CONTINUE_LEAVE)return true;
  if(option!=OptionId.LEAVE)return false;
  var panel=dialog==null?null:dialog.getOptionPanel();
  return panel==null||!panel.hasOption(OptionId.CONTINUE_LEAVE);
 }
 static java.util.function.Consumer<Boolean> prepareStockDropReadback(InteractionDialogPlugin plugin,
             InteractionDialogAPI real, CoopSharedRewardService rewards) {
  if (real != null && plugin != null && plugin.getClass() == com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.class
          && plugin.getContext() instanceof FleetEncounterContext context
          && real.getInteractionTarget() instanceof CampaignFleetAPI target)
   return rewards.installNativeStockDropTables(context, target);
  return success -> {};
 }
 static long characterXP(){try{var s=com.fs.starfarer.api.Global.getSector();return s==null||s.getPlayerStats()==null?-1:s.getPlayerStats().getXP();}catch(RuntimeException|LinkageError ex){return -1;}}
 private static String experienceEncounter(InteractionDialogPlugin plugin,InteractionDialogAPI dialog){
  try{if(!(plugin.getContext() instanceof FleetEncounterContextPlugin context)||context.getBattle()==null)return "";
  var target=dialog==null?null:dialog.getInteractionTarget();
  return Long.toUnsignedString(context.getBattle().getSeed())+":"+(target==null?"":java.util.Objects.toString(target.getId(),""));
  }catch(RuntimeException|LinkageError ex){return "";}
 }
 static void run(InteractionDialogPlugin plugin,InteractionDialogAPI real,CoopSharedRewardService rewards,Set<String> players,Object option,Runnable action){
  runTracked(plugin,real,rewards,players,option,action);
 }
 private static boolean runTracked(InteractionDialogPlugin plugin,InteractionDialogAPI real,CoopSharedRewardService rewards,Set<String> players,Object option,Runnable action){boolean[] failure={false};CoopGuestShipRecoveryScope.run(plugin,rewards,players,option,()->runScoped(plugin,real,rewards,players,option,action,failure));return !failure[0];}
 private static void runScoped(InteractionDialogPlugin plugin,InteractionDialogAPI real,CoopSharedRewardService rewards,Set<String> players,Object option,Runnable action,boolean[] failure){
  if(real==null||rewards==null||players.isEmpty()){action.run();return;}
  if(CoopLateRewardCapture.consumedCargoOption(plugin,option))return;
  waiveStoryRecovery(plugin,false);
  var reference=bindings.get(plugin);var dialog=reference==null?null:reference.get();
  if(dialog==null){
   if(players.size()==1 && !(plugin.getContext() instanceof FleetEncounterContext roundContext && rewards.hasPriorSharedLoot(roundContext.getBattle()))){try{CoopFullShipRecovery.captureOwnerLosses(plugin,rewards,players,option);}catch(RuntimeException|LinkageError ex){failure[0]=true;failed(real,ex);return;}rewards.watchNativeRewards(real,capturePermit);action.run();waiveStoryRecovery(plugin,true);prepareSoloCandidates(plugin,real,option);return;}
   try{CoopFullShipRecovery.capture(plugin,rewards,players,option);}
   catch(RuntimeException|LinkageError ex){failure[0]=true;failed(real,ex);return;}
   if(!CoopLateRewardCapture.run(plugin,real,rewards,players,option,capturePermit,()->{action.run();waiveStoryRecovery(plugin,true);}))failure[0]=true;return;
  }
  var deferred=option==OptionId.CONTINUE_LOOT && plugin.getContext() instanceof FleetEncounterContext c
          ? rewards.deferredLootExperience(c.getBattle(),experienceEncounter(plugin,real),capturePermit,players):null;
  var previous=dialog.scope;dialog.scope=new Scope(rewards,Set.copyOf(players),deferred);float before=wallet();
  if(players.size()==1 && !(plugin.getContext() instanceof FleetEncounterContext roundContext && rewards.hasPriorSharedLoot(roundContext.getBattle()))){
   try{
    try{CoopFullShipRecovery.captureOwnerLosses(plugin,rewards,players,option);}catch(RuntimeException|LinkageError ex){failure[0]=true;failed(real,ex);return;}
    rewards.watchNativeRewards(real,capturePermit);
    // Keep native ship/cargo selection; eligible story recovery is promoted to no-point recovery.
    action.run();
    waiveStoryRecovery(plugin,true);
    prepareSoloCandidates(plugin,real,option);
   }finally{dialog.scope=previous;}return;
  }

  try{
   // Native RECOVERY_SELECT checks the initialized candidate lists itself; no private-field reads.
   if(option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.RECOVERY_CONTINUE)
    CoopEncounterSideView.run(plugin,com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.RECOVERY_SELECT,()->plugin.optionSelected("共享缴获",com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.RECOVERY_SELECT));
   CoopFullShipRecovery.capture(plugin,rewards,players,option);
   CoopFullShipRecovery.withSalvageCasualties(plugin,()->{action.run();waiveStoryRecovery(plugin,true);});
   if(plugin.getContext() instanceof com.fs.starfarer.api.impl.campaign.FleetEncounterContext context){float generated=context.getCreditsLooted(),delta=wallet()-before;if(generated>0&&Math.abs(delta-generated)<.01f)rewards.captureGeneratedCredits(generated,players);}
   if(!CoopLateRewardCapture.captureReadyCargo(plugin,real,rewards,players,option,capturePermit))failure[0]=true;
  }catch(RuntimeException|LinkageError ex){failure[0]=true;failed(real,ex);}finally{dialog.scope=previous;}
 }
 private static void waiveStoryRecovery(InteractionDialogPlugin plugin,boolean refresh){
  if(!(plugin instanceof com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl nativePlugin))return;
  try{if(coop.presence.CoopRecoveryAccess.waiveStoryCost(nativePlugin)&&refresh)coop.presence.CoopRecoveryAccess.refreshWinningPath(nativePlugin);}
  catch(RuntimeException|LinkageError ex){coop.util.CoopLog.warn(CoopNativeRewardHooks.class,"Coop free recovery preparation failed; native state retained",ex);}
 }
 private static void prepareSoloCandidates(InteractionDialogPlugin plugin,InteractionDialogAPI real,Object option){
  try{
    if((option==null||option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.REINIT_CONTINUE||option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.LET_THEM_GO||option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.AUTORESOLVE_PURSUE||option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.CONTINUE_FROM_VICTORY_TRIGGERS)
       &&plugin instanceof com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl nativePlugin
       &&plugin.getContext() instanceof FleetEncounterContext context&&context.didPlayerWinLastEngagement()){
      var candidates=CoopFullShipRecovery.soloCandidates(plugin);
      if(coop.presence.CoopRecoveryAccess.addEnemyCandidates(nativePlugin,candidates))
       coop.presence.CoopRecoveryAccess.refreshWinningPath(nativePlugin);
    }
  }catch(RuntimeException|LinkageError ex){coop.util.CoopLog.warn(CoopNativeRewardHooks.class,"Coop additional solo recovery candidates unavailable; native picker remains usable",ex);}
 }
 static void failed(InteractionDialogAPI dialog,Throwable error){coop.util.CoopLog.warn(CoopNativeRewardHooks.class,"Coop reward capture interrupted; native rewards were not replayed",error);if(dialog!=null&&dialog.getTextPanel()!=null)dialog.getTextPanel().addPara("共享奖励捕获未完成，请保留存档和日志。为避免重复结算，本次不会自动重放原生领取。");}
 private static float wallet(){var s=com.fs.starfarer.api.Global.getSector();return s==null||s.getPlayerFleet()==null?0:s.getPlayerFleet().getCargo().getCredits().get();}
}
