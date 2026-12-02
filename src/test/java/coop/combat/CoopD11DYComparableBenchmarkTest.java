package coop.combat;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.lang.management.*;
import static coop.combat.CoopCombatAuthorityFrame.*;
import static org.junit.jupiter.api.Assertions.*;
/** Same source file runs against the original .59 production tree and the candidate. No graphics/RTT claim. */
class CoopD11DYComparableBenchmarkTest {
 static long gc(){return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(b->Math.max(0,b.getCollectionTime())).sum();}
 @Test void identicalMovingTransportWorkload()throws Exception{var rows=new ArrayList<String>();rows.add("entities,weapons,samples,encodeWallNs,encodeCpuNs,decodeApplyWallNs,decodeApplyCpuNs,allocatedBytes,gcMillis,wireBytes,packets,p50EncodeNs,p95EncodeNs,p99EncodeNs,maxEncodeNs");
  for(int count:new int[]{180,256}){int ships=count==180?40:80;var sender=new CoopCombatEntityStream.Sender("s","b","host");var receiver=new CoopCombatEntityStream.Receiver("s","b","host");var bean=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();long tid=Thread.currentThread().getId();var times=new long[300];long wall=0,cpu=0,apply=0,applyCpu=0,allocated=0,wireBytes=0,packets=0,gcStart=0;
   for(int tick=1;tick<=400;tick++){var entities=new ArrayList<EntityState>();var weapons=new ArrayList<WeaponState>();for(int n=0;n<count;n++){String id=new CoopBattleEntityId("host","entity"+n).wireKey();boolean ship=n<ships;entities.add(new EntityState(id,ship?"host":"",ship?CoopSharedCombatFrame.EntityKind.SHIP:CoopSharedCombatFrame.EntityKind.MISSILE,n%2==0?CoopSharedCombatFrame.Side.FRIENDLY:CoopSharedCombatFrame.Side.HOSTILE,ship?"wolf":"harpoon","",n*57.25f+tick*n*.4f,-n*11.75f+tick*.3f,n*.75f,-n*.25f,(n*13.1f+tick*.25f)%360,n*.12f,.95f,n%13*.07f,0,true));if(ship)for(int slot=0;slot<6;slot++)weapons.add(new WeaponState(id,"WS00"+slot,"weapon-"+slot,(tick+n)%133,n%30,tick%4!=0,false,(125.2f+tick*.4f)%360));}
    var frame=new CoopCombatAuthorityFrame("s","b","host",tick,tick*33,entities,weapons,List.of()).withAuthorityMillis(tick*33+100000);if(tick==101)gcStart=gc();long a=bean.getThreadAllocatedBytes(tid),c=bean.getCurrentThreadCpuTime(),start=System.nanoTime();var wire=sender.encode(frame,Map.of(),100000+tick*33);long elapsed=System.nanoTime()-start,used=bean.getCurrentThreadCpuTime()-c;long app=System.nanoTime(),appCpu=bean.getCurrentThreadCpuTime();CoopD11APRegressionTest.deliver(receiver,wire,100000+tick*33);var result=receiver.flush(100000+tick*33);long appElapsed=System.nanoTime()-app,appUsed=bean.getCurrentThreadCpuTime()-appCpu;assertNotNull(result);assertEquals(count,result.entities().size());
    if(tick>100){times[tick-101]=elapsed;wall+=elapsed;cpu+=used;apply+=appElapsed;applyCpu+=appUsed;allocated+=bean.getThreadAllocatedBytes(tid)-a;packets+=wire.size();wireBytes+=wire.stream().mapToInt(coop.net.CoopMessages::utf8Length).sum();}
   }Arrays.sort(times);rows.add(count+","+(ships*6)+",300,"+wall+","+cpu+","+apply+","+applyCpu+","+allocated+","+(gc()-gcStart)+","+wireBytes+","+packets+","+times[149]+","+times[284]+","+times[296]+","+times[299]);
  }var dir=java.nio.file.Path.of(System.getProperty("coop.benchmark.output","reports/D11DY"));java.nio.file.Files.createDirectories(dir);java.nio.file.Files.write(dir.resolve("transport-benchmark.csv"),rows);rows.forEach(System.out::println);
 }
}
