package coop.combat;
import org.junit.jupiter.api.Test;
import com.fs.starfarer.api.combat.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11AWBaselineTest {
 @Test void aReadyLocalPilotCanUseNativeFireCommand(){var r=new CoopD11AVRuntimeTest.Rig();var p=r.replica("host");p.offer(CoopD11AERuntimeTest.frame(7,0),1000);p.advance(1000);r.blocked.clear();p.advance(1016);assertFalse(r.blocked.contains(ShipCommand.FIRE));p.cleanup();}
 @Test void boundReplicaAllowsNativeCollisionFeedbackWithoutEnablingDamage(){var r=new CoopD11AVRuntimeTest.Rig();var p=r.replica("host");p.offer(CoopD11AERuntimeTest.frame(7,0),1000);p.advance(1000);p.advance(1016);assertEquals(CollisionClass.SHIP,r.f.collision);assertEquals(0,r.f.stats.get("getHullDamageTakenMult").getModifiedValue());p.cleanup();}
 @Test void authoritativeHealthAndAmmoContinueToApply(){var r=new CoopD11AVRuntimeTest.Rig();var p=r.replica("host");p.offer(CoopD11AERuntimeTest.frame(7,0),1000);p.advance(1000);assertEquals(123f,r.f.writes.get("setHitpoints"));assertEquals(17,r.f.writes.get("setAmmo"));p.cleanup();}
}
