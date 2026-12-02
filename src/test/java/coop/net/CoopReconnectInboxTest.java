package coop.net;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopReconnectInboxTest {
    @Test void ordinaryPollIsExactFifoIncludingIdenticalReferences() {
        var q=new CoopReconnectInbox<Object>(2);Object duplicate=new Object();
        List<Object> expected=List.of(duplicate,new Object(),duplicate,new Object());
        for(int i=0;i<expected.size();i++)q.add(i%2,expected.get(i),i%2==0);
        for(Object value:expected)assertSame(value,q.poll());
        assertNull(q.pollControl());assertEquals(0,q.size());
    }
    @Test void selectedRemovalDoesNotWalkOrRotateTenThousandOrdinaryEntries() {
        var q=new CoopReconnectInbox<Integer>(1);
        for(int i=0;i<10000;i++)q.add(0,i,false);
        q.add(0,10000,true);assertEquals(10000,q.pollControl());assertEquals(10000,q.size());
        for(int i=0;i<10000;i++)assertEquals(i,q.poll());assertNull(q.poll());
    }
    @Test void interleavedRemovalIsExactlyOnceAndFairAcrossPhysicalSlots() {
        var q=new CoopReconnectInbox<String>(3);
        q.add(0,"event-a",false);q.add(0,"a1",true);q.add(0,"a2",true);
        q.add(1,"b1",true);q.add(2,"c1",true);q.add(0,"event-b",false);
        assertEquals("a1",q.pollControl());assertEquals("event-a",q.poll());
        assertEquals("b1",q.pollControl());assertEquals("c1",q.pollControl());
        assertEquals("a2",q.poll());assertEquals("event-b",q.poll());assertNull(q.pollControl());
    }
    @Test void replacementRetiresOnlyItsOldIndexAndLeavesReliableFifoIntact() {
        var q=new CoopReconnectInbox<String>(2);q.connection(0,1);q.connection(1,2);
        q.add(0,"old-proof",true);q.add(0,"old-reliable",false);q.add(1,"other-proof",true);
        q.connection(0,3);q.add(0,"new-proof",true);
        assertEquals("new-proof",q.pollControl());assertEquals("other-proof",q.pollControl());
        assertEquals("old-proof",q.poll());assertEquals("old-reliable",q.poll());assertNull(q.pollControl());
    }
    @Test void prependedGraceEventsPreserveTheirOrderAndControlIndex() {
        var q=new CoopReconnectInbox<String>(1);q.add(0,"tail",false);
        q.addFirst(0,"second",false);q.addFirst(0,"first-proof",true);q.addFirst(0,"first-event",false);
        assertEquals("first-proof",q.pollControl());assertEquals("first-event",q.poll());
        assertEquals("second",q.poll());assertEquals("tail",q.poll());
    }
    @Test void leaveBarrierExcludesOnlyItsSlotAndResetClearsBothIndices() {
        var q=new CoopReconnectInbox<Integer>(2);q.add(0,1,true);q.add(1,2,true);
        assertEquals(2,q.pollControl(slot->slot!=0));assertNull(q.pollControl(slot->slot!=0));
        assertEquals(1,q.poll());q.add(0,3,true);q.clear();q.clear();q.add(1,4,true);
        assertEquals(4,q.pollControl());assertEquals(0,q.size());
    }
    @Test void randomizedAdmissionAndBothRemovalRoutesMatchReferenceModel() {
        var q=new CoopReconnectInbox<Integer>(3);var rows=new LinkedHashMap<Integer,Integer>();
        var selected=new HashSet<Integer>();Random r=new Random(274);int id=0;
        for(int step=0;step<15000;step++){
            if(rows.isEmpty()||r.nextInt(3)==0){int key=id++,slot=r.nextInt(3);boolean c=r.nextBoolean();q.add(slot,key,c);rows.put(key,slot);if(c)selected.add(key);}
            else if(r.nextBoolean()){Integer expected=rows.keySet().iterator().next();assertEquals(expected,q.poll());rows.remove(expected);selected.remove(expected);}
            else{Integer got=q.pollControl();if(got==null)assertTrue(selected.isEmpty());else{assertTrue(selected.remove(got));assertNotNull(rows.remove(got));}}
            assertEquals(rows.size(),q.size());
        }
        for(Integer key:rows.keySet())assertEquals(key,q.poll());assertNull(q.pollControl());
    }
}
