package coop.combat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.compat.*;
import coop.net.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DFNativePursuitTest {
 final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();SectorAPI old;
 @BeforeEach void setup(){old=Global.getSector();settings.setup();}@AfterEach void reset(){settings.reset();Global.setSector(old);}
 @Test void anExpiredRestoredMenuCannotSendAnOrdinaryBattleInvitation() throws Exception {
  try(var rig=new Rig()){
   var bridge=new CoopBattleBridge(rig.a.net,rig.a.session,rig.now::get,new coop.time.CoopSharedPauseCoordinator());
   var ui=new UI(rig,false,true);
   var parent=new coop.career.CoopRecoveryOnly.Stage("earlier",rig.h.id(),rig.a.id(),
        CoopBattleIdentity.createId("earlier",rig.a.id(),1));
   var type=Class.forName(CoopBattleBridge.class.getName()+"$RestoredPursuitAttempt");
   var constructor=type.getDeclaredConstructors()[0];constructor.setAccessible(true);
   set(bridge,"restoredPursuitAttempt",constructor.newInstance(rig.a.session.sessionId(),"proof","npc",parent,ui.dialog,1L));
   rig.now.set(121_000);
   rig.a.net.wire.clear();
   assertFalse(bridge.onGuestFleetEngageSelected(ui.dialog,"Pursue",OptionId.PURSUE,ui.menu.getClass().getName()));
   assertTrue(bridge.shouldBlockStaleGuestEngage(ui.dialog,OptionId.PURSUE));
   assertTrue(rig.a.net.wire.isEmpty());
  }
 }
 @Test void restoredMenuUsesTheOriginalNativePursuitCallbackAndRejectsAChangedOpponent() throws Exception {
  var member=api(com.fs.starfarer.api.fleet.FleetMemberAPI.class,(m,a)->null);
  var data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of(member):m.equals("getNumMembers")?1:null);
  var player=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:null);
  var fleeing=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:null);
  var replacement=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:null);
  Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?player:null));
  var config=new com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.FIDConfig();
  var stock=new com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl(config);
  set(stock,"playerFleet",player);
  var nativeContext=(com.fs.starfarer.api.impl.campaign.FleetEncounterContext)stock.getContext();
  nativeContext.setBattle(api(BattleAPI.class,(m,a)->switch(m){
   case "isPlayerInvolved","isInvolved"->true;
   case "getPlayerSide"->List.of(player);
   case "getNonPlayerSide"->List.of(fleeing);
   case "getPlayerCombined"->player;
   case "getNonPlayerCombined"->fleeing;
   default->null;
  }));
  var options=new LinkedHashSet<Object>(List.of(OptionId.ENGAGE,OptionId.LEAVE));
  var panel=api(OptionPanelAPI.class,(m,a)->switch(m){
   case "hasOption"->options.contains(a[0]);
   case "getSavedOptionList"->new ArrayList<>(options);
   case "removeOption"->{options.remove(a[0]);yield null;}
   case "addOption"->{options.add(a[1]);yield null;}
   default->null;
  });
  var seen=new AtomicReference<Object>();
  var wrapper=new CoopFleetInteractionDialogWrapper(stock,new CoopFleetInteractionDialogWrapper.EngageOptionListener(){
   @Override public boolean onEngage(InteractionDialogAPI dialog,String label,Object option,String type){
    seen.set(option);
    return true;
   }
   @Override public boolean shouldDeferNativeEngage(InteractionDialogAPI dialog,String label,Object option,String type){return true;}
  });
  var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){
   case "getOptionPanel"->panel;
   case "getPlugin"->wrapper;
   case "getInteractionTarget"->fleeing;
   default->null;
  });
  wrapper.attachExisting(dialog);
  assertFalse(wrapper.prepareRestoredPursuit(player,replacement));
  assertEquals(Set.of(OptionId.ENGAGE,OptionId.LEAVE),options);
  config.withSalvage=false;
  assertFalse(wrapper.prepareRestoredPursuit(player,fleeing),"stock class with a scripted constructor config is outside generic recovery");
  assertEquals(Set.of(OptionId.ENGAGE,OptionId.LEAVE),options);
  config.withSalvage=true;
  config.delegate=new com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.BaseFIDDelegate();
  assertFalse(wrapper.prepareRestoredPursuit(player,fleeing),"a custom native callback must not be re-created from an unchanged fleet");
  config.delegate=null;
  assertTrue(wrapper.prepareRestoredPursuit(player,fleeing));
  assertEquals(Set.of(OptionId.PURSUE,OptionId.LEAVE),options);
  wrapper.optionSelected("追击",OptionId.PURSUE);
  assertEquals(OptionId.PURSUE,seen.get());
  assertTrue(wrapper.hasDeferredEngage(),"native pursuit must wait for restored room confirmation");
 }
 @Test void nativeRestoredSixOpponentGroupRollsBackAnIncompleteJoinAndKeepsOnlyOriginalFleets() throws Exception {
  var member=api(com.fs.starfarer.api.fleet.FleetMemberAPI.class,(m,a)->null);
  var data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of(member):m.equals("getNumMembers")?1:null);
  var player=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:null);
  var fleeing=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:null);
  var wing=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:null);
  var secondWing=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:null);
  var thirdWing=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:null);
  var fourthWing=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:null);
  var reserve=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:null);
  var outsider=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:null);
  var ally=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:null);
  var supporting=List.of(wing,secondWing,thirdWing,fourthWing,reserve);
  var friends=new ArrayList<>(List.of(player));
  Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?player:null));
  var stock=new com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl(
        new com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.FIDConfig());
  set(stock,"playerFleet",player);
  var nativeContext=(com.fs.starfarer.api.impl.campaign.FleetEncounterContext)stock.getContext();
  var enemies=new ArrayList<>(List.of(fleeing));
  var joins=new java.util.concurrent.atomic.AtomicInteger();
  var side=new AtomicReference<>(BattleAPI.BattleSide.ONE);
  var reserveSide=new AtomicReference<>(BattleAPI.BattleSide.ONE);
  nativeContext.setBattle(api(BattleAPI.class,(m,a)->switch(m){
   case "isPlayerInvolved"->true;
   case "isInvolved"->enemies.contains(a[0]);
   case "canJoin"->supporting.contains(a[0]);
   case "pickSide"->a[0]==reserve?reserveSide.get():side.get();
   case "join"->{assertTrue(supporting.contains(a[0]));assertEquals(BattleAPI.BattleSide.TWO,a[1]);enemies.add((CampaignFleetAPI)a[0]);joins.incrementAndGet();yield true;}
   case "leave"->{enemies.remove(a[0]);yield null;}
   case "getSide"->a[0]==BattleAPI.BattleSide.TWO?enemies:friends;
   case "getPlayerSide"->friends;
   case "getNonPlayerSide"->enemies;
   case "getPlayerCombined"->player;
   case "getNonPlayerCombined"->fleeing;
   default->null;
  }));
  var options=new LinkedHashSet<Object>(List.of(OptionId.ENGAGE,OptionId.LEAVE));
  var panel=api(OptionPanelAPI.class,(m,a)->switch(m){
   case "hasOption"->options.contains(a[0]);
   case "getSavedOptionList"->new ArrayList<>(options);
   case "removeOption"->{options.remove(a[0]);yield null;}
   case "addOption"->{options.add(a[1]);yield null;}
   default->null;
  });
  var observed=new AtomicReference<Object>();
  var wrapper=new CoopFleetInteractionDialogWrapper(stock,new CoopFleetInteractionDialogWrapper.EngageOptionListener(){
   @Override public boolean onEngage(InteractionDialogAPI dialog,String label,Object option,String type){
    observed.set(option);
    return true;
   }
   @Override public boolean shouldDeferNativeEngage(InteractionDialogAPI dialog,String label,Object option,String type){return true;}
  });
  var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){
   case "getOptionPanel"->panel;
   case "getPlugin"->wrapper;
   case "getInteractionTarget"->fleeing;
   default->null;
  });
  wrapper.attachExisting(dialog);
  assertFalse(wrapper.prepareRestoredPursuit(player,fleeing,wing));
  side.set(BattleAPI.BattleSide.TWO);
  assertFalse(wrapper.prepareRestoredPursuit(player,fleeing,outsider));
  assertEquals(0,joins.get());
  assertFalse(wrapper.prepareRestoredGroupPursuit(player,fleeing,supporting));
  assertEquals(List.of(fleeing),enemies);
  assertEquals(4,joins.get());
  reserveSide.set(BattleAPI.BattleSide.TWO);
  assertTrue(wrapper.prepareRestoredGroupPursuit(player,fleeing,supporting));
  assertEquals(List.of(fleeing,wing,secondWing,thirdWing,fourthWing,reserve),enemies);
  assertEquals(9,joins.get());
  friends.add(ally);
  assertFalse(wrapper.prepareRestoredGroupPursuit(player,fleeing,supporting));
  assertFalse(wrapper.prepareRestoredGroupPursuit(player,fleeing,supporting,List.of(outsider)));
  assertTrue(wrapper.prepareRestoredGroupPursuit(player,fleeing,supporting,List.of(ally)));
  assertEquals(List.of(player,ally),friends,"only the native initialization may bring in a friendly NPC");
  assertEquals(9,joins.get());
  enemies.removeAll(supporting);
  assertFalse(wrapper.prepareRestoredGroupPursuit(player,fleeing,List.of(),List.of(outsider)));
  assertTrue(wrapper.prepareRestoredGroupPursuit(player,fleeing,List.of(),List.of(ally)));
  assertEquals(List.of(fleeing),enemies);
  assertFalse(wrapper.prepareRestoredGroupPursuit(player,fleeing,List.of(),List.of()));
  friends.remove(ally);
  assertTrue(wrapper.prepareRestoredGroupPursuit(player,fleeing,List.of(),List.of()));
  wrapper.optionSelected("追击",OptionId.PURSUE);
  assertEquals(OptionId.PURSUE,observed.get());
  assertTrue(wrapper.hasDeferredEngage());
 }
 static class UI {
  final Set<Object> options=new LinkedHashSet<>(List.of(OptionId.PURSUE,OptionId.LET_THEM_GO));final AtomicReference<InteractionDialogPlugin> plugin=new AtomicReference<>();
  final CoopD11DERegressionTest.NativeMenu menu;final InteractionDialogAPI dialog;final SectorAPI sector;final BattleAPI battle;
  UI(Rig r,boolean station,boolean hostile){
   var fd=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of():m.equals("getNumMembers")?1:null);
   var player=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?fd:null);
   var memory=api(com.fs.starfarer.api.campaign.rules.MemoryAPI.class,(m,a)->m.equals("contains")?"$coopNpcFleetId".equals(a[0]):m.equals("get")?(station?"guard":"npc"):null);
   var enemy=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getMemoryWithoutUpdate"->memory;case "getId"->station?"guard":"npc";case "getFleetData"->fd;case "isHostileTo"->hostile;case "isAlive"->true;default->null;});
   battle=api(BattleAPI.class,(m,a)->switch(m){case "isPlayerInvolved","isInvolved"->true;case "getPlayerCombined"->player;case "getNonPlayerCombined"->enemy;case "getNonPlayerSide"->List.of(enemy);default->null;});
   Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?player:null));var returnedContext=new CoopFreshPursuitInvitation297Test.ReturnedContext(battle);menu=new CoopD11DERegressionTest.NativeMenu(battle){@Override public Object getContext(){return returnedContext;}};plugin.set(menu);
   var panel=api(OptionPanelAPI.class,(m,a)->switch(m){case "hasOption"->options.contains(a[0]);case "getSavedOptionList"->new ArrayList<>(options);case "clearOptions"->{options.clear();yield null;}case "addOption"->{options.add(a[1]);yield null;}case "restoreSavedOptions"->{options.addAll((List<?>)a[0]);yield null;}default->null;});
   dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->plugin.get();case "setPlugin"->{plugin.set((InteractionDialogPlugin)a[0]);yield null;}case "getInteractionTarget"->station?null:enemy;case "getOptionPanel"->panel;default->null;});
   var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?dialog:null);sector=api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?player:m.equals("getCampaignUI")?ui:m.equals("getPersistentData")?r.saved:null);Global.setSector(sector);
  }
 }
 @Test void anActualGuestAuthorityPursuitClickSavesItsTargetBeforeTheWireRequest()throws Exception{try(var r=new Rig()){
  String id=r.invite();r.active(id);var b=bridge(r.a,r.now);
  var previous=(CoopBattleTransition)get(b,"sharedBattleTransition");
  previous.apply(CoopBattleTransition.Action.RETURN_BEGIN,r.a.id(),"WIN",2);
  previous.apply(CoopBattleTransition.Action.RETURN_READY,r.b.id(),"",3);
  previous.apply(CoopBattleTransition.Action.RETURN_COMMIT,r.a.id(),"",4);
  r.a.co.localClosed();
  var ui=new UI(r,false,true);
  ((Deque<BattleAPI>)get(b,"sharedCampaignBattles")).add(ui.battle);
  ((List<String>)get(b,"sharedTransitionNpcFleetIds")).add("npc");
  set(b,"localBattleId",id);set(b,"localBattleActive",false);
  assertTrue(b.onGuestFleetEngageSelected(ui.dialog,"PURSUE",OptionId.PURSUE,ui.menu.getClass().getName()));
  assertEquals(0,ui.menu.calls,"the stock callback waits for inherited admission");
  var journal=(Map<?,?>)r.saved.get("coop.career.closedBattleFollowups.v2");
  assertNotNull(journal);
  var selected=CoopJson.parseObject((String)journal.values().iterator().next());
  assertEquals("PURSUE",selected.get("selected"));
  assertEquals("npc",selected.get("pursuitTarget"));
  assertEquals(id,selected.get("round"));
  assertTrue(r.a.net.wire.stream().anyMatch(w->"PURSUIT".equals(CoopMessages.payload(w.m()).requiredString("action"))));

  r.action(id,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
  r.loss(id);
  r.action(id,r.b,CoopMessages.BattleTransitionAction.RETURN_READY);
  r.action(id,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
  r.b.co.localClosed();
  r.deliver(r.a,r.h);
  r.h.co.tick(null);
  r.deliver(r.h,r.a);
  r.deliver(r.h,r.b);
  String child=r.a.binding.battleId();
  assertNotEquals(id,child);
  assertEquals(id,r.a.co.parentBattle());
  assertEquals(journal,r.saved.get("coop.career.closedBattleFollowups.v2"),"inherited CONFIG is still not tactical commitment");
  var childBridge=bridge(r.a,r.now);
  set(childBridge,"localBattleId",child);
  var capture=CoopBattleBridge.class.getDeclaredMethod("rememberCommittedScene",com.fs.starfarer.api.combat.CombatEngineAPI.class,String.class);
  capture.setAccessible(true);
  capture.invoke(childBridge,api(com.fs.starfarer.api.combat.CombatEngineAPI.class,(m,a)->null),r.a.id());
  assertFalse(r.saved.containsKey("coop.career.closedBattleFollowups.v2"),"only the matching committed successor consumes its original choice");
 }}
 @TestFactory Stream<DynamicTest> replacementDialogAndBattleCannotReturnGuestPursuitToHost(){return IntStream.range(0,6).mapToObj(i->DynamicTest.dynamicTest("station="+(i/3)+" owner="+(i%3),()->{try(var r=new Rig()){
  r.h.session.recordSeedLock(123,"seed","fp");var b=CoopD11BQPursuitTest.fresh(r.h,r);var owner=List.of(r.a,r.b,r.c).get(i%3);String id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);
  set(b,"sharedBattleTransition",CoopD11BQPursuitTest.round(r.h.session.sessionId(),id,r.h.id(),owner.id(),true));set(b,"sharedEncounterInitiator",owner.id());
  ((List<String>)get(b,"sharedTransitionNpcFleetIds")).add(i/3==1?"guard":"npc");
  var previous=api(BattleAPI.class,(m,a)->null);((Deque<BattleAPI>)get(b,"sharedCampaignBattles")).add(previous);
  var ui=new UI(r,i/3==1,true);set(b,"localBattleId",id);b.onSharedGuestSettlement(ui.dialog,api(com.fs.starfarer.api.combat.EngagementResultAPI.class,(m,a)->null));b.ensureGuestEncounterWrapped(ui.sector);b.refreshEncounterContinuation(ui.dialog);
  assertInstanceOf(CoopFleetInteractionDialogWrapper.class,ui.plugin.get());assertEquals(Set.of("coop.awaitInitiator"),ui.options);
  assertTrue(r.h.net.wire.stream().anyMatch(w->w.to().equals(owner.id())&&w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION));
 }}));}
 @Test void destroyedStationNativePursuitWaitsForInheritedConsent()throws Exception{try(var r=new Rig()){
  r.h.session.recordSeedLock(123,"seed","fp");var b=CoopD11BQPursuitTest.fresh(r.h,r);String id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);set(b,"sharedBattleTransition",CoopD11BQPursuitTest.round(r.h.session.sessionId(),id,r.h.id(),r.a.id(),true));set(b,"sharedEncounterInitiator",r.h.id());
  var ui=new UI(r,true,true);((Deque<BattleAPI>)get(b,"sharedCampaignBattles")).add(ui.battle);set(b,"localBattleId",id);
  b.onSharedGuestSettlement(ui.dialog,api(com.fs.starfarer.api.combat.EngagementResultAPI.class,(m,a)->null));
  b.ensureGuestEncounterWrapped(ui.sector);ui.plugin.get().optionSelected("追击",OptionId.PURSUE);
  assertEquals(0,ui.menu.calls,"native start must wait even when destroyed station UI target is gone");
  assertTrue(((CoopFleetInteractionDialogWrapper)ui.plugin.get()).hasDeferredEngage());
  assertEquals(CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING,b.hostNativeEngageGateState(ui.dialog));
 }}
 @Test void unrelatedPostBattleMenuCannotInheritOldGuestOwner()throws Exception{try(var r=new Rig()){
  r.h.session.recordSeedLock(123,"seed","fp");var b=CoopD11BQPursuitTest.fresh(r.h,r);String id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);set(b,"sharedBattleTransition",CoopD11BQPursuitTest.round(r.h.session.sessionId(),id,r.h.id(),r.a.id(),true));set(b,"sharedEncounterInitiator",r.a.id());((List<String>)get(b,"sharedTransitionNpcFleetIds")).add("different-enemy");
  var ui=new UI(r,false,true);b.ensureGuestEncounterWrapped(ui.sector);b.refreshEncounterContinuation(ui.dialog);assertTrue(r.h.net.wire.stream().noneMatch(w->w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION));
 }}
}
