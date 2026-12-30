package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.net.*;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.Test;
import java.util.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** API/state-machine simulation, not Windows multiplayer acceptance. */
class CoopD11BQPursuitTest {
 static CoopBattleTransition round(String session,String id,String authority,String replica,boolean closed){
  var m=new CoopBattleTransition(session,"st1."+id,id,authority,replica,1);
  for(var action:List.of(CoopBattleTransition.Action.OFFER,CoopBattleTransition.Action.ACCEPT,CoopBattleTransition.Action.START,CoopBattleTransition.Action.SCENE_READY,CoopBattleTransition.Action.COMMIT,CoopBattleTransition.Action.RETURN_BEGIN))
   m.apply(action,action==CoopBattleTransition.Action.ACCEPT||action==CoopBattleTransition.Action.SCENE_READY?replica:authority,"",1);
  if(closed){m.apply(CoopBattleTransition.Action.RETURN_READY,replica,"",1);m.apply(CoopBattleTransition.Action.RETURN_COMMIT,authority,"",1);}return m;
 }
 static CoopBattleBridge fresh(End e,Rig r){return new CoopBattleBridge(e.net,e.session,r.now::get,new CoopSharedPauseCoordinator());}
 static CoopMessages.Message offer(Rig r,String id,String reason,String npc){return CoopMessages.battleTransition(r.h.session.sessionId(),20,1,"st1."+id,id,CoopMessages.BattleTransitionAction.OFFER,reason,"enemy","Corvus",npc).withSenderId(r.h.id());}
 @org.junit.jupiter.params.ParameterizedTest
 @org.junit.jupiter.params.provider.ValueSource(strings={"leave-done","before","after","repeat","swapped","old-result"})
 void replicaDetachFailureDoesNotAuthorizeLootOrFinalizeAnotherBattle(String mode) throws Exception {
  var fixture=new CoopD11CSStationInitialTest();fixture.setup();
  try(var r=new Rig(2)){
   var b=fresh(r.a,r);
   String sid=r.h.session.sessionId(),id=CoopBattleIdentity.createId(sid,r.h.id(),1);
   var flags=new boolean[]{true,false,false};
   int[] calls={0,0,0};
   var battle=api(BattleAPI.class,(m,a)->switch(m){
     case "isInvolved"->flags[0];
     case "isDone"->flags[1];
     case "leave"->{calls[0]++;flags[0]=false;flags[1]=mode.equals("leave-done");yield null;}
     case "finish"->{
      assertEquals(BattleAPI.BattleSide.NO_JOIN,a[0]);assertEquals(false,a[1]);calls[1]++;
      if(calls[1]==1 && !mode.equals("repeat")&&!mode.equals("old-result")) {
       flags[1]=mode.equals("after");throw new IllegalStateException("RC8 detach step");
      }
      flags[1]=true;yield null;
     }
     default->null;
   });
   var another=api(BattleAPI.class,(m,a)->null);
   var player=api(CampaignFleetAPI.class,(m,a)->m.equals("getBattle")?(flags[2]?another:flags[0]?battle:null):null);
   var menu=new CoopD11BFContinuationTest.Menu(new CoopFreshPursuitInvitation297Test.ReturnedContext(battle));
   var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){
    case "getPlugin"->menu;case "dismiss"->{calls[2]++;yield null;}default->null;
   });
   var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?dialog:null);
   var sector=api(SectorAPI.class,(m,a)->switch(m){case "getPlayerFleet"->player;case "getCampaignUI"->ui;case "getPersistentData"->r.saved;default->null;});
   Global.setSector(sector);
   ((Deque<BattleAPI>)get(b,"sharedCampaignBattles")).add(battle);
   set(b,"localBattleId",id);
   var result=api(com.fs.starfarer.api.combat.EngagementResultAPI.class,(m,a)->switch(m){
     case "getBattle"->mode.equals("old-result")?another:battle;
     case "didPlayerWin"->true;
     default->null;
   });
   assertTrue(b.onSharedGuestSettlement(dialog,result));
   if(mode.equals("old-result")) {
    assertArrayEquals(new int[]{0,0,0},calls);return;
   }
   if(!Set.of("leave-done","repeat").contains(mode)){
    assertEquals(0,calls[2],"unconfirmed detach dismissed the only return dialog");
    assertTrue(b.needsOriginalSceneForSave());
    assertFalse(((Set<?>)get(b,"settledGuestBattles")).contains(battle));
    flags[2]=mode.equals("swapped");
    b.tickCampaign(sector,true,10);
    if(flags[2]) {
     assertEquals(1,calls[1]);assertEquals(0,calls[2]);
     assertTrue(b.needsOriginalSceneForSave());return;
    }
   }
   assertTrue(b.onSharedGuestSettlement(dialog,result));
   assertArrayEquals(new int[]{1,mode.equals("leave-done")?0:mode.equals("before")?2:1,1},calls);
   assertTrue(((Set<?>)get(b,"settledGuestBattles")).contains(battle));
   assertFalse(b.needsOriginalSceneForSave());
   assertEquals(Map.of(),r.saved.getOrDefault("coop.sharedRewardPools.v1",Map.of()));
  }finally{fixture.reset();}
 }
 @Test void priorParticipantAutomaticallyAcceptsPursuitWithoutInvitation()throws Exception{try(var r=new Rig()){
  var b=fresh(r.a,r);String prior=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1),next=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),2);
  set(b,"sharedBattleTransition",round(r.h.session.sessionId(),prior,r.h.id(),r.a.id(),true));
  ((List<String>)get(b,"sharedTransitionNpcFleetIds")).add("npc");
  b.handle(offer(r,next,"pursuit:"+prior,"npc"));
  assertEquals("",get(b,"consentTransitionId"));assertEquals("st1."+next,get(b,"consentGrantedTransitionId"));
  assertEquals(CoopBattleTransition.Phase.ACCEPTED,((CoopBattleTransition)get(b,"sharedBattleTransition")).phase());
  assertEquals(1,r.a.net.wire.size());assertEquals(CoopMessages.BattleTransitionAction.ACCEPT,CoopMessages.parseBattleTransition(r.a.net.wire.get(0).m()).action());
  b.handle(offer(r,next,"pursuit:"+prior,"npc"));assertEquals(1,r.a.net.wire.size());
 }}
 @Test void unrelatedOrUnfinishedEncounterCannotInheritConsent()throws Exception{try(var r=new Rig()){
  for(boolean closed:List.of(false,true)){
   var b=fresh(r.a,r);String prior=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1),next=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),2);
   var old=round(r.h.session.sessionId(),prior,r.h.id(),r.a.id(),closed);set(b,"sharedBattleTransition",old);((List<String>)get(b,"sharedTransitionNpcFleetIds")).add("npc");
   b.handle(offer(r,next,"pursuit:"+prior,closed?"different":"npc"));assertSame(old,get(b,"sharedBattleTransition"));assertTrue(r.a.net.wire.isEmpty());
  }
 }}
 @Test void firstBattleStillRequiresExplicitInvitation()throws Exception{try(var r=new Rig()){
  var b=fresh(r.a,r);String id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),2);b.handle(offer(r,id,"normal engage","npc"));
  assertEquals("st1."+id,get(b,"consentTransitionId"));assertEquals("",get(b,"consentGrantedTransitionId"));assertTrue(r.a.net.wire.isEmpty());
 }}
 @Test void hostHookCannotCaptureGuestAuthorityPursuitWhileOldRoundReturns()throws Exception{try(var r=new Rig()){
  var b=fresh(r.a,r);String id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.a.id(),1);
  set(b,"sharedBattleTransition",round(r.h.session.sessionId(),id,r.a.id(),r.b.id(),false));
  assertFalse(b.onHostFleetEngageSelected(api(InteractionDialogAPI.class,(m,a)->null),"追击",OptionId.PURSUE,"test"));assertNull(get(get(b,"battleEntryState"),"pursuit"));
 }}
 @Test void hostPursuitWaitsForPreviousReturnBarrierWithoutSecondClick()throws Exception{try(var r=new Rig()){
  var b=fresh(r.h,r);String id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);
  set(b,"sharedBattleTransition",round(r.h.session.sessionId(),id,r.h.id(),r.a.id(),false));var dialog=api(InteractionDialogAPI.class,(m,a)->null);
  assertTrue(b.onHostFleetEngageSelected(dialog,"追击",OptionId.PURSUE,"test"));assertTrue(b.shouldDeferNativeEngage(dialog));
  assertEquals(coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING,b.hostNativeEngageGateState(dialog));assertTrue(r.h.net.wire.isEmpty());
 }}
 @Test void guestsWhoDeclinedFirstBattleAreNotInvitedAgainForPursuit()throws Exception{
  var settings=new CoopD11CSStationInitialTest();settings.setup();
  try(var r=new Rig();var host=new CoopFreshPursuitInvitation297Test.Host(r,2)){
   var stage=host.stage("npc");stage.page.show(OptionId.ENGAGE,OptionId.LEAVE);
   stage.wrapper.optionSelected("第一场普通接敌",OptionId.ENGAGE);
   assertEquals(CoopBattleTransition.Phase.OFFERED,host.model().phase());assertTrue(stage.menu.selected.isEmpty());
   var screens=host.askAll();try{
    host.decide(screens.get(0),r.a,false);host.use();stage.wrapper.advance(.016f);
    assertEquals(List.of(OptionId.ENGAGE),stage.menu.selected);assertEquals(CoopBattleTransition.Phase.ABORTED,host.model().phase());
    stage.context.set(new CoopFreshPursuitInvitation297Test.ReturnedContext(stage.battle));
    stage.page.show(OptionId.PURSUE,OptionId.LET_THEM_GO);r.h.net.wire.clear();
    stage.wrapper.optionSelected("同一原生单人战后的追击",OptionId.PURSUE);
    assertEquals(1,stage.menu.pursuits());assertTrue(host.offers().isEmpty());
   }finally{CoopFreshPursuitInvitation297Test.closeScreens(screens);}
  }finally{settings.reset();}
 }
 @Test void hostPursuitTargetsOnlyPriorParticipantsAndRetainsGuestInitiator()throws Exception{var settings=new CoopD11CSStationInitialTest();settings.setup();try(var r=new Rig()){
  r.h.session.recordSeedLock(123,"seed","fp");var b=fresh(r.h,r);String prior=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);
  var battle=api(BattleAPI.class,(m,a)->m.equals("isInvolved")?true:null);
  var player=api(CampaignFleetAPI.class,(m,a)->m.equals("isHostileTo")?true:null);
  var target=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getId"->"npc";case "getBattle"->battle;case "isHostileTo"->true;default->null;});
  Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?player:null));
  var menu=new CoopD11BFContinuationTest.Menu(new CoopFreshPursuitInvitation297Test.ReturnedContext(battle));
  var dialog=api(InteractionDialogAPI.class,(m,a)->m.equals("getPlugin")?menu:m.equals("getInteractionTarget")?target:null);
  ((Deque<BattleAPI>)get(b,"sharedCampaignBattles")).add(battle);
  ((Map<BattleAPI,Set<String>>)get(b,"rewardParticipants")).put(battle,Set.of(r.h.id(),r.a.id()));
  ((Map<BattleAPI,String>)get(b,"encounterInitiators")).put(battle,r.a.id());
  set(b,"sharedBattleTransition",round(r.h.session.sessionId(),prior,r.h.id(),r.a.id(),true));
  assertTrue(b.onHostFleetEngageSelected(dialog,"追击",OptionId.PURSUE,"test"));
  var next=(CoopBattleTransition)get(b,"sharedBattleTransition");assertEquals(Set.of(r.a.id()),next.participantPlayerIds());
  assertEquals(r.a.id(),get(b,"pendingEncounterInitiator"));assertEquals(1,r.h.net.wire.size());assertEquals(r.a.id(),r.h.net.wire.get(0).to());assertEquals("pursuit:"+prior,CoopMessages.parseBattleTransition(r.h.net.wire.get(0).m()).reason());
 }finally{settings.reset();}
 }
 static void close(Rig r,String id){r.active(id);r.action(id,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);r.loss(id);r.action(id,r.b,CoopMessages.BattleTransitionAction.RETURN_READY);r.action(id,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);r.a.co.localClosed();r.b.co.localClosed();r.h.net.wire.clear();}
 static List<Wire> configurations(Rig r){return r.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.DELEGATED_BATTLE&&CoopMessages.payload(w.m()).optionalString("action","").equals("CONFIG")).toList();}
 @Test void delegatedPursuitKeepsAAsAuthorityBAutojoinsHostAndCStayOut()throws Exception{try(var r=new Rig()){
  String old=r.invite();close(r,old);assertTrue(r.a.co.requestPursuit());assertTrue(r.a.co.pursuitPending());r.deliver(r.a,r.h);r.now.set(2000);r.h.co.tick(null);
  assertEquals(2,configurations(r).size());assertTrue(configurations(r).stream().allMatch(w->w.to().equals(r.a.id())||w.to().equals(r.b.id())));
  r.deliver(r.h,r.a);r.deliver(r.h,r.b);String next=r.a.binding.battleId();assertNotEquals(old,next);assertEquals(r.a.binding,r.b.binding);assertEquals(Set.of(r.a.id(),r.b.id()),r.a.binding.players());assertEquals(r.a.id(),r.a.binding.authority());assertFalse(r.a.co.pursuitPending());assertNull(r.c.binding);assertNull(r.h.binding);
  r.active(next);r.action(next,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);r.loss(next);r.action(next,r.b,CoopMessages.BattleTransitionAction.RETURN_READY);r.action(next,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);assertEquals(2,r.h.settled);
 }}
 @Test void supportingGuestCannotStartPursuitOrAddPlayers()throws Exception{try(var r=new Rig()){
  String id=r.invite();close(r,id);assertFalse(r.b.co.requestPursuit());
  r.h.co.handle(new CoopMessages.Message(CoopMessages.Type.DELEGATED_BATTLE,r.h.session.sessionId(),50,1,new org.json.JSONObject(Map.of("action","PURSUIT","battle",id)).toString(),r.b.id()));r.now.set(2000);r.h.co.tick(null);assertTrue(configurations(r).isEmpty());
 }}
 @Test void delegatedPursuitWaitsForFinalReturnAndLossJournal()throws Exception{try(var r=new Rig()){
  String id=r.invite();r.active(id);r.action(id,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);r.h.net.wire.clear();r.a.co.requestPursuit();r.deliver(r.a,r.h);r.now.set(2000);r.h.co.tick(null);assertTrue(configurations(r).isEmpty());
  r.loss(id);r.action(id,r.b,CoopMessages.BattleTransitionAction.RETURN_READY);r.action(id,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);r.a.co.localClosed();r.b.co.localClosed();r.h.net.wire.clear();r.now.set(4000);r.h.co.tick(null);assertEquals(2,configurations(r).size());
 }}
 @Test void disconnectedParticipantDoesNotSilentlyBecomeDifferentPursuitRoster()throws Exception{try(var r=new Rig()){
  String id=r.invite();close(r,id);r.h.net.connected.remove(r.b.id());r.a.co.requestPursuit();r.deliver(r.a,r.h);r.now.set(2000);r.h.co.tick(null);assertTrue(r.h.net.wire.stream().noneMatch(w->CoopMessages.payload(w.m()).requiredString("action").equals("CONFIG")));
 }}
 @Test void delegatedPursuitHasABoundedWaitInsteadOfStartingAlone(){try(var r=new Rig()){
  String id=r.invite();close(r,id);r.a.co.requestPursuit();r.now.set(60002);r.a.co.tick(null);assertFalse(r.a.co.pursuitPending());assertTrue(r.a.co.faulted());assertTrue(r.a.fault.contains("timed out"));
 }}
 @Test void delegatedConfigurationCannotAddCToTheInheritedRoster()throws Exception{try(var r=new Rig()){
  String id=r.invite();close(r,id);r.a.co.requestPursuit();r.deliver(r.a,r.h);r.now.set(2000);r.h.co.tick(null);
  var sent=configurations(r).stream().filter(w->w.to().equals(r.b.id())).findFirst().orElseThrow().m();var body=new org.json.JSONObject(sent.payloadJson());
  body.put("players",CoopCombatEngineReplica.pack(Set.of(r.a.id(),r.b.id(),r.c.id())));body.put("leases",CoopCombatEngineReplica.pack(List.of(r.a.id(),r.a.session.peerSessionId(),r.b.id(),r.b.session.peerSessionId(),r.c.id(),r.c.session.peerSessionId())));
  assertThrows(IllegalArgumentException.class,()->r.b.co.handle(new CoopMessages.Message(sent.type(),sent.sessionId(),sent.seq(),sent.sentAtMillis(),body.toString(),sent.senderId())));assertEquals(id,r.b.binding.battleId());
 }}
 @Test void pursuitRewardUsesCurrentPermitInsteadOfEarlierNativeBattleCache()throws Exception{try(var r=new Rig()){
  r.invite();var b=fresh(r.a,r);set(b,"delegated",r.a.co);
  String permit=new org.json.JSONObject(Map.of("id","permit","producer",r.a.id(),"authority",r.h.id(),"players",List.of(r.a.id(),r.b.id()),"target","npc")).toString();
  r.saved.put("coop.rewardBattlePermits.v1",new LinkedHashMap<>(Map.of("permit",permit)));
  var battle=api(BattleAPI.class,(m,a)->null);((Map<BattleAPI,String>)get(b,"soloRewardPermits")).put(battle,"earlier-round-permit");
  var memory=api(com.fs.starfarer.api.campaign.rules.MemoryAPI.class,(m,a)->m.equals("get")||m.equals("getString")?"npc":m.equals("contains")?true:null);
  var target=api(CampaignFleetAPI.class,(m,a)->m.equals("getMemoryWithoutUpdate")?memory:null);
  var menu=new CoopD11BFContinuationTest.Menu(api(FleetEncounterContextPlugin.class,(m,a)->m.equals("getBattle")?battle:null));
  var dialog=api(InteractionDialogAPI.class,(m,a)->m.equals("getPlugin")?menu:m.equals("getInteractionTarget")?target:null);
  assertEquals("permit",b.rewardPermit(dialog));assertEquals(Set.of(r.a.id(),r.b.id()),b.rewardPlayers(dialog));
 }}
}
