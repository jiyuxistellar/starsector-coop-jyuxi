package coop.rewards;
import com.fs.starfarer.api.Global;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DWRepairPartyTest {
 @TestFactory Collection<DynamicTest> twoToFourPlayersRepairOnlyTheChoosingOwnersOriginalHull(){var tests=new ArrayList<DynamicTest>();for(int n=2;n<=4;n++)for(int i=0;i<n;i++){int count=n,who=i;tests.add(DynamicTest.dynamicTest("players="+n+" owner="+i,()->{try(var p=new CoopD11AHRewardAuthorityTest.Party()){
  var all=List.of(p.host,p.a,p.b,p.c);var owner=all.get(who);var players=new LinkedHashSet<String>();for(int j=0;j<count;j++)players.add(all.get(j).id());
  var mirror=new CoopD11DWDamagedRepairTest.Damaged("display-mirror");var actual=who==0?mirror:new CoopD11DWDamagedRepairTest.Damaged("original-owner");p.host.world.ships.add(mirror.member);if(who!=0)owner.world.ships.add(actual.member);
  p.host.use();p.host.rewards.setRecoveryOwner(m->new CoopSharedRewardService.RecoveryOwner(owner.id(),actual.member.getId()));p.host.rewards.captureDamagedFleetRepairs(players,"battle");String id=p.pool().getString("id"),item=p.pool().getJSONArray("items").getJSONObject(0).getString("id");
  for(var e:List.of(p.a,p.b,p.c))p.deliver(p.host,e);owner.use();owner.rewards.submitChoice(id,Set.of(item));if(who!=0)p.deliver(owner,p.host);for(var e:List.of(p.a,p.b,p.c))p.deliver(p.host,e);
  assertEquals(1,actual.repairs.get());assertSame(actual.member,owner.world.ships.get(0));assertEquals(1,owner.world.ships.size());assertEquals(.7f,actual.cr.get());if(who!=0)assertEquals(0,mirror.repairs.get());
  owner.use();owner.rewards.tick();assertEquals(1,actual.repairs.get());
 }}));}return tests;}
 @Test void guestOnlyBattleOffersRepairWithoutGivingTheAbsentHostAShip(){try(var p=new CoopD11AHRewardAuthorityTest.Party()){
  var players=Set.of(p.a.id(),p.b.id());String ticket=p.permit(players);var damaged=new CoopD11DWDamagedRepairTest.Damaged("guest-only");p.a.world.ships.add(damaged.member);p.a.use();p.a.rewards.inBattle(ticket,()->p.a.rewards.captureDamagedFleetRepairs(players,"guest-encounter"));
  p.deliver(p.a,p.host);p.deliver(p.host,p.a);p.deliver(p.host,p.b);p.host.use();var pool=p.pool();String id=pool.getString("id"),item=pool.getJSONArray("items").getJSONObject(0).getString("id");p.a.use();p.a.rewards.submitChoice(id,Set.of(item));p.deliver(p.a,p.host);p.deliver(p.host,p.a);assertEquals(1,damaged.repairs.get());assertTrue(p.host.world.ships.isEmpty());assertSame(damaged.member,p.a.world.ships.get(0));
  p.a.use();p.a.rewards.tick();p.deliver(p.a,p.host);assertTrue(p.host.world.saved.containsKey(CoopRewardCampaignLedger.ASSETS));
 }}

}
