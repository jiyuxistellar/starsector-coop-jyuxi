package coop.combat;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DYIsolationBenchmarkTest {
 @Test void compareOriginalGlobalCadenceAgainstProductionRecipientIsolation()throws Exception{try(var r=new CoopD11DYSyncTest.Rig(3)){var old=new CoopCombatFrameCadence();int oldFrames=0;for(int tick=1;tick<=300;tick++){long now=100000+tick*33L;if(old.due(now,false,true))oldFrames++;r.pressure.put("p2",100L);r.step(tick,1);}assertEquals(CoopCombatPeerSyncState.Mode.NORMAL,r.server.state("p0").mode);assertEquals(CoopCombatPeerSyncState.Mode.NORMAL,r.server.state("p1").mode);assertTrue(r.sent.get("p0")>oldFrames*2);String rows="model,syntheticDurationMs,A_stateDatagrams,B_stateDatagrams,C_stateDatagrams\n0.2.59_global_backlogged,"+9900+","+oldFrames+","+oldFrames+","+oldFrames+"\nnew_recipient_backlogged,9900,"+r.sent.get("p0")+","+r.sent.get("p1")+","+r.sent.get("p2")+"\n";var dir=java.nio.file.Path.of("reports/D11DY");java.nio.file.Files.createDirectories(dir);java.nio.file.Files.writeString(dir.resolve("isolation-benchmark.csv"),rows);System.out.println(rows);}}
}
