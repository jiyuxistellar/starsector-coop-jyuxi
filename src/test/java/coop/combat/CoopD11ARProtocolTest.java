package coop.combat;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11ARProtocolTest {
 @Test void fullPositiveIntRangeRoundTrips(){for(int n:new int[]{0,127,128,16383,16384,2097151,2097152,268435455,268435456,Integer.MAX_VALUE}){var o=new CoopCombatAuthorityFrameBinary.Output();o.count(n);var i=new CoopCombatAuthorityFrameBinary.Input(o.finish());assertEquals(n,i.count());assertEquals(0,i.available());}}
 @Test void nativeUnlimitedAmmoDoesNotRejectWholeShipBatch(){var f=CoopD11APRegressionTest.fixture(1);var s=new CoopCombatNativeRuntime.State(0,false,"system",0,Integer.MAX_VALUE,0,0,Integer.MAX_VALUE,List.of(),List.of());var r=CoopD11APRegressionTest.receiver();CoopD11APRegressionTest.deliver(r,CoopD11APRegressionTest.sender().encode(f,Map.of(f.entities().get(0).entityId(),s),1100),1100);assertEquals(f,r.flush(1100));assertEquals(s,r.nativeStates().get(f.entities().get(0).entityId()));assertEquals(0,r.rejectedBatches);}
 @Test void oversizedAndTruncatedVarintsStillFail(){for(byte[] b:new byte[][]{{(byte)128},{(byte)255,(byte)255,(byte)255,(byte)255,8},{(byte)128,(byte)128,(byte)128,(byte)128,(byte)128,0}})assertThrows(IllegalArgumentException.class,()->new CoopCombatAuthorityFrameBinary.Input(b).count());}
}
