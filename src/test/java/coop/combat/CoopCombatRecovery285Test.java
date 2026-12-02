package coop.combat;

import coop.net.CoopMessages;
import org.json.JSONArray;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Small deterministic handoffs across two/three replicas; no timed workload or pressure run. */
class CoopCombatRecovery285Test {
 static final class Endpoint implements AutoCloseable {
  final String player,lease;final CoopCombatEntityStream.Sender source;final CoopCombatSyncClient client;
  final List<CoopCombatSyncJson> sent=new ArrayList<>();long seq;boolean failNextAck;
  Endpoint(String player,CoopCombatEntityStream.Sender source){this.player=player;lease="lease-"+player;this.source=source;client=new CoopCombatSyncClient("s","b","host",player,lease,message->{if(failNextAck&&message.getString("action").equals("ACK")){failNextAck=false;throw new IllegalStateException("test ACK enqueue failed");}sent.add(message);},false,()->0L);}
  void control(String action,CoopCombatSyncJson data,long now){data.put("action",action).put("epoch",source.epoch).put("battleId","b").put("lease",lease).put("target",player);client.control(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,"s",++seq,now,data.toString(),"host"),now);}
  void hello(long at){control("HELLO",new CoopCombatSyncJson().put("version",1),at);}
  void begin(CoopCombatEntityStream.Sender.Baseline baseline,CoopCombatBaselineTransfer.Prepared packed,long at){control("BEGIN",new CoopCombatSyncJson().put("base",1).put("token","token-"+player).put("tick",baseline.tick()).put("cutEvent",0).put("serialFloor",baseline.serial()).put("entities",baseline.entities()).put("parts",packed.parts().size()).put("bytes",packed.bytes()).put("sha256",packed.sha256()),at);}
  void commit(CoopCombatBaselineTransfer.Prepared packed,long at){for(int i=0;i<packed.parts().size();i++)control("PART",new CoopCombatSyncJson().put("base",1).put("token","token-"+player).put("index",i).put("data",packed.parts().get(i)),at);control("COMMIT",new CoopCombatSyncJson().put("base",1).put("token","token-"+player),at);}
  void event(long first,long tick,String kinds,List<CoopCombatAuthorityFrame.Removal> deaths,long at){var signals=new JSONArray();for(char kind:kinds.toCharArray())if(kind=='S')signals.put(new CoopCombatSyncJson().put("entity",CoopD11APRegressionTest.fixture(1).entities().get(0).entityId()).put("tick",tick));var frame=new CoopCombatAuthorityFrame("s","b","host",tick,tick*100,List.of(),List.of(),List.of(),List.of(),deaths,List.of(),at);control("EVENT",new CoopCombatSyncJson().put("first",first).put("last",first+kinds.length()-1).put("kinds",kinds).put("signals",signals).put("data",Base64.getEncoder().encodeToString(CoopCombatAuthorityFrameTransfer.compress(CoopCombatAuthorityFrameBinary.encode(frame)))),at);}
  void state(List<String> packets,long now){for(String packet:packets)for(var row:CoopMessages.parseDatagram(packet).sections())client.accept(row.body(),row.chunk(),row.epoch(),now);}
  CoopCombatSyncClient.Publication apply(long now){var p=client.poll();assertNotNull(p,client.failure());client.applied(p,0,now);return p;}
  long requests(){return sent.stream().filter(m->m.getString("action").equals("REQUEST")).count();}
  public void close(){client.close();}
 }
 static CoopCombatEntityStream.Sender.Baseline baseline(CoopCombatEntityStream.Sender source){return source.baseline(new CoopCombatEntityStream.Sender.Cursor(),List.of(new CoopCombatEncodeWorker.Input(CoopD11APRegressionTest.fixture(1),Map.of(),1000)),1000);}
 @TestFactory List<DynamicTest> delayedBaselineDoesNotAgePostCutSignalsBeforeActualApply(){var cases=new ArrayList<DynamicTest>();for(int replicas:new int[]{2,3})cases.add(DynamicTest.dynamicTest("totalPlayers="+(replicas+1),()->{
  var source=CoopD11APRegressionTest.sender();var b=baseline(source);var packed=CoopCombatBaselineTransfer.pack(b.batches());var clients=new ArrayList<Endpoint>();
  try {for(int i=0;i<replicas;i++){var e=new Endpoint("p"+i,source);clients.add(e);e.hello(1000);e.begin(b,packed,1000);e.event(1,2,"S",List.of(),1001);e.commit(packed,2000);var p=e.client.poll();assertNotNull(p);assertTrue(p.baseline());assertEquals(0,p.eventCut());e.client.tick(2001);assertEquals(0,e.requests(),"intentional baseline transfer cannot time out live dependencies");
   // Delaying the game-thread apply must not start the dependency timeout either.
   e.event(1,2,"S",List.of(),3000);e.client.poll();e.client.tick(3000);assertEquals(0,e.requests());e.client.applied(p,0,3001);}
   var packets=source.encode(CoopD11APRegressionTest.fixture(3),Map.of(),3002);for(var e:clients){e.state(packets,3002);var p=e.apply(3002);assertEquals(1,p.eventCut());assertFalse(e.client.holding());e.client.tick(6002);assertEquals(0,e.requests());assertEquals("",e.client.failure());}
  }finally{clients.forEach(Endpoint::close);}
 }));return cases;}
 @Test void failedBaselineAckQueueKeepsDependencyClockIneligibleUntilSuccessfulRetry(){var source=CoopD11APRegressionTest.sender();var b=baseline(source);var packed=CoopCombatBaselineTransfer.pack(b.batches());try(var e=new Endpoint("p",source)){
  e.hello(1000);e.begin(b,packed,1000);e.event(1,5,"S",List.of(),1001);e.commit(packed,2000);var p=e.client.poll();assertNotNull(p);e.failNextAck=true;assertThrows(IllegalStateException.class,()->e.client.applied(p,0,2001));
  e.event(1,5,"S",List.of(),3000);e.client.poll();assertEquals("",e.client.failure());e.client.tick(3001);assertEquals(0,e.requests());assertTrue(e.sent.stream().anyMatch(m->m.getString("action").equals("ACK")));
  e.state(source.encode(CoopD11APRegressionTest.fixture(3),Map.of(),3400),3400);e.apply(3400);e.client.tick(3401);assertEquals(0,e.requests(),"retry ACK, not failed initial attempt, starts the unchanged500ms window");
 }}
 @Test void genuineLateDependencyRequestsRecoveryButArrivalClearsOnlyThatRequest(){var source=CoopD11APRegressionTest.sender();var b=baseline(source);var packed=CoopCombatBaselineTransfer.pack(b.batches());try(var e=new Endpoint("p",source)){
  e.hello(1000);e.begin(b,packed,1000);e.commit(packed,1000);e.apply(1001);e.state(source.encode(CoopD11APRegressionTest.fixture(2),Map.of(),1050),1050);e.apply(1050);e.event(1,5,"S",List.of(),1100);e.state(source.encode(CoopD11APRegressionTest.fixture(3),Map.of(),1700),1700);assertEquals(0,e.apply(1700).eventCut());e.client.tick(1701);assertEquals(1,e.requests());assertEquals(1,e.sent.stream().filter(m->m.getString("action").equals("REQUEST")).findFirst().orElseThrow().getLong("base"));
  e.state(source.encode(CoopD11APRegressionTest.fixture(5),Map.of(),1800),1800);assertEquals(1,e.apply(1800).eventCut());e.client.tick(5000);assertEquals(1,e.requests());assertEquals("",e.client.failure());
 }}
 @Test void dependencyTimerWaitsForActualPostBaselineStateThenStillEnforces500Millis(){var source=CoopD11APRegressionTest.sender();var b=baseline(source);var packed=CoopCombatBaselineTransfer.pack(b.batches());try(var e=new Endpoint("p",source)){
  e.hello(1000);e.begin(b,packed,1000);e.event(1,5,"S",List.of(),1001);e.commit(packed,2000);e.apply(2001);e.event(1,5,"S",List.of(),4000);e.client.poll();e.client.tick(4001);assertEquals(0,e.requests(),"ACK roundtrip is not entity dependency latency");
  e.state(source.encode(CoopD11APRegressionTest.fixture(3),Map.of(),5000),5000);e.apply(5000);e.client.tick(5001);assertEquals(0,e.requests());e.state(source.encode(CoopD11APRegressionTest.fixture(4),Map.of(),5601),5601);e.apply(5601);e.client.tick(5602);assertEquals(1,e.requests(),"same original500ms rule applies once live state resumes");
 }}
 @Test void actualEventGapStillHoldsAndRequestsWithoutAcknowledgingMissingEvents(){var source=CoopD11APRegressionTest.sender();try(var e=new Endpoint("p",source)){
  e.hello(1000);e.state(source.encode(CoopD11APRegressionTest.fixture(1),Map.of(),1000),1000);e.apply(1000);e.event(3,2,"S",List.of(),1100);assertNull(e.client.poll());assertTrue(e.client.holding());e.client.tick(1700);assertEquals(1,e.requests());assertEquals("reliable event gap",e.client.failure());assertTrue(e.sent.stream().noneMatch(m->m.getString("action").equals("EVENT_ACK")&&m.getLong("sequence")>0));
 }}
 @Test void authoritativeRemovalConfirmsSignalAndDoesNotResurrectRetiredShip(){var source=CoopD11APRegressionTest.sender();var b=baseline(source);var packed=CoopCombatBaselineTransfer.pack(b.batches());try(var e=new Endpoint("p",source)){
  e.hello(1000);e.begin(b,packed,1000);String id=CoopD11APRegressionTest.fixture(1).entities().get(0).entityId();e.event(1,6,"SD",List.of(new CoopCombatAuthorityFrame.Removal(id,6,true)),1100);e.commit(packed,2000);var p=e.apply(2001);assertEquals(2,p.eventCut());assertTrue(p.frame().entities().isEmpty());e.client.tick(2002);assertEquals(0,e.requests());e.state(source.encode(CoopD11APRegressionTest.fixture(3),Map.of(),2100),2100);assertTrue(e.apply(2100).frame().entities().isEmpty());
 }}
 static void request(CoopD11DYSyncTest.Rig r,String player,String lease,Long base,long now){var data=new CoopCombatSyncJson().put("action","REQUEST").put("battleId","b").put("epoch",r.server.epoch).put("lease",lease).put("target","host").put("reason","test actual dependency");if(base!=null)data.put("base",base);r.server.handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,"s",++r.seq,now,data.toString(),player),now);}
 @TestFactory List<DynamicTest> requestsArePerPeerPerGenerationAndCurrentLease(){var cases=new ArrayList<DynamicTest>();for(int replicas:new int[]{2,3})cases.add(DynamicTest.dynamicTest("totalPlayers="+(replicas+1),()->{try(var r=new CoopD11DYSyncTest.Rig(replicas)){
  r.step(1,1);request(r,"p0","lease0",0L,r.now);assertEquals(1,r.server.state("p0").baselineVersion);
  for(int i=0;i<4;i++){r.now+=10;r.server.tick(r.now);for(var c:r.clients.values()){var p=c.poll();if(p!=null)c.applied(p,0,r.now);}}
  assertEquals(1,r.server.state("p0").baselineRecoveries);long at=r.now+2100;request(r,"p0","lease0",0L,at);request(r,"p0","lease0",2L,at);assertEquals(1,r.server.state("p0").baselineVersion);assertEquals(0,r.server.state("p0").baselineAttempts);
  request(r,"p0","lease0",1L,at);assertEquals(2,r.server.state("p0").baselineVersion);for(int i=1;i<replicas;i++)assertEquals(0,r.server.state("p"+i).baselineVersion,"another recipient's state remains independent");
  var leases=new LinkedHashMap<String,String>();for(int i=0;i<replicas;i++)leases.put("p"+i,i==0?"replacement":"lease"+i);r.server.recipients(leases,at+1);request(r,"p0","lease0",0L,at+2);assertEquals(0,r.server.state("p0").baselineVersion,"stale lease cannot recover even if base matches");request(r,"p0","replacement",null,at+3);assertEquals(1,r.server.state("p0").baselineVersion,"legacy no-base entry still requires exact current lease");
 }}));return cases;}
}
