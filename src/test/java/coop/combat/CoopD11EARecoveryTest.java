package coop.combat;
import org.junit.jupiter.api.*;
import java.util.*;
import coop.net.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11EARecoveryTest {
 @TestFactory Collection<DynamicTest> highEventRateAcknowledgesWithoutHoldingHealthyReplicas(){
  var tests=new ArrayList<DynamicTest>();for(int peers:new int[]{1,3})tests.add(DynamicTest.dynamicTest("replicas="+peers+" 900 hits/sec",()->{try(var r=new CoopD11DYSyncTest.Rig(peers)){
   long maxBacklog=0;for(int t=1;t<=600;t++){
    r.now=100000+t*33L;var f=CoopD11DYSyncTest.frame(t);var hits=new ArrayList<CoopCombatAuthorityFrame.HitEvent>();String id=f.entities().get(0).entityId();
    for(int i=0;i<30;i++)hits.add(new CoopCombatAuthorityFrame.HitEvent("hit-"+t+"-"+i,t,id,id,"",1,0,false,false));
    r.current=new CoopCombatAuthorityFrame("s","b","host",t,t*33L,f.entities(),f.weapons(),hits,f.shipStates(),List.of(),List.of(),r.now);
    r.server.capture(r.current,r.now);r.server.normal(new CoopCombatEncodeWorker.Output(r.current,r.source.encode(r.current,Map.of(),r.now),0,"",null),r.now);r.server.tick(r.now);
    for(var e:r.clients.entrySet()){var p=e.getValue().poll();if(p!=null)e.getValue().applied(p,10,r.now);e.getValue().tick(r.now);var state=r.server.state(e.getKey());assertNotEquals(CoopCombatPeerSyncState.Mode.HELD,state.mode);maxBacklog=Math.max(maxBacklog,t*30L-state.eventAck);}
   }
   for(String peer:r.clients.keySet())assertTrue(r.server.state(peer).eventAck>=17900,"critical event ACK must not be capped at 256/sec");assertTrue(maxBacklog<512,"bounded normal event latency: "+maxBacklog);
  }}));return tests;
 }
 @Test void missingDefinitionRebuildDoesNotBeginWholeSceneRecovery(){try(var r=new CoopD11DYSyncTest.Rig(3)){
  for(int t=1;t<=120;t++){r.step(t,1);r.server.rebuild("p0","1",r.now);}
  assertEquals(0,r.server.state("p0").baselineAttempts);assertEquals(0,r.server.state("p0").baselineRecoveries);assertEquals(CoopCombatPeerSyncState.Mode.NORMAL,r.server.state("p0").mode);assertEquals(CoopCombatPeerSyncState.Mode.NORMAL,r.server.state("p1").mode);assertTrue(r.source.requests>0);
 }}
 @Test void delayedHealthReportDoesNotRollBackFastEventAck(){var state=new CoopCombatPeerSyncState("p","l","s","b","e");state.eventAck=120;state.report(100,100,1000,1000,0,0,0,100,10,2000);assertEquals(120,state.eventAck);assertEquals(100,state.appliedTick);}
 @Test void fastEventAckRelaysToGuestAuthorityWithTheCurrentReplicaLease(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
  String battle=r.invite();r.active(battle);
  var data=new CoopCombatSyncJson().put("action","EVENT_ACK").put("battleId",battle).put("epoch","test-epoch").put("lease",r.b.session.peerSessionId()).put("target",r.a.id()).put("sequence",20);
  var ack=new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,r.h.session.sessionId(),1,1,data.toString(),r.b.id());
  assertTrue(r.h.co.relayControl(ack));r.deliver(r.h,r.a);assertTrue(r.a.controls.stream().anyMatch(m->m.type()==CoopMessages.Type.COMBAT_SYNC&&m.senderId().equals(r.b.id())));
  var forged=new CoopMessages.Message(ack.type(),ack.sessionId(),2,2,data.toString(),r.a.id());assertThrows(IllegalArgumentException.class,()->r.h.co.relayControl(forged));
  var stale=new CoopCombatSyncJson(data.toString()).put("lease","expired");assertThrows(IllegalArgumentException.class,()->r.h.co.relayControl(new CoopMessages.Message(ack.type(),ack.sessionId(),3,3,stale.toString(),r.b.id())));
 }}

 @Test void eventDependencyCacheIsMutatedOnlyByTheDecoderWorker()throws Exception{
  var owner=new java.util.concurrent.atomic.AtomicReference<Thread>();
  var tracked=new HashSet<Long>(){
   private void checkThread(){owner.compareAndSet(null,Thread.currentThread());assertSame(owner.get(),Thread.currentThread(),"game thread must not mutate worker-owned signal confirmations");}
   @Override public boolean removeIf(java.util.function.Predicate<? super Long> f){checkThread();return super.removeIf(f);}
   @Override public boolean add(Long value){checkThread();return super.add(value);}
  };
  var source=CoopD11APRegressionTest.sender();
  try(var client=new CoopCombatSyncClient("s","b","host","p","lease",m->{},true)){
   var field=CoopCombatSyncClient.class.getDeclaredField("confirmedSignals");field.setAccessible(true);field.set(client,tracked);
   var hello=new CoopCombatSyncJson().put("action","HELLO").put("version",1).put("epoch",source.epoch).put("battleId","b").put("target","p").put("lease","lease");
   client.control(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,"s",1,100033,hello.toString(),"host"),100033);
   for(var packet:source.encode(CoopD11DYSyncTest.frame(1),Map.of(),100033)){var d=CoopMessages.parseDatagram(packet);for(var row:d.sections())client.accept(row.body(),row.chunk(),row.epoch(),100033);}
   CoopCombatSyncClient.Publication publication=null;long deadline=System.nanoTime()+3_000_000_000L;
   while(publication==null&&System.nanoTime()<deadline){publication=client.poll();Thread.yield();}
   assertNotNull(publication);assertNotSame(Thread.currentThread(),owner.get());client.applied(publication,10,100034);assertFalse(client.holding());
  }
 }

}
