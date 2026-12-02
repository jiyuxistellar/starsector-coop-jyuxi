package coop.rewards;
import com.fs.starfarer.api.combat.ShipAPI;
import coop.combat.*;
import coop.net.*;
import coop.rewards.CoopRewardJson.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static coop.rewards.CoopD11AHRewardAuthorityTest.*;
class Coop274RecoveryProofTest {
 static ObjectValue body(CoopMessages.Message m){return new ObjectValue(CoopMessages.payload(m).requiredString("body"));}
 static CoopMessages.Message packet(Party p,ObjectValue body){return new CoopMessages.Message(CoopMessages.Type.REWARD_POOL,p.host.session.sessionId(),10,10,new ObjectValue().put("body",body.toString()).toString(),p.a.id());}
 static class Rig implements AutoCloseable {
  final Party p=new Party();final String ticket;final CoopMessages.Message offer,loss;
  Rig(){ticket=CoopD11AIRewardBarrierTest.permit(p);p.host.use();p.host.rewards.commitBattleSettlement(ticket);p.host.rewards.setLossRelay(m->true);p.deliver(p.host,p.a);p.deliver(p.host,p.b);p.a.use();var b=Coop274RecoverySettlementTest.battle();var member=ship();p.a.rewards.bindRecoveryEncounter(b,"battle-A",Set.of(p.a.id(),p.b.id()),ticket);p.a.rewards.observeRecoveryParticipant(b,"battle-A",new CoopBattleEntityId(p.b.id(),member.getId()).wireKey(),Coop274RecoverySettlementTest.ship(member,new boolean[]{true}));p.a.rewards.finishRecoveryRound(b);p.a.rewards.inNativeEncounter(b,ticket,()->p.a.rewards.captureShips(List.of(member),p.a.world.ships::addAll,Set.of(p.a.id(),p.b.id())));offer=p.a.net.queue.stream().map(Wire::message).filter(m->body(m).getString("action").equals("OFFER")).findFirst().orElseThrow();p.a.rewards.tick();loss=p.a.net.queue.stream().map(Wire::message).filter(m->body(m).getString("action").equals("LOSS_OFFER")).findFirst().orElseThrow();p.host.use();}
  @SuppressWarnings("unchecked") Map<String,String> proofs(){return (Map<String,String>)p.host.world.saved.getOrDefault(CoopRewardLossDelivery.PROOF,Map.of());}
  public void close(){p.close();}
 }
 @Test void poolBeforeProofWaitsAndSameAcceptedPoolSurvivesProofCleanup(){try(var r=new Rig()){
  assertThrows(IllegalArgumentException.class,()->r.p.host.rewards.handle(r.offer));assertTrue(r.p.host.world.ships.isEmpty());r.p.host.rewards.handle(r.loss);assertEquals(1,r.proofs().size());r.p.host.rewards.handle(r.offer);assertTrue(r.proofs().isEmpty());r.p.host.rewards.handle(r.offer);assertEquals(1,((Map<?,?>)r.p.host.world.saved.get("coop.sharedRewardPools.v1")).size());
 }}
 @Test void validRoundCannotAuthorizeAShipAbsentFromDestroyedIds(){try(var r=new Rig()){
  r.p.host.rewards.handle(r.loss);var changed=body(r.offer);changed.getJSONObject("pool").getJSONArray("items").getJSONObject(0).put("memberId","different-member");assertThrows(IllegalArgumentException.class,()->r.p.host.rewards.handle(packet(r.p,changed)));assertEquals(1,r.proofs().size());assertTrue(r.p.host.world.ships.isEmpty());
 }}
 @Test void acknowledgedPoolIdCannotChangeFitOrMemberDuringRetry(){try(var r=new Rig()){
  r.p.host.rewards.handle(r.loss);r.p.host.rewards.handle(r.offer);
  for(String field:List.of("memberId","fit","fixedOwner")){var changed=body(r.offer);changed.getJSONObject("pool").getJSONArray("items").getJSONObject(0).put(field,"changed");assertThrows(IllegalArgumentException.class,()->r.p.host.rewards.handle(packet(r.p,changed)));}
  assertEquals(1,((Map<?,?>)r.p.host.world.saved.get("coop.sharedRewardPools.v1")).size());
 }}
 @Test void acceptingOneRoundDoesNotRemoveAnotherRoundsProof(){try(var r=new Rig()){
  r.p.host.rewards.handle(r.loss);String second=r.p.host.rewards.authorizeSharedBattle("npc",r.p.a.id(),Set.of(r.p.a.id(),r.p.b.id()),"battle-B");var row=body(r.loss).getJSONObject("loss");String ledger="shared:battle-B:"+r.p.b.id();row.put("battle","battle-B").put("permit",second).put("ledger",ledger).put("payload",CoopMessages.allyBattleResult(r.p.host.session.sessionId(),1,1,ledger,r.p.a.id(),new CoopAllyBattleOutcome(r.p.b.id(),List.of("another"),List.of())).payloadJson());r.p.host.rewards.handle(packet(r.p,new ObjectValue().put("action","LOSS_OFFER").put("loss",row)));assertEquals(2,r.proofs().size());r.p.host.rewards.handle(r.offer);assertEquals(Set.of(ledger),r.proofs().keySet());
 }}
}
