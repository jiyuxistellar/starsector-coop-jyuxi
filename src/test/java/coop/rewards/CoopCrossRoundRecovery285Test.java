package coop.rewards;

import coop.combat.CoopBattleEntityId;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.net.*;
import coop.rewards.CoopRewardJson.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static coop.rewards.CoopD11AHRewardAuthorityTest.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Actual reward producer/host handlers, finite 3/4 room scopes.
 * Old owner recovery keeps its original permit while current pursuit loot uses its own roster.
 */
class CoopCrossRoundRecovery285Test {
 static String readyPermit(Party p,String round,Set<String> players){
  p.host.use();String id=p.host.rewards.authorizeSharedBattle("npc",p.a.id(),players,round);
  p.host.rewards.sealBattleParticipants(id,players);p.host.rewards.commitBattleSettlement(id);
  p.deliver(p.host,p.a);p.deliver(p.host,p.b);p.deliver(p.host,p.c);return id;
 }
 static ObjectValue payload(CoopMessages.Message message){return new ObjectValue(CoopMessages.payload(message).requiredString("body"));}
 static Set<String> players(ObjectValue pool){return CoopRewardCampaignLedger.strings(pool.getJSONArray("players"));}
 @SuppressWarnings("unchecked") static List<ObjectValue> pools(End e){
  return ((Map<String,String>)e.world.saved.getOrDefault(CoopSharedRewardService.ROOT,Map.of()))
    .values().stream().map(ObjectValue::new).toList();
 }
 static List<CoopMessages.Message> messages(End from,String action){
  return from.net.queue.stream().map(Wire::message)
    .filter(m->payload(m).getString("action").equals(action)).toList();
 }
 @TestFactory List<DynamicTest> priorOwnerRepairIsSeparateFromSurvivingPursuitLoot(){
  var cases=new ArrayList<DynamicTest>();
  for(int mode:new int[]{3,4,40})cases.add(DynamicTest.dynamicTest(
    "cross-round room="+(mode==3?3:4)+" survivors="+(mode==4?"A,C":"A"),()->{
   var oldFactory=Global.getFactory();var oldSettings=Global.getSettings();try(var p=new Party()){
    // A room host plus 2/3 delegated participants; unrelated C is excluded in room3.
    if(mode==3)p.host.session.peerRegistry().remove(p.c.id());
    Set<String> first=mode==3?Set.of(p.a.id(),p.b.id()):Set.of(p.a.id(),p.b.id(),p.c.id());
    Set<String> next=mode==4?Set.of(p.a.id(),p.c.id()):Set.of(p.a.id());
    String oldPermit=readyPermit(p,"round-old",first);p.host.use();p.host.rewards.setLossRelay(m->true);
    p.a.use();var battle=Coop274RecoverySettlementTest.battle();var oldB=ship();
    p.a.rewards.bindRecoveryEncounter(battle,"round-old",first,oldPermit);
    p.a.rewards.observeRecoveryParticipant(battle,"round-old",new CoopBattleEntityId(p.b.id(),oldB.getId()).wireKey(),
      Coop274RecoverySettlementTest.ship(oldB,new boolean[]{true}));
    p.a.rewards.finishRecoveryRound(battle);p.a.rewards.tick();
    // Feed actual old LOSS_OFFER to host before a recovery OFFER can prove this destroyed hull.
    var oldLosses=messages(p.a,"LOSS_OFFER");assertFalse(oldLosses.isEmpty());
    p.host.use();for(var m:oldLosses)p.host.rewards.handle(m);p.a.net.queue.clear();p.host.net.queue.clear();

    String currentPermit=readyPermit(p,"round-new",next);p.a.use();
    // Proposed overload is explicit, preserving old default changed-roster rejection.
    p.a.rewards.bindRecoveryEncounter(battle,"round-new",next,currentPermit,true);
    assertEquals(next,p.a.rewards.boundRecoveryPlayers(battle));
    assertEquals(currentPermit,p.a.rewards.boundRecoveryPermit(battle));
    assertTrue(p.a.rewards.tacticalRecoveryCandidates(battle).contains(oldB));
    var nativeCalls=new AtomicInteger();var cleanupCalls=new AtomicInteger();var baseEnemy=ship();
    var enemy=(FleetMemberAPI)java.lang.reflect.Proxy.newProxyInstance(FleetMemberAPI.class.getClassLoader(),new Class[]{FleetMemberAPI.class},(proxy,method,args)->{if(method.getDeclaringClass()==Object.class)return switch(method.getName()){case "equals"->proxy==args[0];case "hashCode"->System.identityHashCode(proxy);default->"new-enemy";};if(method.getName().equals("getId"))return "new-enemy";return method.invoke(baseEnemy,args);});
    Runnable capture=()->p.a.rewards.inNativeEncounter(battle,currentPermit,()->p.a.rewards.captureShips(List.of(oldB,enemy),selected->{nativeCalls.incrementAndGet();assertEquals(2,selected.size());p.a.world.ships.addAll(selected);},next,cleanupCalls::incrementAndGet));
    @SuppressWarnings("unchecked") var localPools=(Map<String,String>)p.a.world.saved.computeIfAbsent(CoopSharedRewardService.ROOT,k->new LinkedHashMap<String,String>());
    for(int i=0;i<255;i++)localPools.put("capacity-"+i,new ObjectValue().put("authority","foreign").put("escrow","READY").toString());
    assertThrows(IllegalStateException.class,capture::run);assertEquals(255,localPools.size());assertEquals(0,nativeCalls.get());localPools.clear();
    @SuppressWarnings("unchecked") var localPermits=(Map<String,String>)p.a.world.saved.get(CoopRewardCampaignLedger.PERMITS);String currentRaw=localPermits.remove(currentPermit);
    assertThrows(IllegalArgumentException.class,capture::run);assertTrue(localPools.isEmpty(),"a failed second-scope preflight cannot strand the first scope's escrow");assertEquals(0,nativeCalls.get());localPermits.put(currentPermit,currentRaw);
    capture.run();
    assertEquals(1,nativeCalls.get());assertEquals(1,cleanupCalls.get());assertTrue(p.a.world.ships.isEmpty());
    var producedRepair=messages(p.a,"OFFER").stream().map(CoopCrossRoundRecovery285Test::payload)
      .map(b->b.getJSONObject("pool")).filter(b->b.getString("permit").equals(oldPermit)).findFirst().orElseThrow();
    assertEquals(first,players(producedRepair));var item=producedRepair.getJSONArray("items").getJSONObject(0);
    assertEquals(p.b.id(),item.getString("fixedOwner"));assertEquals("round-old",item.getString("recoveryOrigin"));
    assertEquals(oldPermit,item.getString("recoveryPermit"));
    assertEquals("shared:round-old:"+p.b.id(),item.getString("requiredLossLedger"));

    // Current cargo/XP retains only the actual new round; B has no new entitlement.
    var stock=new ArrayList<>(List.of(stack("supplies",20)));
    p.a.rewards.inNativeEncounter(battle,currentPermit,()->p.a.rewards.captureCargo(loot(stock),()->{},next));
    p.a.rewards.captureBattleExperience("same-native-encounter",currentPermit,next,120);
    var reports=messages(p.a,"XP_REPORT");assertEquals(1,reports.size());
    assertEquals(next,players(payload(reports.get(0))));
    var offers=messages(p.a,"OFFER");assertEquals(3,offers.size());
    p.host.use();for(var m:offers)p.host.rewards.handle(m);for(var m:reports)p.host.rewards.handle(m);
    var accepted=pools(p.host);assertEquals(3,accepted.size());
    var repair=accepted.stream().filter(b->b.getString("permit").equals(oldPermit)).findFirst().orElseThrow();
    var cargo=accepted.stream().filter(b->b.getString("permit").equals(currentPermit)&&b.getJSONArray("items").getJSONObject(0).getString("kind").equals("CARGO")).findFirst().orElseThrow();
    assertEquals(first,players(repair));assertEquals(next,players(cargo));assertFalse(players(cargo).contains(p.b.id()));
    assertFalse(players(cargo).contains(p.host.id()));assertFalse(repair.getBoolean("resolved"));
    // Owner repair has automatic no-choice claims for A/C; only B must decide, never cargo rolls.
    p.deliver(p.host,p.b);p.b.use();p.b.rewards.submitChoice(repair.getString("id"),Set.of("ship-"+oldB.getId()));
    p.deliver(p.b,p.host);p.host.use();var resolved=pools(p.host).stream()
      .filter(b->b.getString("id").equals(repair.getString("id"))).findFirst().orElseThrow();
    assertTrue(resolved.getBoolean("resolved"));var award=resolved.getJSONArray("awards").getJSONObject(0);
    assertEquals(p.b.id(),award.getString("winner"));assertFalse(award.getJSONObject("rolls").keys().hasNext());
    p.b.world.saved.put("coop.appliedSharedLoss:shared:round-old:"+p.b.id(),Boolean.TRUE);p.b.rewards.setLossReady(id->Boolean.TRUE.equals(p.b.world.saved.get("coop.appliedSharedLoss:"+id)));
    Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createFleetMember")?ship():null));Global.setSettings(api(SettingsAPI.class,(m,a)->switch(m){case "createEmptyVariant"->oldB.getVariant();case "getHullSpec"->oldB.getHullSpec();case "getColor"->java.awt.Color.WHITE;default->null;}));
    var states=p.host.net.queue.stream().filter(w->w.to().equals(p.b.id())).map(Wire::message).toList();p.deliver(p.host,p.b);assertEquals(1,p.b.world.ships.size(),"original owner's old-round hull is actually delivered");p.b.use();for(var message:states)p.b.rewards.handle(message);assertEquals(1,p.b.world.ships.size(),"duplicate owner state cannot clone the restored hull");
    // Retry same original recovery must not replay native callback or make a third pool.
    p.a.use();p.a.rewards.inNativeEncounter(battle,currentPermit,()->
      p.a.rewards.captureShips(List.of(oldB),s->nativeCalls.incrementAndGet(),next,cleanupCalls::incrementAndGet));
    assertEquals(1,nativeCalls.get());assertEquals(1,cleanupCalls.get());
   }finally{Global.setFactory(oldFactory);Global.setSettings(oldSettings);}
  }));return cases;
 }
}
