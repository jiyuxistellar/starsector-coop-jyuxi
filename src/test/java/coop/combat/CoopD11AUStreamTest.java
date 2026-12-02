package coop.combat;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopD11APRegressionTest.*;
import static coop.combat.CoopCombatEntityStream.*;
class CoopD11AUStreamTest {
 @Test void unrelatedProjectileBatchCannotReTimestampAShipSample() {
  var r=receiver();var f=fixture(1);raw(r,f,profileRecord(1,profile(f,1)),armorRecord(1,armor(f,1)),dynamic(f,1,1,1));
  r.flush(1100);String id=f.entities().get(0).entityId();var initial=r.motionSamples().get(id);
  var shot=CoopD11ANRegressionTest.missile();
  var n=new CoopCombatAuthorityFrame("s","b","host",2,200,List.of(shot),List.of(),List.of()).withAuthorityMillis(1200);
  raw(r,n,profileRecord(2,profile(n,1)),dynamicRecord(2,profile(n,1),null,shot,null,List.of(),null));
  var merged=r.flush(1200);assertEquals(2,merged.entities().size());assertEquals(initial,r.motionSamples().get(id));
  assertEquals(100,initial.simulationMillis());assertEquals(1100,initial.receivedAt());
  assertEquals(200,r.motionSamples().get(shot.entityId()).simulationMillis());
  raw(r,f,dynamic(f,1,1,1));r.flush(1250);assertEquals(initial,r.motionSamples().get(id));
 }
}
