package coop.combat;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.zip.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11ADDecompressionTest {
 static byte[] compress(byte[] bytes){var d=new Deflater();try{d.setInput(bytes);d.finish();var out=new byte[bytes.length+100];int n=d.deflate(out);assertTrue(d.finished());return Arrays.copyOf(out,n);}finally{d.end();}}
 @Test void growsFromSmallBufferAndStillEnforcesExactCap(){byte[] body=new byte[25000];Arrays.fill(body,(byte)65);byte[] encoded=compress(body);assertArrayEquals(body,CoopCombatAuthorityFrameTransfer.decompress(encoded,body.length));assertThrows(IllegalArgumentException.class,()->CoopCombatAuthorityFrameTransfer.decompress(encoded,body.length-1));}
 @Test void trailingAndTruncatedPayloadsRemainRejected(){byte[] encoded=compress(new byte[20000]);assertThrows(IllegalArgumentException.class,()->CoopCombatAuthorityFrameTransfer.decompress(Arrays.copyOf(encoded,encoded.length-1),30000));assertThrows(IllegalArgumentException.class,()->CoopCombatAuthorityFrameTransfer.decompress(Arrays.copyOf(encoded,encoded.length+1),30000));}
 static volatile Object sink;
 @Test void smallFramesNoLongerAllocateMaximumOutputBuffer(){var mx=java.lang.management.ManagementFactory.getThreadMXBean();org.junit.jupiter.api.Assumptions.assumeTrue(mx instanceof com.sun.management.ThreadMXBean);var bean=(com.sun.management.ThreadMXBean)mx;org.junit.jupiter.api.Assumptions.assumeTrue(bean.isThreadAllocatedMemorySupported());bean.setThreadAllocatedMemoryEnabled(true);byte[] body=new byte[2000],encoded=compress(body);int cap=CoopCombatAuthorityFrame.MAX_BODY_CHARS*4;for(int n=0;n<100;n++)sink=CoopCombatAuthorityFrameTransfer.decompress(encoded,cap);long tid=Thread.currentThread().getId(),start=bean.getThreadAllocatedBytes(tid);for(int n=0;n<100;n++)sink=CoopCombatAuthorityFrameTransfer.decompress(encoded,cap);long allocated=bean.getThreadAllocatedBytes(tid)-start;System.out.println("D11AD_DECOMPRESS iterations=100 bodyBytes=2000 outputCap="+cap+" allocatedBytes="+allocated);assertTrue(allocated<100L*cap/4);}
}
