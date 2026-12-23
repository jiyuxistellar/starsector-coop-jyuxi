package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import coop.net.*;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.Test;
import java.util.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CFDelegatedReturnTest {
 @Test void guestAuthorityAndOneOrTwoGuestReplicasReturnWhileRoomHostStaysOutside()throws Exception{
  for(int count:new int[]{1,2}){
   var old=Global.getSettings();try(var r=new Rig()){
    Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("getCurrentState")?GameState.CAMPAIGN:null));
    assertTrue(r.h.co.offer("station-market:jangala",r.a.id(),1,"station","Corvus"));
    for(var e:List.of(r.a,r.b,r.c))r.deliver(r.h,e);
    r.b.co.decide(r.invited(r.b),true);r.c.co.decide(r.invited(r.c),count==2);r.deliver(r.b,r.h);r.deliver(r.c,r.h);
    for(var e:List.of(r.a,r.b,r.c))r.deliver(r.h,e);
    String battle=r.a.binding.battleId();var replicas=count==2?List.of(r.b,r.c):List.of(r.b);
    for(var e:replicas)r.action(battle,e,CoopMessages.BattleTransitionAction.ACCEPT);
    r.action(battle,r.a,CoopMessages.BattleTransitionAction.START);for(var e:replicas)r.action(battle,e,CoopMessages.BattleTransitionAction.SCENE_READY);
    r.action(battle,r.a,CoopMessages.BattleTransitionAction.COMMIT);
    for(var e:List.of(r.a,r.b,r.c)){r.deliver(r.h,e);e.controls.clear();}
    var bridges=new IdentityHashMap<End,CoopBattleBridge>();var engines=new IdentityHashMap<End,CoopD11CFReturnExitTest.Engine>();
    for(var e:r.a.binding.players().stream().map(id->List.of(r.a,r.b,r.c).stream().filter(x->x.id().equals(id)).findFirst().orElseThrow()).toList()){
     var b=new CoopBattleBridge(e.net,e.session,r.now::get,new CoopSharedPauseCoordinator());bridges.put(e,b);var engine=new CoopD11CFReturnExitTest.Engine();engines.put(e,engine);
     var model=new CoopBattleTransition(r.h.session.sessionId(),"st1."+battle,battle,r.a.id(),r.a.binding.replicas(),1);
     model.apply(CoopBattleTransition.Action.OFFER,r.a.id(),"",1);for(var p:replicas)model.apply(CoopBattleTransition.Action.ACCEPT,p.id(),"",1);
     model.apply(CoopBattleTransition.Action.START,r.a.id(),"",1);for(var p:replicas)model.apply(CoopBattleTransition.Action.SCENE_READY,p.id(),"",1);model.apply(CoopBattleTransition.Action.COMMIT,r.a.id(),"",1);
     set(b,"delegated",e.co);set(b,"sharedBattleTransition",model);set(b,"localBattleActive",true);set(b,"sawCombatFrame",true);set(b,"localBattleSharesTransition",true);
     set(b,"localBattleId",CoopBattleIdentity.createId(e.session.sessionId(),e.id(),20));set(b,"authorityReplicaEngine",engine.api);
    }
    r.now.set(10);
    assertTrue(r.h.co.relayControl(CoopMessages.battleTransition(r.h.session.sessionId(),10,10,"st1."+battle,battle,
        CoopMessages.BattleTransitionAction.RETURN_BEGIN,"WIN","station","Corvus","station-market:jangala").withSenderId(r.a.id())));
    model(bridges.get(r.a)).apply(CoopBattleTransition.Action.RETURN_BEGIN,r.a.id(),"WIN",10);
    for(var e:replicas){r.deliver(r.h,e);for(var m:new ArrayList<>(e.controls))forward(bridges.get(e),m);
     e.controls.clear();assertEquals(1,engines.get(e).ends);assertFalse(engines.get(e).paused);}
    // Only the authority-owned final journals authorize eventual settlement, never a UI timeout.
    for(var e:replicas)assertTrue(r.h.co.relayControl(CoopMessages.allyBattleResult(r.h.session.sessionId(),1,10,"shared:"+battle+":"+e.id(),r.a.id(),new CoopAllyBattleOutcome(e.id(),List.of(),List.of())).withSenderId(r.a.id())));
    // Final loss delivery has its own existing ledger tests; here only relay lifecycle controls.
    r.h.net.wire.removeIf(w->w.m().type()!=CoopMessages.Type.DELEGATED_BATTLE);
    set(bridges.get(r.a),"localBattleActive",false);
    for(var e:replicas){r.now.addAndGet(10);CoopD11CFMultiReturnTest.invoke(bridges.get(e),"endLocalBattle",new Class[]{String.class},"WIN");
     relay(e,r);for(var receiver:List.of(r.a,r.b,r.c)){r.deliver(r.h,receiver);if(bridges.containsKey(receiver)){for(var m:new ArrayList<>(receiver.controls))forward(bridges.get(receiver),m);receiver.controls.clear();}}
    }
    assertEquals(CoopBattleTransition.Phase.CLOSED,model(bridges.get(r.a)).phase(),"authority");
    relay(r.a,r);assertEquals(1,r.h.settled,"host settled after commit");for(var e:replicas){r.deliver(r.h,e);for(var m:new ArrayList<>(e.controls))forward(bridges.get(e),m);e.controls.clear();assertEquals(CoopBattleTransition.Phase.CLOSED,model(bridges.get(e)).phase());}
    assertEquals(1,r.h.settled);assertEquals(0,engines.get(r.a).ends); // authority end is not a replica command
   }finally{Global.setSettings(old);}
  }
 }
 static CoopBattleTransition model(CoopBattleBridge b)throws Exception{return CoopD11CFMultiReturnTest.model(b);}
 static void forward(CoopBattleBridge b,CoopMessages.Message m)throws Exception{set(b,"delegatedDispatch",true);try{b.handle(m);}finally{set(b,"delegatedDispatch",false);}}
 static void relay(End e,Rig r){for(var w:new ArrayList<>(e.net.wire))if(w.m().type()==CoopMessages.Type.BATTLE_TRANSITION)assertTrue(r.h.co.relayControl(w.m()));e.net.wire.removeIf(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION);}
}
