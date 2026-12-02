package coop.combat;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.nio.file.*;
import static coop.combat.CoopCombatAuthorityFrame.*;
import static org.junit.jupiter.api.Assertions.*;
/** Identical dense event input for old/new receiver; not game FPS or network latency. */
class CoopD11DEDenseBenchmarkTest {
 @Test void identicalDenseStationEventStream() throws Exception {
  var r=new CoopCombatEntityStream.Receiver("s","b","host");
  var frames=new ArrayList<byte[]>();
  for(int tick=1;tick<=1100;tick++){
   var records=new ArrayList<byte[]>();
   for(int n=0;n<8;n++)records.add(CoopD11DERegressionTest.hit(new HitEvent("dense"+tick+":"+n,tick,"source","target","shot",1,0,false,false)));
   records.add(CoopD11DERegressionTest.removal(new Removal(new CoopBattleEntityId("host","dead"+(tick%128)).wireKey(),1,true)));
   frames.add(CoopCombatEntityStream.Sender.batch(CoopD11DERegressionTest.eventFrame(tick,List.of(),List.of()),records));
  }
  for(int n=0;n<100;n++)r.acceptRaw(frames.get(n),(n+1)*16);
  var bean=(com.sun.management.ThreadMXBean)java.lang.management.ManagementFactory.getThreadMXBean();
  long id=Thread.currentThread().getId(),before=bean.getThreadAllocatedBytes(id),copies=r.rollbackCopiedEntries;
  long start=System.nanoTime();
  for(int n=100;n<1100;n++)r.acceptRaw(frames.get(n),(n+1)*16);
  long ns=System.nanoTime()-start,bytes=bean.getThreadAllocatedBytes(id)-before;
  var finalFrame=r.flush(17600);assertEquals(256,finalFrame.hitEvents().size());assertEquals(94,finalFrame.removals().size(),"only removals observed within the last 1500ms remain ACK candidates; permanent replica tombstones are separate");
  var result=new org.json.JSONObject().put("samples",1000).put("newHitsPerSample",8).put("repeatedRemovalsPerSample",1)
    .put("totalNs",ns).put("meanUs",ns/1000.0/1000).put("allocatedBytes",bytes)
    .put("rollbackCopiedEntries",r.rollbackCopiedEntries-copies).put("finalFrameHash",finalFrame.hashCode()).put("windowsGameAcceptance",false);
  Path out=Path.of("reports/D11DE/dense-receiver-benchmark.json");Files.createDirectories(out.getParent());Files.writeString(out,result.toString(2));
 }
}
