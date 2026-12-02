package coop.net;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DAUdpQueueTest{
 @Test void fifoAndUtf8Bytes(){var q=new CoopUdpDiagnosticQueue();q.add("abc");q.add("中文");assertEquals(9,q.bytes);assertEquals(9,q.peakBytes);assertEquals("abc",q.poll());assertEquals(6,q.bytes);assertEquals("中文",q.peek());assertTrue(q.oldestNs()>=0);q.poll();assertEquals(0,q.bytes);assertNull(q.poll());}
 @Test void metadataGrowthAndWrapPreserveFifo(){var q=new CoopUdpDiagnosticQueue();for(int i=0;i<80;i++)q.add("x"+i);for(int i=0;i<60;i++)assertEquals("x"+i,q.poll());for(int i=80;i<300;i++)q.add("x"+i);for(int i=60;i<300;i++)assertEquals("x"+i,q.poll());assertEquals(0,q.bytes);assertTrue(q.isEmpty());}
 @Test void clearAndReuseDoNotKeepOldAgeOrBytes(){var q=new CoopUdpDiagnosticQueue();q.add("old");q.clear();assertEquals(0,q.bytes);q.sampled();assertEquals(0,q.oldestNs());q.add("new");assertEquals(3,q.bytes);assertEquals("new",q.poll());assertEquals(0,q.bytes);}
 @Test void queueMetricsDoNotChangePayload(){var q=new CoopUdpDiagnosticQueue();String s="fire|带空格 x 😀";q.add(s);assertSame(s,q.poll());assertEquals(0,q.bytes);}
}
