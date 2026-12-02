package coop.net;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopOutboundQueue305Test {
    @Test void queueSupportsInjectedImmutableDataWithoutDependingOnMessageTypes() {
        var queue=new CoopOutboundQueue<String>(String::length,value->value.length()*10L);
        queue.addAll(Arrays.asList("a",null,"bb"));
        assertEquals(3,queue.estimatedBytes());assertEquals(90,queue.oldestAge(100));
        var it=queue.listIterator();assertEquals("a",it.next());queue.set(0,"bb");
        it.remove();assertEquals(Arrays.asList(null,"bb"),queue);
        assertEquals(2,queue.estimatedBytes());assertEquals(80,queue.oldestAge(100));
        assertNull(queue.removeFirst());queue.clear();
        assertEquals(0,queue.estimatedBytes());assertEquals(0,queue.oldestAge(100));
    }
    static void pressureMatchesQueue(CoopOutboundQueue<CoopMessages.Message> queue,long now) {
        long bytes=queue.stream().mapToLong(m->(long)m.payloadJson().length()*2+128).sum();
        long age=queue.stream().mapToLong(CoopMessages.Message::sentAtMillis).min()
                .stream().map(t->Math.max(0,now-t)).findFirst().orElse(0);
        assertEquals(bytes,queue.estimatedBytes()); assertEquals(age,queue.oldestAge(now));
    }
    static CoopOutboundQueue<CoopMessages.Message> queue() {
        return new CoopOutboundQueue<>(m -> (long)m.payloadJson().length()*2+128,
                CoopMessages.Message::sentAtMillis);
    }
    static CoopMessages.Message message(long seq,long time) {
        return new CoopMessages.Message(CoopMessages.Type.PING,"s",seq,time,"{}","H");
    }

    @Test void listSemanticsPreserveControlInsertionReplacementAndIteratorFlush() {
        var queue=queue();
        var a=message(1,30);var b=message(2,10);var c=message(3,20);
        queue.add(a); queue.addFirst(b); queue.addAll(1,List.of(c));
        assertEquals(List.of(b,c,a),queue);
        var cursor=queue.listIterator();
        assertSame(b,cursor.next());cursor.remove();
        assertSame(c,cursor.next());cursor.set(b);cursor.add(c);
        assertEquals(List.of(b,c,a),queue);
        assertSame(a,queue.removeLast());assertSame(b,queue.removeFirst());
        assertSame(c,queue.peek());queue.clear();assertNull(queue.peek());
        assertTrue(queue.isEmpty());
    }

    @Test void iterationAndRemoveIfPreserveDuplicateMessages() {
        var queue=queue();var a=message(1,10);var b=message(2,20);
        queue.addAll(List.of(a,a,b));
        assertEquals(3,queue.stream().count());
        queue.removeIf(m->m.seq()==2); assertEquals(List.of(a,a),queue);
        var reverse=queue.listIterator(queue.size()); assertSame(a,reverse.previous());
        reverse.remove(); assertEquals(List.of(a),queue);
    }

    @Test void statisticsFollowEveryReplacementAndRemovalIncludingDuplicateTimes() {
        var q=queue();var a=message(1,30);var b=message(2,10);var c=message(3,20);
        q.addAll(List.of(a,b,b));pressureMatchesQueue(q,100);
        var it=q.listIterator();it.next();it.set(c);pressureMatchesQueue(q,100);
        it.next();it.remove();pressureMatchesQueue(q,100);
        it.next();it.set(a);pressureMatchesQueue(q,100);
        it.previous();it.add(b);pressureMatchesQueue(q,100);
        q.removeIf(m->m.seq()==2);pressureMatchesQueue(q,100);
        q.removeLast();pressureMatchesQueue(q,100);
        q.clear();pressureMatchesQueue(q,100);
        q.addFirst(a);pressureMatchesQueue(q,100);
    }

    @Test void failingIteratorOperationsAndPartialPredicateFailureKeepStatisticsConsistent() {
        var q=queue();var a=message(1,10);var b=message(2,20);var c=message(3,30);
        q.addAll(List.of(a,b,c));var it=q.listIterator();
        assertThrows(IllegalStateException.class,it::remove);
        assertThrows(IllegalStateException.class,()->it.set(a));pressureMatchesQueue(q,100);
        assertThrows(IllegalStateException.class,()->q.removeIf(m->{
            if(m==b)throw new IllegalStateException("predicate");return true;
        }));
        assertEquals(List.of(b,c),q);pressureMatchesQueue(q,100);
        var stale=q.listIterator();q.add(a);
        assertThrows(ConcurrentModificationException.class,stale::next);pressureMatchesQueue(q,100);
    }

    @Test void pendingSocketWriteUsesItsCurrentRemainingBytes() {
        var peer=new CoopPeerLink(0,8192);var a=message(1,10);
        peer.outbound().add(a);var pending=java.nio.ByteBuffer.wrap(new byte[11]);
        peer.setPendingWrite(pending,a);
        long queued=(long)a.payloadJson().length()*2+128;
        assertEquals(queued+11,peer.queuedEstimatedBytes());
        pending.position(7);assertEquals(queued+4,peer.queuedEstimatedBytes());
        peer.outbound().clear();assertEquals(4,peer.queuedEstimatedBytes());
        assertEquals(0,peer.oldestQueuedAge(100),"pending write is not part of the old queue-age definition");
        peer.clearPendingWrite();assertEquals(0,peer.queuedEstimatedBytes());
    }

    @Test void anotherIteratorCanReplaceTheLastReturnedNodeBeforeRemoval() {
        var q=queue();var a=message(1,10);var b=message(2,20);
        q.add(a);var it=q.listIterator();it.next();q.set(0,b);
        it.remove();assertTrue(q.isEmpty());pressureMatchesQueue(q,100);
    }

    @Test void anotherIteratorCanReplaceTheLastReturnedNodeBeforeSetInEitherDirection() {
        for(boolean backwards:List.of(false,true)) {
            var q=queue();var a=message(1,10);var b=message(2,20);var c=message(3,30);
            q.add(a);var it=q.listIterator(backwards?1:0);
            if(backwards)it.previous();else it.next();q.set(0,b);
            it.set(c);assertEquals(List.of(c),q);pressureMatchesQueue(q,100);
            it.remove();assertTrue(q.isEmpty());pressureMatchesQueue(q,100);
        }
    }
}
