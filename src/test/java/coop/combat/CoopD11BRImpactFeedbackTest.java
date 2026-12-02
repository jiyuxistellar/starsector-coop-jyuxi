package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.ProjectileSpecAPI;
import org.lwjgl.util.vector.Vector2f;
import org.junit.jupiter.api.Test;
import java.awt.Color;
import java.util.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopD11UNativePresentationTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Public API rendering calls and event timing only; not Windows/OpenGL visual acceptance. */
class CoopD11BRImpactFeedbackTest {
 static CoopCombatAuthorityFrame.HitEvent hit(String id,long tick,boolean shield){return new CoopCombatAuthorityFrame.HitEvent(id,tick,SHIP,SHIP,"shot",100,0,shield,false,true,10,20);}
 static CoopCombatAuthorityFrame f(long tick,List<CoopCombatAuthorityFrame.HitEvent> hits){return frame(tick,List.of(),List.of(),hits,List.of());}
 @Test void fastIncomingSnapshotsCannotSkipTheirHitFeedback(){
  var fixture=new Fixture();var p=fixture.create();p.offer(f(1,List.of()),1000);
  p.offerWeapons(f(2,List.of(hit("short-lived",2,false))),1010);p.offer(f(3,List.of()),1020);p.advance(1020);
  assertTrue(fixture.particles>=4);assertTrue(p.statistics().contains("hitFeedback=1"));
  int count=fixture.particles;p.offer(f(4,List.of(hit("short-lived",2,false))),1040);p.advance(1040);assertEquals(count,fixture.particles);p.cleanup();
 }
 @Test void pendingHitWaitsForItsTargetInsteadOfDisappearingWithNextFrame(){
  var fixture=new Fixture();boolean[] exists={false};var p=new CoopCombatNativePresentation(fixture.engine,id->exists[0]?fixture.ship:null);
  p.offer(f(1,List.of(hit("waiting",1,true))),1000);p.advance(1000);assertEquals(0,fixture.particles);
  p.offer(f(2,List.of()),1050);exists[0]=true;p.advance(1050);assertTrue(fixture.particles>0);assertTrue(p.statistics().contains("pendingHitFeedback=0"));p.cleanup();
 }
 @Test void expiredUnknownTargetDoesNotCreateLatePhantomHits(){
  var fixture=new Fixture();boolean[] exists={false};var p=new CoopCombatNativePresentation(fixture.engine,id->exists[0]?fixture.ship:null);
  p.offer(f(1,List.of(hit("expired",1,false))),1000);p.advance(1000);p.offer(f(2,List.of()),2301);exists[0]=true;p.advance(2301);
  assertEquals(0,fixture.particles);assertTrue(p.statistics().contains("expiredHitFeedback=1"));p.cleanup();
 }
 @Test void aRepeatedExpiredEventCannotReenterTheFeedbackQueue(){
  var fixture=new Fixture();boolean[] exists={false};var p=new CoopCombatNativePresentation(fixture.engine,id->exists[0]?fixture.ship:null);
  var old=hit("expired-again",1,false);p.offer(f(1,List.of(old)),1000);p.advance(1000);p.offer(f(2,List.of()),2301);p.advance(2301);
  exists[0]=true;p.offer(f(3,List.of(old)),2400);p.advance(2400);assertEquals(0,fixture.particles);assertTrue(p.statistics().contains("pendingHitFeedback=0"));p.cleanup();
 }
 @Test void visibleFeedbackIsBudgetedAndQueuedRatherThanDumpedInOneFrame(){
  var fixture=new Fixture();var p=fixture.create();var hits=new ArrayList<CoopCombatAuthorityFrame.HitEvent>();for(int i=0;i<50;i++)hits.add(hit("hit"+i,1,false));
  p.offer(f(1,hits),1000);p.advance(1000);assertTrue(p.statistics().contains("hitFeedback=24 "));p.advance(1016);assertTrue(p.statistics().contains("hitFeedback=48 "));p.advance(1032);assertTrue(p.statistics().contains("hitFeedback=50 "));p.cleanup();assertTrue(p.statistics().contains("pendingHitFeedback=0"));
 }
 @Test void ballisticHullAndShieldImpactsHaveSparksWithZeroLocalDamage(){
  for(boolean shield:List.of(false,true)){
   int[] counts={0,0};var target=api(ShipAPI.class,(m,a)->m.equals("getVelocity")?new Vector2f(2,3):null);
   var spec=api(ProjectileSpecAPI.class,(m,a)->m.equals("getHitGlowRadius")?80f:m.equals("getFringeColor")?Color.ORANGE:null);
   var shot=api(DamagingProjectileAPI.class,(m,a)->m.equals("getProjectileSpec")?spec:m.equals("getVelocity")?new Vector2f(500,0):null);
   var engine=api(CombatEngineAPI.class,(m,a)->{
    if(Set.of("applyDamage","spawnProjectile","spawnDamagingExplosion").contains(m))fail("effects cannot cause damage or scripts");
    if(m.equals("addHitParticle")){counts[0]++;assertTrue((float)a[3]>0);}if(m.equals("spawnExplosion"))counts[1]++;return null;});
   assertTrue(CoopCombatImpactVisuals.show(engine,target,new Vector2f(10,20),shield,shot));assertEquals(7,counts[0]);assertEquals(shield?0:1,counts[1]);
  }
 }
 @Test void zeroConfiguredGlowRadiusUsesNativeProjectileLengthFallback(){
  float[] size={0};var spec=api(ProjectileSpecAPI.class,(m,a)->m.equals("getLength")?40f:null);
  var shot=api(DamagingProjectileAPI.class,(m,a)->m.equals("getProjectileSpec")?spec:null);var target=api(ShipAPI.class,(m,a)->null);
  var engine=api(CombatEngineAPI.class,(m,a)->{if(m.equals("addHitParticle")&&size[0]==0)size[0]=(float)a[2];return null;});
  assertTrue(CoopCombatImpactVisuals.show(engine,target,new Vector2f(),false,shot));assertEquals(80,size[0]);
 }
 @Test void cachedProjectileAppearanceSurvivesProjectileOmissionBeforeImpact(){
  var fixture=new Fixture();var spec=api(ProjectileSpecAPI.class,(m,a)->m.equals("getHitGlowRadius")?120f:null);
  fixture.projectile=api(DamagingProjectileAPI.class,(m,a)->switch(m){case "getProjectileSpec"->spec;case "getLocation"->fixture.position;case "getVelocity"->fixture.velocity;case "getDamage"->fixture.damage;default->null;});
  float[] size={0};var engine=api(CombatEngineAPI.class,(m,a)->{if(m.equals("addHitParticle")&&size[0]==0)size[0]=(float)a[2];return CoopD11BJWorldFireTest.invoke(fixture.engine,m,a);});
  var p=new CoopCombatNativePresentation(engine,id->fixture.ship);p.offer(frame(1,List.of(bullet()),List.of(),List.of(),List.of()),1000);p.advance(1000);
  p.offer(f(2,List.of()),1050);p.advance(1050);assertTrue(fixture.present.isEmpty());p.offer(f(3,List.of(hit("late",3,false))),1100);p.advance(1100);
  assertEquals(120,size[0]);p.cleanup();
 }
 @Test void malformedModAppearanceKeepsAFallbackInsteadOfDroppingTheHit(){
  var target=api(ShipAPI.class,(m,a)->null);var shot=api(DamagingProjectileAPI.class,(m,a)->{if(m.equals("getProjectileSpec"))throw new IllegalStateException("mod spec unavailable");return null;});
  int[] count={0};var engine=api(CombatEngineAPI.class,(m,a)->{if(m.equals("addHitParticle"))count[0]++;return null;});assertTrue(CoopCombatImpactVisuals.show(engine,target,new Vector2f(),false,shot));assertTrue(count[0]>0);
 }
 @Test void ordinaryBeamFeedbackDoesNotBecomeACannonExplosion(){
  var fixture=new Fixture();var p=fixture.create();var beam=new CoopCombatAuthorityFrame.HitEvent("beam",1,SHIP,SHIP,"",5,0,true,false,true,10,20);
  p.offer(f(1,List.of(beam)),1000);p.advance(1000);assertEquals(1,fixture.particles);p.cleanup();
 }
}
