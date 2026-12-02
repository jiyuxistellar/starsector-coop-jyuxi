package coop.combat;

import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.DynamicTest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.Deflater;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopD11APRegressionTest.*;

/** Real ordered sender/receiver output; latches prove ownership and nonblocking boundaries. */
class CoopCombatAdaptiveCodecTest {
 @TestFactory List<DynamicTest> processorBudgetsReserveCapacityAndNeverInventMoreCores(){
  var tests=new ArrayList<DynamicTest>();
  for(int cpus:new int[]{0,1,2,4,6,8,12,16,32,128})tests.add(DynamicTest.dynamicTest("logical="+cpus,()->{
   var p=CoopCombatWorkPool.profile(cpus);int expected=cpus>=16?4:cpus>=8?2:1;
   assertEquals(expected,p.totalWorkers());assertEquals(expected-1,p.helpers());assertTrue(p.totalWorkers()<=Math.max(1,cpus));
   assertEquals(cpus>=16?128:cpus>=8?96:64,p.decodeItems());assertEquals(cpus>=16?6_000_000:cpus>=8?4_500_000:3_000_000,p.decodeNanos());
  }));return tests;
 }
 private static List<byte[]> raw(int count,int size){var random=new Random(277);var rows=new ArrayList<byte[]>();for(int i=0;i<count;i++){var row=new byte[size];random.nextBytes(row);rows.add(row);}return rows;}
 @Test void smallFramesDoNotDispatchHelpersAndLargeFramesAreByteIdentical(){
  var helpers=Executors.newFixedThreadPool(3);
  try{
   var compression=new CoopCombatWorkPool.Compression(CoopCombatWorkPool.profile(16),helpers);
   var small=raw(3,1024);var smallOut=compression.compress(small,CoopCombatAuthorityFrameTransfer::compress);
   for(int i=0;i<small.size();i++)assertArrayEquals(small.get(i),CoopCombatAuthorityFrameTransfer.decompress(smallOut.get(i),8192));
   assertTrue(compression.statistics().contains("codecHelperJobs=0"));
   var rows=raw(12,4096);var parallel=compression.compress(rows,CoopCombatAuthorityFrameTransfer::compress);
   for(int i=0;i<rows.size();i++){assertArrayEquals(CoopCombatAuthorityFrameTransfer.compress(rows.get(i)),parallel.get(i));assertArrayEquals(rows.get(i),CoopCombatAuthorityFrameTransfer.decompress(parallel.get(i),8192));}
   assertTrue(compression.statistics().contains("codecHelperJobs=3"));
  }finally{helpers.shutdownNow();}
 }
 @Test void helperRejectionFallsBackOnCoordinatorWithoutDroppingOrReorderingBatches(){
  var executor=Executors.newSingleThreadExecutor();executor.shutdown();var c=new CoopCombatWorkPool.Compression(CoopCombatWorkPool.profile(16),executor);var rows=raw(12,4096);
  var output=c.compress(rows,CoopCombatAuthorityFrameTransfer::compress);
  for(int i=0;i<rows.size();i++)assertArrayEquals(CoopCombatAuthorityFrameTransfer.compress(rows.get(i)),output.get(i));
  assertTrue(c.statistics().contains("codecHelperRejected=3"));
 }
 @Test void lowCpuNeverUsesHelpersEvenForHeavyFrames(){
  var executor=Executors.newFixedThreadPool(3);try{
   var c=new CoopCombatWorkPool.Compression(CoopCombatWorkPool.profile(4),executor);var rows=raw(12,4096);assertEquals(rows.size(),c.compress(rows,CoopCombatAuthorityFrameTransfer::compress).size());assertTrue(c.statistics().contains("codecHelperJobs=0"));
  }finally{executor.shutdownNow();}
 }
 static CoopCombatAuthorityFrame heavy(){
  var entities=new ArrayList<CoopCombatAuthorityFrame.EntityState>();for(int i=0;i<24;i++)entities.add(CoopCombatPublicationPagingTest.ship(i,1));
  return CoopCombatPublicationPagingTest.frame(1,entities,20,true);
 }
 @Test void senderCanAcceptRebuildWhileBackgroundCompressionIsBlocked()throws Exception{
  var helper=Executors.newSingleThreadExecutor();var background=Executors.newSingleThreadExecutor();var request=Executors.newSingleThreadExecutor();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
  helper.submit(()->{entered.countDown();try{release.await();}catch(InterruptedException ex){Thread.currentThread().interrupt();}});assertTrue(entered.await(2,TimeUnit.SECONDS));
  var source=sender();var compression=new CoopCombatWorkPool.Compression(CoopCombatWorkPool.profile(8),helper);var z=new Deflater(Deflater.BEST_SPEED);
  try{
   var encoding=background.submit(()->source.encode(heavy(),Map.of(),100033,z,compression));
   long deadline=System.nanoTime()+2_000_000_000L;while(!compression.statistics().contains("codecHelperJobs=1")&&System.nanoTime()<deadline)Thread.yield();
   assertTrue(compression.statistics().contains("codecHelperJobs=1"),compression.statistics());assertFalse(encoding.isDone());
   request.submit(()->source.request("guest","1",100034)).get(1,TimeUnit.SECONDS);
   assertEquals(1,source.requests,"game-side rebuild is not blocked behind Deflater or helper wait");
   release.countDown();var packets=encoding.get(3,TimeUnit.SECONDS);var receiver=receiver();deliver(receiver,packets,100034);
   assertTrue(receiver.dependenciesComplete());assertEquals(24,receiver.flush(100034).entities().size());assertEquals(480,receiver.completeLoadouts().values().stream().mapToInt(List::size).sum());
  }finally{release.countDown();background.shutdownNow();helper.shutdownNow();request.shutdownNow();z.end();}
 }
 @Test void mixedParallelAndOrdinaryEncodingPreservesDefinitionsStateAndDeath()throws Exception{
  var executor=Executors.newFixedThreadPool(3);var z=new Deflater(Deflater.BEST_SPEED);
  try{
   var source=sender();var c=new CoopCombatWorkPool.Compression(CoopCombatWorkPool.profile(16),executor);var r=receiver();var f=heavy();
   deliver(r,source.encode(f,Map.of(),100033,z,c),100033);assertEquals(24,r.flush(100033).entities().size());
   String dead=f.entities().get(0).entityId();var death=new CoopCombatAuthorityFrame.Removal(dead,2,true);
   var terminal=new CoopCombatAuthorityFrame("s","b","host",2,66,List.of(),List.of(),List.of(),List.of(),List.of(death),List.of(),100066);
   deliver(r,source.encode(terminal,Map.of(),100066,z),100066);assertTrue(r.deaths().contains(death));
   deliver(r,source.encode(f,Map.of(),100067,z,c),100067);assertTrue(r.deaths().contains(death));assertTrue(r.flush(100068).entities().stream().noneMatch(e->e.entityId().equals(dead)));
  }finally{executor.shutdownNow();z.end();}
 }
 @Test void legalFullPumpBurstFitsAsyncQueueWithoutCallerDecode()throws Exception{
  // Block the actual shared coordinator: accepts/polls must not run decoding on this caller.
  Executor shared=CoopCombatWorkPool.acquire();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
  shared.execute(()->{entered.countDown();try{release.await();}catch(InterruptedException ex){Thread.currentThread().interrupt();}});assertTrue(entered.await(2,TimeUnit.SECONDS));
  try(var client=new CoopCombatSyncClient("s","b","host","p","lease",ignored->{},true,()->0L)){
   var rows=CoopCombatSyncClientBurstTest.rows(sender(),256);var reference=receiver();
   for(var row:rows){CoopCombatSyncClientBurstTest.accept(client,row);reference.accept("host",row.body(),row.chunk(),row.serial(),row.at());}
   assertNull(client.poll());assertFalse(client.holding(),client.failure());assertTrue(client.statistics().contains("syncStateQueuePeak=256"));assertTrue(client.statistics().contains("codecDecodeCallerInline=0"));
   release.countDown();CoopCombatSyncClient.Publication result=null;long until=System.nanoTime()+3_000_000_000L;
   while(System.nanoTime()<until){var p=client.poll();if(p!=null)result=p;if(result!=null&&result.sourceTick()>=reference.appliedTick())break;Thread.yield();}
   assertNotNull(result);assertEquals(reference.appliedTick(),result.sourceTick());assertFalse(client.holding(),client.failure());assertTrue(client.statistics().contains("syncQueueOverflows=0"));
  }finally{release.countDown();CoopCombatWorkPool.release();}
 }
 @Test void asyncQueueStillHasAHardBoundAndClosedDecoderDoesNotPublish()throws Exception{
  Executor shared=CoopCombatWorkPool.acquire();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);shared.execute(()->{entered.countDown();try{release.await();}catch(InterruptedException ex){Thread.currentThread().interrupt();}});assertTrue(entered.await(2,TimeUnit.SECONDS));
  var c=new CoopCombatSyncClient("s","b","host","p","lease",ignored->{},true,()->0L);
  try{for(var row:CoopCombatSyncClientBurstTest.rows(sender(),257))CoopCombatSyncClientBurstTest.accept(c,row);assertTrue(c.holding());assertTrue(c.statistics().contains("syncQueueOverflows=1"));c.close();release.countDown();assertNull(c.poll());}finally{c.close();release.countDown();CoopCombatWorkPool.release();}
 }
 @Test void closeBetweenPublicationConstructionAndCommitCannotResurrectOutputOrSendLateAcks()throws Exception{
  var sent=new ArrayList<CoopCombatSyncJson>();var source=sender();var client=new CoopCombatSyncClient("s","b","host","p","lease",sent::add,false,()->0L);
  CoopCombatSyncClientBurstTest.control(client,source.epoch,"HELLO",new CoopCombatSyncJson().put("version",1),1000);client.poll();
  var receiverField=CoopCombatSyncClient.class.getDeclaredField("receiver");receiverField.setAccessible(true);var decoder=(CoopCombatEntityStream.Receiver)receiverField.get(client);
  var frame=fixture(1);deliver(decoder,source.encode(frame,Map.of(),1100),1100);
  var publish=CoopCombatSyncClient.class.getDeclaredMethod("publish",long.class);publish.setAccessible(true);
  var failure=new java.util.concurrent.atomic.AtomicReference<Throwable>();var entered=new CountDownLatch(1);
  var publisher=new Thread(()->{entered.countDown();try{publish.invoke(client,1100L);}catch(Throwable ex){failure.set(ex);}},"late-combat-publication-test");publisher.setDaemon(true);
  try{
   synchronized(client){
    publisher.start();assertTrue(entered.await(1,TimeUnit.SECONDS));long until=System.nanoTime()+2_000_000_000L;boolean blocked=false;
    while(System.nanoTime()<until&&publisher.isAlive()){
     if(publisher.getState()==Thread.State.BLOCKED&&Arrays.stream(publisher.getStackTrace()).anyMatch(row->row.getMethodName().equals("publish")&&row.getClassName().equals(CoopCombatSyncClient.class.getName()))){blocked=true;break;}Thread.yield();
    }
    assertTrue(blocked,"publication construction must stay outside the close monitor, then commit under it");client.close();
   }
   publisher.join(2000);assertFalse(publisher.isAlive());assertNull(failure.get());assertNull(client.poll(),"late commit cannot refill a closed decoder");
   var stale=new CoopCombatSyncClient.Publication(frame,1100,1,Map.of(),Map.of(),List.of(),true,"late-token",1,1,"",Map.of());
   client.applied(stale,10,1200);client.important(new CoopCombatInputCommand("s","b","p","lease",1,1,frame.entities().get(0).entityId(),0,0,0,0,-1,true,true,""));client.tick(5000);client.applicationCost(10);
   assertTrue(sent.isEmpty(),"closed decoder cannot ACK an unapplied baseline, replay inputs or publish reports");
  }finally{client.close();publisher.join(2000);}
 }

 @Test void newerAtomicBaselineCanPassBlockedOldCompressionAndRejectItsLatePackets()throws Exception{
  var helper=Executors.newSingleThreadExecutor();var background=Executors.newSingleThreadExecutor();var game=Executors.newSingleThreadExecutor();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
  helper.submit(()->{entered.countDown();try{release.await();}catch(InterruptedException ex){Thread.currentThread().interrupt();}});assertTrue(entered.await(2,TimeUnit.SECONDS));
  var source=sender();var compression=new CoopCombatWorkPool.Compression(CoopCombatWorkPool.profile(8),helper);var z=new Deflater(Deflater.BEST_SPEED);
  try{
   var old=background.submit(()->source.encode(heavy(),Map.of(),100033,z,compression));
   long until=System.nanoTime()+2_000_000_000L;while(!compression.statistics().contains("codecHelperJobs=1")&&System.nanoTime()<until)Thread.yield();
   assertTrue(compression.statistics().contains("codecHelperJobs=1"));assertFalse(old.isDone());
   var entities=new ArrayList<CoopCombatAuthorityFrame.EntityState>();for(int i=0;i<24;i++)entities.add(CoopCombatPublicationPagingTest.ship(i,2));
   var newer=CoopCombatPublicationPagingTest.frame(2,entities,20,true);String dead=entities.get(0).entityId();var death=new CoopCombatAuthorityFrame.Removal(dead,2,true);
   var baseline=game.submit(()->source.baseline(new CoopCombatEntityStream.Sender.Cursor(),List.of(new CoopCombatEncodeWorker.Input(newer,Map.of(),100066)),100066,List.of(death))).get(1,TimeUnit.SECONDS);
   var r=receiver();r.expectEpoch(source.epoch);for(var raw:baseline.batches())r.acceptRaw(raw,100066);
   assertTrue(r.baselineComplete(24));r.baselineFloor(baseline.serial());var applied=r.flush(100066);
   assertNotNull(applied);assertEquals(2,r.appliedTick());assertEquals(23,applied.entities().size());assertEquals(2,r.stateTick(dead));assertTrue(r.deaths().contains(death));
   release.countDown();deliver(r,old.get(3,TimeUnit.SECONDS),100067);assertNull(r.flush(100067),"old reserved serials cannot dirty or replace the atomic baseline");assertEquals(2,r.appliedTick());assertEquals(2,r.stateTick(dead));
   entities.clear();for(int i=0;i<24;i++)entities.add(CoopCombatPublicationPagingTest.ship(i,3));var live=CoopCombatPublicationPagingTest.frame(3,entities,20,true);
   deliver(r,source.encode(live,Map.of(),100099),100099);var resumed=r.flush(100099);assertNotNull(resumed);assertEquals(3,r.appliedTick());assertEquals(23,resumed.entities().size());assertTrue(resumed.entities().stream().noneMatch(e->e.entityId().equals(dead)));assertTrue(r.deaths().contains(death));
  }finally{release.countDown();background.shutdownNow();helper.shutdownNow();game.shutdownNow();z.end();}
 }

}
