package coop.combat;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import com.fs.starfarer.api.combat.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11BETransientMotionTest {
 @Test void repeatedSamplesDoNotOverwriteNativeMovement(){
  var at=new Vector2f();var velocity=new Vector2f();float[] angle={0};var p=api(DamagingProjectileAPI.class,(m,a)->switch(m){case "getLocation"->at;case "getVelocity"->velocity;case "getFacing"->angle[0];case "setFacing"->{angle[0]=(float)a[0];yield null;}default->null;});
  var n=new CoopCombatTransientMotion();var s=CoopD11BESyncDetailTest.entity(1,1,CoopSharedCombatFrame.EntityKind.PROJECTILE,true);var pose=new CoopCombatVisualMotion.Pose(10,20,30);
  assertTrue(n.apply(p,s,pose,1));at.x=30;angle[0]=40;
  assertFalse(n.apply(p,s,pose,1));assertEquals(30,at.x);assertEquals(40,angle[0]);
  assertTrue(n.apply(p,s,pose,2));assertEquals(26,at.x);assertEquals(38,angle[0]);
 }
 @Test void largeOffsetResetsButOldRevisionsCannotReapply(){
  var at=new Vector2f();var velocity=new Vector2f();var p=api(DamagingProjectileAPI.class,(m,a)->m.equals("getLocation")?at:m.equals("getVelocity")?velocity:null);
  var n=new CoopCombatTransientMotion();var s=CoopD11BESyncDetailTest.entity(1,1,CoopSharedCombatFrame.EntityKind.MISSILE,true);
  n.apply(p,s,new CoopCombatVisualMotion.Pose(0,0,0),1);n.apply(p,s,new CoopCombatVisualMotion.Pose(1000,0,0),3);assertEquals(1000,at.x);
  assertFalse(n.apply(p,s,new CoopCombatVisualMotion.Pose(0,0,0),2));assertEquals(1000,at.x);
 }
 @Test void bothMissileModesUseAuthorityGuidance(){
  for(var detail:java.util.List.of(CoopCombatSyncDetail.LIGHT,CoopCombatSyncDetail.PRECISE)){
   var r=new CoopD11AWWeaponsTest.Rig();r.missileShot=true;
   var bullet=CoopD11UNativePresentationTest.bullet();
   var missile=new CoopCombatAuthorityFrame.EntityState(bullet.entityId(),bullet.ownerPlayerId(),CoopSharedCombatFrame.EntityKind.MISSILE,bullet.side(),bullet.specId(),bullet.displayName(),bullet.x(),bullet.y(),bullet.velocityX(),bullet.velocityY(),bullet.facing(),bullet.angularVelocity(),1,0,0,true).withOrigin(CoopD11AWWeaponsTest.ID,"WS0001","lightautocannon");
   var p=new CoopCombatNativePresentation(r.engine,id->CoopD11AWWeaponsTest.ID.equals(id)?r.ship:null,detail);
   p.offer(CoopD11UNativePresentationTest.frame(1,java.util.List.of(CoopD11AWWeaponsTest.ownedShip(),missile),java.util.List.of(),java.util.List.of(),java.util.List.of()),1000);p.advance(1000);
   assertEquals(1,r.manualSpawns);assertTrue(r.writes.containsKey("missileAI"));p.cleanup();assertTrue(r.present.isEmpty());
  }
 }
}
