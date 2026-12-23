package coop.career;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import java.util.*;
import java.util.stream.*;
import static org.junit.jupiter.api.Assertions.*;

class FourPlayerCareerOrdersTest {
    static final List<String> ROOM=List.of("H","A","B","C");

    @TestFactory Stream<DynamicTest> mixedEquipmentSurvivesPartialAcknowledgementAndReload() {
        return ROOM.stream().flatMap(owner->ROOM.stream().filter(other->!other.equals(owner)).map(other->
                DynamicTest.dynamicTest("mixed equipment "+owner+" / foreign receipt "+other,()->{
                    var draft=new NexEquipmentBasket();
                    assertTrue(draft.change("W:pulse",1));assertTrue(draft.change("F:talon",1));
                    assertTrue(draft.change("W:pulse",1));assertTrue(draft.change("F:talon",-1));assertTrue(draft.change("F:talon",1));
                    var frozen=NexEquipmentBasket.read(draft.encode());
                    assertNotNull(frozen);draft.change("W:pulse",-1);
                    var lines=frozen.delivery("invoice",owner);
                    assertEquals(List.of(1,2),lines.stream().map(CareerTransfers.Effect::quantity).toList());
                    Map<String,Object> save=new LinkedHashMap<>();var transfers=new CareerTransfers(save,"H");
                    assertEquals("PENDING",NexEquipmentBasket.dispatch(transfers,lines));
                    assertEquals(lines,transfers.pending(owner));
                    for(String actor:ROOM)if(!actor.equals(owner))assertTrue(transfers.pending(actor).isEmpty());
                    transfers.acknowledge(other,lines.get(0).id(),"APPLIED");
                    assertEquals("PENDING",transfers.status(lines.get(0).id()));
                    transfers.acknowledge(owner,lines.get(0).id(),"APPLIED");
                    var restored=new CareerTransfers(save,"H");
                    assertEquals("PENDING",NexEquipmentBasket.dispatch(restored,NexEquipmentBasket.read(frozen.encode()).delivery("invoice",owner)));
                    assertEquals(List.of(lines.get(1)),restored.pending(owner));
                    restored.acknowledge(owner,lines.get(1).id(),"APPLIED");
                    assertEquals("APPLIED",NexEquipmentBasket.dispatch(restored,lines));
                    assertTrue(restored.pending(owner).isEmpty());
                })));
    }

    @TestFactory Stream<DynamicTest> originalHullHasOneRecipientAcrossAllFundersAndReload() {
        return ROOM.stream().flatMap(creator->ROOM.stream().map(recipient->DynamicTest.dynamicTest("pooled hull "+creator+" -> "+recipient,()->{
            Map<String,Object> save=new LinkedHashMap<>();var transfers=new CareerTransfers(save,"H");var orders=new CareerOrders(save,transfers);
            var o=orders.open("port","SHIP",CareerContactHulls.ITEM+"one","原单舰",1,100,creator,Map.of(recipient,1),0L);
            assertTrue(CareerContactHulls.handles(o));
            for(String payer:ROOM)assertTrue(orders.pledge(orders.get(o.id()),payer,25));
            assertFalse(orders.pledge(orders.get(o.id()),creator,1));
            var yard=new CareerOrders.Yard(){
                int calls;
                public CareerOrders.Manifest produce(CareerOrders.Order order){
                    assertEquals(1,++calls);return new CareerOrders.Manifest("original-id","frozen-stock-ship");
                }
                public boolean ready(long start){return true;}
            };
            orders.advance(1,yard);
            for(String payer:ROOM){
                var debit=transfers.pending(payer).get(0);assertEquals(-25,debit.quantity());
                transfers.acknowledge(payer,debit.id(),"APPLIED");
            }
            orders=new CareerOrders(save,new CareerTransfers(save,"H"));
            orders.advance(2,yard);orders.advance(3,yard);
            for(String actor:ROOM)if(!actor.equals(recipient))orders.collect(orders.get(o.id()),actor);
            orders.advance(4,yard);for(String actor:ROOM)assertTrue(transfers.pending(actor).isEmpty());
            orders.collect(orders.get(o.id()),recipient);orders.advance(5,yard);
            var ship=transfers.pending(recipient).get(0);
            assertEquals("original-id",ship.item());assertEquals("frozen-stock-ship",ship.payload());
            transfers.acknowledge(recipient,ship.id(),"APPLIED");
            orders=new CareerOrders(save,new CareerTransfers(save,"H"));orders.advance(6,yard);
            assertEquals("APPLIED",orders.receipt(orders.get(o.id()),recipient));
            for(String actor:ROOM)assertTrue(transfers.pending(actor).isEmpty());
        })));
    }

    @Test void legacySingletonAndInvalidNativeManifest() {
        assertEquals(Map.of("W:laser",1),NexEquipmentBasket.read("W:laser").lines());
        for(String bad:List.of("{}","{\"F:x\":0}","{\"W:y\":100000001}","{\"W:y\":1.5}","{\"S:h\":1}"))assertNull(NexEquipmentBasket.read(bad));
        var pastOldLimit=new NexEquipmentBasket();
        for (int n=0;n<33;n++) assertTrue(pastOldLimit.change("W:weapon"+n,1));
        for (int count=1;count<1000;count++) assertTrue(pastOldLimit.change("W:weapon32",1));
        assertEquals(33,NexEquipmentBasket.read(pastOldLimit.encode()).lines().size());
        assertEquals(1000,NexEquipmentBasket.read(pastOldLimit.encode()).quantity("W:weapon32"));
        var a=NexEquipmentBasket.read("{\"W:p\":2,\"F:q\":1}");
        var t=new CareerTransfers(new HashMap<>(),"H");var lines=a.delivery("job","C");
        assertEquals("PENDING",NexEquipmentBasket.dispatch(t,lines));
        t.acknowledge("C",lines.get(0).id(),"REFUSED");
        assertEquals("PENDING",NexEquipmentBasket.dispatch(t,lines));
        t.acknowledge("C",lines.get(1).id(),"APPLIED");
        assertEquals("REVIEW",NexEquipmentBasket.dispatch(t,lines));
    }
}
