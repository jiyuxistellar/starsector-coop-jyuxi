package coop.combat;
import com.fs.starfarer.api.combat.*;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11AYStateApplicationTest {
 static class World {
  final CoopD11AVRuntimeTest.Rig base=new CoopD11AVRuntimeTest.Rig();int hullWrites,cooldownWrites;
  final WeaponAPI weapon=(WeaponAPI)Proxy.newProxyInstance(WeaponAPI.class.getClassLoader(),new Class[]{WeaponAPI.class},(p,m,a)->{if(m.getName().equals("setRemainingCooldownTo"))cooldownWrites++;return m.invoke(base.f.weapon,a);});
  final ShipAPI ship=(ShipAPI)Proxy.newProxyInstance(ShipAPI.class.getClassLoader(),new Class[]{ShipAPI.class},(p,m,a)->{if(m.getName().equals("setHitpoints"))hullWrites++;if(m.getName().equals("getAllWeapons"))return List.of(weapon);return m.invoke(base.ship,a);});
  final CombatEngineAPI engine=(CombatEngineAPI)Proxy.newProxyInstance(CombatEngineAPI.class.getClassLoader(),new Class[]{CombatEngineAPI.class},(p,m,a)->switch(m.getName()){case "getShips"->List.of(ship);case "getPlayerShip"->ship;case "isEntityInPlay"->a[0]==ship;default->m.invoke(base.engine,a);});
  final CoopCombatEngineReplica replica=new CoopCombatEngineReplica(engine,"host",x->{});
  void offer(long publication,long actual,long now,float hp){
   var b=CoopD11AERuntimeTest.frame(publication,0);var s=b.shipStates().get(0);var detail=new CoopCombatAuthorityFrame.ShipState(s.entityId(),s.variantId(),hp,s.currentFlux(),s.hardFlux(),s.combatReadiness(),s.armorWidth(),s.armorHeight(),s.armor(),s.vents(),s.capacitors(),s.hullMods(),s.wings(),s.phased(),s.alpha(),s.visual());
   var f=new CoopCombatAuthorityFrame(b.sessionId(),b.battleId(),b.authorityPlayerId(),publication,b.simulationMillis(),b.entities(),b.weapons(),b.hitEvents(),List.of(detail),b.removals(),b.beams());var e=f.entities().get(0);
   replica.offer(f,now,Map.of(e.entityId(),new CoopCombatSnapshotBuffer.MotionSample(e,actual,actual*100,1000+(actual-7)*16)));replica.advance(now);
  }
 }
 @Test void repeatedGlobalBatchesDoNotResetNativeCooldown(){var w=new World();w.offer(7,7,1000,123);int before=w.cooldownWrites;for(int n=8;n<15;n++)w.offer(n,7,1000+(n-7)*16,123);assertEquals(before,w.cooldownWrites);w.replica.cleanup();}
 @Test void newActualShipStateStillAppliesHealthImmediately(){var w=new World();w.offer(7,7,1000,123);w.offer(8,8,1016,80);assertEquals(2,w.hullWrites);assertEquals(80f,w.base.f.writes.get("setHitpoints"));w.replica.cleanup();}
 @Test void stateDeduplicationDoesNotDisableNativePilotMovement(){var w=new World();w.offer(7,7,1000,123);w.base.f.location.x=4;w.base.f.velocity.x=100;w.offer(8,7,1016,123);assertEquals(4,w.base.f.location.x);assertEquals(100,w.base.f.velocity.x);w.replica.cleanup();}
 @Test void perEntityRevisionStopsUnrelatedPacketsFromReCorrectingNativeShots(){var f=new CoopD11AWWeaponsTest.Rig();var p=f.presentation();p.setRevisionSampler(id->7);var shot=f.nativeShot();p.offer(CoopD11AWWeaponsTest.frame(1,true,false),1000);p.advance(1000);shot.getLocation().x=200;p.offer(CoopD11AWWeaponsTest.frame(2,true,false),1016);p.advance(1016);assertEquals(200,shot.getLocation().x);p.cleanup();}
 @Test void aNewShotRevisionStillCorrectsTrueLargeDivergence(){var f=new CoopD11AWWeaponsTest.Rig();var p=f.presentation();var tick=new AtomicLong(7);p.setRevisionSampler(id->tick.get());var shot=f.nativeShot();p.offer(CoopD11AWWeaponsTest.frame(1,true,false),1000);p.advance(1000);shot.getLocation().x=2000;tick.incrementAndGet();p.offer(CoopD11AWWeaponsTest.frame(2,true,false),1016);p.advance(1016);assertEquals(20,shot.getLocation().x);p.cleanup();}
 static CoopCombatAuthorityFrame.EntityState fastShot(){var b=CoopD11UNativePresentationTest.bullet();return new CoopCombatAuthorityFrame.EntityState(b.entityId(),b.ownerPlayerId(),b.kind(),b.side(),b.specId(),b.displayName(),b.x(),b.y(),1000,0,b.facing(),b.angularVelocity(),b.hullFraction(),b.fluxLevel(),b.shieldRadius(),b.alive()).withOrigin(b.sourceEntityId(),b.sourceSlotId(),b.sourceWeaponId());}
 @Test void fastLocalProjectileKeepsItsBoundedPredictionLead(){var f=new CoopD11AWWeaponsTest.Rig();var n=f.registry();var shot=f.nativeShot();n.observe(1000);var s=fastShot();assertSame(shot,n.claim(s,f.ship,1000).object());shot.getLocation().x=220;n.correct(s.entityId(),s,new CoopCombatVisualMotion.Pose(20,30,45),7);assertEquals(220,shot.getLocation().x);n.cleanup();}
 @Test void remoteProjectileDoesNotInheritTheLocalPredictionAllowance(){var f=new CoopD11AWWeaponsTest.Rig();f.local=false;var n=f.registry();var shot=f.nativeShot();n.observe(1000);var s=fastShot();n.claim(s,f.ship,1000);shot.getLocation().x=220;n.correct(s.entityId(),s,new CoopCombatVisualMotion.Pose(20,30,45),7);assertTrue(shot.getLocation().x<220);n.cleanup();}
 @Test void localAngularCorrectionIsBoundedAfterAFrameHitch(){var r=new CoopD11AVRuntimeTest.Rig();var p=new CoopCombatLocalMotion();p.apply(r.ship,CoopD11AYBaselineTest.sample(1,0,0,1000),new CoopCombatVisualMotion.Pose(0,0,0),1000);p.apply(r.ship,CoopD11AYBaselineTest.sample(2,0,0,1100),new CoopCombatVisualMotion.Pose(0,0,90),1100);assertTrue((float)r.f.writes.get("setFacing")<=3.201);}
}
