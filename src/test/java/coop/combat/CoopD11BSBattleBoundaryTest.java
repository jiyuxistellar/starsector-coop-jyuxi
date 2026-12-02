package coop.combat;
import coop.net.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11BSBattleBoundaryTest {
 @Test void allDeclinedSoloPathAlsoRemovesAnUninvitedAiAlly()throws Exception{try(var r=new Rig()){
  r.h.session.recordSeedLock(123,"seed","fp");var bridge=new CoopBattleBridge(r.h.net,r.h.session,r.now::get,new coop.time.CoopSharedPauseCoordinator());String id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);
  var model=new CoopBattleTransition(r.h.session.sessionId(),"st1."+id,id,r.h.id(),r.c.id(),1);model.apply(CoopBattleTransition.Action.OFFER,r.h.id(),"",1);model.apply(CoopBattleTransition.Action.ABORT,r.c.id(),"declined",1);
  set(bridge,"sharedBattleTransition",model);set(bridge,"localBattleActive",true);((List<String>)get(bridge,"localBattleNpcFleetIds")).add("npc");((List<String>)get(bridge,"sharedTransitionNpcFleetIds")).add("npc");
  var outsider=CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.combat.ShipAPI.class,(m,a)->null);Set<Object> removed=Collections.newSetFromMap(new IdentityHashMap<>());bridge.setCombatEntityMapper(ship->new CoopBattleEntityId(r.c.id(),"member").wireKey());
  var engine=CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.combat.CombatEngineAPI.class,(m,a)->switch(m){case "getShips"->List.of(outsider);case "removeEntity"->{removed.add(a[0]);yield null;}default->null;});
  var drive=CoopBattleBridge.class.getDeclaredMethod("driveCombatPilotInput",com.fs.starfarer.api.combat.CombatEngineAPI.class,long.class);drive.setAccessible(true);drive.invoke(bridge,engine,1L);assertTrue(removed.contains(outsider));
 }}
 @Test void aDecliningPlayersNativeAllyShipCannotRemainInTheManagedTacticalScene()throws Exception{try(var r=new Rig()){
  var bridge=new CoopBattleBridge(r.h.net,r.h.session,r.now::get,new coop.time.CoopSharedPauseCoordinator());String id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);
  var model=new CoopBattleTransition(r.h.session.sessionId(),"st1."+id,id,r.h.id(),r.a.id(),1);
  for(var action:List.of(CoopBattleTransition.Action.OFFER,CoopBattleTransition.Action.ACCEPT,CoopBattleTransition.Action.START,CoopBattleTransition.Action.SCENE_READY,CoopBattleTransition.Action.COMMIT))model.apply(action,action==CoopBattleTransition.Action.ACCEPT||action==CoopBattleTransition.Action.SCENE_READY?r.a.id():r.h.id(),"",1);
  set(bridge,"sharedBattleTransition",model);var a=CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.combat.ShipAPI.class,(m,x)->null);var c=CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.combat.ShipAPI.class,(m,x)->null);
  bridge.setCombatEntityMapper(ship->new CoopBattleEntityId(ship==a?r.a.id():r.c.id(),"same-member").wireKey());Set<Object> removed=Collections.newSetFromMap(new IdentityHashMap<>());
  var engine=CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.combat.CombatEngineAPI.class,(m,x)->switch(m){case "getShips"->List.of(a,c);case "removeEntity"->{removed.add(x[0]);yield null;}default->null;});
  var apply=CoopBattleBridge.class.getDeclaredMethod("applyQueuedCombatInputs",com.fs.starfarer.api.combat.CombatEngineAPI.class,long.class,String.class);apply.setAccessible(true);apply.invoke(bridge,engine,1L,id);
  assertTrue(removed.contains(c));assertFalse(removed.contains(a));
 }}
 @Test void replayedSoloDeclinesCannotAuthorizeTheSameEncounterTwice(){try(var r=new Rig()){
  assertTrue(r.h.co.offer("npc",r.a.id(),1,"enemy","Corvus"));for(End e:List.of(r.a,r.b,r.c))r.deliver(r.h,e);
  r.b.co.decide(r.invited(r.b),false);r.c.co.decide(r.invited(r.c),false);
  var replay=r.c.net.wire.get(0).m();r.deliver(r.b,r.h);r.deliver(r.c,r.h);assertEquals(1,r.h.solo);
  r.h.co.handle(replay);assertEquals(1,r.h.solo,"duplicate no-join cannot issue another solo/reward permit");
 }}
 @Test void duplicateFinalCommitDoesNotExecuteSettlementAgain(){try(var r=new Rig()){
  String id=r.invite();r.active(id);r.action(id,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);r.loss(id);r.action(id,r.b,CoopMessages.BattleTransitionAction.RETURN_READY);r.action(id,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);assertEquals(1,r.h.settled);
  r.action(id,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);assertEquals(1,r.h.settled,"a repeated control packet is not another settlement");
 }}
 @Test void anUnansweredInvitationCancelsPreparationWithoutDroppingTheSilentParticipant()throws Exception{try(var r=new Rig()){
  var b=new CoopBattleBridge(r.h.net,r.h.session,r.now::get,new coop.time.CoopSharedPauseCoordinator());r.h.session.recordSeedLock(123,"seed","fp");
  String id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);var model=new CoopBattleTransition(r.h.session.sessionId(),"st1."+id,id,r.h.id(),Set.of(r.a.id(),r.b.id(),r.c.id()),1);
  model.apply(CoopBattleTransition.Action.OFFER,r.h.id(),"",1);model.apply(CoopBattleTransition.Action.ACCEPT,r.a.id(),"",1);model.apply(CoopBattleTransition.Action.ACCEPT,r.b.id(),"",1);
  set(b,"sharedBattleTransition",model);set(b,"pendingPreEngageBattleId",id);set(b,"pendingPreEngageTargetId","npc");set(b,"pendingPreEngageAtMillis",1L);
  r.now.set(CoopBattleTransition.DEFAULT_JOIN_TIMEOUT_MILLIS+2);var expire=CoopBattleBridge.class.getDeclaredMethod("expirePendingPreEngageIfNeeded",long.class);expire.setAccessible(true);expire.invoke(b,r.now.get());
  assertEquals(Set.of(r.a.id(),r.b.id(),r.c.id()),model.participantPlayerIds(),"silence cannot authorize a smaller roster");
  assertEquals(Set.of(r.a.id(),r.b.id()),model.acceptedParticipantPlayerIds());
  assertEquals(CoopBattleTransition.Phase.ABORTED,model.phase());
  assertEquals("",get(b,"hostSoloDeclinedBattleId"));assertEquals("",get(b,"pendingPreEngageBattleId"));
  assertEquals("",get(b,"pendingPreEngageTargetId"));assertEquals(0,r.h.solo);
  assertEquals(3,r.h.net.wire.size());
  assertTrue(r.h.net.wire.stream().allMatch(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION
    &&CoopMessages.parseBattleTransition(w.m()).action()==CoopMessages.BattleTransitionAction.ABORT));
 }}
 @Test void allUnansweredInvitationsCancelWithoutReleasingTheHostSoloGate()throws Exception{try(var r=new Rig()){
  var b=new CoopBattleBridge(r.h.net,r.h.session,r.now::get,new coop.time.CoopSharedPauseCoordinator());r.h.session.recordSeedLock(123,"seed","fp");String id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);
  var model=new CoopBattleTransition(r.h.session.sessionId(),"st1."+id,id,r.h.id(),Set.of(r.a.id(),r.b.id(),r.c.id()),1);model.apply(CoopBattleTransition.Action.OFFER,r.h.id(),"",1);
  set(b,"sharedBattleTransition",model);set(b,"pendingPreEngageBattleId",id);set(b,"pendingPreEngageAtMillis",1L);r.now.set(CoopBattleTransition.DEFAULT_JOIN_TIMEOUT_MILLIS+2);
  var expire=CoopBattleBridge.class.getDeclaredMethod("expirePendingPreEngageIfNeeded",long.class);expire.setAccessible(true);expire.invoke(b,r.now.get());
  assertEquals(CoopBattleTransition.Phase.ABORTED,model.phase());
  assertEquals(Set.of(r.a.id(),r.b.id(),r.c.id()),model.participantPlayerIds());assertTrue(model.acceptedParticipantPlayerIds().isEmpty());
  assertEquals("",get(b,"hostSoloDeclinedBattleId"));assertEquals("",get(b,"pendingPreEngageBattleId"));
  assertEquals("",get(b,"pendingPreEngageTargetId"));assertEquals(0,r.h.solo);assertEquals(3,r.h.net.wire.size());
  assertTrue(r.h.net.wire.stream().allMatch(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION
    &&CoopMessages.parseBattleTransition(w.m()).action()==CoopMessages.BattleTransitionAction.ABORT));
 }}
 @Test void acceptedPlayersWhoFailSceneLoadingAreNotSilentlyTreatedAsDecliners()throws Exception{try(var r=new Rig()){
  var b=new CoopBattleBridge(r.h.net,r.h.session,r.now::get,new coop.time.CoopSharedPauseCoordinator());String id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);
  var model=new CoopBattleTransition(r.h.session.sessionId(),"st1."+id,id,r.h.id(),r.a.id(),1);model.apply(CoopBattleTransition.Action.OFFER,r.h.id(),"",1);model.apply(CoopBattleTransition.Action.ACCEPT,r.a.id(),"",1);model.apply(CoopBattleTransition.Action.START,r.h.id(),"",1);
  set(b,"sharedBattleTransition",model);set(b,"pendingPreEngageBattleId",id);set(b,"pendingPreEngageAtMillis",1L);r.now.set(100000);
  var expire=CoopBattleBridge.class.getDeclaredMethod("expirePendingPreEngageIfNeeded",long.class);expire.setAccessible(true);expire.invoke(b,r.now.get());
  assertEquals(Set.of(r.a.id()),model.participantPlayerIds());assertEquals(CoopBattleTransition.Phase.ABORTED,model.phase());assertEquals("",get(b,"hostSoloDeclinedBattleId"));
 }}
}
