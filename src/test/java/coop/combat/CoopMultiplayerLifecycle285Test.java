package coop.combat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import coop.net.*;
import coop.session.*;
import org.junit.jupiter.api.*;
import java.util.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Finite business scenarios through the actual room coordinator, relay and battle bridge. */
class CoopMultiplayerLifecycle285Test {
 static String enter(Rig r,int players){
  if(players==3){r.h.session.peerRegistry().remove(r.c.id());r.h.net.connected.remove(r.c.id());}
  assertTrue(r.h.co.offer("npc",r.a.id(),1,"enemy","Corvus"));r.deliver(r.h,r.a);r.deliver(r.h,r.b);if(players==4)r.deliver(r.h,r.c);
  r.b.co.decide(r.invited(r.b),true);r.deliver(r.b,r.h);if(players==4){r.c.co.decide(r.invited(r.c),true);r.deliver(r.c,r.h);}
  r.deliver(r.h,r.a);r.deliver(r.h,r.b);if(players==4)r.deliver(r.h,r.c);
  String id=r.a.co.binding().battleId();r.action(id,r.b,CoopMessages.BattleTransitionAction.ACCEPT);if(players==4)r.action(id,r.c,CoopMessages.BattleTransitionAction.ACCEPT);
  r.action(id,r.a,CoopMessages.BattleTransitionAction.START);r.action(id,r.b,CoopMessages.BattleTransitionAction.SCENE_READY);if(players==4)r.action(id,r.c,CoopMessages.BattleTransitionAction.SCENE_READY);r.action(id,r.a,CoopMessages.BattleTransitionAction.COMMIT);
  r.h.net.wire.clear();return id;
 }
 static void health(Rig r,long at){r.now.set(at);r.h.co.tick(null);r.deliver(r.h,r.a);r.deliver(r.h,r.b);r.deliver(r.h,r.c);}
 static void own(CoopBattleBridge bridge,CombatEngineAPI engine,String player)throws Exception{var method=CoopBattleBridge.class.getDeclaredMethod("rememberCommittedScene",CombatEngineAPI.class,String.class);method.setAccessible(true);method.invoke(bridge,engine,player);}
 static String renew(Rig r,End e){r.h.session.peerRegistry().markReconnecting(e.id());r.h.session.hostAcceptGuest(new CoopPlayerInfo(e.id(),"G"),3);r.h.session.hostAcceptHandshakeForPeer(e.id());r.h.session.peerRegistry().recordSeedLock(e.id(),123,"seed","fp");String lease=r.h.session.peerRegistry().find(e.id()).orElseThrow().peerSessionId();e.session.guestAcceptHandshake(r.h.session.sessionId(),lease);e.session.recordSeedLock(123,"seed","fp");r.h.net.connected.add(e.id());return lease;}
 static void loss(Rig r,String id,End owner){assertTrue(r.h.co.relayControl(CoopMessages.allyBattleResult(r.h.session.sessionId(),1,r.now.get(),"shared:"+id+":"+owner.id(),r.a.id(),new CoopAllyBattleOutcome(owner.id(),List.of(),List.of())).withSenderId(r.a.id())));}

 @Test void rotatingEitherPursuitLeaseDoesNotRestartTheOtherBattle() {
  try (var r = new Rig()) {
   String first = r.invite("npc");
   r.active(first);
   r.action(first, r.a, CoopMessages.BattleTransitionAction.RETURN_BEGIN);
   loss(r, first, r.b);
   r.action(first, r.b, CoopMessages.BattleTransitionAction.RETURN_READY);
   r.action(first, r.a, CoopMessages.BattleTransitionAction.RETURN_COMMIT);
   r.a.co.localClosed();
   r.b.co.localClosed();
   assertTrue(r.a.co.requestPursuit());
   r.deliver(r.a, r.h);
   health(r, 1001);
   var pursuit = r.a.co.binding();
   assertNotEquals(first, pursuit.battleId());
   assertEquals(Set.of(r.a.id(), r.b.id()), pursuit.players());
   r.active(pursuit.battleId());

   r.h.originalPersonal="other-npc";r.h.missionActor=r.c.id();
   r.c.protectedTarget = "other-npc";
   r.c.requestedPatrolSeq = 2;
   assertTrue(r.h.co.offerPersonalEncounter("other-npc", r.c.id(), 2, "independent", "Magec"));
   r.deliver(r.h, r.c);
   var independent = r.c.co.binding();
   assertNotNull(independent);
   r.action(independent.battleId(), r.c, CoopMessages.BattleTransitionAction.START);
   r.action(independent.battleId(), r.c, CoopMessages.BattleTransitionAction.COMMIT);
   assertTrue(r.h.co.engaged(r.c.id()));

   var peerRecovery = new CoopPeerRecoveryRuntime(60_000);
   var sid = r.h.session.sessionId();
   var membership = r.h.session.peerRegistry();
   var recoveryContext = new CoopPeerRecoveryRuntime.Context(true, true, r.a.id(), sid);
   var secondaryWindow = peerRecovery.disconnected(recoveryContext, r.b.id(),
       id -> membership.find(id).orElse(null), 2001, 12);
   assertNotNull(secondaryWindow);
   String priorReplicaLease = r.b.session.peerSessionId();
   r.b.net.online = false;
   r.h.net.connected.remove(r.b.id());
   membership.markReconnecting(r.b.id());
   health(r, 2001);
   assertFalse(r.a.co.replicaLeases().containsKey(r.b.id()));
   assertTrue(r.a.co.localReady());
   assertSame(independent, r.c.co.binding());
   assertTrue(peerRecovery.provesTail(recoveryContext, sid, r.b.id(), 12,
       id -> membership.find(id).orElse(null), r.now::get));
   assertFalse(peerRecovery.provesTail(recoveryContext, sid, r.b.id(), 13,
       id -> membership.find(id).orElse(null), r.now::get));

   String replicaLease = renew(r, r.b);
   r.b.net.online = true;
   assertNotEquals(priorReplicaLease, replicaLease);
   assertEquals(secondaryWindow, peerRecovery.registry()
       .completeResumeWithRotatedLease(r.b.id(), sid, priorReplicaLease, replicaLease, 3001).orElseThrow());
   health(r, 3001);
   assertEquals(pursuit.battleId(), r.a.co.binding().battleId());
   assertEquals(r.a.co.binding(), r.b.co.binding());
   assertTrue(r.b.co.localReady());
   assertTrue(r.h.co.engaged(r.c.id()));

   String priorAuthorityLease = r.a.session.peerSessionId();
   r.a.net.online = false;
   r.h.net.connected.remove(r.a.id());
   membership.markReconnecting(r.a.id());
   health(r, 4001);
   assertFalse(r.b.co.localReady(), "the replica waits for the original authority");
   assertSame(independent, r.c.co.binding());
   assertTrue(r.h.co.engaged(r.c.id()));
   r.action(independent.battleId(), r.c, CoopMessages.BattleTransitionAction.RETURN_BEGIN);
   r.action(independent.battleId(), r.c, CoopMessages.BattleTransitionAction.RETURN_COMMIT);
   assertEquals(1,r.h.settled);
   r.originalResult(independent,"WIN");
   assertEquals(2, r.h.settled, "the separate battle can settle during the pursuit outage");
   assertTrue(r.h.co.engaged(r.b.id()));
   assertFalse(r.h.co.engaged(r.c.id()));

   String authorityLease = renew(r, r.a);
   r.a.net.online = true;
   health(r, 5001);
   assertNotEquals(priorAuthorityLease, authorityLease);
   assertEquals(pursuit.battleId(), r.b.co.binding().battleId());
   assertEquals(pursuit.players(), r.b.co.binding().players());
   assertEquals(Map.of(r.a.id(), authorityLease, r.b.id(), replicaLease), r.b.co.binding().leases());
   assertEquals(r.a.co.binding(), r.b.co.binding());
   assertTrue(r.b.co.localReady());
   assertTrue(r.a.co.localReady());
   assertEquals(independent.leases().get(r.c.id()), r.c.session.peerSessionId());
   for (String lease : List.of(priorReplicaLease, replicaLease)) {
    var input = new CoopCombatInputCommand(sid, pursuit.battleId(), r.b.id(), lease, 1, 1,
        new CoopBattleEntityId(r.b.id(), "deployed-ship").wireKey(), 0, 0, 0, 1, -1, false, false, "");
    var packet = CoopMessages.datagram(sid, r.b.id(), CoopMessages.Type.COMBAT_INPUT, 1, 1, input.encodeBody());
    assertTrue(r.h.co.relayDatagram(r.b.id(), CoopMessages.parseDatagram(packet)));
    assertEquals(lease.equals(replicaLease) ? 1 : 0, r.h.net.udp.size());
   }
   assertEquals(r.a.id(), r.h.net.udp.get(0).to());
   r.action(pursuit.battleId(), r.a, CoopMessages.BattleTransitionAction.RETURN_BEGIN);
   loss(r, pursuit.battleId(), r.b);
   r.action(pursuit.battleId(), r.b, CoopMessages.BattleTransitionAction.RETURN_READY);
   r.action(pursuit.battleId(), r.a, CoopMessages.BattleTransitionAction.RETURN_COMMIT);
   assertEquals(3, r.h.settled);
  }
 }

 @TestFactory List<DynamicTest> replicaReconnectKeepsOtherPlayersAndSameSceneThenReturnsAndPursues(){var tests=new ArrayList<DynamicTest>();for(int n:new int[]{3,4})tests.add(DynamicTest.dynamicTest("room="+n,()->{try(var r=new Rig()){
  String battle=enter(r,n);var original=r.a.co.binding();String old=r.b.session.peerSessionId();r.h.session.peerRegistry().markReconnecting(r.b.id());r.h.net.connected.remove(r.b.id());health(r,1001);
  assertFalse(r.a.co.faulted());assertEquals(original.authority(),r.a.co.binding().authority());assertFalse(r.a.co.replicaLeases().containsKey(r.b.id()));if(n==4)assertEquals(r.c.session.peerSessionId(),r.a.co.replicaLeases().get(r.c.id()));
  String lease=renew(r,r.b);assertNotEquals(old,lease);health(r,2001);
  assertEquals(battle,r.a.co.binding().battleId());assertEquals(original.players(),r.a.co.binding().players());assertEquals(lease,r.a.co.replicaLeases().get(r.b.id()));assertEquals(r.a.co.binding(),r.b.co.binding());assertTrue(r.b.co.localReady());
  var input=new CoopCombatInputCommand(r.h.session.sessionId(),battle,r.b.id(),old,1,1,new CoopBattleEntityId(r.b.id(),"ship").wireKey(),0,0,0,0,-1,false,false,"");
  r.h.co.relayDatagram(r.b.id(),CoopMessages.parseDatagram(CoopMessages.datagram("s","b",CoopMessages.Type.COMBAT_INPUT,1,1,input.encodeBody())));assertTrue(r.h.net.udp.isEmpty(),"old lease cannot route input");
  r.action(battle,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);loss(r,battle,r.b);if(n==4)loss(r,battle,r.c);
  if(n==4)r.action(battle,r.c,CoopMessages.BattleTransitionAction.RETURN_READY);r.action(battle,r.b,CoopMessages.BattleTransitionAction.RETURN_READY);r.action(battle,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);assertEquals(1,r.h.settled);
  r.a.co.localClosed();r.b.co.localClosed();if(n==4)r.c.co.localClosed();assertTrue(r.a.co.requestPursuit());r.deliver(r.a,r.h);health(r,3001);
  assertNotEquals(battle,r.a.co.binding().battleId());assertEquals(original.players(),r.a.co.binding().players());assertEquals(lease,r.a.co.binding().leases().get(r.b.id()));assertEquals(r.a.co.binding(),r.b.co.binding());assertFalse(r.a.co.faulted());
 }}));return tests;}
 @TestFactory List<DynamicTest> authorityUpstreamLossOwnsReleasablePauseAndRetainsNativeAndStreamIdentity(){var tests=new ArrayList<DynamicTest>();for(int n:new int[]{3,4})for(boolean prior:new boolean[]{false,true})tests.add(DynamicTest.dynamicTest("room="+n+" priorPause="+prior,()->{try(var r=new Rig()){
  String battle=enter(r,n);var bridge=bridge(r.a,r.now);set(bridge,"manualCombatPause",prior);set(bridge,"combatAuthorityCaptureBattleId",battle);set(bridge,"combatAuthorityTick",1234L);
  var sender=new CoopCombatEntityStream.Sender(r.a.session.sessionId(),battle,r.a.id());set(bridge,"entityStreamSender",sender);var gate=new CoopCombatInputRecovery285Test.GateRig(1);set(bridge,"syncServer",gate.server);
  boolean[] paused={prior};var engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "isInCampaign"->true;case "isPaused"->paused[0];case "setPaused"->{paused[0]=(boolean)a[0];yield null;}default->null;});
  own(bridge,engine,r.a.id());r.a.net.online=false;r.h.net.connected.remove(r.a.id());r.h.session.peerRegistry().markReconnecting(r.a.id());bridge.onCombatFrame(engine,1001);health(r,1001);
  assertTrue(paused[0]);assertFalse(r.a.co.faulted());assertFalse(r.b.co.localReady());assertSame(sender,get(bridge,"entityStreamSender"));assertSame(gate.server,get(bridge,"syncServer"));assertEquals(1234L,get(bridge,"combatAuthorityTick"));
  r.a.net.online=true;renew(r,r.a);health(r,2001);var hold=CoopBattleBridge.class.getDeclaredMethod("maintainDelegatedReconnectHold",CombatEngineAPI.class);hold.setAccessible(true);assertFalse((boolean)hold.invoke(bridge,engine));assertEquals(prior,paused[0]);assertSame(sender,get(bridge,"entityStreamSender"));assertSame(gate.server,get(bridge,"syncServer"));assertEquals(1234L,get(bridge,"combatAuthorityTick"));assertEquals(prior,get(bridge,"manualCombatPause"));gate.close();
 }}));return tests;}
 @Test void finiteConfiguredGraceExpiresOnlyMissingReplicaAndKeepsCommittedRewardRights()throws Exception{String key=CoopNetStartupConfig.RECONNECT_GRACE_PROPERTY,old=System.getProperty(key);System.setProperty(key,"2");try(var r=new Rig()){
  String battle=enter(r,4);r.h.net.connected.remove(r.b.id());r.h.session.peerRegistry().markReconnecting(r.b.id());health(r,1001);health(r,2001);assertFalse(r.a.co.faulted());health(r,3001);assertFalse(r.a.co.faulted());assertFalse(r.a.co.replicaLeases().containsKey(r.b.id()));assertTrue(r.h.rewardPlayers.contains(r.b.id()));
  r.action(battle,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);loss(r,battle,r.b);loss(r,battle,r.c);r.action(battle,r.c,CoopMessages.BattleTransitionAction.RETURN_READY);r.action(battle,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);assertEquals(1,r.h.settled);
  renew(r,r.b);health(r,4001);assertFalse(r.a.co.replicaLeases().containsKey(r.b.id()),"expired replica cannot reenter native scene");
 }finally{if(old==null)System.clearProperty(key);else System.setProperty(key,old);}}
 @Test void expiredAuthorityNeverPromotesAnotherPlayer(){String key=CoopNetStartupConfig.RECONNECT_GRACE_PROPERTY,old=System.getProperty(key);System.setProperty(key,"0");try(var r=new Rig()){enter(r,4);r.h.net.connected.remove(r.a.id());r.h.session.peerRegistry().markReconnecting(r.a.id());health(r,1001);assertTrue(r.b.co.faulted());assertEquals(r.a.id(),r.b.co.binding().authority());assertEquals(0,r.h.settled);}finally{if(old==null)System.clearProperty(key);else System.setProperty(key,old);}}
 @TestFactory List<DynamicTest> expiredReplicaCannotBlockSurvivingOrAuthorityOnlyPursuit(){var tests=new ArrayList<DynamicTest>();for(int n:new int[]{3,4})tests.add(DynamicTest.dynamicTest("pursuit room="+n,()->{String key=CoopNetStartupConfig.RECONNECT_GRACE_PROPERTY,old=System.getProperty(key);System.setProperty(key,"1");try(var r=new Rig()){
  String battle=enter(r,n);r.h.net.connected.remove(r.b.id());r.h.session.peerRegistry().markReconnecting(r.b.id());health(r,1001);health(r,2001);
  r.action(battle,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);loss(r,battle,r.b);if(n==4){loss(r,battle,r.c);r.action(battle,r.c,CoopMessages.BattleTransitionAction.RETURN_READY);}r.action(battle,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);assertEquals(1,r.h.settled);
  r.a.co.localClosed();if(n==4)r.c.co.localClosed();assertTrue(r.a.co.requestPursuit());r.deliver(r.a,r.h);health(r,3001);String next=r.a.co.binding().battleId();assertNotEquals(battle,next);assertEquals(n-2,r.a.co.binding().players().size());assertFalse(r.a.co.binding().players().contains(r.b.id()));assertEquals(r.a.id(),r.a.co.binding().authority());assertEquals(r.a.co.binding().players(),r.h.rewardPlayers);
  if(n==4)r.action(next,r.c,CoopMessages.BattleTransitionAction.ACCEPT);r.action(next,r.a,CoopMessages.BattleTransitionAction.START);if(n==4)r.action(next,r.c,CoopMessages.BattleTransitionAction.SCENE_READY);r.action(next,r.a,CoopMessages.BattleTransitionAction.COMMIT);r.action(next,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);if(n==4){loss(r,next,r.c);r.action(next,r.c,CoopMessages.BattleTransitionAction.RETURN_READY);}r.action(next,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);assertEquals(2,r.h.settled);
 }finally{if(old==null)System.clearProperty(key);else System.setProperty(key,old);}}));return tests;}
 @Test void completedAuthorityCanRenewThenRequestPursuitWithoutInvalidatingSettlement(){try(var r=new Rig()){
  String battle=enter(r,3);r.action(battle,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);loss(r,battle,r.b);r.action(battle,r.b,CoopMessages.BattleTransitionAction.RETURN_READY);r.action(battle,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);r.a.co.localClosed();r.b.co.localClosed();String lease=renew(r,r.a);assertTrue(r.a.co.requestPursuit());r.deliver(r.a,r.h);health(r,1001);assertNotEquals(battle,r.a.co.binding().battleId());assertEquals(lease,r.a.co.binding().leases().get(r.a.id()));assertFalse(r.a.co.faulted());assertEquals(1,r.h.settled);
 }}
 @Test void deadlineCannotBeBypassedByAlreadyReadyFreshHandshake(){String key=CoopNetStartupConfig.RECONNECT_GRACE_PROPERTY,old=System.getProperty(key);System.setProperty(key,"2");try(var r=new Rig()){
  enter(r,4);r.h.net.connected.remove(r.b.id());r.h.session.peerRegistry().markReconnecting(r.b.id());health(r,1001);renew(r,r.b);health(r,3001);assertFalse(r.a.co.replicaLeases().containsKey(r.b.id()));assertFalse(r.a.co.faulted());
 }finally{if(old==null)System.clearProperty(key);else System.setProperty(key,old);}}

 @Test void reconnectHoldConsumesNativePauseBeforeCoreAndOnlyOriginalAuthorityChangesIntent()throws Exception{try(var r=new Rig()){
  enter(r,3);var a=bridge(r.a,r.now);var b=bridge(r.b,r.now);var ae=new CoopCombatPause280Test.Engine();var be=new CoopCombatPause280Test.Engine();own(a,ae.api,r.a.id());own(b,be.api,r.b.id());r.a.net.online=false;r.b.net.online=false;
  for(var pair:List.of(Map.entry(a,ae),Map.entry(b,be))){var consumed=new java.util.concurrent.atomic.AtomicBoolean();pair.getKey().captureCombatInputEvents(pair.getValue().api,List.of(CoopCombatPause280Test.key(false,consumed)));if(!consumed.get())pair.getValue().paused=!pair.getValue().paused;assertTrue(consumed.get());assertTrue(pair.getValue().paused,"pre-core callback must own the disconnected-scene hold");}
  assertEquals(true,get(a,"manualCombatPause"));assertEquals(false,get(b,"manualCombatPause"));r.a.net.online=true;var hold=CoopBattleBridge.class.getDeclaredMethod("maintainDelegatedReconnectHold",CombatEngineAPI.class);hold.setAccessible(true);hold.invoke(a,ae.api);assertTrue(ae.paused,"authority's manual intent survives release");
 }}

 @Test void newReplicaLeaseMustCompleteSealedReturnBeforeInheritedConfiguration(){try(var r=new Rig()){
  String battle=enter(r,3);r.action(battle,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);loss(r,battle,r.b);r.action(battle,r.b,CoopMessages.BattleTransitionAction.RETURN_READY);r.action(battle,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);r.a.co.localClosed();r.h.net.wire.clear();renew(r,r.b);assertTrue(r.a.co.requestPursuit());r.deliver(r.a,r.h);health(r,1001);assertEquals(battle,r.a.co.binding().battleId(),"new lease has not confirmed its old native scene return");
  r.action(battle,r.b,CoopMessages.BattleTransitionAction.RETURN_READY);r.b.co.localClosed();health(r,2001);assertNotEquals(battle,r.a.co.binding().battleId());assertEquals(r.a.co.binding(),r.b.co.binding());
 }}
 @Test void pursuitWaitUsesHostsSealedGraceInsteadOfFixedSixtySecondFault(){String key=CoopNetStartupConfig.RECONNECT_GRACE_PROPERTY,old=System.getProperty(key);System.setProperty(key,"120");try(var r=new Rig()){
  String battle=enter(r,3);r.h.net.connected.remove(r.b.id());r.h.session.peerRegistry().markReconnecting(r.b.id());health(r,1001);r.action(battle,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);assertTrue(r.a.co.requestPursuit());r.deliver(r.a,r.h);r.deliver(r.h,r.a);r.now.set(62001);r.a.co.tick(null);assertFalse(r.a.co.faulted());assertTrue(r.a.co.pursuitPending());assertEquals(r.a.id(),r.a.co.binding().authority());
 }finally{if(old==null)System.clearProperty(key);else System.setProperty(key,old);}}

 @Test void foreignNativeCallbackCannotAcquireHoldOrClearOriginalSceneState()throws Exception{try(var r=new Rig()){
  enter(r,3);var bridge=bridge(r.a,r.now);var owned=new CoopCombatPause280Test.Engine();var other=new CoopCombatPause280Test.Engine();own(bridge,owned.api,r.a.id());var sender=new CoopCombatEntityStream.Sender(r.a.session.sessionId(),r.a.co.binding().battleId(),r.a.id());set(bridge,"entityStreamSender",sender);r.a.net.online=false;bridge.captureCombatInputEvents(owned.api,List.of());assertTrue(owned.paused);Object marker=get(bridge,"delegatedReconnectEngine");bridge.captureCombatInputEvents(other.api,List.of());bridge.onCombatFrame(other.api,1001);assertFalse(other.paused);assertSame(marker,get(bridge,"delegatedReconnectEngine"));assertSame(sender,get(bridge,"entityStreamSender"));
 }}

 @Test void rejectedTerminalCommitQueueKeepsCurrentLeaseEligibleForPeriodicReplay(){String key=CoopNetStartupConfig.RECONNECT_GRACE_PROPERTY,old=System.getProperty(key);System.setProperty(key,"1");try(var r=new Rig()){
  final boolean[] reject={false};var net=new Net(CoopConnectionRole.HOST,r.h.id()){
   public boolean sendToPeerIfConnected(String to,CoopMessages.Message message){if(reject[0]&&message.type()==CoopMessages.Type.DELEGATED_BATTLE){var body=CoopMessages.payload(message);if(body.optionalString("action","").equals("FORWARD")&&body.optionalString("type","").equals("BATTLE_TRANSITION")){var raw=new CoopMessages.Message(CoopMessages.Type.BATTLE_TRANSITION,message.sessionId(),1,1,body.requiredString("payload"));if(CoopMessages.parseBattleTransition(raw).action()==CoopMessages.BattleTransitionAction.RETURN_COMMIT)return false;}}return super.sendToPeerIfConnected(to,message);}
  };net.connected.addAll(r.h.net.connected);r.h.net=net;r.h.co=new CoopDelegatedBattleCoordinator(net,r.h.session,r.now::get,r.h);
  String battle=enter(r,3);r.h.net.connected.remove(r.b.id());r.h.session.peerRegistry().markReconnecting(r.b.id());health(r,1001);health(r,2001);r.action(battle,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);loss(r,battle,r.b);r.action(battle,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);r.h.net.wire.clear();renew(r,r.b);reject[0]=true;r.action(battle,r.b,CoopMessages.BattleTransitionAction.RETURN_READY);r.h.net.wire.clear();r.now.set(4001);r.h.co.tick(null);assertTrue(r.h.net.wire.stream().anyMatch(w->w.to().equals(r.b.id())&&w.m().type()==CoopMessages.Type.DELEGATED_BATTLE&&CoopMessages.payload(w.m()).optionalString("terminal","").equals("1")),"a rejected COMMIT cannot permanently suppress original-scene recovery");
  reject[0]=false;r.action(battle,r.b,CoopMessages.BattleTransitionAction.RETURN_READY);r.h.net.wire.clear();r.now.set(7001);r.h.co.tick(null);// A roster refresh to the authority is independent of terminal replay for B.
  for(var packet:r.h.net.wire) {
   assertEquals(r.a.id(),packet.to());
   assertEquals(CoopMessages.Type.DELEGATED_BATTLE,packet.m().type());
   assertEquals("LEASES",CoopMessages.payload(packet.m()).requiredString("action"));
  }
  assertTrue(r.h.net.wire.stream().noneMatch(w->w.to().equals(r.b.id())),
          "successfully queued sealed completion ends periodic replay for that lease");
 }finally{if(old==null)System.clearProperty(key);else System.setProperty(key,old);}}

}
