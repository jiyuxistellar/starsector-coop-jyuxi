package coop.combat;
import coop.util.CoopPerformanceDiagnostics;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopCombatDiagnosticTimingTest {
 static CoopPerformanceDiagnostics.Histogram histogram(CoopPerformanceDiagnostics.Stage stage)throws Exception{
  var field=CoopPerformanceDiagnostics.class.getDeclaredField("TIMES");field.setAccessible(true);
  return ((CoopPerformanceDiagnostics.Histogram[])field.get(null))[stage.ordinal()];
 }
 @Test void frameThreadCpuIncludesBetweenCallbacksButSkipsUnavailableChangesAndLongGaps()throws Exception{
  AtomicLong wall=new AtomicLong(1),cpu=new AtomicLong(10),thread=new AtomicLong(1);
  var p=new CoopCombatFrameProfiler(wall::get,cpu::get,thread::get);var h=histogram(CoopPerformanceDiagnostics.Stage.FRAME_THREAD_CPU);h.drain();
  p.begin();wall.set(101);cpu.set(60);p.begin();var normal=h.drain();assertEquals(1,normal.count());assertEquals(50,normal.total());
  wall.set(201);cpu.set(-1);p.begin();wall.set(301);cpu.set(90);p.begin();assertEquals(0,h.drain().count());
  wall.set(401);thread.set(2);p.begin();wall.set(501);cpu.set(80);p.begin();assertEquals(0,h.drain().count());
  wall.set(6_000_000_000L);cpu.set(100);p.begin();assertEquals(0,h.drain().count());
 }
 @Test void actualReplicaAdvanceRecordsRenderWorkOnReuseAndFailure()throws Exception{
  var f=new CoopCombatEngineReplicaTest.Fixture();f.ships.add(f.ship);var replica=new CoopCombatEngineReplica(f.engine,"guest",r->{});
  var h=histogram(CoopPerformanceDiagnostics.Stage.REPLICA_RENDER);h.drain();
  try{replica.offer(CoopCombatEngineReplicaTest.frame());long start=System.nanoTime();replica.advance(1000);replica.advance(1016);var snap=h.drain();assertEquals(2,snap.count());assertTrue(snap.total()>0);assertTrue(snap.total()<=System.nanoTime()-start);}
  finally{replica.cleanup();}
  var bad=CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.combat.CombatEngineAPI.class,(m,a)->{if(m.equals("getShips"))throw new IllegalStateException("fixture");return null;});
  var failing=new CoopCombatEngineReplica(bad,"guest",r->{});h.drain();assertThrows(IllegalStateException.class,()->failing.advance(1032));assertEquals(1,h.drain().count());failing.cleanup();
 }
}
