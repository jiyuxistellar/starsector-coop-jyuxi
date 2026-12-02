package coop.combat;
import org.junit.jupiter.api.Test;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11BFShotOriginTest {
 @Test void displacedAndRotatedHullKeepsShotAtItsOwnMuzzleAndRotatesVelocity(){
  var out=CoopCombatShotOrigin.map(new CoopCombatVisualMotion.Pose(110,200,0),100,0,new CoopCombatVisualMotion.Pose(100,200,0),new CoopCombatVisualMotion.Pose(500,600,90));
  assertEquals(500,out.pose().x(),.001);assertEquals(610,out.pose().y(),.001);assertEquals(90,out.pose().facing(),.001);assertEquals(0,out.vx(),.001);assertEquals(100,out.vy(),.001);
 }
 @Test void matchingHullDoesNotMoveOrRotateShot(){var pose=new CoopCombatVisualMotion.Pose(20,30,45);var hull=new CoopCombatVisualMotion.Pose(100,200,10);var out=CoopCombatShotOrigin.map(pose,100,50,hull,hull);assertEquals(pose,out.pose());assertEquals(100,out.vx());assertEquals(50,out.vy());}
 @Test void lightFallbackBulletDoesNotSteerWhenLaterAuthoritySampleTurns(){
  var r=new CoopD11UNativePresentationTest.Fixture();var p=new CoopCombatNativePresentation(r.engine,id->r.ship,CoopCombatSyncDetail.LIGHT);
  var b=CoopD11UNativePresentationTest.bullet();p.offer(CoopD11UNativePresentationTest.frame(1,List.of(b),List.of(),List.of(),List.of()),1000);p.advance(1000);
  r.position.set(150,30);r.velocity.set(100,0);
  var changed=new CoopCombatAuthorityFrame.EntityState(b.entityId(),"",b.kind(),b.side(),b.specId(),"",200,200,0,100,90,0,0,0,0,true).withOrigin(b.sourceEntityId(),b.sourceSlotId(),b.sourceWeaponId());
  p.offer(CoopD11UNativePresentationTest.frame(2,List.of(changed),List.of(),List.of(),List.of()),1100);p.advance(1100);assertEquals(new Vector2f(150,30),r.position);assertEquals(new Vector2f(100,0),r.velocity);p.cleanup();
 }
 @Test void remoteGunUsesLatestWorldAngleButLocalGunKeepsNativeAim(){
  for(boolean local:List.of(false,true)){
   var r=new CoopD11UNativePresentationTest.Fixture();var p=r.create();p.nativeWeapons(ship->true,ship->local,()->0);
   var hull=new CoopCombatAuthorityFrame.EntityState(CoopD11UNativePresentationTest.SHIP,"host",CoopSharedCombatFrame.EntityKind.SHIP,CoopSharedCombatFrame.Side.FRIENDLY,"apogee","",0,0,0,0,90,0,1,0,0,true);
   var w=new CoopCombatAuthorityFrame.WeaponState(hull.entityId(),"WS0001","lightautocannon",0,0,false,false,135);
   p.offer(CoopD11UNativePresentationTest.frame(1,List.of(hull),List.of(w),List.of(),List.of()),1000);p.advance(1000);
   if(local)assertFalse(r.writes.containsKey("setCurrAngle"));else assertEquals(135f,r.writes.get("setCurrAngle"));p.cleanup();
  }
 }
 @Test void adoptedOrdinaryBulletKeepsStraightTrajectoryAcrossNewRevisions(){
  var r=new CoopD11AWWeaponsTest.Rig();var p=r.presentation();var shot=r.nativeShot();p.offer(CoopD11AWWeaponsTest.frame(1,true,false),1000);p.advance(1000);
  shot.getLocation().x=200;shot.getVelocity().set(100,0);p.offer(CoopD11AWWeaponsTest.frame(2,true,false),1016);p.advance(1016);
  assertEquals(200,shot.getLocation().x);assertEquals(new Vector2f(100,0),shot.getVelocity());p.cleanup();
 }
}
