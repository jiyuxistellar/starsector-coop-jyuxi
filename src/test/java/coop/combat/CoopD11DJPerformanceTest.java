package coop.combat;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopD11APRegressionTest.*;
class CoopD11DJPerformanceTest {
 @Test void boundedWorkerEncodesImmutableLatestPendingAndCloses()throws Exception{
  var worker=new CoopCombatEncodeWorker(sender());var frame=fixture(1);var runtime=new HashMap<String,CoopCombatNativeRuntime.State>();
  synchronized(worker){for(int i=1;i<=100;i++)worker.offer(new CoopCombatEncodeWorker.Input(fixture(i),runtime,1000+i*100));}
  assertEquals(99,worker.superseded());runtime.put("not-in-input",null);
  CoopCombatEncodeWorker.Output out=null;long until=System.nanoTime()+5_000_000_000L;
  while(out==null&&System.nanoTime()<until){out=worker.poll();if(out==null)Thread.sleep(1);}
  assertNotNull(out);assertNull(out.error());assertEquals(100,out.frame().authorityTick());var receiver=receiver();deliver(receiver,out.packets(),11000);assertEquals(fixture(100),receiver.flush(11000));
  worker.close();worker.offer(new CoopCombatEncodeWorker.Input(frame,Map.of(),12000));assertNull(worker.poll());
 }
 @Test void historicalRemovalStopsCreatingReliableAckTrafficButTombstoneStillRejectsResurrection(){
  var receiver=receiver();var source=sender();var f=fixture(1);deliver(receiver,source.encode(f,Map.of(),1100),1100);receiver.flush(1100);
  var removal=new CoopCombatAuthorityFrame.Removal(f.entities().get(0).entityId(),2,true);
  var out=new CoopCombatAuthorityFrameBinary.Output();out.writeByte(CoopCombatEntityStream.REMOVAL);out.record(removal);raw(receiver,fixture(2),out.finish());
  assertEquals(1,receiver.flush(1200).removals().size());var after=receiver.flush(3000);assertNotNull(after);assertTrue(after.removals().isEmpty());
  var port=new CoopCombatEntityReconcilerTest.Port();var ack=new AtomicInteger();var model=new CoopCombatEntityReconciler<>(port,r->ack.incrementAndGet());
  model.offer(CoopCombatEntityReconcilerTest.frame(2,List.of(),List.of(removal)));model.advance(1200);assertEquals(1,ack.get());
  model.offer(CoopCombatEntityReconcilerTest.frame(3,List.of(),List.of()));for(int i=0;i<300;i++)model.advance(3000+i*17);assertEquals(1,ack.get());
  model.offer(CoopCombatEntityReconcilerTest.frame(4,List.of(CoopCombatEntityReconcilerTest.ship(removal.entityId())),List.of()));model.advance(9000);assertEquals(0,port.spawns);
 }
 @Test void removalOrphanChecksHaveAnActualPerFrameBudget(){var port=new CoopCombatEntityReconcilerTest.Port();var ack=new AtomicInteger();var model=new CoopCombatEntityReconciler<>(port,r->ack.incrementAndGet());var losses=new ArrayList<CoopCombatAuthorityFrame.Removal>();for(int n=0;n<64;n++)losses.add(new CoopCombatAuthorityFrame.Removal("lost-"+n,1,true));model.offer(CoopCombatEntityReconcilerTest.frame(1,List.of(),losses));model.advance(0);assertEquals(16,ack.get());for(int n=1;n<4;n++)model.advance(n*17);assertEquals(64,ack.get());}
}
