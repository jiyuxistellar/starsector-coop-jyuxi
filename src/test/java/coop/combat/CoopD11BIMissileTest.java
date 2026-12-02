package coop.combat;
import com.fs.starfarer.api.combat.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11BIMissileTest {
 static CoopCombatAuthorityFrame.EntityState missile(){var b=CoopD11UNativePresentationTest.bullet();return new CoopCombatAuthorityFrame.EntityState(b.entityId(),"",CoopSharedCombatFrame.EntityKind.MISSILE,b.side(),b.specId(),"",20,30,0,100,90,0,1,0,0,true).withOrigin(b.sourceEntityId(),b.sourceSlotId(),b.sourceWeaponId()).withPropulsion(new CoopCombatAuthorityFrame.MissileVisual(1,false,false,1));}
 @Test void adoptedMissileHasOneGuidanceControllerAndUpwardMotion(){
  var r=new CoopD11AWWeaponsTest.Rig();r.missileShot=true;var original=r.nativeShot();MissileAIPlugin[] ai={api(MissileAIPlugin.class,(m,a)->null)};float[] facing={0};
  var shot=(MissileAPI)java.lang.reflect.Proxy.newProxyInstance(MissileAPI.class.getClassLoader(),new Class[]{MissileAPI.class},(p,m,a)->switch(m.getName()){case "getMissileAI"->ai[0];case "setMissileAI"->{ai[0]=(MissileAIPlugin)a[0];yield null;}case "getFacing"->facing[0];case "setFacing"->{facing[0]=(float)a[0];yield null;}default->m.invoke(original,a);});
  original.getVelocity().set(0,100);r.present.remove(original);r.present.add(shot);var p=r.presentation();p.offer(CoopD11UNativePresentationTest.frame(1,List.of(CoopD11AWWeaponsTest.ownedShip(),missile()),List.of(),List.of(),List.of()),1000);p.advance(1000);
  assertNull(ai[0]);assertEquals(new Vector2f(0,100),shot.getVelocity());assertEquals(90,facing[0]);assertEquals(0,r.manualSpawns);p.cleanup();
 }
 @Test void packetArrivalDoesNotCauseAnInstantTwentyPercentTrailStep(){
  var at=new Vector2f();var v=new Vector2f();float[] angle={90};
  var missile=api(MissileAPI.class,(m,a)->switch(m){case "getLocation"->at;case "getVelocity"->v;case "getFacing"->angle[0];case "setFacing"->{angle[0]=(float)a[0];yield null;}default->null;});
  var motion=new CoopCombatMissileMotion();motion.apply(missile,missile(),new CoopCombatVisualMotion.Pose(0,0,90),1,1000);
  motion.apply(missile,missile(),new CoopCombatVisualMotion.Pose(100,0,90),2,1016);assertTrue(at.x>0&&at.x<=6.401);
  float before=at.x;motion.apply(missile,missile(),new CoopCombatVisualMotion.Pose(100,0,90),2,1032);assertTrue(at.x>before&&at.x-before<=6.401);assertEquals(2,motion.updates());
  v.set(0,123);motion.apply(missile,missile(),new CoopCombatVisualMotion.Pose(999,999,0),1,1048);assertEquals(123,v.y);assertEquals(2,motion.updates());
 }
 @Test void sidewaysMissilePredictionIsRebuiltWithAFreshTrailInsteadOfDrawingATBar(){
  var r=new CoopD11AWWeaponsTest.Rig();r.missileShot=true;var wrong=r.nativeShot();var p=r.presentation();p.offer(CoopD11UNativePresentationTest.frame(1,List.of(CoopD11AWWeaponsTest.ownedShip(),missile()),List.of(),List.of(),List.of()),1000);p.advance(1000);
  assertFalse(r.present.contains(wrong));assertEquals(1,r.manualSpawns);assertEquals(1,r.present.size());assertFalse(r.writes.containsKey("muzzle"));var replacement=(MissileAPI)r.present.iterator().next();assertEquals(new Vector2f(0,100),replacement.getVelocity());
  p.advance(1016);assertEquals(1,r.manualSpawns);p.cleanup();assertTrue(r.present.isEmpty());
 }
 @Test void latestMissilePoseVelocityAndPropulsionAreNotMixedWithDelayedFrame(){
  var r=new CoopD11AWWeaponsTest.Rig();r.missileShot=true;var p=new CoopCombatNativePresentation(r.engine,id->r.ship,CoopCombatSyncDetail.LIGHT);
  p.setMotionSampler(id->new CoopCombatSnapshotBuffer.MotionSample(missile(),2,200,1000));
  var old=missile();var delayed=new CoopCombatAuthorityFrame.EntityState(old.entityId(),"",old.kind(),old.side(),old.specId(),"",500,500,100,0,0,0,1,0,0,true).withOrigin(old.sourceEntityId(),old.sourceSlotId(),old.sourceWeaponId());
  p.offer(CoopD11UNativePresentationTest.frame(1,List.of(CoopD11AWWeaponsTest.ownedShip(),delayed),List.of(),List.of(),List.of()),1000);p.advance(1000);
  var object=(MissileAPI)r.present.iterator().next();assertEquals(new Vector2f(20,30),object.getLocation());assertEquals(new Vector2f(0,100),object.getVelocity());assertEquals(1,r.manualSpawns);p.cleanup();assertTrue(r.present.isEmpty());
 }
}
