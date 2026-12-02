package coop.combat;
import org.junit.jupiter.api.Test;
import java.util.*;
import static coop.combat.CoopCombatAuthorityFrame.*;
import static org.junit.jupiter.api.Assertions.*;
/** Identical synthetic stream for 0.2.32, 0.2.40, candidate. Not RTT or FPS. */
class CoopD11DDBenchmarkTest {
 @Test void same180Entity240WeaponStreamRoundTrips()throws Exception{
  var base=CoopD11AORegressionTest.stress();var entities=base.entities().stream().map(e->new EntityState(new CoopBattleEntityId("host",e.entityId()).wireKey(),e.ownerPlayerId().isEmpty()?"":"host",e.kind(),e.side(),e.specId(),e.displayName(),e.x(),e.y(),e.velocityX(),e.velocityY(),e.facing(),e.angularVelocity(),e.hullFraction(),e.fluxLevel(),e.shieldFacing(),e.alive())).toList();var weapons=base.weapons().stream().map(w->new WeaponState(new CoopBattleEntityId("host",w.shipEntityId()).wireKey(),w.slotId(),w.weaponId(),w.cooldownRemainingMillis(),w.ammoRemaining(),w.firing(),w.disabled(),w.angle())).toList();
  var sender=new CoopCombatEntityStream.Sender("s","b","host");var receiver=new CoopCombatEntityStream.Receiver("s","b","host");long nanos=0,bytes=0,packets=0,alloc=0;var bean=(com.sun.management.ThreadMXBean)java.lang.management.ManagementFactory.getThreadMXBean();long tid=Thread.currentThread().getId();
  for(int tick=1;tick<=200;tick++){var f=new CoopCombatAuthorityFrame("s","b","host",tick,tick*16,entities,weapons,List.of()).withAuthorityMillis(tick*16+1000);long before=bean.getThreadAllocatedBytes(tid),start=System.nanoTime();var wire=sender.encode(f,Map.of(),tick*16);long elapsed=System.nanoTime()-start,allocated=bean.getThreadAllocatedBytes(tid)-before;
   if(tick>50){nanos+=elapsed;alloc+=allocated;packets+=wire.size();bytes+=wire.stream().mapToInt(coop.net.CoopMessages::utf8Length).sum();}CoopD11APRegressionTest.deliver(receiver,wire,tick*16+1000);var state=receiver.flush(tick*16+1000);if(state!=null)assertEquals(180,state.entities().size());}
  String result="D11DD_BENCH samples=150 entities=180 weapons=240 encodeTotalNs="+nanos+" encodeAllocatedBytes="+alloc+" wireBytes="+bytes+" packets="+packets;var path=java.nio.file.Path.of("reports/D11DD/benchmark.txt");java.nio.file.Files.createDirectories(path.getParent());java.nio.file.Files.writeString(path,result+"\n");System.out.println(result);
 }
}
