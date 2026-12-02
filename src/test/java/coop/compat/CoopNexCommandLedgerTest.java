package coop.compat;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static coop.compat.CoopNexCommandLedger.*;
class CoopNexCommandLedgerTest {
 static Offer offer(String asset){return new Offer("offer-"+asset,"GROUND_MOVE",asset,"target","revision","移动","主机资产");}
 @Test void duplicateAndSavedReceiptNeverExecuteTwice(){Map<String,Object> data=new HashMap<>();var l=new CoopNexCommandLedger(data);var o=offer("unit");var n=new AtomicInteger();l.submit("B","r",o);l.decide("B","r",true,x->{n.incrementAndGet();return "ok";});l=new CoopNexCommandLedger(data);assertEquals(Status.APPLIED,l.submit("B","r",o).status());l.decide("B","r",true,x->{n.incrementAndGet();return "bad";});assertEquals(1,n.get());}
 @Test void threeOwnersMayUseSameRequestIdWithoutSharingReceipts(){var l=new CoopNexCommandLedger(new HashMap<>());for(String p:List.of("B","C","D"))l.submit(p,"same",offer(p));l.decide("C","same",false,o->fail());assertEquals(Status.WAITING,l.find("B","same").status());assertEquals(Status.REJECTED,l.view("C").get(0).status());assertEquals(3,l.view(null).size());}
 @Test void partialMutationQuarantinesAssetAndReviewDoesNotRetry(){var l=new CoopNexCommandLedger(new HashMap<>());var o=offer("unit");var n=new AtomicInteger();l.submit("B","r",o);assertEquals(Status.UNCERTAIN,l.decide("B","r",true,x->{n.incrementAndGet();throw new Exception();}).status());assertEquals(Status.REJECTED,l.submit("C","next",o).status());l.reviewed("B","r");assertEquals(1,n.get());assertEquals(Status.WAITING,l.submit("C","third",o).status());}
 @Test void reentrantAndInterruptedExecutionNeverRepeat(){Map<String,Object> data=new HashMap<>();var l=new CoopNexCommandLedger(data);l.submit("B","r",offer("unit"));l.decide("B","r",true,o->{assertEquals(Status.RUNNING,l.decide("B","r",true,x->fail()).status());var restored=new CoopNexCommandLedger(new HashMap<>(data));assertEquals(Status.UNCERTAIN,restored.find("B","r").status());return "ok";});}
 @Test void changedPayloadAndStalePreconditionAreRejected(){var l=new CoopNexCommandLedger(new HashMap<>());l.submit("B","r",offer("one"));assertThrows(IllegalArgumentException.class,()->l.submit("B","r",offer("two")));assertEquals(Status.REJECTED,l.decide("B","r",true,o->{throw new PreconditionFailed("stale");}).status());}
 @Test void pendingCapsAndCorruptSavedTypeFailWithoutErasingHistory(){var l=new CoopNexCommandLedger(new HashMap<>());for(int i=0;i<8;i++)l.submit("B","r"+i,offer("u"+i));assertEquals(Status.REJECTED,l.submit("B","overflow",offer("n")).status());Map<String,Object> data=new HashMap<>();data.put(KEY,42L);assertThrows(IllegalStateException.class,()->new CoopNexCommandLedger(data));assertEquals(42L,data.get(KEY));}
}
