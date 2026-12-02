package coop.combat;
import com.fs.starfarer.api.combat.*;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11AVRuntimeTest {
 static class Rig {
  final CoopCombatEngineReplicaTest.Fixture f=new CoopCombatEngineReplicaTest.Fixture();
  final List<ShipCommand> blocked=new ArrayList<>();
  final ShipAPI ship=(ShipAPI)Proxy.newProxyInstance(ShipAPI.class.getClassLoader(),new Class[]{ShipAPI.class},(p,m,a)->switch(m.getName()){
   case "isAlive"->true;case "blockCommandForOneFrame"->{blocked.add((ShipCommand)a[0]);yield null;}
   default->m.invoke(f.ship,a);
  });
  final CombatEngineAPI engine=(CombatEngineAPI)Proxy.newProxyInstance(CombatEngineAPI.class.getClassLoader(),new Class[]{CombatEngineAPI.class},(p,m,a)->switch(m.getName()){
   case "getShips"->List.of(ship);case "getPlayerShip"->ship;case "isEntityInPlay"->a[0]==ship;
   default->m.invoke(f.engine,a);
  });
  CoopCombatEngineReplica replica(String local){return new CoopCombatEngineReplica(engine,local,r->{});}
 }
 @Test void localNativeMovementIsNotOverwrittenWhenNoNewAuthoritySampleArrives(){
  var r=new Rig();var replica=r.replica("host");replica.offer(CoopD11AERuntimeTest.frame(7,0),1000);replica.advance(1000);
  r.f.location.x=5; r.f.velocity.x=100;replica.advance(1016);
  assertEquals(5,r.f.location.x,.001);assertEquals(100,r.f.velocity.x,.001);replica.cleanup();
 }
 @Test void localNativeMovementAndFireAreAllowedWhileDamageStaysAuthorityOwned(){
  var r=new Rig();var replica=r.replica("host");replica.offer(CoopD11AERuntimeTest.frame(7,0),1000);replica.advance(1000);r.blocked.clear();replica.advance(1016);
  assertFalse(r.blocked.contains(ShipCommand.ACCELERATE));assertFalse(r.blocked.contains(ShipCommand.TURN_LEFT));
  assertFalse(r.blocked.contains(ShipCommand.FIRE));assertEquals(CollisionClass.SHIP,r.f.collision);replica.cleanup();
 }
 @Test void remoteShipsStillCannotAcceptLocalMovement(){var r=new Rig();var replica=r.replica("guest");replica.offer(CoopD11AERuntimeTest.frame(7,0),1000);replica.advance(1000);assertTrue(r.blocked.contains(ShipCommand.ACCELERATE));replica.cleanup();}
 @Test void frameRateSamplesDoNotKeepTheOldHundredTwentyMillisecondDelay(){
  var b=new CoopCombatSnapshotBuffer();for(int i=0;i<8;i++)b.offer(CoopD11AUMotionTest.frame(i+1,i*16,i*1.6f),i*16);
  assertTrue(b.delay()<=48,"high-cadence interpolation must use a short buffer");
 }

 @Test void staleSamplesPreserveNativeControl(){
  var r=new Rig();var replica=r.replica("host");replica.offer(CoopD11AERuntimeTest.frame(7,0),1000);replica.advance(1000);r.blocked.clear();replica.advance(1400);assertFalse(r.blocked.contains(ShipCommand.ACCELERATE));
  replica.offer(CoopD11AERuntimeTest.frame(8,10),1416);replica.advance(1416);r.blocked.clear();replica.advance(1432);assertFalse(r.blocked.contains(ShipCommand.ACCELERATE));replica.cleanup();
 }
 @Test void commandUiAndAutopilotUseTheExistingAuthorityPath(){
  var r=new Rig();var replica=r.replica("host");replica.offer(CoopD11AERuntimeTest.frame(7,0),1000);replica.advance(1000);
  for(boolean autopilot:List.of(false,true)){replica.localPilotReady(!autopilot?false:true,autopilot);r.blocked.clear();replica.advance(1016);assertTrue(r.blocked.contains(ShipCommand.ACCELERATE));}replica.cleanup();
 }
 @Test void authorityHealthAmmoAndDamageIsolationRemainImmediateDuringNativeMovement(){
  var r=new Rig();var replica=r.replica("host");replica.offer(CoopD11AERuntimeTest.frame(7,0),1000);replica.advance(1000);
  assertEquals(123f,r.f.writes.get("setHitpoints"));assertEquals(17,r.f.writes.get("setAmmo"));assertEquals(0,r.f.stats.get("getHullDamageTakenMult").getModifiedValue());assertEquals(true,r.f.writes.get("setForceNoFireOneFrame"));replica.cleanup();
 }

 @Test void nativePilotCanBeDisabledWithoutDisablingCombatOrAuthorityUpdates(){
  String key="coop.combat.localNativePilot",old=System.getProperty(key);
  try{System.setProperty(key,"false");var r=new Rig();var replica=r.replica("host");replica.offer(CoopD11AERuntimeTest.frame(7,0),1000);replica.advance(1000);r.f.location.x=5;r.blocked.clear();replica.advance(1016);assertEquals(0,r.f.location.x);assertTrue(r.blocked.contains(ShipCommand.ACCELERATE));assertEquals(123f,r.f.writes.get("setHitpoints"));replica.cleanup();}
  finally{if(old==null)System.clearProperty(key);else System.setProperty(key,old);}
 }
}
