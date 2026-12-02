package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.campaign.*;
import coop.net.*;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.stream.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;
/** Actual bridge handlers with simulated native engine/campaign edges, not live game instances. */
class CoopD11CFMultiReturnTest {
 @TestFactory Stream<DynamicTest> everyTwoThreeFourPlayerReturnOrderAndBothOutcomes(){
  var tests=new ArrayList<DynamicTest>();
  for(int count:new int[]{2,3,4}){
   var orders=new ArrayList<List<String>>();CoopD11CEDeploymentTest.permute(new ArrayList<>(),new ArrayList<>(List.of("H","A","B","C").subList(0,count)),orders);
   for(var order:orders)for(String result:List.of("WIN","LOSS"))tests.add(DynamicTest.dynamicTest(order+" "+result,()->run(order,result)));
  }
  return tests.stream();
 }
 static void run(List<String> order,String result)throws Exception{
  var oldSettings=Global.getSettings();
  try(var r=new Rig()){
   Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("getCurrentState")?GameState.CAMPAIGN:null));
   r.h.session.recordSeedLock(123,"seed","fp");
   Map<String,End> ends=Map.of("H",r.h,"A",r.a,"B",r.b,"C",r.c);
   var guests=order.stream().filter(x->!x.equals("H")).map(x->ends.get(x).id()).collect(java.util.stream.Collectors.toSet());
   String battle=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),10),transition="st1."+battle;
   Map<String,CoopBattleBridge> bridges=new LinkedHashMap<>();Map<String,CoopD11CFReturnExitTest.Engine> engines=new HashMap<>();
   for(String name:List.of("H","A","B","C")){
    End e=ends.get(name);var bridge=new CoopBattleBridge(e.net,e.session,r.now::get,new CoopSharedPauseCoordinator());bridges.put(name,bridge);
    var engine=new CoopD11CFReturnExitTest.Engine();engines.put(name,engine);
    if(!order.contains(name))continue;
    Set<String> peers=name.equals("H")?guests:Set.of(e.id());
    var model=new CoopBattleTransition(r.h.session.sessionId(),transition,battle,r.h.id(),peers,1);
    model.apply(CoopBattleTransition.Action.OFFER,r.h.id(),"",1);for(String id:peers)model.apply(CoopBattleTransition.Action.ACCEPT,id,"",1);
    model.apply(CoopBattleTransition.Action.START,r.h.id(),"",1);for(String id:peers)model.apply(CoopBattleTransition.Action.SCENE_READY,id,"",1);
    model.apply(CoopBattleTransition.Action.COMMIT,r.h.id(),"",1);
    set(bridge,"sharedBattleTransition",model);set(bridge,"localBattleActive",true);set(bridge,"sawCombatFrame",true);set(bridge,"localBattleSharesTransition",true);
    set(bridge,"authorityReplicaEngine",engine.api);set(bridge,"localBattleId",name.equals("H")?battle:CoopBattleIdentity.createId(e.session.sessionId(),e.id(),20));
   }
   r.now.set(10);var host=bridges.get("H");model(host).apply(CoopBattleTransition.Action.RETURN_BEGIN,r.h.id(),result,10);
   invoke(host,"sendTransitionAction",new Class[]{CoopMessages.BattleTransitionAction.class,String.class},CoopMessages.BattleTransitionAction.RETURN_BEGIN,result);
   // Lose the first RETURN_BEGIN before any guest sees it; authority must replay it.
   r.h.net.wire.clear();r.now.addAndGet(1001);
   invoke(host,"driveSharedTransitionInCombat",new Class[]{long.class},r.now.get());
   var begin=r.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION).toList();r.h.net.wire.clear();
   assertEquals(guests.size(),begin.size());
   for(String name:order)if(!name.equals("H")){
    var e=ends.get(name);var bridge=bridges.get(name);for(var wire:begin)if(wire.to().equals(e.id()))bridge.handle(wire.m());
    assertEquals(1,engines.get(name).ends);assertFalse(engines.get(name).paused);
    // A delayed duplicate cannot restart fade or replace the sealed winner.
    engines.get(name).paused=true;for(var wire:begin)if(wire.to().equals(e.id()))bridge.handle(wire.m());
    assertEquals(1,engines.get(name).ends);assertFalse(engines.get(name).paused);
   }
   int returned=0;
   for(String name:order){
    r.now.addAndGet(100);End e=ends.get(name);invoke(bridges.get(name),"endLocalBattle",new Class[]{String.class},result);
    if(!name.equals("H")){
     // Lose this player's first RETURN_READY after native return, then replay it from campaign.
     e.net.wire.removeIf(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION);r.now.addAndGet(1001);
     invoke(bridges.get(name),"driveSharedTransitionInCombat",new Class[]{long.class},r.now.get());
     var replies=e.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION).toList();assertEquals(1,replies.size());
     for(var w:replies)host.handle(w.m());
    }
    e.net.wire.removeIf(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION);returned++;
    if(returned<order.size())assertNotEquals(CoopBattleTransition.Phase.CLOSED,model(host).phase(),"must wait for the last native return");
   }
   assertEquals(CoopBattleTransition.Phase.CLOSED,model(host).phase());
   // Drop the original COMMIT delivery, then drive its bounded replay in campaign.
   r.h.net.wire.clear();r.now.addAndGet(1001);invoke(host,"driveSharedTransitionInCombat",new Class[]{long.class},r.now.get());
   var commits=r.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION).toList();
   assertEquals(guests.size(),commits.size());
   for(String name:order)if(!name.equals("H")){
    for(var wire:commits)if(wire.to().equals(ends.get(name).id()))bridges.get(name).handle(wire.m());
    assertEquals(CoopBattleTransition.Phase.CLOSED,model(bridges.get(name)).phase());assertEquals(1,engines.get(name).ends);
   }
   for(String name:ends.keySet())if(!order.contains(name))assertEquals(0,engines.get(name).ends,"nonparticipants stay outside the battle");
  }finally{Global.setSettings(oldSettings);}
 }
 static CoopBattleTransition model(CoopBattleBridge b)throws Exception{return (CoopBattleTransition)get(b,"sharedBattleTransition");}
 static Object invoke(Object o,String name,Class<?>[] types,Object... args)throws Exception{var m=o.getClass().getDeclaredMethod(name,types);m.setAccessible(true);return m.invoke(o,args);}
}
