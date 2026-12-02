package coop.combat;
import com.fs.starfarer.api.combat.*;
import java.lang.reflect.Proxy;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11AYBaselineTest {
 static CoopCombatVisualMotion.Pose pose(float x){return new CoopCombatVisualMotion.Pose(x,0,0);}
 static CoopCombatSnapshotBuffer.MotionSample sample(long tick,float x,float velocity,long at){var b=CoopD11AUMotionTest.frame(tick,at,x);var e=b.entities().get(0);var ship=new CoopCombatAuthorityFrame.EntityState(e.entityId(),e.ownerPlayerId(),e.kind(),e.side(),e.specId(),e.displayName(),x,0,velocity,0,0,0,1,0,0,true);return new CoopCombatSnapshotBuffer.MotionSample(ship,tick,at,at);}
 @Test void uninterruptedPacketsMustNotKeepRestartingTheSameCorrection(){var p=new CoopCombatRemoteMotion();p.sample(pose(0),1,1000,0,0,0);float x=0;for(int i=2;i<=30;i++)x=p.sample(pose(100),i,1000+(i-1)*16,0,0,0).x();assertTrue(x>95,"normal subsequent packets must let the original correction finish");}
 @Test void localCorrectionAfterAFrameHitchHasABoundedStep(){var r=new CoopD11AVRuntimeTest.Rig();var p=new CoopCombatLocalMotion();p.apply(r.ship,sample(1,0,0,1000),pose(0),1000);r.f.location.x=1200;p.apply(r.ship,sample(2,0,0,1100),pose(0),1100);assertTrue(1200-r.f.location.x<=80.01,"a delayed callback must not become a huge pullback");}
 @Test void aFastLocalShipKeepsItsSmallLongitudinalPredictionLead(){var r=new CoopD11AVRuntimeTest.Rig();var p=new CoopCombatLocalMotion();p.apply(r.ship,sample(1,0,1000,1000),pose(0),1000);r.f.location.x=116;p.apply(r.ship,sample(2,16,1000,1016),pose(16),1016);assertEquals(116,r.f.location.x,.001);}
 @Test void anotherEntityBatchDoesNotReapplyOldShipHealth(){
  var r=new CoopD11AVRuntimeTest.Rig();int[] writes={0};
  var ship=(ShipAPI)Proxy.newProxyInstance(ShipAPI.class.getClassLoader(),new Class[]{ShipAPI.class},(p,m,a)->{if(m.getName().equals("setHitpoints"))writes[0]++;return m.invoke(r.ship,a);});
  var engine=(CombatEngineAPI)Proxy.newProxyInstance(CombatEngineAPI.class.getClassLoader(),new Class[]{CombatEngineAPI.class},(p,m,a)->switch(m.getName()){case "getShips"->List.of(ship);case "getPlayerShip"->ship;case "isEntityInPlay"->a[0]==ship;default->m.invoke(r.engine,a);});
  var replica=new CoopCombatEngineReplica(engine,"host",x->{});var f=CoopD11AERuntimeTest.frame(7,0);var e=f.entities().get(0);var actual=new CoopCombatSnapshotBuffer.MotionSample(e,7,f.simulationMillis(),1000);
  replica.offer(f,1000,Map.of(e.entityId(),actual));replica.advance(1000);assertEquals(1,writes[0]);
  replica.offer(CoopD11AERuntimeTest.frame(8,0),1016,Map.of(e.entityId(),actual));replica.advance(1016);assertEquals(1,writes[0]);replica.cleanup();
 }
}
