package coop.combat;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.mission.FleetSide;
import org.junit.jupiter.api.Test;
import org.lwjgl.input.Keyboard;
import java.util.*;
import java.util.concurrent.atomic.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CEVisualExitTest {
 @Test void pausedDeploymentDoesNotAccumulateNewImpactOrProjectileEffects(){
  var paused=new AtomicBoolean(true);var f=new CoopD11UNativePresentationTest.Fixture();
  var engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "isPaused"->paused.get();case "spawnProjectile"->{f.spawns++;yield f.projectile;}case "isEntityInPlay"->true;default->null;});
  var p=new CoopCombatNativePresentation(engine,id->f.ship);
  for(int n=1;n<=300;n++){
   var hit=new CoopCombatAuthorityFrame.HitEvent("impact"+n,n,"",CoopD11UNativePresentationTest.SHIP,"",1,0,true,false,true,0,0);
   p.offer(CoopD11UNativePresentationTest.frame(n,List.of(CoopD11UNativePresentationTest.bullet()),List.of(),List.of(hit),List.of()),n*20L);p.advance(n*20L);
  }
  assertEquals(0,f.spawns);assertTrue(p.statistics().contains("pendingHitFeedback=0"));
  paused.set(false);p.advance(6001);assertEquals(1,f.spawns);
 }
 @Test void exitOnlyUsesConfirmedNativeWinnerAndIsIdempotent(){
  for(int winner:new int[]{0,1}){
   var consumed=new AtomicBoolean();int[] calls={0};var over=new AtomicBoolean();
   var event=api(InputEventAPI.class,(m,a)->switch(m){case "isKeyDownEvent"->true;case "getEventValue"->Keyboard.KEY_ESCAPE;case "isConsumed"->consumed.get();case "consume"->{consumed.set(true);yield null;}default->null;});
   var engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "isCombatOver"->over.get();case "getWinningSideId"->winner;case "endCombat"->{calls[0]++;assertEquals(winner==0?FleetSide.PLAYER:FleetSide.ENEMY,a[1]);yield null;}default->null;});
   var exit=new CoopCombatTerminalExit();exit.capture(engine,List.of(event));assertEquals(0,calls[0]);assertFalse(consumed.get());
   over.set(true);exit.capture(engine,List.of(event));exit.capture(engine,List.of(event));assertEquals(1,calls[0]);assertTrue(consumed.get());
  }
 }
 @Test void unconfirmedWinnerCannotBeInventedByEscape(){
  int[] calls={0};var engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "isCombatOver"->true;case "getWinningSideId"->-1;case "endCombat"->{calls[0]++;yield null;}default->null;});
  var event=api(InputEventAPI.class,(m,a)->m.equals("isKeyDownEvent")?true:m.equals("getEventValue")?Keyboard.KEY_ESCAPE:null);
  new CoopCombatTerminalExit().capture(engine,List.of(event));assertEquals(0,calls[0]);
 }
 @Test void deathExplosionWaitsForUnpausedAnimationTime(){
  var paused=new AtomicBoolean(true);int[] damage={0};var f=new CoopCombatEngineReplicaTest.Fixture();
  var engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "isPaused"->paused.get();case "applyDamage"->{damage[0]++;yield null;}default->null;});
  var replica=new CoopCombatEngineReplica(engine,"guest",v->{});
  for(int n=0;n<300;n++)replica.remove(f.ship,true);assertEquals(0,damage[0]);
  paused.set(false);replica.remove(f.ship,true);replica.remove(f.ship,true);assertEquals(1,damage[0]);
 }
}
