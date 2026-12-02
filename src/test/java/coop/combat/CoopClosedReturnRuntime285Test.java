package coop.combat;

import coop.net.*;
import java.lang.reflect.Method;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatPause280Test.transition;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Finite functional scenarios through the published runtime handlers.
 * Actual room coordinator + Bridge FORWARD hooks + native endCombat readback.
 * ALLY_BATTLE_RESULT is deliberately delivered to the actual NetPump handler,
 * because Bridge.handle does not execute owner losses.
 */
class CoopClosedReturnRuntime285Test {
 static com.fs.starfarer.api.SettingsAPI originalSettings;
 @BeforeAll static void settings(){originalSettings=com.fs.starfarer.api.Global.getSettings();com.fs.starfarer.api.Global.setSettings(coop.testing.ApiProxies.whiteSettings());}
 @AfterAll static void restoreSettings(){com.fs.starfarer.api.Global.setSettings(originalSettings);}
 static Object invoke(Object object,String name,Class<?>[] types,Object... args)throws Exception {
  Method m=object.getClass().getDeclaredMethod(name,types);m.setAccessible(true);return m.invoke(object,args);
 }
 static final class Fleet implements CoopAllyLossApplier.PlayerFleetOps {
  final LinkedHashSet<String> members=new LinkedHashSet<>(List.of("lost","alive"));
  float hull=1,cr=1;int removed,hullWrites,crWrites,finishes;
  public List<String> memberIds(){return List.copyOf(members);}
  public String describe(String id){return id;}
  public float hullFraction(String id){return hull;}
  public float cr(String id){return cr;}
  public boolean remove(String id){removed++;return members.remove(id);}
  public boolean setHullFraction(String id,float value){hull=value;hullWrites++;return true;}
  public boolean setCr(String id,float value){cr=value;crWrites++;return true;}
  public void finish(){finishes++;}
 }
 static void installFleet(CoopNetPump pump,Fleet fleet)throws Exception {
  var m=CoopNetPump.class.getDeclaredMethod("installAllyFleetOpsForTest",java.util.function.Supplier.class);
  m.setAccessible(true);m.invoke(pump,(java.util.function.Supplier<CoopAllyLossApplier.PlayerFleetOps>)()->fleet);
 }
 static void loss(CoopNetPump pump,CoopMessages.Message message)throws Exception {
  invoke(pump,"handleAllyBattleResult",new Class<?>[]{CoopMessages.Message.class},message);
 }
 /** Drain only actually connected recipients; fixture Net records failed sends too. */
 static List<CoopMessages.Message> toB(CoopCombatPause280Test.DelegatedParty p,
                                     CoopNetPump pump,boolean applyLoss)throws Exception {
  var r=p.room;var messages=new ArrayList<CoopMessages.Message>();
  var rows=new ArrayList<>(r.h.net.wire);r.h.net.wire.clear();
  for(var w:rows){
   if(!r.h.net.connected.contains(w.to())||!w.to().equals(r.b.id()))continue;
   messages.add(w.m());
   if(w.m().type()==CoopMessages.Type.ALLY_BATTLE_RESULT){if(applyLoss)loss(pump,w.m());}
   else p.bridges.get(r.b).handle(w.m());
  }
  return messages;
 }
 static void relayB(CoopCombatPause280Test.DelegatedParty p){
  var rows=new ArrayList<>(p.room.b.net.wire);p.room.b.net.wire.clear();
  for(var w:rows)if(w.m().type()==CoopMessages.Type.BATTLE_TRANSITION)
   assertTrue(p.room.h.co.relayControl(w.m()));
 }
 static CoopMessages.Message finalLoss(CoopCombatPause280Test.DelegatedParty p,End owner){
  return CoopMessages.allyBattleResult(owner.session.sessionId(),1,p.room.now.get(),
    "shared:"+p.battle+":"+owner.id(),p.room.a.id(),
    new CoopAllyBattleOutcome(owner.id(),owner==p.room.b?List.of("lost"):List.of(),
       owner==p.room.b?List.of(new CoopAllyBattleOutcome.Survivor("alive",.5f,.4f)):List.of()))
    .withSenderId(p.room.a.id());
 }
 @TestFactory List<DynamicTest> expiredReplicaCanFinishOriginalNativeSceneAfterAuthorityHasGone(){
  var tests=new ArrayList<DynamicTest>();
  for(int count:new int[]{2,3})tests.add(DynamicTest.dynamicTest("closed return room="+(count+1),()->{
   String key=CoopNetStartupConfig.RECONNECT_GRACE_PROPERTY,old=System.getProperty(key);
   System.setProperty(key,"1");
   try(var p=new CoopCombatPause280Test.DelegatedParty(count)){
    var r=p.room;var b=p.bridges.get(r.b);var be=p.engines.get(r.b);
    set(b,"authorityReplicaEngine",be.api);
    var originalTransition=transition(b);String oldLease=r.b.session.peerSessionId();
    try(var pump=new CoopNetPump(r.b.net,r.b.session,r.now::get)){var fleet=new Fleet();installFleet(pump,fleet);

    // B misses every withdrawal and return packet, while A/C remain in the old battle.
    r.b.net.online=false;r.h.net.connected.remove(r.b.id());
    r.h.session.peerRegistry().markReconnecting(r.b.id());
    r.now.set(1001);r.h.co.tick(null);r.h.net.wire.clear();
    r.now.set(2001);r.h.co.tick(null);r.h.net.wire.clear();
    assertFalse(r.h.rewardPlayers.isEmpty());assertTrue(r.h.rewardPlayers.contains(r.b.id()));
    assertEquals(CoopBattleTransition.Phase.ACTIVE,originalTransition.phase());assertEquals(0,be.ended);

    // Seal original authority result and all original participant loss journals.
    assertTrue(r.h.co.relayControl(CoopMessages.battleTransition(r.h.session.sessionId(),1,
       r.now.get(),"st1."+p.battle,p.battle,CoopMessages.BattleTransitionAction.RETURN_BEGIN,
       "WIN","enemy","Corvus","npc").withSenderId(r.a.id())));
    assertTrue(r.h.co.relayControl(finalLoss(p,r.b)));
    if(count==3){assertTrue(r.h.co.relayControl(finalLoss(p,r.c)));
      r.action(p.battle,r.c,CoopMessages.BattleTransitionAction.RETURN_READY);}
    r.action(p.battle,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
    assertEquals(1,r.h.settled);r.h.net.wire.clear();
    r.a.co.localClosed();set(p.bridges.get(r.a),"localBattleActive",false);
    r.a.net.online=false;r.h.net.connected.remove(r.a.id());
    r.h.session.peerRegistry().markReconnecting(r.a.id());

    // Fresh B lease never reenters the battle or needs a live authority/baseline to exit it.
    r.b.net.online=true;String fresh=CoopMultiplayerLifecycle285Test.renew(r,r.b);
    assertNotEquals(oldLease,fresh);r.now.set(4001);r.h.co.tick(null);
    var first=toB(p,pump,false);
    assertTrue(first.stream().anyMatch(m->m.type()==CoopMessages.Type.DELEGATED_BATTLE
      &&CoopMessages.payload(m).optionalString("terminal","").equals("1")));
    var losses=first.stream().filter(m->m.type()==CoopMessages.Type.ALLY_BATTLE_RESULT).toList();
    assertEquals(1,losses.size());
    assertSame(originalTransition,transition(b));assertEquals(p.battle,transition(b).battleId());
    assertEquals(CoopBattleTransition.Phase.RETURNING,transition(b).phase());
    assertEquals(1,be.ended,"authenticated sealed RETURN_BEGIN asks original native engine to exit");
    assertEquals("WIN",get(b,"pendingOutcome"));

    // Native campaign callback boundary: avoid pretending the API double runs native UI.
    // We verified endCombat above; now invoke the actual campaign-ready method.
    set(b,"localBattleActive",false);
    invoke(b,"sendReturnReady",new Class<?>[]{String.class},"test observed native campaign return");
    relayB(p);var completed=toB(p,pump,true);
    assertEquals(CoopBattleTransition.Phase.CLOSED,transition(b).phase());
    assertFalse((boolean)get(b,"localBattleSharesTransition"));
    assertFalse(r.b.co.localReady(),"terminal replay must not readmit withdrawn B");
    assertEquals(1,r.h.settled,"host reward settlement stays once");

    // Actual Pump applies its authoritative original journal once; replay/new Pump uses receipt.
    for(var m:losses)loss(pump,m);
    for(var m:completed)if(m.type()==CoopMessages.Type.ALLY_BATTLE_RESULT)loss(pump,m);
    assertEquals(1,fleet.removed);assertEquals(1,fleet.hullWrites);assertEquals(1,fleet.crWrites);
    assertEquals(Set.of("alive"),fleet.members);assertEquals(.5f,fleet.hull);assertEquals(.4f,fleet.cr);
    assertEquals(Boolean.TRUE,r.saved.get("coop.appliedSharedLoss:shared:"+p.battle+":"+r.b.id()));
    // Duplicate terminal BEGIN must answer READY, without ending native engine twice.
    for(var m:first)if(m.type()==CoopMessages.Type.DELEGATED_BATTLE)b.handle(m);
    relayB(p);toB(p,pump,true);assertEquals(1,be.ended);assertEquals(1,r.h.settled);
    assertEquals(1,fleet.removed);assertEquals(1,fleet.finishes);
    try(var replacementPump=new CoopNetPump(r.b.net,r.b.session,r.now::get)){installFleet(replacementPump,fleet);
        for(var m:losses)loss(replacementPump,m);
        assertEquals(1,fleet.removed);assertEquals(1,fleet.finishes,"persistent receipt protects replacement Pump");
    }
    }
   }finally{if(old==null)System.clearProperty(key);else System.setProperty(key,old);}
  }));return tests;
 }
}
