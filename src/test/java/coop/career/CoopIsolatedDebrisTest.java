package coop.career;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopIsolatedDebrisTest {
    private final Map<String,Object> q=Map.of("place","p","field","f","seal","s");
    private final String id=DebrisTransmitter.key(q);
    private final Map<String,String> rows=new HashMap<>();

    @Test void explicitNullStaysPending() {
        rows.put("other","intact");
        assertThrows(IllegalStateException.class,()->DebrisTransmitter.dispatchPrepared(
                rows,id,q,"A",true,()->null));
        assertEquals(Map.of("other","intact",id,"DISPATCHING"),rows);
        assertThrows(IllegalStateException.class,()->DebrisTransmitter.dispatchPrepared(
                new HashMap<>(rows),id,q,"A",true,()->{throw new AssertionError("repeated factory");}));
    }

    @Test void replayCannotDispatchAgain() {
        AtomicInteger events=new AtomicInteger();
        String receipt=DebrisTransmitter.dispatchPrepared(rows,id,q,"A",true,()->events::incrementAndGet);
        assertEquals("SIGNAL",coop.net.CoopJson.parseObject(receipt).get("result"));
        assertEquals(receipt,DebrisTransmitter.dispatchPrepared(rows,id,q,"A",true,
                ()->{throw new AssertionError("replayed factory");}));
        assertEquals(1,events.get());
    }

    @Test void factoryThrowAndWorldThrowRemainUnresolved() {
        for(boolean duringFactory:List.of(true,false)) {
            rows.clear();
            final RuntimeException failure=new IllegalStateException("unknown effects");
            assertSame(failure,assertThrows(RuntimeException.class,()->DebrisTransmitter.dispatchPrepared(
                    rows,id,q,"A",true,()->{
                        if(duringFactory)throw failure;
                        return ()->{throw failure;};
                    })));
            assertEquals("DISPATCHING",rows.get(id));
            assertThrows(IllegalStateException.class,()->DebrisTransmitter.dispatch(
                    rows,id,q,"A",true,()->{throw new AssertionError("repeated event");}));
            assertEquals("DISPATCHING",rows.get(id));
        }
    }

    @Test void changedMarkerSurvivesFailedPreparation() {
        assertThrows(IllegalStateException.class,()->DebrisTransmitter.dispatchPrepared(
                rows,id,q,"A",true,()->{rows.put(id,"other evidence");return null;}));
        assertEquals("other evidence",rows.get(id));
    }

    @Test void inertNeverCallsFactory() {
        String receipt=DebrisTransmitter.dispatchPrepared(rows,id,q,"A",false,
                ()->{throw new AssertionError("inert factory");});
        assertEquals("INERT",coop.net.CoopJson.parseObject(receipt).get("result"));
    }

    @Test void originalAndInlineMustAgreeWhenBothPresent() {
        assertTrue(DebrisSaveProof.consistent(Map.of(),"old"));
        assertTrue(DebrisSaveProof.consistent(Map.of("inline","only"),null));
        assertTrue(DebrisSaveProof.consistent(Map.of("inline","ok"),"ok"));
        assertFalse(DebrisSaveProof.consistent(Map.of("inline","conflict"),"ok"));
    }

    @Test void registrationPreservesNewerAndMalformedVisits() {
        DebrisFirstVisit.writeVisit(rows,"A",null,"one");
        DebrisFirstVisit.writeVisit(rows,"A","one","two");
        assertThrows(RuntimeException.class,()->DebrisFirstVisit.writeVisit(rows,"A","one","three"));
        assertThrows(RuntimeException.class,()->DebrisFirstVisit.writeVisit(rows,"A",null,"three"));
        assertEquals("two",rows.get("A"));
        rows.put("A",null);
        assertThrows(RuntimeException.class,()->DebrisFirstVisit.writeVisit(rows,"A",null,"three"));
        assertTrue(rows.containsKey("A"));
        assertNull(rows.get("A"));
    }

    @Test void visitMustReadBackBeforeOffer() {
        Map<String,String> dropped=new HashMap<>() {
            @Override public String putIfAbsent(String key,String value){return null;}
        };
        assertThrows(RuntimeException.class,()->DebrisFirstVisit.writeVisit(dropped,"A",null,"one"));
        assertTrue(dropped.isEmpty());
    }

    @Test void failedOrReplacedReceiptDoesNotAuthorizeAnOffer() {
        String old=new String("same");
        Map<String,String> map=new HashMap<>(){
            @Override public boolean remove(Object k,Object v){return false;}
        };
        map.put("A",old);
        assertThrows(RuntimeException.class,()->DebrisFirstVisit.consumeReceipt(map,"A",old));
        assertSame(old,map.get("A"));
        var replaced=new HashMap<>(map);
        var replacement=new String("same");
        replaced.put("A",replacement);
        assertThrows(RuntimeException.class,()->DebrisFirstVisit.consumeReceipt(replaced,"A",old));
        assertSame(replacement,replaced.get("A"));
    }
}
