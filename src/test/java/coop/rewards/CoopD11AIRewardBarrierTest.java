package coop.rewards;
import com.fs.starfarer.api.*;
import coop.rewards.CoopRewardJson.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;
import static coop.rewards.CoopD11AHRewardAuthorityTest.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;
class CoopD11AIRewardBarrierTest {
 // A genuine producer now waits. Replay the actual escrow as an early wire offer
 // separately, so both generation and reception are tested against the return barrier.
 static coop.net.CoopMessages.Message premature(Party p){
  assertTrue(p.a.net.queue.stream().noneMatch(w->body(w.message()).getString("action").equals("OFFER")));
  var rows=CoopD11BSFourPlayerRewardsMatrixTest.pools(p.a);
  assertEquals(1,rows.size());
  var offer=new ObjectValue().put("action","OFFER").put("pool",rows.get(0));
  return new coop.net.CoopMessages.Message(coop.net.CoopMessages.Type.REWARD_POOL,
   p.a.session.sessionId(),1,1,new ObjectValue().put("body",offer.toString()).toString(),p.a.id());
 }
 static String permit(Party p){p.host.use();String id=p.host.rewards.authorizeSharedBattle("npc",p.a.id(),Set.of(p.a.id(),p.b.id()),"battle-A");p.deliver(p.host,p.a);p.deliver(p.host,p.b);return id;}
 @Test void earlyNativeLootOfferCannotBypassFinalReturnAndLossBarrier(){try(var p=new Party()){String id=permit(p);p.cargo(id,Set.of(p.a.id(),p.b.id()));p.host.use();var early=premature(p);assertThrows(IllegalStateException.class,()->p.host.rewards.handle(early));assertFalse(p.host.world.saved.containsKey("coop.sharedRewardPools.v1"));assertTrue(p.host.world.cargoItems.isEmpty());}}
 @Test void returnedProducerAndSupporterChooseButSupporterWaitsForItsAppliedLosses(){try(var p=new Party()){String ticket=permit(p);p.host.use();p.host.rewards.commitBattleSettlement(ticket);p.deliver(p.host,p.a);p.deliver(p.host,p.b);p.cargo(ticket,Set.of(p.a.id(),p.b.id()));p.deliver(p.a,p.host);p.deliver(p.host,p.a);p.deliver(p.host,p.b);String id=p.pool().getString("id");p.a.use();p.a.rewards.submitChoice(id,Set.of());p.b.use();p.b.rewards.submitChoice(id,Set.of("cargo-0"));p.deliver(p.a,p.host);p.deliver(p.b,p.host);AtomicBoolean lossApplied=new AtomicBoolean();p.b.rewards.setLossReady(ledger->{assertEquals("shared:battle-A:"+p.b.id(),ledger);return lossApplied.get();});p.deliver(p.host,p.b);assertTrue(p.b.world.cargoItems.isEmpty());lossApplied.set(true);p.b.use();p.b.rewards.tick();assertEquals(20,p.b.world.cargoItems.get("supplies"));p.b.rewards.tick();assertEquals(20,p.b.world.cargoItems.get("supplies"));}}
 @Test void recoveredFriendlyShipBelongsToOriginalOwnerAndNeverRollsAgainstA(){var oldFactory=Global.getFactory();var oldSettings=Global.getSettings();try(var p=new Party()){var recovered=ship();Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createFleetMember")?recovered:null));Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("createEmptyVariant")?recovered.getVariant():m.equals("getHullSpec")?recovered.getHullSpec():null));String ticket=permit(p);p.host.use();p.host.rewards.commitBattleSettlement(ticket);p.deliver(p.host,p.a);p.deliver(p.host,p.b);p.a.rewards.setRecoveryOwner(member->new CoopSharedRewardService.RecoveryOwner(p.b.id(),"captured-ship"));p.a.use();p.a.rewards.inBattle(ticket,()->p.a.rewards.captureShips(List.of(recovered),p.a.world.ships::addAll,Set.of(p.a.id(),p.b.id())));assertTrue(p.a.world.ships.isEmpty());p.deliver(p.a,p.host);var pool=p.pool();assertFalse(pool.getBoolean("resolved"));p.deliver(p.host,p.a);p.deliver(p.host,p.b);p.b.use();p.b.rewards.submitChoice(pool.getString("id"),Set.of("ship-captured-ship"));p.deliver(p.b,p.host);pool=p.pool();assertTrue(pool.getBoolean("resolved"));var award=pool.getJSONArray("awards").getJSONObject(0);assertEquals(p.b.id(),award.getString("winner"));assertFalse(award.getJSONObject("rolls").keys().hasNext());boolean[] lossReady={false};p.b.rewards.setLossReady(key->lossReady[0]);p.deliver(p.host,p.a);p.deliver(p.host,p.b);assertTrue(p.b.world.ships.isEmpty());lossReady[0]=true;p.b.use();p.b.rewards.tick();assertTrue(p.a.world.ships.isEmpty());assertEquals(1,p.b.world.ships.size());p.deliver(p.host,p.b);assertEquals(1,p.b.world.ships.size());assertTrue(p.host.world.ships.isEmpty());assertTrue(p.c.world.ships.isEmpty());p.b.use();p.b.rewards.tick();p.deliver(p.b,p.host);assertTrue(p.host.world.saved.containsKey(CoopRewardCampaignLedger.DELIVERIES));}finally{Global.setFactory(oldFactory);Global.setSettings(oldSettings);}}
 @Test void friendlyRecoveryCannotBeAssignedToNonparticipant(){try(var p=new Party()){String ticket=p.permit(Set.of(p.a.id(),p.b.id()));p.a.rewards.setRecoveryOwner(member->new CoopSharedRewardService.RecoveryOwner(p.c.id(),"ship"));p.a.use();assertThrows(IllegalArgumentException.class,()->p.a.rewards.inBattle(ticket,()->p.a.rewards.captureShips(List.of(ship()),p.a.world.ships::addAll,Set.of(p.a.id(),p.b.id()))));assertTrue(p.a.world.ships.isEmpty());assertTrue(((Map<?,?>)p.a.world.saved.get("coop.sharedRewardPools.v1")).isEmpty());}}
}
