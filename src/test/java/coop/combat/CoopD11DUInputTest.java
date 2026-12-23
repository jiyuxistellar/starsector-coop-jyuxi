package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.input.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DUInputTest {
 static <T>T raw(Class<T> type)throws Exception{var f=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");f.setAccessible(true);return (T)((sun.misc.Unsafe)f.get(null)).allocateInstance(type);}
 @Test void suppliedRealInputImplementationRejectsTheOldControlName()throws Exception{
  var event=(InputEventAPI)raw(Class.forName(coop.Rc8Fixture.name("com.fs.starfarer.util.A.C","com.fs.starfarer.util.super.Object")));var ex=assertThrows(IllegalArgumentException.class,()->event.isControlDownEvent("SHOW_REINFORCEMENTS"));assertTrue(ex.getMessage().contains("SHOW_REINFORCEMENTS"));
  var ui=api(CombatUIAPI.class,(m,a)->m.equals("isShowingCommandUI")?true:null);var engine=api(CombatEngineAPI.class,(m,a)->m.equals("getCombatUI")?ui:null);
  assertDoesNotThrow(()->new CoopReinforcementButton().capture(engine,List.of(event),()->fail("keyboard event must remain native")));assertFalse(event.isConsumed());
 }
 @Test void mouseClickDoesNotLookUpAnyNativeControlEnum(){
  var old=Global.getSettings();Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("getScreenWidth")?1200f:null));try{
   var ui=api(CombatUIAPI.class,(m,a)->m.equals("isShowingCommandUI")?true:null);var engine=api(CombatEngineAPI.class,(m,a)->m.equals("getCombatUI")?ui:null);var consumed=new AtomicBoolean();var calls=new AtomicInteger();
   var e=api(InputEventAPI.class,(m,a)->switch(m){case "isControlDownEvent","isControlUpEvent","isControlActivated"->throw new IllegalArgumentException("native enum must not be queried");case "isLMBDownEvent"->true;case "getX"->1000;case "getY"->145;case "consume"->{consumed.set(true);yield null;}default->null;});
   assertDoesNotThrow(()->new CoopReinforcementButton().capture(engine,List.of(e),calls::incrementAndGet));assertTrue(consumed.get());assertEquals(1,calls.get());
  }finally{Global.setSettings(old);}
 }
 @Test void optionalButtonFailureDoesNotAbortNormalPilotCapture()throws Exception{
  var old=Global.getSettings();Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("getScreenWidth")?1200f:null));try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
   var scene=new CoopD11DTRuntimeTest.Scene(List.of(r.h,r.a));scene.local(r.a);var rt=new CoopSharedDeploymentRuntime(r.a.net,r.a.session);rt.tick(scene.engine,"battle",false,r.h.id(),Set.of(r.h.id(),r.a.id()),scene::key,scene::resolve,1);
   var bridge=CoopD11BQPursuitTest.fresh(r.a,r);var model=new CoopBattleTransition(r.a.session.sessionId(),"st1.battle","battle",r.h.id(),r.a.id(),1);
   for(var action:List.of(CoopBattleTransition.Action.OFFER,CoopBattleTransition.Action.ACCEPT,CoopBattleTransition.Action.START,CoopBattleTransition.Action.SCENE_READY,CoopBattleTransition.Action.COMMIT))model.apply(action,action==CoopBattleTransition.Action.ACCEPT||action==CoopBattleTransition.Action.SCENE_READY?r.a.id():r.h.id(),"",1);
   CoopDelegatedBattleCoordinatorTest.set(bridge,"sharedBattleTransition",model);CoopDelegatedBattleCoordinatorTest.set(bridge,"deploymentRuntime",rt);
   var ui=api(CombatUIAPI.class,(m,a)->m.equals("isShowingCommandUI")?true:null);var engine=api(CombatEngineAPI.class,(m,a)->m.equals("getCombatUI")?ui:null);var bad=api(InputEventAPI.class,(m,a)->switch(m){case "isLMBDownEvent"->true;case "getX"->throw new IllegalStateException("optional widget failure");default->null;});
   assertDoesNotThrow(()->bridge.captureCombatInputEvents(engine,List.of(bad)));assertEquals(true,CoopDelegatedBattleCoordinatorTest.get(bridge,"reinforcementInputDisabled"));assertEquals(1L,CoopDelegatedBattleCoordinatorTest.get(bridge,"capturedInputCalls"));
   assertDoesNotThrow(()->bridge.captureCombatInputEvents(engine,List.of(bad)));assertEquals(2L,CoopDelegatedBattleCoordinatorTest.get(bridge,"capturedInputCalls"));
  }finally{Global.setSettings(old);}
 }
}
