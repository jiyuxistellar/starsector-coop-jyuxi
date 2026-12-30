package coop.rewards;
import com.fs.starfarer.api.Global;
import coop.combat.CoopAllyBattleOutcome;
import coop.net.*;
import coop.rewards.CoopRewardJson.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class Coop274LossDeliveryTest {
 static class Rig implements AutoCloseable {
  final CoopSharedRewardServiceTest.Rig base=new CoopSharedRewardServiceTest.Rig();
  final List<ObjectValue> hs=new ArrayList<>(),gs=new ArrayList<>();final AtomicLong now=new AtomicLong(10);final AtomicInteger writes=new AtomicInteger();final AtomicBoolean blocked=new AtomicBoolean();
  final CoopRewardCampaignLedger ledger=new CoopRewardCampaignLedger(base.hn,base.hs,(peer,row)->{});
  final CoopRewardLossDelivery host=new CoopRewardLossDelivery(base.hn,base.hs,ledger,(peer,row)->hs.add(row),id->false,m->{},m->true,now::get);
  final CoopRewardLossDelivery guest=new CoopRewardLossDelivery(base.gn,base.gs,new CoopRewardCampaignLedger(base.gn,base.gs,(peer,row)->{}),(peer,row)->gs.add(row),id->Boolean.TRUE.equals(base.guest.saved.get("coop.appliedSharedLoss:"+id)),m->{if(!blocked.get()){writes.incrementAndGet();base.guest.saved.put("coop.appliedSharedLoss:"+CoopMessages.parseAllyBattleResult(m).ledgerId(),true);}},m->false,now::get);
  ObjectValue row(String battle){String owner=base.gs.localPlayerId(),authority=base.hs.localPlayerId(),id="shared:"+battle+":"+owner;return new ObjectValue().put("ledger",id).put("authority",authority).put("producer",authority).put("owner",owner).put("battle",battle).put("permit","").put("players",new ArrayValue(Set.of(owner,authority))).put("payload",CoopMessages.allyBattleResult(base.hs.sessionId(),1,1,id,authority,new CoopAllyBattleOutcome(owner,List.of("9a99"),List.of())).payloadJson());}
  void receive(ObjectValue row){Global.setSector(base.guest.sector);guest.handle("LOSS_STATE",new ObjectValue().put("loss",row),base.hs.localPlayerId());}
  @SuppressWarnings("unchecked") Map<String,String> map(Map<String,Object> data,String key){return (Map<String,String>)data.getOrDefault(key,new LinkedHashMap<String,String>());}
  public void close(){base.close();}
 }
 @Test void blockedOwnerWaitsForPersistedReceiptBeforeAcknowledgement(){try(var r=new Rig()){
  var row=r.row("A");r.blocked.set(true);r.receive(row);assertEquals(0,r.writes.get());assertTrue(r.gs.isEmpty());assertEquals(1,r.map(r.base.guest.saved,CoopRewardLossDelivery.IN).size());
  r.blocked.set(false);r.now.addAndGet(1001);r.guest.tick();assertEquals(1,r.writes.get());assertEquals("LOSS_ACK",r.gs.get(0).getString("action"));assertTrue(r.map(r.base.guest.saved,CoopRewardLossDelivery.IN).isEmpty());
  r.receive(row);assertEquals(1,r.writes.get());assertEquals(2,r.gs.size());
 }}
 @Test void pendingOwnerDeliverySurvivesServiceRecreation(){try(var r=new Rig()){
  var row=r.row("A");r.blocked.set(true);r.receive(row);var newGuest=new CoopRewardLossDelivery(r.base.gn,r.base.gs,new CoopRewardCampaignLedger(r.base.gn,r.base.gs,(peer,b)->{}),(peer,b)->r.gs.add(b),id->Boolean.TRUE.equals(r.base.guest.saved.get("coop.appliedSharedLoss:"+id)),m->{r.writes.incrementAndGet();r.base.guest.saved.put("coop.appliedSharedLoss:"+CoopMessages.parseAllyBattleResult(m).ledgerId(),true);},m->false,r.now::get);
  newGuest.tick();assertEquals(1,r.writes.get());assertEquals("LOSS_ACK",r.gs.get(0).getString("action"));
 }}
 @Test void ownerForeignAuthorityAndWrongLedgerAreRejectedBeforeCallback(){try(var r=new Rig()){
  var row=r.row("A");assertThrows(IllegalArgumentException.class,()->{Global.setSector(r.base.guest.sector);r.guest.handle("LOSS_STATE",new ObjectValue().put("loss",row),"foreign");});assertEquals(0,r.writes.get());
  row.put("ledger","shared:B:"+r.base.gs.localPlayerId());assertThrows(IllegalArgumentException.class,()->r.receive(row));assertEquals(0,r.writes.get());
 }}
 @Test void duplicatePendingLedgerCannotChangeDestroyList(){try(var r=new Rig()){
  r.blocked.set(true);var row=r.row("A");r.receive(row);var payload=new ObjectValue(row.getString("payload")).put("destroyed","different");row.put("payload",payload.toString());assertThrows(IllegalArgumentException.class,()->r.receive(row));assertEquals(1,r.map(r.base.guest.saved,CoopRewardLossDelivery.IN).size());
 }}
 @Test void nonFiniteAndRepeatedExternalMembersAreRejected(){try(var r=new Rig()){
  for(String value:List.of("NaN","Infinity","-Infinity","2")){var row=r.row("A");var payload=new ObjectValue(row.getString("payload")).put("destroyed","").put("survivors","9a99|"+value+"|0.7");row.put("payload",payload.toString());assertThrows(IllegalArgumentException.class,()->CoopRewardLossDelivery.validate(row));}
  var row=r.row("A");row.put("payload",new ObjectValue(row.getString("payload")).put("destroyed","9a99\n9a99").toString());assertThrows(IllegalArgumentException.class,()->CoopRewardLossDelivery.validate(row));
 }}
 @Test void completedOwnerInboxDoesNotFillAfterManyBattles(){try(var r=new Rig()){for(int i=0;i<300;i++)r.receive(r.row("A"+i));assertEquals(300,r.writes.get());assertTrue(r.map(r.base.guest.saved,CoopRewardLossDelivery.IN).isEmpty());}}
 @Test void guestCannotForgeHostSourceWithoutDelegatedPermit(){try(var r=new Rig()){
  var row=r.row("A");Global.setSector(r.base.host.sector);assertThrows(IllegalArgumentException.class,()->r.host.handle("LOSS_OFFER",new ObjectValue().put("loss",row),r.base.gs.localPlayerId()));assertTrue(r.hs.isEmpty());assertTrue(r.map(r.base.host.saved,CoopRewardLossDelivery.OUT).isEmpty());
 }}
 @Test void delegatedFaultRetainsPendingWithoutForwardingAssets(){try(var r=new Rig()){
  String producer=r.base.gs.localPlayerId(),owner="second-guest",host=r.base.hs.localPlayerId();r.base.hs.hostAcceptGuest(new coop.session.CoopPlayerInfo(owner,"B"),3);String permit=r.ledger.authorize("target",producer,Set.of(producer,owner),"A");String id="shared:A:"+owner;
  var row=new ObjectValue().put("ledger",id).put("authority",host).put("producer",producer).put("owner",owner).put("battle","A").put("permit",permit).put("players",new ArrayValue(Set.of(producer,owner))).put("payload",CoopMessages.allyBattleResult(r.base.hs.sessionId(),1,1,id,producer,new CoopAllyBattleOutcome(owner,List.of("x"),List.of())).payloadJson());
  var attempts=new AtomicInteger();
  var stopped=new CoopRewardLossDelivery(r.base.hn,r.base.hs,r.ledger,(peer,b)->r.hs.add(b),x->false,m->{},m->attempts.incrementAndGet()>1,r.now::get);
  stopped.handle("LOSS_OFFER",new ObjectValue().put("loss",row),producer);stopped.tick();
  assertEquals(1,attempts.get(),"host timer must never impersonate a fresh producer after renewal");assertTrue(r.hs.isEmpty());assertEquals(1,r.map(r.base.host.saved,CoopRewardLossDelivery.OUT).size());
  var ack=new ObjectValue().put("ledger",id);
  assertThrows(IllegalArgumentException.class,()->stopped.handle("LOSS_ACK",ack,owner));
  assertTrue(r.map(r.base.host.saved,CoopRewardLossDelivery.ACK).isEmpty());
  stopped.handle("LOSS_OFFER",new ObjectValue().put("loss",row),producer);
  assertEquals(1,r.hs.size());
  stopped.handle("LOSS_ACK",ack,owner);
  assertTrue(r.map(r.base.host.saved,CoopRewardLossDelivery.OUT).isEmpty());
  stopped.handle("LOSS_OFFER",new ObjectValue().put("loss",row),producer);
  assertEquals("LOSS_ACK",r.hs.get(1).getString("action"));
 }}
 @Test void acknowledgedHostOutboxIsReleasedAndWrongOwnerAckCannotReleaseIt(){try(var r=new Rig()){
  var b=new CoopEncounterRecovery(r.base.hs).bind(Coop274RecoverySettlementTest.battle(),"A",Set.of(r.base.hs.localPlayerId(),r.base.gs.localPlayerId()),"");r.host.queue(b,new CoopAllyBattleOutcome(r.base.gs.localPlayerId(),List.of("9a99"),List.of()));r.host.tick();assertEquals(1,r.hs.size());var row=r.hs.get(0).getJSONObject("loss");
  assertThrows(IllegalArgumentException.class,()->r.host.handle("LOSS_ACK",new ObjectValue().put("ledger",row.getString("ledger")),"foreign"));assertEquals(1,r.map(r.base.host.saved,CoopRewardLossDelivery.OUT).size());
  r.receive(row);Global.setSector(r.base.host.sector);r.host.handle("LOSS_ACK",r.gs.get(0),r.base.gs.localPlayerId());assertTrue(r.map(r.base.host.saved,CoopRewardLossDelivery.OUT).isEmpty());
 }}
 @Test void disconnectedProducerQueuesWithoutNullSessionAndResumesUnderCurrentEnvelope(){try(var r=new Rig()){
  var b=new CoopEncounterRecovery(r.base.hs).bind(Coop274RecoverySettlementTest.battle(),"A",Set.of(r.base.hs.localPlayerId(),r.base.gs.localPlayerId()),"");r.base.hs.onChannelDisconnected();r.host.queue(b,new CoopAllyBattleOutcome(r.base.gs.localPlayerId(),List.of("9a99"),List.of()));r.host.tick();assertTrue(r.hs.isEmpty());
  r.base.hs.hostAcceptGuest(new coop.session.CoopPlayerInfo(r.base.gs.localPlayerId(),"G"));r.base.hs.hostAcceptHandshake();r.host.tick();assertEquals("LOSS_STATE",r.hs.get(0).getString("action"));assertEquals("A",r.hs.get(0).getJSONObject("loss").getString("battle"));
 }}
}
