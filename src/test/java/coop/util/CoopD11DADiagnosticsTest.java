package coop.util;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DADiagnosticsTest {
 @Test void emptyWindowIsZero(){var s=new CoopPerformanceDiagnostics.Histogram().drain();assertEquals(0,s.count());assertEquals(0,s.max());assertEquals(0,s.p99());}
 @Test void percentileBoundsIncludeExactRank(){var h=new CoopPerformanceDiagnostics.Histogram();for(int i=1;i<=10000;i++)h.add(i*1000L);var s=h.drain();assertEquals(10000,s.count());assertEquals(10_000_000,s.max());assertTrue(s.p50()>=5_000_000&&s.p50()<=5_625_000);assertTrue(s.p95()>=9_500_000&&s.p95()<=10_000_000);assertTrue(s.p99()>=9_900_000&&s.p99()<=10_000_000);assertEquals(0,h.drain().count());}
 @Test void spikeSurvivesAsExactMax(){var h=new CoopPerformanceDiagnostics.Histogram();for(int i=0;i<999;i++)h.add(1000);h.add(1_000_000_000L);var s=h.drain();assertEquals(1_000_000_000L,s.max());assertTrue(s.p99()<2000);}
 @Test void concurrentSamplesDoNotLoseCounts()throws Exception{var h=new CoopPerformanceDiagnostics.Histogram();var a=new Thread(()->{for(int i=0;i<10000;i++)h.add(1000);});var b=new Thread(()->{for(int i=0;i<10000;i++)h.add(2000);});a.start();b.start();a.join();b.join();var s=h.drain();assertEquals(20000,s.count());assertEquals(30_000_000,s.total());}
 @Test void negativeAndVeryLargeDurationsStayBounded(){var h=new CoopPerformanceDiagnostics.Histogram();h.add(-1);h.add(Long.MAX_VALUE);var s=h.drain();assertEquals(2,s.count());assertEquals(Long.MAX_VALUE,s.max());assertTrue(s.p99()>0);}
 @Test void sameSourceSampleDoesNotInventZeroReceiveGaps()throws Exception{
  CoopPerformanceDiagnostics.receivedState(7,"test-one",10,1000);CoopPerformanceDiagnostics.receivedState(7,"test-one",10,1001);CoopPerformanceDiagnostics.receivedState(7,"test-one",11,1050);
  var f=CoopPerformanceDiagnostics.class.getDeclaredField("PEERS");f.setAccessible(true);Object p=((Object[])f.get(null))[7];var g=p.getClass().getDeclaredField("gaps");g.setAccessible(true);var s=((CoopPerformanceDiagnostics.Histogram)g.get(p)).drain();assertEquals(1,s.count());assertEquals(50_000_000,s.max());
  CoopPerformanceDiagnostics.receivedState(7,"different-battle",1,5000);assertEquals(0,((CoopPerformanceDiagnostics.Histogram)g.get(p)).drain().count());
 }
}
