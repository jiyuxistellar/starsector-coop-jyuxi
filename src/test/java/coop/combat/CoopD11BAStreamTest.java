package coop.combat;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopD11APRegressionTest.*;
import static coop.combat.CoopCombatEntityStream.*;
class CoopD11BAStreamTest {
 static byte[] removal(CoopCombatAuthorityFrame.Removal r){var o=new CoopCombatAuthorityFrameBinary.Output(64);o.writeByte(REMOVAL);o.record(r);return o.finish();}
 @Test void movementOnlyBatchDoesNotCopyExistingEventLedgers(){var r=receiver();var f=fixture(1);var id=f.entities().get(0).entityId();raw(r,f,removal(new CoopCombatAuthorityFrame.Removal(id,1,true)));long copied=r.rollbackCopiedEntries;raw(r,fixture(2));assertEquals(copied,r.rollbackCopiedEntries);assertEquals(1,r.flush(1200).removals().size());}
 @Test void splitBatchesRunMaintenanceOnlyOncePerAuthorityTick(){var r=receiver();var f=fixture(1);for(int i=0;i<40;i++)raw(r,f);assertEquals(40,r.acceptedBatches);assertEquals(1,r.maintenancePasses);raw(r,fixture(2));assertEquals(2,r.maintenancePasses);}
 @Test void removalLedgerIsRolledBackWhenLaterRecordFails(){
  var r=receiver();var f=fixture(1);raw(r,f,profileRecord(1,profile(f,1)),armorRecord(1,armor(f,1)),dynamic(f,1,1,1));r.flush(1100);
  var n=fixture(2);var bad=armorRecord(1,new Armor(1,0,0,""));
  assertThrows(IllegalArgumentException.class,()->raw(r,n,removal(new CoopCombatAuthorityFrame.Removal(f.entities().get(0).entityId(),2,true)),bad));
  raw(r,fixture(3),dynamic(fixture(3),1,1,1));var result=r.flush(1300);assertEquals(1,result.entities().size());assertTrue(result.removals().isEmpty());
 }
}
