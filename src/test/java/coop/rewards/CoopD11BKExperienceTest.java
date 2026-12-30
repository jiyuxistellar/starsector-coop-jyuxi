package coop.rewards;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import coop.net.*;
import coop.rewards.CoopRewardJson.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static coop.rewards.CoopD11AHRewardAuthorityTest.*;
import static coop.rewards.CoopSharedRewardServiceTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** In-memory four-client API/transport simulations; not live Windows gameplay. */
class CoopD11BKExperienceTest {
 static class Progress {
  long xp,bonus=10000;int level=1,adds,levels;boolean failAfterAdd;
  final MutableCharacterStatsAPI stats=api(MutableCharacterStatsAPI.class,(m,a)->switch(m){
   case "getXP"->xp;case "getLevel"->level;
   case "addXP"->{assertEquals(5,a.length);assertEquals(false,a[2]);assertEquals(false,a[3]);assertEquals(false,a[4]);adds++;xp+=(long)a[0];if(failAfterAdd)throw new IllegalStateException("uncertain native return");yield null;}
   case "levelUpIfNeeded"->{levels++;level=1+(int)(xp/1000);yield null;}default->null;});
 }
 static class Game extends Party {
  final Map<End,Progress> progress=new IdentityHashMap<>();
  Game(){this(4);}
  Game(int n){super(n);for(var e:all){var xp=new Progress();progress.put(e,xp);e.world.characterStats=xp.stats;}}
  Progress xp(End e){return progress.get(e);}
  void gain(End e,String encounter,String permit,Set<String> players,long amount){e.use();xp(e).xp+=amount;e.rewards.captureBattleExperience(encounter,permit,players,amount);}
  void deliverAll(){for(var e:guests)deliver(e,host);for(var e:guests)deliver(host,e);for(var e:guests)deliver(e,host);}
 }
 static ObjectValue body(CoopMessages.Message m){return new ObjectValue(CoopMessages.payload(m).requiredString("body"));}
 static CoopMessages.Message message(End sender,ObjectValue body){return new CoopMessages.Message(CoopMessages.Type.REWARD_POOL,sender.session.sessionId(),99,1000,new ObjectValue().put("body",body.toString()).toString(),sender.id());}
 static ObjectValue state(End e){return e.net.sent.stream().map(CoopD11BKExperienceTest::body).filter(b->b.getString("action").equals("XP_STATE")).reduce((a,b)->b).orElseThrow();}

 @Test void hostNativeExperienceIsNotDoublePaidAndAllActualParticipantsGetTheFullAmount(){try(var p=new Game()){
  var players=Set.of(p.host.id(),p.a.id(),p.b.id());p.gain(p.host,"native-1","",players,1800);p.deliverAll();
  assertEquals(1800,p.xp(p.host).xp);assertEquals(0,p.xp(p.host).adds);assertEquals(1800,p.xp(p.a).xp);assertEquals(1800,p.xp(p.b).xp);assertEquals(0,p.xp(p.c).xp);
 }}
 @Test void twoGuestsFightWhileHostAndCReceiveNoExperienceOrPopup(){try(var p=new Game()){
  var players=Set.of(p.a.id(),p.b.id());String permit=p.permit(players);p.gain(p.a,"guest-fight",permit,players,2200);p.deliverAll();
  assertEquals(2200,p.xp(p.a).xp);assertEquals(0,p.xp(p.a).adds);assertEquals(2200,p.xp(p.b).xp);assertEquals(0,p.xp(p.host).xp);assertEquals(0,p.xp(p.c).xp);
  p.host.use();var journal=(Map<?,?>)p.host.world.saved.get(CoopSharedBattleExperience.JOURNAL);var row=new ObjectValue((String)journal.values().iterator().next());assertTrue(row.getJSONObject("progress").has(p.b.id()));
 }}
 @Test void largestNativeAwardWinsAndOnlyTheDifferenceIsAdded(){try(var p=new Game()){
  var players=Set.of(p.a.id(),p.b.id());String permit=p.permit(players);
  p.gain(p.a,"fight",permit,players,1000);p.deliver(p.a,p.host);
  p.gain(p.b,"fight",permit,players,1400);p.deliver(p.b,p.host);p.deliverAll();
  assertEquals(1400,p.xp(p.a).xp);assertEquals(1400,p.xp(p.b).xp);assertEquals(1,p.xp(p.a).adds);assertEquals(0,p.xp(p.b).adds);
 }}
 @Test void repeatedAndOlderStateAndServiceRecreationCannotMultiplyExperience(){try(var p=new Game()){
  var players=Set.of(p.host.id(),p.a.id());p.gain(p.host,"one","",players,1000);var old=state(p.host);p.deliverAll();
  p.gain(p.host,"one","",players,500);var newest=state(p.host);p.deliverAll();
  p.a.rewards=new CoopSharedRewardService(p.a.net,p.a.session);p.a.use();p.a.rewards.handle(message(p.host,newest));p.a.rewards.handle(message(p.host,old));p.a.rewards.tick();assertEquals(1500,p.xp(p.a).xp);assertEquals(1500,p.xp(p.host).xp);
 }}
 @org.junit.jupiter.params.ParameterizedTest
 @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
 void f26TwoRoundsDetachedSeatAndDuplicateStateCannotBorrowExperience(boolean firstOnly){try(var p=new Game(3)){
  var first=firstOnly?Set.of(p.host.id(),p.a.id(),p.b.id()):Set.of(p.host.id(),p.a.id());
  var child=Set.of(p.host.id(),p.a.id());
  p.gain(p.host,"parent","",first,1122);var one=state(p.host);p.deliverAll();
  p.gain(p.host,"pursuit","",child,2603);var two=state(p.host);p.deliverAll();
  for(int i=0;i<2;i++)for(var seat:List.of(p.a,p.b)){
   seat.rewards=new CoopSharedRewardService(seat.net,seat.session);seat.use();
   for(var packet:List.of(two,one,two)){
    if(seat==p.b && (packet==two || !firstOnly)){
     var err=assertThrows(IllegalArgumentException.class,()->seat.rewards.handle(message(p.host,packet)));
     assertEquals("XP grant scope",err.getMessage());
    }else seat.rewards.handle(message(p.host,packet));
   }
   seat.rewards.tick();
   assertEquals(3725,p.xp(p.a).xp);assertEquals(firstOnly?1122:0,p.xp(p.b).xp);
   assertEquals(3725,p.xp(p.host).xp);
  }
 }}
 @Test void continuedEncounterAndNextEncounterAccumulateWithoutCopyingLifetimeXP(){try(var p=new Game()){
  p.xp(p.host).xp=15000;p.xp(p.a).xp=100;
  var players=Set.of(p.host.id(),p.a.id());p.gain(p.host,"engagement+chase","",players,1000);p.deliverAll();p.gain(p.host,"engagement+chase","",players,250);p.deliverAll();p.gain(p.host,"new-battle","",players,500);p.deliverAll();
  assertEquals(16750,p.xp(p.host).xp);assertEquals(1850,p.xp(p.a).xp);
 }}
 @Test void receiverBonusPoolIsNotConsumedOrUsedToMultiplyTheTopUp(){try(var p=new Game()){
  p.gain(p.host,"bonus-inclusive","",Set.of(p.host.id(),p.a.id()),2000);p.deliverAll();assertEquals(2000,p.xp(p.a).xp);assertEquals(10000,p.xp(p.a).bonus);assertTrue(p.xp(p.a).levels>0);
 }}
 @Test void aSoloGuestKeepsItsNativeXPAndOthersGetNothing(){try(var p=new Game()){
  var players=Set.of(p.a.id());String permit=p.permit(players);p.gain(p.a,"solo",permit,players,800);p.deliverAll();assertEquals(800,p.xp(p.a).xp);assertEquals(0,p.xp(p.a).adds);assertEquals(0,p.xp(p.b).xp);assertEquals(0,p.xp(p.host).xp);
 }}
 @Test void combatDefersGrantButReceivedStateSurvivesRestart(){var settings=Global.getSettings();try(var p=new Game()){
  p.gain(p.host,"delayed","",Set.of(p.host.id(),p.a.id()),900);Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("getCurrentState")?GameState.COMBAT:null));p.deliver(p.host,p.a);assertEquals(0,p.xp(p.a).xp);
  p.a.rewards=new CoopSharedRewardService(p.a.net,p.a.session);Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("getCurrentState")?GameState.CAMPAIGN:null));p.a.use();p.a.rewards.tick();assertEquals(900,p.xp(p.a).xp);
 }finally{Global.setSettings(settings);}}
 @Test void lostReportIsResentFromDurableOutbox(){try(var p=new Game()){
  var players=Set.of(p.a.id(),p.b.id());String permit=p.permit(players);p.gain(p.a,"outbox",permit,players,500);p.a.net.queue.clear();p.a.rewards=new CoopSharedRewardService(p.a.net,p.a.session);p.a.use();p.a.rewards.tick();p.deliverAll();assertEquals(500,p.xp(p.b).xp);
 }}
 @Test void outsidePlayerCannotIntroduceOrInflateAnExperienceEvent(){try(var p=new Game()){
  var players=Set.of(p.a.id(),p.b.id());String permit=p.permit(players);p.gain(p.a,"scoped",permit,players,700);
  var report=p.a.net.sent.stream().map(CoopD11BKExperienceTest::body).filter(b->b.getString("action").equals("XP_REPORT")).findFirst().orElseThrow();p.host.use();assertThrows(IllegalArgumentException.class,()->p.host.rewards.handle(message(p.c,report)));p.deliverAll();
  var forged=state(p.host);p.c.use();assertThrows(IllegalArgumentException.class,()->p.c.rewards.handle(message(p.host,forged)));assertEquals(0,p.xp(p.c).xp);
 }}
 @Test void guestExperienceWaitsForCommittedReturnBarrier(){try(var p=new Game()){
  p.host.use();var players=Set.of(p.a.id(),p.b.id());String permit=p.host.rewards.authorizeSharedBattle("npc",p.a.id(),players,"battle");p.deliver(p.host,p.a);p.deliver(p.host,p.b);p.gain(p.a,"wait",permit,players,500);p.host.use();assertThrows(IllegalStateException.class,()->p.deliver(p.a,p.host));assertEquals(0,p.xp(p.b).xp);
  p.host.use();p.host.rewards.commitBattleSettlement(permit);p.deliver(p.host,p.a);p.a.rewards=new CoopSharedRewardService(p.a.net,p.a.session);p.a.use();p.a.rewards.tick();p.deliverAll();assertEquals(500,p.xp(p.b).xp);
 }}
 @Test void uncertainApplicationIsNotBlindlyReplayedAfterRestart(){try(var p=new Game()){
  p.xp(p.a).failAfterAdd=true;p.gain(p.host,"uncertain","",Set.of(p.host.id(),p.a.id()),700);p.deliverAll();assertEquals(700,p.xp(p.a).xp);
  p.xp(p.a).failAfterAdd=false;p.a.rewards=new CoopSharedRewardService(p.a.net,p.a.session);p.a.use();p.a.rewards.tick();p.a.rewards.handle(message(p.host,state(p.host)));assertEquals(700,p.xp(p.a).xp);assertEquals(1,p.xp(p.a).adds);
 }}
 @Test void xpAcknowledgementsCannotFillSendQueueEveryFrame(){try(var p=new Game()){
  p.gain(p.host,"bounded","",Set.of(p.host.id(),p.a.id()),400);p.deliverAll();p.a.use();p.a.rewards.tick();int n=p.a.net.sent.size();for(int i=0;i<1000;i++)p.a.rewards.tick();assertEquals(n,p.a.net.sent.size());
  long ack=p.a.net.sent.stream().map(CoopD11BKExperienceTest::body).filter(m->m.getString("action").equals("XP_ACK")).count();
  for(int i=0;i<10;i++){p.a.rewards=new CoopSharedRewardService(p.a.net,p.a.session);p.a.rewards.tick();}
  assertEquals(ack,p.a.net.sent.stream().map(CoopD11BKExperienceTest::body).filter(m->m.getString("action").equals("XP_ACK")).count());
 }}

 @Test void lateNativeDecisionMustNotChangeLocalCharacterBeforeHostCommits() throws Exception {
  try(var p=new Game()){
   p.host.use();
   var players=Set.of(p.a.id(),p.b.id());
   String permit=p.host.rewards.authorizeSharedBattle("b290",p.a.id(),players,"round-789");
   p.host.rewards.sealBattleParticipants(permit,players);
   p.deliver(p.host,p.a);
   p.a.use();
   var hook=Class.forName("coop.compat.CoopNativeRewardHooks").getDeclaredMethod("run",
      com.fs.starfarer.api.campaign.InteractionDialogPlugin.class,com.fs.starfarer.api.campaign.InteractionDialogAPI.class,
      CoopSharedRewardService.class,Set.class,Object.class,String.class,Runnable.class);
   hook.setAccessible(true);
   var plugin=api(com.fs.starfarer.api.campaign.InteractionDialogPlugin.class,(m,a)->null);
   var dialog=api(com.fs.starfarer.api.campaign.InteractionDialogAPI.class,(m,a)->null);
   var option=com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.CONTINUE_LOOT;
   Runnable gain=()->p.xp(p.a).xp+=24817;
   assertTrue(p.a.rewards.awaitingNativeSettlement(permit,option));
   assertFalse(p.a.rewards.awaitingNativeSettlement(permit,null),"do not block the native return/loss callback itself");
   assertFalse(p.a.rewards.awaitingNativeSettlement(permit,com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE));
   assertTrue(p.a.rewards.awaitingNativeSettlement(permit+"-foreign",option));
   hook.invoke(null,plugin,dialog,p.a.rewards,players,option,permit,gain);
   assertEquals(0,p.xp(p.a).xp,"D3-16 must fence the native callback before the experience mutation");
   p.a.rewards=new CoopSharedRewardService(p.a.net,p.a.session);
   hook.invoke(null,plugin,dialog,p.a.rewards,players,option,permit,gain);
   assertEquals(0,p.xp(p.a).xp);
   p.host.use();p.host.rewards.commitBattleSettlement(permit);p.deliver(p.host,p.a);p.a.use();
   hook.invoke(null,plugin,dialog,p.a.rewards,players,option,permit,gain);
   assertEquals(24817,p.xp(p.a).xp,"original receipt must reopen the same callback");
   assertFalse(p.a.rewards.awaitingNativeSettlement(permit,option));
   p.deliver(p.host,p.b);p.b.use();
   assertTrue(p.b.rewards.awaitingNativeSettlement(permit,option),"a replica may not produce a second settlement");
   assertEquals(0,p.xp(p.b).xp);
  }
 }
}
