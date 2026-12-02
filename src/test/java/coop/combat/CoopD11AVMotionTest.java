package coop.combat;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11AVMotionTest {
 static CoopCombatSnapshotBuffer.MotionSample sample(long tick,float x,long at){return new CoopCombatSnapshotBuffer.MotionSample(CoopD11AUMotionTest.frame(tick,at,x).entities().get(0),tick,at,at);}
 static CoopCombatVisualMotion.Pose target(float x){return new CoopCombatVisualMotion.Pose(x,0,0);}
 @Test void nativePhysicsBetweenSamplesKeepsVelocityAndPosition(){var f=new CoopD11AVRuntimeTest.Rig();var p=new CoopCombatLocalMotion();p.apply(f.ship,sample(1,0,1000),target(0),1000);f.f.location.x=7;f.f.velocity.x=123;p.apply(f.ship,sample(1,0,1000),target(0),1016);assertEquals(7,f.f.location.x);assertEquals(123,f.f.velocity.x);}
 @Test void smallPredictionLeadDoesNotCausePeriodicPullBack(){var r=new CoopD11AVRuntimeTest.Rig();var p=new CoopCombatLocalMotion();p.apply(r.ship,sample(1,0,1000),target(0),1000);r.f.location.x=9;p.apply(r.ship,sample(2,4,1016),target(4),1016);assertEquals(9,r.f.location.x);}
 @Test void ordinaryAuthorityErrorConvergesWithoutTeleport(){var r=new CoopD11AVRuntimeTest.Rig();var p=new CoopCombatLocalMotion();p.apply(r.ship,sample(1,0,1000),target(0),1000);r.f.location.x=100;float before=r.f.location.x;for(int i=2;i<=32;i++){p.apply(r.ship,sample(i,0,1000+i*16),target(0),1000+i*16);assertTrue(r.f.location.x<=before);before=r.f.location.x;}assertTrue(r.f.location.x<=8);assertTrue(r.f.location.x>0);}
 @Test void authorityTeleportAndInvalidLocalCoordinateAreCorrectedImmediately(){var r=new CoopD11AVRuntimeTest.Rig();var p=new CoopCombatLocalMotion();p.apply(r.ship,sample(1,0,1000),target(0),1000);p.apply(r.ship,sample(2,2000,1016),target(2000),1016);assertEquals(2000,r.f.location.x);r.f.location.x=Float.NaN;p.apply(r.ship,sample(3,4,1032),target(4),1032);assertEquals(4,r.f.location.x);}
 @Test void resetDoesNotCarryPredictionAcrossBattles(){var r=new CoopD11AVRuntimeTest.Rig();var p=new CoopCombatLocalMotion();p.apply(r.ship,sample(9,0,1000),target(0),1000);r.f.location.x=5;p.clear();p.apply(r.ship,sample(1,42,1016),target(42),1016);assertEquals(42,r.f.location.x);}
}
