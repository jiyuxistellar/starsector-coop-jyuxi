package coop.combat;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.combat.listeners.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
/** Simulates vanilla's projectile-before-damage/attacking-ship-after-damage callback pair. */
class CoopD11BRContactCaptureTest {
 static class Rig {
  Object observer;ShipHullSpecAPI hull=api(ShipHullSpecAPI.class,(m,a)->m.equals("getHullId")?"wolf":null);
  ShipAPI ship(String id){return api(ShipAPI.class,(m,a)->switch(m){case "getId","getFleetMemberId"->id;case "getHullSpec"->hull;case "getLocation","getVelocity"->new Vector2f();case "isAlive"->true;default->null;});}
  ShipAPI source=ship("source"),target=ship("target");
  DamagingProjectileAPI shot=api(DamagingProjectileAPI.class,(m,a)->m.equals("getSource")?source:m.equals("getLocation")?new Vector2f(999,999):null);
  CombatListenerManagerAPI manager=api(CombatListenerManagerAPI.class,(m,a)->switch(m){case "addListener"->{observer=a[0];yield null;}case "hasListener"->observer==a[0];case "removeListener"->{observer=null;yield null;}default->null;});
  CombatEngineAPI engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "getShips"->List.of(source,target);case "getMissiles","getProjectiles","getBeams"->List.of();case "getPlayerShip"->source;case "getListenerManager"->manager;default->null;});
  ApplyDamageResultAPI result=api(ApplyDamageResultAPI.class,(m,a)->m.equals("getDamageToHull")?10f:null);
  CoopCombatAuthorityCapture capture=new CoopCombatAuthorityCapture();
  Rig(){capture.capture(engine,"s","b","host",1,null);}
  List<CoopCombatAuthorityFrame.HitEvent> hits(){return capture.capture(engine,"s","b","host",2,null).hitEvents();}
 }
 @Test void vanillaShipSourceRetainsProjectileIdentityAndExactContactPoint(){
  var r=new Rig();assertTrue(r.observer instanceof DamageTakenModifier);
  Vector2f point=new Vector2f(10,20);assertNull(((DamageTakenModifier)r.observer).modifyDamageTaken(r.shot,r.target,null,point,true));point.set(50,60);
  ((DamageListener)r.observer).reportDamageApplied(r.source,r.target,r.result);var hits=r.hits();assertEquals(1,hits.size());var hit=hits.get(0);
  assertFalse(hit.projectileEntityId().isEmpty());assertTrue(hit.hasPosition());assertEquals(10,hit.hitX());assertEquals(20,hit.hitY());assertTrue(hit.shieldHit());r.capture.cleanup(r.engine);assertNull(r.observer);
 }
 @Test void contactObservationByItselfCannotCreateAHitOrDamage(){
  var r=new Rig();((DamageTakenModifier)r.observer).modifyDamageTaken(r.shot,r.target,null,new Vector2f(10,20),false);
  assertTrue(r.hits().isEmpty());r.capture.cleanup(r.engine);
 }
 @Test void unrelatedAttackerCannotInheritAStoredProjectileContact(){
  var r=new Rig();((DamageTakenModifier)r.observer).modifyDamageTaken(r.shot,r.target,null,new Vector2f(10,20),true);
  ((DamageListener)r.observer).reportDamageApplied(r.ship("other"),r.target,r.result);var hit=r.hits().get(0);assertTrue(hit.projectileEntityId().isEmpty());assertFalse(hit.hasPosition());r.capture.cleanup(r.engine);
 }
 @Test void nestedContactsOnTheSameTargetResolveInStackOrder(){
  var r=new Rig();var listener=(DamageTakenModifier)r.observer;listener.modifyDamageTaken(r.shot,r.target,null,new Vector2f(1,2),false);listener.modifyDamageTaken(r.shot,r.target,null,new Vector2f(3,4),true);
  ((DamageListener)r.observer).reportDamageApplied(r.source,r.target,r.result);((DamageListener)r.observer).reportDamageApplied(r.source,r.target,r.result);
  var hits=r.hits();assertEquals(2,hits.size());assertEquals(3,hits.get(0).hitX());assertEquals(1,hits.get(1).hitX());r.capture.cleanup(r.engine);
 }
}
