package coop.compat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.listeners.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.rewards.CoopSharedRewardService;
import java.util.*;
/** Public-API fallback for dialogs initialized before the observer. Never regenerates recovery/loot. */
final class CoopLateRewardCapture {
 private static Watch watching;
 private static final Set<FleetEncounterContext> cargoTaken=Collections.newSetFromMap(new WeakHashMap<>());
 private static final class Watch implements ShipRecoveryListener {
  final InteractionDialogPlugin plugin;final InteractionDialogAPI dialog;final CoopSharedRewardService rewards;final Set<String> players;final String permit;final float before;final ListenerManagerAPI listeners;
  final BattleAPI battle;List<FleetMemberAPI> recovered;
  Watch(InteractionDialogPlugin p,InteractionDialogAPI d,CoopSharedRewardService r,Set<String> ps,String ticket,ListenerManagerAPI manager){plugin=p;dialog=d;rewards=r;battle=p.getContext() instanceof FleetEncounterContext context?CoopEncounterBattleIdentity.original(context.getBattle()):null;players=Set.copyOf(ps);permit=ticket;before=wallet();listeners=manager;}
  public void reportShipsRecovered(List<FleetMemberAPI> ships,InteractionDialogAPI source){if(source==dialog)recovered=List.copyOf(ships);}
 }
 private static float wallet(){var s=Global.getSector();return s==null||s.getPlayerFleet()==null?0:s.getPlayerFleet().getCargo().getCredits().get();}
 private static void stop(){var old=watching;watching=null;if(old!=null)old.listeners.removeListener(old);}
 static boolean poll(InteractionDialogPlugin plugin){
  var w=watching;if(w==null||w.plugin!=plugin||w.recovered==null)return true;
  stop(); // retire before transfer; never run a native recovery callback twice
  try{w.rewards.inNativeEncounter(w.battle,w.permit,()->{
   w.rewards.captureShips(w.recovered,alreadyRecovered->{},w.players);
   if(plugin.getContext() instanceof FleetEncounterContext context){float generated=context.getCreditsLooted();if(generated>0&&Math.abs(wallet()-w.before-generated)<.01f)w.rewards.captureGeneratedCredits(generated,w.players);}
  });}catch(RuntimeException|LinkageError ex){CoopNativeRewardHooks.failed(w.dialog,ex);return false;}return true;
 }
 static boolean run(InteractionDialogPlugin plugin,InteractionDialogAPI dialog,CoopSharedRewardService rewards,Set<String> players,Object option,String permit,Runnable action){
  if(!poll(plugin))return false;
  if(!(plugin.getContext() instanceof FleetEncounterContext context)){action.run();return true;}
  try{
   if(option==OptionId.RECOVERY_SELECT){
    stop();var sector=Global.getSector();var manager=sector==null?null:sector.getListenerManager();
    if(manager==null)throw new IllegalStateException("native recovery listener unavailable");
    watching=new Watch(plugin,dialog,rewards,players,permit,manager);manager.addListener(watching,true);
    action.run();return poll(plugin);
   }
   if(watching!=null&&watching.plugin==plugin)stop(); // cancellation/continue without a native selection
   if((option==OptionId.CONTINUE_LOOT||option==OptionId.LOOT_THEN_LEAVE)&&context.getLoot()!=null){
    if(cargoTaken.contains(context))return true;
    if(plugin.getClass()==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.class
        && dialog.getInteractionTarget() instanceof CampaignFleetAPI fleet)
     rewards.observeNativeFixedFleetSalvage(context,fleet,context.getLoot());
    var sector=Global.getSector();if(sector!=null)sector.reportEncounterLootGenerated(context,context.getLoot());
    int stackCount=context.getLoot().getStacksCopy().size();float credits=context.getLoot().getCredits().get();
    cargoTaken.add(context);
    rewards.captureCargo(context.getLoot(),()->{
     dialog.showTextPanel();dialog.showVisualPanel();
     CoopEncounterSideView.run(plugin,OptionId.CONTINUE_LEAVE,()->plugin.optionSelected("共享战利品完成",OptionId.CONTINUE_LEAVE));
    },players);coop.util.CoopLog.info(CoopLateRewardCapture.class,"Coop shared native cargo captured stacks="+stackCount+" credits="+credits+" participants="+players.size());return true;
   }
   float before=wallet();CoopFullShipRecovery.withSalvageCasualties(plugin,action);float generated=context.getCreditsLooted();
   if(generated>0&&Math.abs(wallet()-before-generated)<.01f)rewards.captureGeneratedCredits(generated,players);
   return captureReadyCargo(plugin,dialog,rewards,players,option,permit);
  }catch(RuntimeException|LinkageError ex){CoopNativeRewardHooks.failed(dialog,ex);return false;}
 }
 static boolean consumedCargoOption(InteractionDialogPlugin plugin,Object option){
  return (option==OptionId.CONTINUE_LOOT||option==OptionId.LOOT_THEN_LEAVE)
      &&plugin.getContext() instanceof FleetEncounterContext c&&cargoTaken.contains(c);
 }
 static boolean captureReadyCargo(InteractionDialogPlugin plugin,InteractionDialogAPI dialog,CoopSharedRewardService rewards,Set<String> players,Object option,String permit){
  if(option!=OptionId.RECOVERY_CONTINUE||!(plugin.getContext() instanceof FleetEncounterContext context)||cargoTaken.contains(context))return true;
  var loot=context.getLoot();if(loot==null)return true;
  var stacks=loot.getStacksCopy();boolean hasStacks=stacks!=null&&!stacks.isEmpty();
  if(!hasStacks&&(loot.getCredits()==null||loot.getCredits().get()<=0))return true;
  // Native winningPath has already generated this cargo. Capture that exact loot
  // once, so the ship pool cannot strand the remaining native material picker.
  return run(plugin,dialog,rewards,players,OptionId.CONTINUE_LOOT,permit,()->{});
 }

}
