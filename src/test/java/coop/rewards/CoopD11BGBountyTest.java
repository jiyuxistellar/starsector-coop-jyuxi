package coop.rewards;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.intel.PersonBountyIntel;
import coop.combat.CoopBattleResult;
import coop.net.*;
import coop.rewards.CoopRewardJson.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static coop.rewards.CoopD11AHRewardAuthorityTest.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11BGBountyTest {
 static class Contract extends PersonBountyIntel {
  BountyResult completed;CampaignFleetAPI target;com.fs.starfarer.api.characters.PersonAPI person;
  Contract(){target=api(CampaignFleetAPI.class,(m,a)->m.equals("getId")?"bounty-target":null);}
  @Override public com.fs.starfarer.api.characters.PersonAPI getPerson(){return person==null?api(com.fs.starfarer.api.characters.PersonAPI.class,(m,a)->m.equals("getId")?"wanted-person":null):person;}
  @Override public CampaignFleetAPI getFleet(){return target;}@Override public float getBountyCredits(){return 8000;}@Override public String getName(){return "联合赏金";}@Override public BountyResult getResult(){return completed;}
 }
 static class Rig implements AutoCloseable {
  Party p=new Party();Contract contract;Map<End,SectorAPI> sectors=new HashMap<>();
  Rig(){var oldFactory=Global.getFactory();var oldSettings=Global.getSettings();try{
   Global.setSettings(coop.testing.ApiProxies.whiteSettings());Global.setFactory(api(FactoryAPI.class,(m,a)->null));var f=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");f.setAccessible(true);contract=(Contract)((sun.misc.Unsafe)f.get(null)).allocateInstance(Contract.class);contract.target=api(CampaignFleetAPI.class,(m,a)->m.equals("getId")?"bounty-target":null);
  }catch(ReflectiveOperationException ex){throw new AssertionError(ex);}finally{Global.setFactory(oldFactory);Global.setSettings(oldSettings);}
   for(var e:List.of(p.a,p.b,p.c)){p.host.session.peerRegistry().recordSeedLock(e.id(),123,"seed","fp");}
   for(var e:List.of(p.host,p.a,p.b,p.c)){
    var intel=api(com.fs.starfarer.api.campaign.comm.IntelManagerAPI.class,(m,a)->m.equals("getIntel")?(e==p.host?List.of(contract):List.of()):null);
    sectors.put(e,api(SectorAPI.class,(m,a)->switch(m){case "getPersistentData"->e.world.saved;case "getPlayerFleet"->e.world.fleet;case "getIntelManager"->intel;default->null;}));
   }
  }
  void use(End e){Global.setSector(sectors.get(e));}
  CoopSharedBountyRewards manager(End e){return new CoopSharedBountyRewards(e.net,e.session,(to,body)->{var msg=new CoopMessages.Message(CoopMessages.Type.REWARD_POOL,e.session.sessionId(),e.net.nextSeq(),1,new ObjectValue().put("body",body.toString()).toString());if(e==p.host)e.net.sendToPeerIfConnected(to,msg);else e.net.send(msg);});}
  void deliver(End from,End to,CoopSharedBountyRewards receiver){var rows=from.net.queue.stream().filter(w->to==p.host?w.to().isEmpty():w.to().equals(to.id())).toList();from.net.queue.removeAll(rows);use(to);for(var w:rows){var b=body(w.message());receiver.handle(b.getString("action"),b,w.message().senderId());}}
  double credits(End e){return e.world.credits.get();}
  void watch(CoopSharedBountyRewards h){use(p.host);h.tick();}
  void confirmedNativeWin(CoopSharedBountyRewards host,End... participants){
   use(p.host);
   var players=new LinkedHashSet<String>();players.add(p.host.id());
   for(var participant:participants)players.add(participant.id());
   var battle=api(BattleAPI.class,(m,a)->m.equals("getNonPlayerSideSnapshot")?List.of(contract.target):null);
   host.observeNativeVictory(battle,players);
   won();
  }
  void won(){contract.completed=new PersonBountyIntel.BountyResult(PersonBountyIntel.BountyResultType.END_PLAYER_BOUNTY,8000,null);p.host.world.credits.add(8000);}
  public void close(){p.close();}
 }
 @Test void nativeHostPaidOnceAndEachOfThreeGuestsGetsEightThousand(){try(var r=new Rig()){
  var h=r.manager(r.p.host);r.watch(h);r.confirmedNativeWin(h,r.p.a,r.p.b,r.p.c);h=r.manager(r.p.host);h.tick();
  for(var e:List.of(r.p.a,r.p.b,r.p.c)){var guest=r.manager(e);r.deliver(r.p.host,e,guest);assertEquals(8000,r.credits(e));r.deliver(e,r.p.host,h);}
  assertEquals(8000,r.credits(r.p.host));
 }}
 @Test void receiverRecreationAndDuplicateMessagesNeverPayTwice(){try(var r=new Rig()){
  var h=r.manager(r.p.host);r.watch(h);r.confirmedNativeWin(h,r.p.a);h=r.manager(r.p.host);h.tick();var offer=r.p.host.net.queue.stream().filter(w->w.to().equals(r.p.a.id())).findFirst().orElseThrow();
  var b=body(offer.message());r.use(r.p.a);r.manager(r.p.a).handle("BOUNTY_GRANT",b,r.p.host.id());r.manager(r.p.a).handle("BOUNTY_GRANT",b,r.p.host.id());assertEquals(8000,r.credits(r.p.a));
 }}
 @Test void unobservedHistoricalBountyAndExpiredContractDoNotMint(){try(var r=new Rig()){
  r.won();r.watch(r.manager(r.p.host));assertTrue(r.p.host.net.queue.isEmpty());assertEquals(0,r.credits(r.p.a));
 }}
 @Test void guestAAndBFullVictoryPaysOnlyTheSealedParticipantsWithoutUsingLootPool(){try(var r=new Rig()){
  var h=r.manager(r.p.host);r.watch(h);
  var result=new CoopBattleResult("confirmed",r.p.a.id(),"WIN",2,List.of("bounty-target"),List.of());
  h.reconciled(result,target->Set.of(r.p.a.id(),r.p.b.id()));h.tick();
  for(var e:List.of(r.p.a,r.p.b,r.p.c))r.deliver(r.p.host,e,r.manager(e));
  assertEquals(8000,r.credits(r.p.a));assertEquals(8000,r.credits(r.p.b));
  assertEquals(0,r.credits(r.p.host));assertEquals(0,r.credits(r.p.c));
  assertFalse(r.p.host.world.saved.containsKey("coop.sharedRewardPools.v1"));
 }}
 @Test void foreignSenderAndWrongRecipientCannotPay(){try(var r=new Rig()){
  var h=r.manager(r.p.host);r.watch(h);r.confirmedNativeWin(h,r.p.a);r.manager(r.p.host).tick();var row=r.p.host.net.queue.stream().filter(w->w.to().equals(r.p.a.id())).findFirst().orElseThrow();var data=body(row.message());r.use(r.p.a);var g=r.manager(r.p.a);g.handle("BOUNTY_GRANT",data,r.p.b.id());assertEquals(0,r.credits(r.p.a));r.use(r.p.c);r.manager(r.p.c).handle("BOUNTY_GRANT",data,r.p.host.id());assertEquals(0,r.credits(r.p.c));
 }}
 @Test void partialRetreatDoesNotInventTargetOfficerDeath(){try(var r=new Rig()){
  var h=r.manager(r.p.host);r.watch(h);h.reconciled(new CoopBattleResult("partial","A","WIN",2,List.of(),List.of()));h.reconciled(new CoopBattleResult("loss","A","LOSS",2,List.of("bounty-target"),List.of()));h.tick();assertEquals(0,r.credits(r.p.host));assertTrue(r.p.host.net.queue.isEmpty());
 }}
 @Test void expiredContractDoesNotPayAfterBeingWatched(){try(var r=new Rig()){
  var h=r.manager(r.p.host);r.watch(h);r.contract.completed=new PersonBountyIntel.BountyResult(PersonBountyIntel.BountyResultType.END_TIME,0,null);r.use(r.p.host);r.manager(r.p.host).tick();assertTrue(r.p.host.net.queue.isEmpty());assertEquals(0,r.credits(r.p.host));
 }}
 @Test void lostAckIsRecoveredAfterHostAndGuestManagersAreRecreated(){try(var r=new Rig()){
  var h=r.manager(r.p.host);r.watch(h);r.confirmedNativeWin(h,r.p.a);r.manager(r.p.host).tick();r.deliver(r.p.host,r.p.a,r.manager(r.p.a));r.p.a.net.queue.clear();
  r.use(r.p.host);r.manager(r.p.host).tick();r.deliver(r.p.host,r.p.a,r.manager(r.p.a));assertEquals(8000,r.credits(r.p.a));assertFalse(r.p.a.net.queue.isEmpty());
 }}
 @Test void realRewardMessageHandlerPaysOnceAndRefreshesGuestSnapshot(){try(var r=new Rig()){
  var h=r.manager(r.p.host);r.watch(h);r.confirmedNativeWin(h,r.p.a);r.manager(r.p.host).tick();var offer=r.p.host.net.queue.stream().filter(w->w.to().equals(r.p.a.id())).findFirst().orElseThrow();
  r.use(r.p.a);int[] refresh={0};r.p.a.rewards.setAssetsChanged(()->refresh[0]++);r.p.a.rewards.handle(offer.message());r.p.a.rewards.handle(offer.message());assertEquals(8000,r.credits(r.p.a));assertEquals(1,refresh[0]);assertFalse(r.p.a.world.saved.containsKey("coop.sharedRewardPools.v1"));
 }}
 @Test void unfinishedContractRebindsToCurrentRoomHostAtCompletion(){try(var r=new Rig()){
  var h=r.manager(r.p.host);r.watch(h);var rows=(Map<String,String>)r.p.host.world.saved.get(CoopSharedBountyRewards.JOURNAL);var entry=rows.entrySet().iterator().next();rows.put(entry.getKey(),new ObjectValue(entry.getValue()).put("authority","previous-room-host").toString());r.confirmedNativeWin(h,r.p.a);r.manager(r.p.host).tick();r.deliver(r.p.host,r.p.a,r.manager(r.p.a));assertEquals(8000,r.credits(r.p.a));
 }}
 @Test void nativeCleanupClearingFleetReferenceDoesNotLosePayment(){try(var r=new Rig()){
  var h=r.manager(r.p.host);r.watch(h);r.confirmedNativeWin(h,r.p.a);r.contract.target=null;r.use(r.p.host);r.manager(r.p.host).tick();r.deliver(r.p.host,r.p.a,r.manager(r.p.a));assertEquals(8000,r.credits(r.p.a));assertEquals(8000,r.credits(r.p.host));
 }}
 @Test void delegatedDespawnClearingTargetStillUsesPreviouslyRecordedFleet(){try(var r=new Rig()){
  var h=r.manager(r.p.host);r.watch(h);r.contract.target=null;r.contract.completed=new PersonBountyIntel.BountyResult(PersonBountyIntel.BountyResultType.END_OTHER,0,null);
  h.reconciled(new CoopBattleResult("b",r.p.a.id(),"WIN",2,List.of("bounty-target"),List.of()));h.tick();
  r.deliver(r.p.host,r.p.a,r.manager(r.p.a));assertEquals(8000,r.credits(r.p.a));assertEquals(0,r.credits(r.p.host));
 }}
 @Test void posterSeenBeforeTargetSpawnRecordsTheFleetWhenItAppears(){try(var r=new Rig()){
  var target=r.contract.target;r.contract.target=null;r.watch(r.manager(r.p.host));
  r.contract.target=target;var h=r.manager(r.p.host);h.tick();
  r.contract.target=null;r.contract.completed=new PersonBountyIntel.BountyResult(PersonBountyIntel.BountyResultType.END_OTHER,0,null);
  h.reconciled(new CoopBattleResult("b",r.p.a.id(),"WIN",2,List.of("bounty-target"),List.of()));h.tick();
  r.deliver(r.p.host,r.p.a,r.manager(r.p.a));assertEquals(8000,r.credits(r.p.a));assertEquals(0,r.credits(r.p.host));
 }}
}
