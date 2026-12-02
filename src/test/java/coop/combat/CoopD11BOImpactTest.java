package coop.combat;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.combat.listeners.DamageDealtModifier;
import com.fs.starfarer.api.loading.*;
import org.lwjgl.util.vector.Vector2f;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.awt.Color;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
/** API simulations, not an OpenGL/Windows rendering acceptance test. */
class CoopD11BOImpactTest {
 @Test void fastPulseSweepsToNearestActiveShieldInsteadOfCrossingItBetweenFrames(){
  var source=api(ShipAPI.class,(m,a)->null);var head=new Vector2f(40,0);
  var shot=api(DamagingProjectileAPI.class,(m,a)->switch(m){case "getLocation"->head;case "getTailEnd"->new Vector2f(35,0);case "getSource"->source;default->null;});
  var shield=api(ShieldAPI.class,(m,a)->switch(m){case "isOn","isWithinArc"->true;case "getLocation"->new Vector2f(100,0);case "getRadius"->20f;default->null;});
  var target=api(ShipAPI.class,(m,a)->switch(m){case "getOwner"->1;case "isAlive"->true;case "getShield"->shield;case "getCollisionClass"->CollisionClass.SHIP;default->null;});
  var trace=new CoopCombatRayShieldVisuals();assertNull(trace.contact(shot,List.of(target)));
  head.set(150,0);var contact=trace.contact(shot,List.of(target));assertNotNull(contact);assertEquals(80,contact.point().x,.001);assertSame(target,contact.target());
 }
 @Test void inactiveArcsAndPulsesBornInsideShieldAreNotFalseContacts(){
  assertTrue(Double.isNaN(CoopCombatRayShieldVisuals.entry(new Vector2f(100,0),new Vector2f(150,0),new Vector2f(100,0),20)));
  assertTrue(Double.isNaN(CoopCombatRayShieldVisuals.entry(new Vector2f(0,50),new Vector2f(150,50),new Vector2f(100,0),20)));
  var shield=api(ShieldAPI.class,(m,a)->switch(m){case "isOn"->true;case "getLocation"->new Vector2f(100,0);case "getRadius"->20f;default->null;});
  var target=api(ShipAPI.class,(m,a)->switch(m){case "getOwner"->1;case "isAlive"->true;case "getShield"->shield;case "getCollisionClass"->CollisionClass.SHIP;default->null;});
  var shot=api(DamagingProjectileAPI.class,(m,a)->switch(m){case "getLocation"->new Vector2f(150,0);case "getTailEnd"->new Vector2f(0,0);default->null;});
  assertNull(new CoopCombatRayShieldVisuals().contact(shot,List.of(target)));
 }
 @Test void secondaryExplosionFailureDoesNotSuppressTheVisibleGlow(){
  var spec=new DamagingExplosionSpec(.3f,100,50,1000,500,CollisionClass.PROJECTILE_FF,CollisionClass.PROJECTILE_FF,0,0,.5f,0,Color.ORANGE,Color.WHITE);
  var mSpec=api(MissileSpecAPI.class,(n,a)->n.equals("getExplosionSpec")?spec:null);
  var missile=api(MissileAPI.class,(n,a)->n.equals("getSpec")?mSpec:null);
  var fx=new CoopCombatMissileExplosions();fx.remember(CoopD11BMMissileEndTest.frame(1,List.of(CoopD11BMMissileEndTest.missile()),List.of()),Map.of(CoopD11BMMissileEndTest.ID,missile),1000);
  int[] glow={0};var engine=api(CombatEngineAPI.class,(n,a)->{if(n.equals("spawnExplosion"))glow[0]++;if(n.equals("spawnDamagingExplosion"))throw new IllegalStateException("custom explosion failure");return null;});
  fx.event(engine,CoopD11BMMissileEndTest.end(CoopCombatMissileEndCapture.IMPACT));assertEquals(1,glow[0]);assertTrue(fx.statistics().contains("missileEndFailures=1"));
 }
 @Test void damageOnlyMissileSpecAlsoGetsAVisibleStationaryGlow(){
  var spec=new DamagingExplosionSpec(.3f,100,50,1000,500,CollisionClass.PROJECTILE_FF,CollisionClass.PROJECTILE_FF,0,0,.5f,0,new Color(0,0,0,0),new Color(0,0,0,0));
  spec.setShowGraphic(false);spec.setMaxEMPDamage(100);spec.setMinEMPDamage(50);
  var mSpec=api(MissileSpecAPI.class,(n,a)->switch(n){case "getExplosionSpec"->spec;case "getExplosionColor"->new Color(0,0,0,0);case "getExplosionRadius"->80f;default->null;});
  var missile=api(MissileAPI.class,(n,a)->n.equals("getSpec")?mSpec:null);
  var fx=new CoopCombatMissileExplosions();fx.remember(CoopD11BMMissileEndTest.frame(1,List.of(CoopD11BMMissileEndTest.missile()),List.of()),Map.of(CoopD11BMMissileEndTest.ID,missile),1000);
  int[] counts={0,0};var engine=api(CombatEngineAPI.class,(n,a)->{
   if(n.equals("spawnDamagingExplosion")){var clone=(DamagingExplosionSpec)a[0];assertEquals(0,clone.getMaxDamage());assertEquals(0,clone.getMaxEMPDamage());assertEquals(0,clone.getMinEMPDamage());assertEquals(CollisionClass.NONE,clone.getCollisionClass());counts[0]++;}
   if(n.equals("spawnExplosion")){assertEquals(new Vector2f(70,80),a[0]);assertEquals(new Vector2f(),a[1]);assertTrue(((Color)a[2]).getAlpha()>0);assertTrue((float)a[3]>=24);counts[1]++;}return null;});
  fx.event(engine,CoopD11BMMissileEndTest.end(CoopCombatMissileEndCapture.IMPACT));
  fx.event(engine,CoopD11BMMissileEndTest.end(CoopCombatMissileEndCapture.IMPACT));
  assertArrayEquals(new int[]{1,1},counts);assertFalse(spec.isShowGraphic());assertEquals(100,spec.getMaxEMPDamage());
 }
 @Test void shieldAndHullHitsUseNativeParticlesWithoutApplyingDamage(){
  var target=api(ShipAPI.class,(n,a)->n.equals("getVelocity")?new Vector2f(3,4):null);
  for(boolean shield:List.of(false,true)){int[] counts={0,0};var engine=api(CombatEngineAPI.class,(n,a)->{switch(n){
   case "applyDamage","spawnProjectile","spawnDamagingExplosion"->fail("visual feedback must not execute damage or scripts");
   case "addHitParticle"->{assertEquals(new Vector2f(10,20),a[0]);counts[0]++;}
   case "addSmoothParticle"->counts[1]++;
  }return null;});assertTrue(CoopCombatImpactVisuals.show(engine,target,new Vector2f(10,20),shield,null));assertArrayEquals(new int[]{1,1},counts);}
 }
 @Test void zeroDamageCollisionStillEmitsGlowAndEndsNativeRayWithoutMovingItsEndpoints(){
  var f=new CoopD11AWWeaponsTest.Rig();var ray=CoopD11BLNativeGeometryTest.ray(f);var n=f.registry();n.observe(1000);n.claim(CoopD11UNativePresentationTest.bullet(),f.ship,1000);n.guard(f.ship);
  var listener=(DamageDealtModifier)f.listeners.get(0);
  listener.modifyDamageDealt(ray,f.ship,ray.getDamage(),new Vector2f(20,30),true);
  assertTrue(n.rayStopped(ray));n.retireImpacts();assertFalse(f.present.contains(ray));
  assertTrue(n.claim(CoopD11UNativePresentationTest.bullet(),f.ship,2000).waitForNative(),"late authority sample cannot recreate an ended ray");
  assertTrue(n.consumeImpact("shot",f.ship,f.ship,1016));assertFalse(n.consumeImpact("shot",f.ship,f.ship,1016));n.cleanup();
 }
 @Test void ordinaryProjectileAndConfiguredFighterPiercingAreNotTurnedIntoStoppingRays(){
  var f=new CoopD11AWWeaponsTest.Rig();var n=f.registry();assertFalse(n.stopRay(f.nativeShot(),f.ship,1000));
  var spec=api(ProjectileSpecAPI.class,(m,a)->m.equals("isPassThroughFighters")?true:null);
  var ray=api(DamagingProjectileAPI.class,(m,a)->switch(m){case "getSpawnType"->ProjectileSpawnType.BALLISTIC_AS_BEAM;case "getProjectileSpec"->spec;default->null;});
  var fighter=api(ShipAPI.class,(m,a)->m.equals("isFighter")||m.equals("isAlive")?true:null);
  assertFalse(n.stopRay(ray,fighter,1000));assertFalse(n.rayStopped(ray));n.cleanup();
 }
 @Test void authorityHitEndsFallbackRayAndOldSnapshotsCannotRespawnIt(){
  var f=new CoopD11AWWeaponsTest.Rig();var ray=CoopD11BLNativeGeometryTest.ray(f);f.present.clear();int[] spawns={0};
  var engine=api(CombatEngineAPI.class,(m,a)->{if(m.equals("spawnProjectile")){f.present.add(ray);spawns[0]++;return ray;}return CoopD11BJWorldFireTest.invoke(f.engine,m,a);});
  var p=new CoopCombatNativePresentation(engine,id->f.ship,CoopCombatSyncDetail.LIGHT);p.nativeWeapons(s->true,s->false,()->0);
  var hit=new CoopCombatAuthorityFrame.HitEvent("hit",2,CoopD11UNativePresentationTest.SHIP,CoopD11UNativePresentationTest.SHIP,"shot",25,0,true,false,true,20,30);
  var entities=List.of(CoopD11UNativePresentationTest.bullet());
  p.offer(CoopD11UNativePresentationTest.frame(1,entities,List.of(),List.of(),List.of()),1000);p.advance(1000);p.advance(1041);assertEquals(1,spawns[0]);
  p.offer(CoopD11UNativePresentationTest.frame(2,entities,List.of(),List.of(hit),List.of()),1050);p.advance(1050);assertFalse(f.present.contains(ray));
  p.offer(CoopD11UNativePresentationTest.frame(3,entities,List.of(),List.of(),List.of()),1400);p.advance(1400);assertEquals(1,spawns[0]);p.cleanup();
 }
}
