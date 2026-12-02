package coop.compat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.events.CampaignEventPlugin;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import coop.combat.CoopBattleBridge;
import java.util.Map;

/** Keep the native RuleBasedDialog type and its initialized memory while gating mktEngage. */
public final class CoopStationMarketDialog extends RuleBasedInteractionDialogPluginImpl {
 private final RuleBasedInteractionDialogPluginImpl nativeDialog;
 private final CoopFleetInteractionDialogWrapper gate;
 private final InteractionDialogAPI dialog;
 private final SectorEntityToken marketEntity;
 private CoopStationMarketReturn.BarVisit barVisit;
 private boolean battleReturn;
 private boolean rewardMilitaryMenu=true;
 public void beforeRewards(){gate.runNativeCall(false,()->{var panel=dialog.getOptionPanel();rewardMilitaryMenu=panel!=null&&panel.hasOption("mktGoBack");});}
 public boolean hasBattleReturn(){return battleReturn;}
 public void markBattleReturn(){battleReturn=true;}
 public CoopStationMarketDialog(RuleBasedInteractionDialogPluginImpl nativeDialog,CoopBattleBridge bridge,InteractionDialogAPI dialog){
  this.nativeDialog=nativeDialog;this.dialog=dialog;this.marketEntity=dialog.getInteractionTarget();gate=CoopFleetInteractionCampaignPlugin.wrap(bridge,nativeDialog);gate.attachExisting(dialog);
 }
 /** Recompute defenses, disabled actions, confirmations and ESC bindings from live state. */
 public void resumeAfterRewards(){
  gate.runNativeCall(true,this::resumeNativeAfterRewards);
 }
 private void resumeNativeAfterRewards(){
  gate.resetMarketEngage();
  try{nativeDialog.optionSelected(null,rewardMilitaryMenu?"marketConsiderHostile":"mktGoBack");}finally{retain();}
  if(!rewardMilitaryMenu&&dialog.getPlugin()==this)CoopStationMarketReturn.ensureMain(dialog,nativeDialog);
 }
 public CoopFleetInteractionDialogWrapper continuationGate(){return gate;}
 public RuleBasedInteractionDialogPluginImpl nativeDelegate(){return nativeDialog;}
 private void retain(){
  var current=dialog.getPlugin();
  var candidate=current instanceof CoopFleetInteractionDialogWrapper wrapped?wrapped.nativeDelegate():current;
  if(marketEntity!=null&&marketEntity.getMarket()!=null
      && candidate instanceof com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl fleet
      && fleet.getContext() instanceof FleetEncounterContextPlugin context&&context.getBattle()==null){
   // MarketCMD installs its new FID before init; the rule runner catches init errors.
   // Do not leave that half-initialized object handling the next Leave click.
   barVisit=null;dialog.setPlugin(this);dialog.setInteractionTarget(marketEntity);gate.resetMarketEngage();
   coop.util.CoopLog.warn(getClass(),"Coop discarded an uninitialized market fleet dialog and restored its market target");
   nativeDialog.optionSelected(null,"mktGoBack");CoopStationMarketReturn.ensureMain(dialog,nativeDialog);return;
  }
  if(current==gate||current==nativeDialog)dialog.setPlugin(this);
  var panel=dialog.getOptionPanel();
  if(dialog.getInteractionTarget()!=marketEntity
      || dialog.getPlugin()==this && panel!=null && (panel.hasOption("marketLeave")||panel.hasOption("marketVisitBar")))
   barVisit=null;
 }
 @Override public void init(InteractionDialogAPI dialog){gate.runNativeInitialization(()->{try{gate.init(dialog);}finally{retain();}});}
 @Override public void optionSelected(String text,Object data){
  if(!gate.ownsNativeDialog())return;
  if(gate.blocksNativeInput(data)){retain();return;}
  gate.runNativeCall(false,()->selectNative(text,data));
 }
 private void selectNative(String text,Object data){
  coop.util.CoopLog.info(getClass(),"Coop station option selected id="+data+" plugin="+(dialog.getPlugin()==null?"none":dialog.getPlugin().getClass().getName())
      +" back="+(dialog.getOptionPanel()!=null&&dialog.getOptionPanel().hasOption("mktGoBack"))
      +" leave="+(dialog.getOptionPanel()!=null&&dialog.getOptionPanel().hasOption("marketLeave")));
  // A completed station encounter returns to this initialized market rule dialog. Native
  // LEAVE is an enum, while marketLeave is a rule string; never send REINIT_CONTINUE here.
  boolean stationLeave="marketLeave".equals(data)
      && dialog.getOptionPanel()!=null && dialog.getOptionPanel().hasOption(data)
      && !dialog.getOptionPanel().optionHasConfirmDelegate(data);
  boolean visitingBar="marketVisitBar".equals(data);
  boolean academyReturn=dialog.getInteractionTarget()==marketEntity && CoopStationMarketReturn.isAcademyMarketReturn(dialog,data);
  if(visitingBar)barVisit=null;
  try{
   boolean deferredEngage=gate.hasDeferredEngage();
   if(!deferredEngage){
    CoopStationMarketReturn.refreshBeforePersonOption(dialog,nativeDialog,marketEntity,data);
    CoopStationMarketReturn.refreshBeforeScriptedBarLeave(dialog,nativeDialog,marketEntity,data);
   }
   if(deferredEngage || !CoopStationMarketReturn.leaveDetachedBar(dialog,nativeDialog,marketEntity,barVisit,text,data))
    gate.optionSelected(text,data);
  }finally{
   retain();
   if(visitingBar && dialog.getInteractionTarget()==marketEntity && dialog.getPlugin() instanceof BarCMD bar
      && bar.getMemoryMap()==nativeDialog.getMemoryMap() && marketEntity.getMarket()!=null)
    barVisit=new CoopStationMarketReturn.BarVisit(bar,marketEntity.getMarket());
  }
  if(academyReturn && dialog.getPlugin()==this && dialog.getInteractionTarget()==marketEntity)
   CoopStationMarketReturn.finishAcademyMarketReturn(dialog,nativeDialog);
  if("mktGoBack".equals(data)&&dialog.getPlugin()==this
      &&dialog.getOptionPanel()!=null&&dialog.getOptionPanel().getOptionDataBeingConfirmed()==null)
   CoopStationMarketReturn.ensureMain(dialog,nativeDialog);
  // Preserve native/Nex rules first. An unchanged, explicit marketLeave can close
  // this market even when the military action was cancelled without entering combat.
  if(stationLeave && dialog.getPlugin()==this && dialog.getOptionPanel().hasOption(data)
      && dialog.getOptionPanel().getOptionDataBeingConfirmed()==null){
   var sector=com.fs.starfarer.api.Global.getSector();var ui=sector==null?null:sector.getCampaignUI();
   if(ui!=null&&ui.getCurrentInteractionDialog()==dialog){
    coop.util.CoopLog.info(getClass(),"Coop completed station marketLeave retained native option; using stock DismissDialog");
    new com.fs.starfarer.api.impl.campaign.rulecmd.DismissDialog().execute(null,dialog,null,getMemoryMap());
   }
  }
 }
 @Override public void optionMousedOver(String text,Object data){gate.optionMousedOver(text,data);}
 @Override public void advance(float amount){gate.runNativeCall(false,()->{try{gate.advance(amount);}finally{retain();}});}
 @Override public void backFromEngagement(EngagementResultAPI result){gate.runNativeCall(false,()->{try{gate.backFromEngagement(result);}finally{retain();}});}
 @Override public Object getContext(){return nativeDialog==null?super.getContext():nativeDialog.getContext();}
 @Override public Map<String,MemoryAPI> getMemoryMap(){return nativeDialog==null?super.getMemoryMap():nativeDialog.getMemoryMap();}
 @Override public void setEmbeddedMode(boolean value){if(nativeDialog==null)super.setEmbeddedMode(value);else nativeDialog.setEmbeddedMode(value);}
 @Override public void reinit(boolean notify){nativeDialog.reinit(notify);}
 @Override public void updateMemory(){nativeDialog.updateMemory();}
 @Override public void notifyActivePersonChanged(){
  nativeDialog.notifyActivePersonChanged();
  CoopStationMarketReturn.refreshContactMarketFacts(dialog,nativeDialog,marketEntity);
 }
 @Override public void setActiveMission(CampaignEventPlugin mission){nativeDialog.setActiveMission(mission);}
 @Override public boolean fireAll(String trigger){return nativeDialog.fireAll(trigger);}
 @Override public boolean fireBest(String trigger){return nativeDialog.fireBest(trigger);}
 @Override public Object getCustom1(){return nativeDialog==null?super.getCustom1():nativeDialog.getCustom1();}
 @Override public Object getCustom2(){return nativeDialog==null?super.getCustom2():nativeDialog.getCustom2();}
 @Override public Object getCustom3(){return nativeDialog==null?super.getCustom3():nativeDialog.getCustom3();}
 @Override public void setCustom1(Object value){if(nativeDialog==null)super.setCustom1(value);else nativeDialog.setCustom1(value);}
 @Override public void setCustom2(Object value){if(nativeDialog==null)super.setCustom2(value);else nativeDialog.setCustom2(value);}
 @Override public void setCustom3(Object value){if(nativeDialog==null)super.setCustom3(value);else nativeDialog.setCustom3(value);}
}
