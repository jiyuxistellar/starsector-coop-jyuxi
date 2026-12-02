package coop.combat;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
/** API simulation: advances native vectors without running the game engine. */
class CoopD11AZNativeRemoteTest {
 static final class Rig {
  final CoopCombatEngineReplicaTest.Fixture f=new CoopCombatEngineReplicaTest.Fixture();
  final CoopCombatEngineReplica replica=new CoopCombatEngineReplica(f.engine,"guest",r->{});
  Rig(){f.ships.add(f.ship);}
  void offer(long tick,float x,long now){replica.offer(CoopD11AERuntimeTest.frame(tick,x),now);replica.advance(now);}
 }
 @Test void nativePositionBetweenPacketsIsNotOverwritten(){var r=new Rig();r.offer(7,0,1000);r.f.location.set(5,8);r.replica.advance(1016);assertEquals(5,r.f.location.x);assertEquals(8,r.f.location.y);r.replica.cleanup();}
 @Test void nativeVelocityAndRotationBetweenPacketsAreNotOverwritten(){var r=new Rig();r.offer(7,0,1000);r.f.velocity.set(42,43);r.f.writes.put("setFacing",77f);r.f.writes.put("setAngularVelocity",9f);r.replica.advance(1016);assertEquals(42,r.f.velocity.x);assertEquals(77f,r.f.writes.get("setFacing"));assertEquals(9f,r.f.writes.get("setAngularVelocity"));r.replica.cleanup();}
 @Test void freshSequenceSmoothsSmallRemotePoseError(){var r=new Rig();r.offer(7,0,1000);r.offer(8,20,1100);assertTrue(r.f.location.x>0&&r.f.location.x<20);r.replica.cleanup();}
 @Test void unrelatedBatchDoesNotRewriteRemoteMotion(){var r=new Rig();var frame=CoopD11AERuntimeTest.frame(7,0);var e=frame.entities().get(0);var sample=new CoopCombatSnapshotBuffer.MotionSample(e,7,700,1000);r.replica.offer(frame,1000,Map.of(e.entityId(),sample));r.replica.advance(1000);r.f.location.x=17;r.replica.offer(CoopD11AERuntimeTest.frame(8,0),1016,Map.of(e.entityId(),sample));r.replica.advance(1016);assertEquals(17,r.f.location.x);r.replica.cleanup();}
}
