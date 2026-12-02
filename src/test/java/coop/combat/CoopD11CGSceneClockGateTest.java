package coop.combat;
import com.fs.starfarer.api.combat.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.set;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CGSceneClockGateTest {
 @Test void sceneUiClockRequiresProgressFreshnessAndActiveMembership()throws Exception{
  for(String mode:List.of("fresh","stalled","zero-time","staging","waiting-stream","foreign-scene")){
   var r=new CoopD11AJFirstInputTest.Rig();CoopCombatPause280Test.resumed(r.bridge);var paused=new AtomicBoolean(true);
   var engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "isInCampaign"->true;case "isPaused"->paused.get();case "setPaused"->{paused.set((boolean)a[0]);yield null;}case "getCombatUI"->api(CombatUIAPI.class,(n,b)->n.equals("isShowingCommandUI")?true:null);default->null;});
   set(r.bridge,"latestRemoteAuthorityFrame",new CoopCombatAuthorityFrame("session",r.transition.battleId(),"host",1,mode.equals("zero-time")?0:30,List.of(),List.of(),List.of(),List.of(),List.of(),List.of()));
   set(r.bridge,"latestRemoteAuthorityReceivedAtMillis",mode.equals("stalled")?-3000L:90L);
   if(mode.equals("staging"))r.transition.apply(CoopBattleTransition.Action.RETURN_BEGIN,"host","WIN",100);
   if(mode.equals("waiting-stream"))set(r.bridge,"replicaStreamPaused",true);
   if(mode.equals("foreign-scene"))set(r.bridge,"localBattleSharesTransition",false);
   var release=CoopBattleBridge.class.getDeclaredMethod("releaseReplicaUiPause",CombatEngineAPI.class);release.setAccessible(true);release.invoke(r.bridge,engine);
   assertEquals(!mode.equals("fresh"),paused.get(),mode);
  }
 }
}
