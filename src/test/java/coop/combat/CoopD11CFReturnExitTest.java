package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.mission.FleetSide;
import org.lwjgl.input.Keyboard;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.set;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CFReturnExitTest {
 @Test void aSealedDisengagementEndsOnlyTheReplicaAndCannotTurnIntoVictory(){
  var e=new Engine();var exit=new CoopCombatReturnExit();
  assertTrue(exit.request(e.api,"withdrew","DISENGAGED"));
  assertTrue(exit.request(e.api,"withdrew","DISENGAGED"));
  assertFalse(exit.request(e.api,"withdrew","WIN"));
  assertEquals(1,e.ends);
 }
 static class Engine {
  boolean paused=true,hold=true;int ends;FleetSide side;boolean fail,throwAfter,over;
  final CombatEngineAPI api=api(CombatEngineAPI.class,(m,a)->switch(m){
   case "isInCampaign"->true;
   case "isPaused"->paused;case "setPaused"->{paused=(boolean)a[0];yield null;}
   case "isUIShowingDialog"->true;
   case "getCombatUI"->api(CombatUIAPI.class,(n,b)->n.equals("isShowingDeploymentDialog")||n.equals("isShowingCommandUI")?true:null);
   case "setDoNotEndCombat"->{hold=(boolean)a[0];yield null;}
   case "isCombatOver"->over;
   case "endCombat"->{ends++;if(throwAfter){throwAfter=false;over=true;throw new IllegalStateException("after end");}if(fail){fail=false;throw new IllegalStateException("temporary engine failure");}side=(FleetSide)a[1];yield null;}
   default->null;
  });
 }
 @Test void pausedDeploymentAndCommandUiCannotHoldAnAuthenticatedReplicaReturn(){
  var e=new Engine();var exit=new CoopCombatReturnExit();
  for(int n=0;n<500;n++){
   e.paused=true;e.hold=true;assertTrue(exit.request(e.api,"battle","LOSS"));
   assertFalse(e.paused);assertFalse(e.hold);
  }
  assertEquals(1,e.ends);assertEquals(FleetSide.ENEMY,e.side);
 }
 @Test void unknownOutcomeCannotDefaultToAPlayerVictory(){
  var e=new Engine();var exit=new CoopCombatReturnExit();
  for(String outcome:List.of("UNKNOWN","","NOT_STARTED","timeout"))assertFalse(exit.request(e.api,"battle",outcome));
  assertEquals(0,e.ends);assertTrue(e.paused);
 }
 @Test void replayCannotChangeWinnerButANewBattleOnTheSameEngineCanFinish(){
  var e=new Engine();var exit=new CoopCombatReturnExit();assertTrue(exit.request(e.api,"one","WIN"));
  assertFalse(exit.request(e.api,"one","LOSS"));assertEquals(1,e.ends);assertEquals(FleetSide.PLAYER,e.side);
  assertTrue(exit.request(e.api,"two","LOSS"));assertEquals(2,e.ends);assertEquals(FleetSide.ENEMY,e.side);
 }
 @Test void f46OriginalConfirmedReturnDoesNotEndAnotherEngineWithTheSameRound(){
  var original=new Engine();var next=new Engine();var exit=new CoopCombatReturnExit();
  assertTrue(exit.request(original.api,"a","WIN"));assertFalse(exit.request(next.api,"a","WIN"));
  assertTrue(next.paused);assertEquals(0,next.ends);assertTrue(exit.maintain(original.api));assertEquals(1,original.ends);
 }
 @Test void f46InterruptedConfirmedReturnCannotEndAnAlreadyEndedEngineTwice(){
  var e=new Engine();e.throwAfter=true;var exit=new CoopCombatReturnExit();
  assertThrows(IllegalStateException.class,()->exit.request(e.api,"a","LOSS"));
  assertTrue(exit.maintain(e.api));assertEquals(1,e.ends);
  assertFalse(exit.request(e.api,"a","WIN"));assertEquals(1,e.ends);
 }
 @Test void f46RetiredReplicaCannotUnpauseASubsequentScene()throws Exception{
  var r=new CoopD11AJFirstInputTest.Rig();
  r.transition.apply(CoopBattleTransition.Action.RETURN_BEGIN,"host","LOSS",100);
  var e=new Engine();
  var finish=CoopBattleBridge.class.getDeclaredMethod("finishConfirmedReplicaScene",CombatEngineAPI.class);
  finish.setAccessible(true);assertEquals(true,finish.invoke(r.bridge,e.api));
  var retire=CoopBattleBridge.class.getDeclaredMethod("retireLocalBattleScene");retire.setAccessible(true);retire.invoke(r.bridge);
  e.paused=true;
  var exit=(CoopCombatReturnExit)CoopDelegatedBattleCoordinatorTest.get(r.bridge,"replicaReturnExit");
  assertFalse(exit.maintain(e.api));assertTrue(e.paused);assertEquals(1,e.ends);
 }
 @Test void temporaryEngineErrorCanRetryWithoutLatchingAFalseSuccess(){
  var e=new Engine();e.fail=true;var exit=new CoopCombatReturnExit();
  assertThrows(IllegalStateException.class,()->exit.request(e.api,"battle","WIN"));
  assertTrue(exit.request(e.api,"battle","WIN"));assertTrue(exit.maintain(e.api));assertEquals(2,e.ends);
 }
 @Test void replicaAdvanceCannotRearmTheCombatHoldAfterFinish(){
  var old=Global.getSector();try{
   Global.setSector(null);var e=new Engine();var replica=new CoopCombatEngineReplica(e.api,"guest",v->{});
   replica.finish("WIN");for(int n=0;n<100;n++){e.paused=true;replica.advance(n);}
   assertFalse(e.hold);assertFalse(e.paused);assertEquals(1,e.ends);
  }finally{Global.setSector(old);}
 }
 @Test void guestReturnWorksEvenWhenNoReplicaObjectWasEverCreated()throws Exception{
  var r=new CoopD11AJFirstInputTest.Rig();r.transition.apply(CoopBattleTransition.Action.RETURN_BEGIN,"host","WIN",100);
  var e=new Engine();var drive=CoopBattleBridge.class.getDeclaredMethod("driveCombatPilotInput",CombatEngineAPI.class,long.class);drive.setAccessible(true);
  for(int n=0;n<100;n++)drive.invoke(r.bridge,e.api,100L);
  assertEquals(1,e.ends);assertFalse(e.paused);assertEquals("WIN",CoopDelegatedBattleCoordinatorTest.get(r.bridge,"pendingOutcome"));
 }
 @Test void staleOrUnacceptedReturnCannotCloseAnUnrelatedLocalScene()throws Exception{
  var r=new CoopD11AJFirstInputTest.Rig();r.transition.apply(CoopBattleTransition.Action.RETURN_BEGIN,"host","WIN",100);
  set(r.bridge,"localBattleSharesTransition",false);var e=new Engine();
  var finish=CoopBattleBridge.class.getDeclaredMethod("finishConfirmedReplicaScene",CombatEngineAPI.class);finish.setAccessible(true);
  assertEquals(false,finish.invoke(r.bridge,e.api));assertEquals(0,e.ends);
 }
 @Test void explicitAuthorityExitKeepsProgressingAfterAUiRepauseAndResetsForTheNextBattle(){
  int[] calls={0};var paused=new AtomicBoolean(true);var consumed=new AtomicBoolean();
  var engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "isCombatOver"->true;case "getWinningSideId"->0;
   case "isPaused"->paused.get();case "setPaused"->{paused.set((boolean)a[0]);yield null;}
   case "endCombat"->{calls[0]++;yield null;}default->null;});
  var key=api(InputEventAPI.class,(m,a)->switch(m){case "isKeyDownEvent"->true;case "getEventValue"->Keyboard.KEY_ESCAPE;
   case "isConsumed"->consumed.get();case "consume"->{consumed.set(true);yield null;}default->null;});
  var exit=new CoopCombatTerminalExit();exit.capture(engine,List.of(key));for(int n=0;n<100;n++){paused.set(true);assertTrue(exit.maintain(engine));assertFalse(paused.get());}
  assertEquals(1,calls[0]);exit.clear();assertFalse(exit.maintain(engine));consumed.set(false);exit.capture(engine,List.of(key));assertEquals(2,calls[0]);
 }
 @Test void confirmedReturnCanLeaveAfterLinkLossButAnActiveFightCannotInventAResult()throws Exception{
  for(boolean confirmed:new boolean[]{false,true}){
   var r=new CoopD11AJFirstInputTest.Rig();
   if(confirmed)r.transition.apply(CoopBattleTransition.Action.RETURN_BEGIN,"host","WIN",100);
   var offline=new coop.net.CoopNetService(){public coop.net.CoopConnectionRole role(){return coop.net.CoopConnectionRole.GUEST;}public boolean isConnected(){return false;}};
   var bridge=new CoopBattleBridge(offline,r.s,()->100L,new coop.time.CoopSharedPauseCoordinator());
   set(bridge,"sharedBattleTransition",r.transition);set(bridge,"localBattleActive",true);set(bridge,"localBattleSharesTransition",true);set(bridge,"sawCombatFrame",true);
   var engine=new Engine();for(int n=0;n<20;n++)bridge.onCombatFrame(engine.api,100L);
   assertEquals(confirmed?1:0,engine.ends);if(confirmed)assertFalse(engine.paused);
  }
 }
}
