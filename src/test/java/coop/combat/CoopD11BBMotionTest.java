package coop.combat;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
/** Deterministic API simulation, NOT a running Starsector/Windows test. */
class CoopD11BBMotionTest {
 static CoopCombatSnapshotBuffer.MotionSample sample(long tick,float x,long at){return CoopD11AYBaselineTest.sample(tick,x,100,at);}
 @Test void packetGapDoesNotStopRemoteShip(){var f=new CoopCombatEngineReplicaTest.Fixture();var m=new CoopCombatNativeRemoteMotion();var s=sample(1,0,1000);m.apply(f.ship,s,s.state(),1,1000);m.apply(f.ship,s,s.state(),1,1600);assertEquals(100,f.velocity.x);assertEquals(0,m.stops());}
 @Test void shortGapDoesNotRevokeLocalControl(){var r=new CoopD11AVRuntimeTest.Rig();var m=r.replica("host");m.offer(CoopD11AERuntimeTest.frame(7,0),1000);m.advance(1000);r.f.location.x=80;r.blocked.clear();m.advance(1600);assertFalse(r.blocked.contains(com.fs.starfarer.api.combat.ShipCommand.ACCELERATE));assertEquals(80,r.f.location.x,.001);m.cleanup();}
 @Test void smallArrivalErrorDoesNotSnapToPastPosition(){var f=new CoopCombatEngineReplicaTest.Fixture();var m=new CoopCombatNativeRemoteMotion();var s=sample(1,0,1000);m.apply(f.ship,s,s.state(),1,1000);f.location.x=40;var n=sample(2,20,1400);m.apply(f.ship,n,n.state(),2,1400);assertTrue(f.location.x>35,"20 units behind must not reset a moving ship");}
 @Test void reusedLocalTargetDoesNotKeepPulling(){var f=new CoopCombatEngineReplicaTest.Fixture();var m=new CoopCombatLocalMotion();var s=sample(1,0,1000);m.apply(f.ship,s,CoopD11AYBaselineTest.pose(0),1000);f.location.x=100;var n=sample(2,0,1016);m.apply(f.ship,n,CoopD11AYBaselineTest.pose(0),1016);f.location.x=200;m.apply(f.ship,n,CoopD11AYBaselineTest.pose(0),1500);assertEquals(200,f.location.x,.001);}
}
