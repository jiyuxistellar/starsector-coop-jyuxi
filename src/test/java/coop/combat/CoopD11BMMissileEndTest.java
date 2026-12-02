package coop.combat;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.*;
import java.awt.Color;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Deterministic lifecycle/API simulations, not Windows graphical gameplay acceptance. */
class CoopD11BMMissileEndTest {
 static final String ID="ce1.aG9zdA.bWlzc2lsZQ";
 static CoopCombatAuthorityFrame.HitEvent end(String prefix){return new CoopCombatAuthorityFrame.HitEvent(prefix+"event",2,"",ID,ID,0,0,false,true,true,70,80);}
 static CoopCombatAuthorityFrame frame(long tick,List<CoopCombatAuthorityFrame.EntityState> entities,List<CoopCombatAuthorityFrame.HitEvent> hits){return new CoopCombatAuthorityFrame("s","b","host",tick,tick*100,entities,List.of(),hits);}
 static CoopCombatAuthorityFrame.EntityState missile(){return new CoopCombatAuthorityFrame.EntityState(ID,"host",CoopSharedCombatFrame.EntityKind.MISSILE,CoopSharedCombatFrame.Side.FRIENDLY,"hammer","",10,20,5,6,90,0,1,0,0,true);}
 @Test void interceptedMissileGetsNativeExplosionWithoutAShipTargetAndDuplicatesAreIgnored(){
  int[] count={0};var engine=api(CombatEngineAPI.class,(m,a)->{if(m.equals("spawnExplosion")){count[0]++;assertEquals(new Vector2f(70,80),a[0]);}return null;});
  var p=new CoopCombatNativePresentation(engine,id->null);
  p.offer(frame(1,List.of(missile()),List.of()),1000);p.advance(1000);
  p.offer(frame(2,List.of(),List.of(end(CoopCombatMissileEndCapture.DESTROYED))),1016);p.advance(1016);p.advance(1032);
  p.offer(frame(3,List.of(),List.of(end(CoopCombatMissileEndCapture.DESTROYED))),1048);p.advance(1048);
  assertEquals(1,count[0]);p.cleanup();
 }
 @Test void omissionStaleFrameAndCleanupCannotInventExplosions(){
  var engine=api(CombatEngineAPI.class,(m,a)->{if(m.equals("spawnExplosion")||m.equals("spawnDamagingExplosion"))fail("cleanup is not detonation");return null;});
  var p=new CoopCombatNativePresentation(engine,id->null);p.offer(frame(1,List.of(missile()),List.of()),1000);p.advance(1000);p.advance(2000);
  p.offer(frame(2,List.of(),List.of()),2016);p.advance(2016);p.cleanup();
 }
 @Test void terminalFeedbackSurvivesTextBinaryAndCompressedEntityStream(){
  var f=frame(2,List.of(),List.of(end(CoopCombatMissileEndCapture.IMPACT)));
  assertEquals(f,CoopCombatAuthorityFrame.decodeBody(f.encodeBody()));assertEquals(f,CoopCombatAuthorityFrameBinary.decode(CoopCombatAuthorityFrameBinary.encode(f)));
  var sender=new CoopCombatEntityStream.Sender("s","b","host");var receiver=new CoopCombatEntityStream.Receiver("s","b","host");
  CoopD11APRegressionTest.deliver(receiver,sender.encode(f,Map.of(),1000),1000);var result=receiver.flush(1000);assertNotNull(result);assertEquals(f.hitEvents(),result.hitEvents());
 }
 @Test void ordinaryDamageOrMalformedSelfTargetCannotBecomeAnExplosion(){
  var e=new CoopCombatMissileExplosions();var engine=api(CombatEngineAPI.class,(m,a)->{fail("not a missile terminal");return null;});
  assertFalse(e.event(engine,new CoopCombatAuthorityFrame.HitEvent("normal",2,"",ID,ID,10,0,false,true,true,1,2)));
  assertFalse(e.event(engine,new CoopCombatAuthorityFrame.HitEvent("missile-impact:fake",2,"",ID,"other",0,0,false,true,true,1,2)));
 }
 @Test void captureOnlyEmitsWhenDisappearanceHasImpactOrDestructionEvidence(){
  var observer=new CoopCombatMissileEndCapture();boolean[] dead={false},fizzle={false},impact={false};int[] count={0};
  var m=api(MissileAPI.class,(n,a)->switch(n){case "getHitpoints"->dead[0]?0f:10f;case "didDamage"->impact[0];case "isExpired"->dead[0];case "isFizzling"->fizzle[0];default->null;});
  observer.observe(List.of(m),1000,x->{if(observer.first(x,1000))count[0]++;});observer.observe(List.of(),1016,x->{if(observer.first(x,1016))count[0]++;});assertEquals(0,count[0]);
  dead[0]=true;observer.observe(List.of(),1032,x->{if(observer.first(x,1032))count[0]++;});observer.observe(List.of(),1048,x->{if(observer.first(x,1048))count[0]++;});assertEquals(1,count[0]);
  observer.clear();fizzle[0]=true;observer.observe(List.of(m),2000,x->fail("fizzle is not an interception"));assertEquals(1,count[0]);
 }
 @Test void configuredExplosionIsClonedAndStrippedOfAllLocalDamageAndScripts(){
  var original=new DamagingExplosionSpec(.3f,100,50,1000,500,CollisionClass.PROJECTILE_FF,CollisionClass.PROJECTILE_FF,3,4,.5f,15,Color.ORANGE,Color.WHITE);
  original.setEffect((p,t,l,s,r,e)->{});
  var spec=api(MissileSpecAPI.class,(n,a)->n.equals("getExplosionSpec")?original:null);
  var missile=api(MissileAPI.class,(n,a)->n.equals("getSpec")?spec:null);
  var effects=new CoopCombatMissileExplosions();effects.remember(frame(1,List.of(missile()),List.of()),Map.of(ID,missile),1000);
  int[] count={0};var engine=api(CombatEngineAPI.class,(n,a)->{if(n.equals("spawnDamagingExplosion")){var visual=(DamagingExplosionSpec)a[0];assertNotSame(original,visual);assertEquals(0,visual.getMaxDamage());assertEquals(0,visual.getMinDamage());assertEquals(CollisionClass.NONE,visual.getCollisionClass());assertEquals(CollisionClass.NONE,visual.getCollisionClassIfByFighter());assertNull(visual.getEffect());assertNull(a[1]);assertEquals(original.getRadius(),visual.getRadius());count[0]++;}return null;});
  effects.event(engine,end(CoopCombatMissileEndCapture.IMPACT));assertEquals(1,count[0]);assertEquals(1000,original.getMaxDamage());assertNotNull(original.getEffect());
 }
 @Test void authoritativeCaptureRetainsAnExplicitEndAfterTheMissileLeavesTheEngine(){
  for(boolean impact:List.of(false,true)){
   var live=new ArrayList<MissileAPI>();boolean[] ended={false};
   var m=api(MissileAPI.class,(n,a)->switch(n){
    case "getHitpoints"->ended[0]&&!impact?0f:10f;case "isExpired"->ended[0];case "didDamage"->ended[0]&&impact;
    case "getLocation"->new Vector2f(70,80);case "getVelocity"->new Vector2f(5,6);case "getProjectileSpecId"->"hammer";default->null;});
   var engine=api(CombatEngineAPI.class,(n,a)->switch(n){case "getShips","getProjectiles"->List.of();case "getMissiles"->live;default->null;});
   live.add(m);var capture=new CoopCombatAuthorityCapture();capture.capture(engine,"s","b","host",1,null,1000);
   ended[0]=true;live.clear();var f=capture.capture(engine,"s","b","host",2,null,1016);
   assertEquals(1,f.hitEvents().size());var e=f.hitEvents().get(0);assertTrue(CoopCombatMissileEndCapture.terminal(e));assertEquals(70,e.hitX());assertEquals(80,e.hitY());
   assertTrue(e.eventId().startsWith(impact?CoopCombatMissileEndCapture.IMPACT:CoopCombatMissileEndCapture.DESTROYED));
   assertEquals(e.eventId(),capture.capture(engine,"s","b","host",3,null,1032).hitEvents().get(0).eventId());
   assertTrue(capture.capture(engine,"s","b","host",4,null,1900).hitEvents().isEmpty());capture.cleanup(engine);
  }
 }
 @Test void expiredMissileWithoutDamageOrDestroyedHullDoesNotInventATerminalEvent(){
  var live=new ArrayList<MissileAPI>();boolean[] expired={false};
  var m=api(MissileAPI.class,(n,a)->switch(n){case "getHitpoints"->10f;case "isExpired"->expired[0];case "getLocation","getVelocity"->new Vector2f();case "getProjectileSpecId"->"hammer";default->null;});
  var engine=api(CombatEngineAPI.class,(n,a)->switch(n){case "getShips","getProjectiles"->List.of();case "getMissiles"->live;default->null;});
  live.add(m);var capture=new CoopCombatAuthorityCapture();capture.capture(engine,"s","b","host",1,null,1000);
  expired[0]=true;live.clear();assertTrue(capture.capture(engine,"s","b","host",2,null,1016).hitEvents().isEmpty());capture.cleanup(engine);
 }
 @Test void lostTerminalPacketIsRetriedWithoutRepeatingItEveryCombatFrame(){
  var sender=new CoopCombatEntityStream.Sender("s","b","host");var receiver=new CoopCombatEntityStream.Receiver("s","b","host");
  var hit=end(CoopCombatMissileEndCapture.DESTROYED);
  sender.encode(frame(2,List.of(),List.of(hit)),Map.of(),1000); // deliberately lose first packet
  sender.encode(frame(3,List.of(),List.of(hit)),Map.of(),1016);assertEquals(1,sender.terminalEventsSent);
  var packets=sender.encode(frame(4,List.of(),List.of(hit)),Map.of(),1100);assertEquals(2,sender.terminalEventsSent);
  CoopD11APRegressionTest.deliver(receiver,packets,1100);assertEquals(List.of(hit),receiver.flush(1100).hitEvents());
 }
 @Test void proximityFuseRequiresRealExplosionEvidenceFromTheSameSourceAndPoint(){
  var observer=new CoopCombatMissileEndCapture();var source=api(ShipAPI.class,(n,a)->null);
  var m=api(MissileAPI.class,(n,a)->switch(n){case "getSource"->source;case "getHitpoints"->10f;case "getLocation"->new Vector2f(70,80);default->null;});
  var spec=new DamagingExplosionSpec(.3f,100,50,1,0,CollisionClass.NONE,CollisionClass.NONE,1,1,.2f,1,Color.ORANGE,Color.WHITE);
  var blast=api(DamagingProjectileAPI.class,(n,a)->switch(n){case "getExplosionSpecIfExplosion"->spec;case "getSource"->source;case "getLocation"->new Vector2f(70,80);default->null;});
  observer.track(m,1000);int[] count={0};
  observer.observeNativeExplosions(List.of(blast),List.of(m),1000,(x,impact)->fail("missile still alive"));
  observer.observeNativeExplosions(List.of(blast),List.of(),1016,(x,impact)->{assertTrue(impact);assertSame(m,x);assertTrue(observer.first(x,1016));count[0]++;});
  observer.observeNativeExplosions(List.of(blast),List.of(),1032,(x,impact)->fail("duplicate native blast"));assertEquals(1,count[0]);
 }
 @Test void unrelatedExplosionCannotTurnAHealthyMissingMissileIntoADetonation(){
  var observer=new CoopCombatMissileEndCapture();var source=api(ShipAPI.class,(n,a)->null);
  var m=api(MissileAPI.class,(n,a)->switch(n){case "getSource"->source;case "getHitpoints"->10f;case "getLocation"->new Vector2f(70,80);default->null;});observer.track(m,1000);
  var spec=new DamagingExplosionSpec(.3f,100,50,1,0,CollisionClass.NONE,CollisionClass.NONE,1,1,.2f,1,Color.ORANGE,Color.WHITE);
  var blast=api(DamagingProjectileAPI.class,(n,a)->switch(n){case "getExplosionSpecIfExplosion"->spec;case "getLocation"->new Vector2f(70,80);default->null;});
  observer.observeNativeExplosions(List.of(blast),List.of(),1016,(x,impact)->fail("different source"));
 }
}
