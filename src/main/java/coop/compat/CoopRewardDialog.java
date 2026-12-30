package coop.compat;
/** Typed API delegation: safe under the game script class loader. */
class CoopRewardDialog implements com.fs.starfarer.api.campaign.InteractionDialogAPI {
 private final com.fs.starfarer.api.campaign.InteractionDialogAPI real;
 private final com.fs.starfarer.api.campaign.VisualPanelAPI visual;
 CoopNativeRewardHooks.Scope scope;
 private final Runnable beforeLoot;
 private final java.util.function.Predicate<com.fs.starfarer.api.campaign.CargoAPI> escrow;
 private final java.util.function.Consumer<Runnable> complete;
 private final Runnable afterLoot;
 CoopRewardDialog(com.fs.starfarer.api.campaign.InteractionDialogAPI real){this(real, null);}
 CoopRewardDialog(com.fs.starfarer.api.campaign.InteractionDialogAPI real,Runnable beforeLoot){
  this(real, beforeLoot, null, null);
 }
 CoopRewardDialog(com.fs.starfarer.api.campaign.InteractionDialogAPI real,Runnable beforeLoot,
                  java.util.function.Predicate<com.fs.starfarer.api.campaign.CargoAPI> escrow,
                  java.util.function.Consumer<Runnable> complete){
  this(real, beforeLoot, escrow, complete, null);
 }
 CoopRewardDialog(com.fs.starfarer.api.campaign.InteractionDialogAPI real,Runnable beforeLoot,
                  java.util.function.Predicate<com.fs.starfarer.api.campaign.CargoAPI> escrow,
                  java.util.function.Consumer<Runnable> complete,Runnable afterLoot){
  this.real=real;this.beforeLoot=beforeLoot;this.escrow=escrow;this.complete=complete;this.afterLoot=afterLoot;
  visual=real.getVisualPanel()==null?null:new CoopRewardVisualPanel(real.getVisualPanel(),this);
 }
 boolean captureCargo(com.fs.starfarer.api.campaign.CargoAPI cargo,com.fs.starfarer.api.campaign.CoreInteractionListener callback){
  if(beforeLoot!=null)beforeLoot.run();
  if(escrow!=null && escrow.test(cargo)){
   if(callback!=null)complete.accept(callback::coreUIDismissed);
   return true;
  }
  if(scope==null||solo())return false;
  try{
   if (real.getPlugin() instanceof CoopFleetInteractionDialogWrapper wrapper
       && wrapper.delegatePluginClassName().equals(com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.class.getName())
       && wrapper.getContext() instanceof com.fs.starfarer.api.impl.campaign.FleetEncounterContext nativeContext
       && real.getInteractionTarget() instanceof com.fs.starfarer.api.campaign.CampaignFleetAPI fleet)
    scope.rewards().observeNativeFixedFleetSalvage(nativeContext, fleet, cargo);
   scope.rewards().captureCargo(cargo,callback,scope.players());
  }catch(RuntimeException|LinkageError ex){CoopNativeRewardHooks.failed(real,ex);}return true;
 }
 boolean captureShips(java.util.List<com.fs.starfarer.api.fleet.FleetMemberAPI> ships,com.fs.starfarer.api.campaign.FleetMemberPickerListener callback){
  if(scope==null||solo()||ships.isEmpty())return false;
  // Native selected recovery callbacks immediately generate salvage. Keep enemy
  // hulls out of that early callback; the complete enemy pool handles them next.
  var friendly=new java.util.ArrayList<com.fs.starfarer.api.fleet.FleetMemberAPI>();
  for(var ship:ships){var owner=scope.rewards().recoveryOwnerFor(ship);if(owner!=null&&scope.players().contains(owner.playerId()))friendly.add(ship);}
  try{if(friendly.isEmpty())callback.pickedFleetMembers(friendly);else {scope.rewards().captureShips(friendly,callback::pickedFleetMembers,scope.players());ships.removeAll(friendly);}}
  catch(RuntimeException|LinkageError ex){CoopNativeRewardHooks.failed(real,ex);}return true;
 }

 boolean solo(){return scope!=null&&scope.players().size()==1;}
 com.fs.starfarer.api.campaign.CoreInteractionListener cargoCallback(com.fs.starfarer.api.campaign.CoreInteractionListener callback){
  if(!solo()){
   if(afterLoot==null)return callback;
   return ()->{try{if(callback!=null)callback.coreUIDismissed();}finally{afterLoot.run();}};
  }
  var current=scope;String permit=current.rewards().currentCapturePermit();var guard=CoopRewardUiGuard.open(real);
  var consumed=new java.util.concurrent.atomic.AtomicBoolean();
  return ()->{
   if(!consumed.compareAndSet(false,true))return;
   // Inline dismissal is already measured by the surrounding option hook.
   var delayed=scope==current?null:current.delayedXP();
   try{
    if(delayed!=null)try{delayed.accept(0);}
    catch(RuntimeException|LinkageError stale){CoopNativeRewardHooks.failed(real,stale);return;}
    long before=delayed==null?-1:CoopNativeRewardHooks.characterXP();
    try{if(callback!=null)current.rewards().inBattle(permit,callback::coreUIDismissed);}
    finally{
     if(delayed!=null)try{
      long after=CoopNativeRewardHooks.characterXP();
      if(before<0||after<before)throw new IllegalStateException("Uncertain XP on native loot dismissal");
      delayed.accept(after-before);
     }catch(RuntimeException|LinkageError uncertain){CoopNativeRewardHooks.failed(real,uncertain);}
    }
   }finally{guard.run();}
  };
 }
 private com.fs.starfarer.api.campaign.FleetMemberPickerListener shipCallback(com.fs.starfarer.api.campaign.FleetMemberPickerListener callback){
  if(!solo())return callback;var current=scope;String permit=current.rewards().currentCapturePermit();var guard=CoopRewardUiGuard.open(real);
  return new com.fs.starfarer.api.campaign.FleetMemberPickerListener(){
   // The picker owns one terminal edge. A duplicate choice or a late cancellation
   // cannot replay the native transfer, even after it has closed the reward UI.
   private final java.util.concurrent.atomic.AtomicBoolean consumed=new java.util.concurrent.atomic.AtomicBoolean();
   public void pickedFleetMembers(java.util.List<com.fs.starfarer.api.fleet.FleetMemberAPI> ships){
    if(!consumed.compareAndSet(false,true))return;
    try{
     var shown = real.getPlugin();
     var plugin = shown instanceof CoopFleetInteractionDialogWrapper wrapper ? wrapper.nativeDelegate() : shown;
     var battle = plugin != null && plugin.getContext() instanceof com.fs.starfarer.api.campaign.FleetEncounterContextPlugin context
         ? context.getBattle() : null;
     current.rewards().inNativeEncounter(battle,permit,()->{
      var finish = CoopNativeRewardHooks.prepareStockDropReadback(plugin,real,current.rewards());
      boolean success = false;
      try{callback.pickedFleetMembers(ships);success = true;}finally{finish.accept(success);}
     });
    }finally{guard.run();}
   }
   public void cancelledFleetMemberPicking(){if(!consumed.compareAndSet(false,true))return;try{current.rewards().inBattle(permit,callback::cancelledFleetMemberPicking);}finally{guard.run();}}
  };
 }
 @Override public void setTextWidth(float a0){real.setTextWidth(a0);}
 @Override public void setTextHeight(float a0){real.setTextHeight(a0);}
 @Override public void setXOffset(float a0){real.setXOffset(a0);}
 @Override public void setYOffset(float a0){real.setYOffset(a0);}
 @Override public void setPromptText(java.lang.String a0){real.setPromptText(a0);}
 @Override public void hideTextPanel(){real.hideTextPanel();}
 @Override public void showTextPanel(){real.showTextPanel();}
 @Override public float getTextWidth(){return real.getTextWidth();}
 @Override public float getTextHeight(){return real.getTextHeight();}
 @Override public float getXOffset(){return real.getXOffset();}
 @Override public float getYOffset(){return real.getYOffset();}
 @Override public java.lang.String getPromptText(){return real.getPromptText();}
 @Override public void flickerStatic(float a0, float a1){real.flickerStatic(a0, a1);}
 @Override public com.fs.starfarer.api.campaign.OptionPanelAPI getOptionPanel(){return real.getOptionPanel();}
 @Override public com.fs.starfarer.api.campaign.TextPanelAPI getTextPanel(){return real.getTextPanel();}
 @Override public com.fs.starfarer.api.campaign.VisualPanelAPI getVisualPanel(){return visual;}
 @Override public com.fs.starfarer.api.campaign.SectorEntityToken getInteractionTarget(){return real.getInteractionTarget();}
 @Override public com.fs.starfarer.api.campaign.InteractionDialogPlugin getPlugin(){return real.getPlugin();}
 @Override public void setOptionOnEscape(java.lang.String a0, java.lang.Object a1){real.setOptionOnEscape(a0, a1);}
 @Override public void startBattle(com.fs.starfarer.api.combat.BattleCreationContext a0){real.startBattle(a0);}
 @Override public void dismiss(){real.dismiss();}
 @Override public void dismissAsCancel(){real.dismissAsCancel();}
 @Override public void showFleetMemberPickerDialog(java.lang.String a0, java.lang.String a1, java.lang.String a2, int a3, int a4, float a5, boolean a6, boolean a7, java.util.List<com.fs.starfarer.api.fleet.FleetMemberAPI> a8, com.fs.starfarer.api.campaign.FleetMemberPickerListener a9){
  if(a9==null){real.showFleetMemberPickerDialog(a0,a1,a2,a3,a4,a5,a6,a7,a8,null);return;}
  Runnable release=CoopRewardUiGuard.holdPicker(real);
  try {
   real.showFleetMemberPickerDialog(a0,a1,a2,a3,a4,a5,a6,a7,a8,new com.fs.starfarer.api.campaign.FleetMemberPickerListener(){
    @Override public void pickedFleetMembers(java.util.List<com.fs.starfarer.api.fleet.FleetMemberAPI> members){
     try { a9.pickedFleetMembers(members); } finally { release.run(); }
    }
    @Override public void cancelledFleetMemberPicking(){
     try { a9.cancelledFleetMemberPicking(); } finally { release.run(); }
    }
   });
  }catch(RuntimeException | Error failed){release.run();throw failed;}
 }
 @Override public void showCustomDialog(float a0, float a1, com.fs.starfarer.api.campaign.CustomDialogDelegate a2){real.showCustomDialog(a0, a1, a2);}
 @Override public void hideVisualPanel(){real.hideVisualPanel();}
 @Override public void showCommDirectoryDialog(com.fs.starfarer.api.campaign.CommDirectoryAPI a0){real.showCommDirectoryDialog(a0);}
 @Override public void setOptionOnConfirm(java.lang.String a0, java.lang.Object a1){real.setOptionOnConfirm(a0, a1);}
 @Override public void setOpacity(float a0){real.setOpacity(a0);}
 @Override public void setBackgroundDimAmount(float a0){real.setBackgroundDimAmount(a0);}
 @Override public void setPlugin(com.fs.starfarer.api.campaign.InteractionDialogPlugin a0){real.setPlugin(a0);}
 @Override public void setInteractionTarget(com.fs.starfarer.api.campaign.SectorEntityToken a0){real.setInteractionTarget(a0);}
 @Override public void showCargoPickerDialog(java.lang.String a0, java.lang.String a1, java.lang.String a2, boolean a3, float a4, com.fs.starfarer.api.campaign.CargoAPI a5, com.fs.starfarer.api.campaign.CargoPickerListener a6){real.showCargoPickerDialog(a0, a1, a2, a3, a4, a5, a6);}
 @Override public void showIndustryPicker(java.lang.String a0, java.lang.String a1, com.fs.starfarer.api.campaign.econ.MarketAPI a2, java.util.List<com.fs.starfarer.api.campaign.econ.Industry> a3, com.fs.starfarer.api.campaign.IndustryPickerListener a4){real.showIndustryPicker(a0, a1, a2, a3, a4);}
 @Override public void makeOptionOpenCore(java.lang.String a0, com.fs.starfarer.api.campaign.CoreUITabId a1, com.fs.starfarer.api.campaign.CampaignUIAPI.CoreUITradeMode a2){real.makeOptionOpenCore(a0, a1, a2);}
 @Override public void makeOptionOpenCore(java.lang.String a0, com.fs.starfarer.api.campaign.CoreUITabId a1, com.fs.starfarer.api.campaign.CampaignUIAPI.CoreUITradeMode a2, boolean a3){real.makeOptionOpenCore(a0, a1, a2, a3);}
 @Override public void setOptionColor(java.lang.Object a0, java.awt.Color a1){real.setOptionColor(a0, a1);}
 @Override public void makeStoryOption(java.lang.Object a0, int a1, float a2, java.lang.String a3){real.makeStoryOption(a0, a1, a2, a3);}
 @Override public void addOptionSelectedText(java.lang.Object a0){real.addOptionSelectedText(a0);}
 @Override public void addOptionSelectedText(java.lang.Object a0, boolean a1){real.addOptionSelectedText(a0, a1);}
 @Override public void showFleetMemberRecoveryDialog(java.lang.String a0, java.util.List<com.fs.starfarer.api.fleet.FleetMemberAPI> a1, com.fs.starfarer.api.campaign.FleetMemberPickerListener a2){if(captureShips(a1,a2))return;real.showFleetMemberRecoveryDialog(a0, a1, shipCallback(a2));}
 @Override public void showFleetMemberRecoveryDialog(java.lang.String a0, java.util.List<com.fs.starfarer.api.fleet.FleetMemberAPI> a1, java.util.List<com.fs.starfarer.api.fleet.FleetMemberAPI> a2, com.fs.starfarer.api.campaign.FleetMemberPickerListener a3){if(scope!=null&&!a2.isEmpty()){
  var free=new java.util.ArrayList<com.fs.starfarer.api.fleet.FleetMemberAPI>(a1);var ids=new java.util.HashSet<String>();for(var m:free)ids.add(m.getId());for(var m:a2)if(ids.add(m.getId()))free.add(m);
  if(captureShips(free,a3)){a1.removeIf(m->scope.rewards().recoveryOwnerFor(m)!=null);a2.removeIf(m->scope.rewards().recoveryOwnerFor(m)!=null);return;}
  real.showFleetMemberRecoveryDialog(a0,free,java.util.List.of(),shipCallback(a3));return;
 }if(captureShips(a1,a3))return;real.showFleetMemberRecoveryDialog(a0, a1, a2, shipCallback(a3));}
 @Override public void showGroundRaidTargetPicker(java.lang.String a0, java.lang.String a1, com.fs.starfarer.api.campaign.econ.MarketAPI a2, java.util.List<com.fs.starfarer.api.impl.campaign.graid.GroundRaidObjectivePlugin> a3, com.fs.starfarer.api.campaign.GroundRaidTargetPickerDelegate a4){real.showGroundRaidTargetPicker(a0, a1, a2, a3, a4);}
 @Override public void showVisualPanel(){real.showVisualPanel();}
 @Override public void showCustomProductionPicker(com.fs.starfarer.api.campaign.CustomProductionPickerDelegate a0){real.showCustomProductionPicker(a0);}
 @Override public void showCampaignEntityPicker(java.lang.String a0, java.lang.String a1, java.lang.String a2, com.fs.starfarer.api.campaign.FactionAPI a3, java.util.List<com.fs.starfarer.api.campaign.SectorEntityToken> a4, com.fs.starfarer.api.campaign.CampaignEntityPickerListener a5){real.showCampaignEntityPicker(a0, a1, a2, a3, a4, a5);}
 @Override public boolean isCurrentOptionHadAConfirm(){return real.isCurrentOptionHadAConfirm();}
 @Override public void showCustomVisualDialog(float a0, float a1, com.fs.starfarer.api.campaign.CustomVisualDialogDelegate a2){real.showCustomVisualDialog(a0, a1, a2);}
 @Override public void showCargoPickerDialog(java.lang.String a0, java.lang.String a1, java.lang.String a2, boolean a3, float a4, float a5, float a6, com.fs.starfarer.api.campaign.CargoAPI a7, com.fs.starfarer.api.campaign.CargoPickerListener a8){real.showCargoPickerDialog(a0, a1, a2, a3, a4, a5, a6, a7, a8);}
}
