package coop.rewards;
import com.fs.starfarer.api.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.stream.*;
import static coop.rewards.CoopD11AHRewardAuthorityTest.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DFOutsideHostAssetsTest {
 @TestFactory Stream<DynamicTest> outsideHostOnlyRecordsActualParticipantsAssets(){return IntStream.range(0,8).mapToObj(i->DynamicTest.dynamicTest("participants="+(i/4+2)+" choicePattern="+(i%4),()->run(i/4==1,i%4)));}
 void run(boolean thirdGuest,int pattern){var factory=Global.getFactory();var settings=Global.getSettings();try(var p=new CoopD11BKExperienceTest.Game()){
  var players=thirdGuest?Set.of(p.a.id(),p.b.id(),p.c.id()):Set.of(p.a.id(),p.b.id());var all=List.of(p.host,p.a,p.b,p.c);var ship=ship();
  Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createFleetMember")?ship:null));Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("createEmptyVariant")?ship.getVariant():m.equals("getHullSpec")?ship.getHullSpec():null));
  p.host.use();String permit=p.host.rewards.authorizeSharedBattle("npc",p.a.id(),players,"shared-simulation");p.deliverAll();
  p.a.use();var premature=new ArrayList<>(List.of(stack("supplies",20)));p.a.rewards.inBattle(permit,()->p.a.rewards.captureCargo(loot(premature),()->{},players));
  var early=p.a.net.queue.stream().map(Wire::message).filter(m->CoopD11AHRewardAuthorityTest.body(m).getString("action").equals("OFFER")).findFirst().orElseThrow();
  p.host.use();assertThrows(IllegalStateException.class,()->p.host.rewards.handle(early));assertTrue(p.host.world.cargoItems.isEmpty());
  p.host.use();p.host.rewards.commitBattleSettlement(permit);p.deliverAll();
  p.a.use();p.a.rewards.inBattle(permit,()->p.a.rewards.captureShips(List.of(ship),p.a.world.ships::addAll,players));p.deliverAll();
  var pools=CoopD11BSFourPlayerRewardsMatrixTest.pools(p.host);assertEquals(2,pools.size());
  for(var pool:pools){String id=pool.getString("id");var wanted=new LinkedHashSet<String>();var items=pool.getJSONArray("items");for(int n=0;n<items.length();n++)wanted.add(items.getJSONObject(n).getString("id"));
   p.host.use();assertThrows(IllegalArgumentException.class,()->p.host.rewards.submitChoice(id,wanted));
   for(var e:all)if(players.contains(e.id())){e.use();boolean selects=pattern==0||pattern==1&&e==p.a||pattern==2&&e==p.b;e.rewards.submitChoice(id,selects?wanted:Set.of());}p.deliverAll();
  }
  assertTrue(CoopD11BSFourPlayerRewardsMatrixTest.pools(p.host).stream().allMatch(v->v.getBoolean("resolved")));
  assertTrue(p.host.world.cargoItems.isEmpty());assertTrue(p.host.world.ships.isEmpty());
  float expected=pattern==3?0:20;int expectedShips=pattern==3?0:1;
  assertEquals(expected,all.stream().mapToDouble(e->e.world.cargoItems.getOrDefault("supplies",0f)).sum());assertEquals(expectedShips,all.stream().mapToInt(e->e.world.ships.size()).sum());
  // This is the same post-return dirty/report path; the host's own inventory is never the reward recipient.
  for(var e:all)if(players.contains(e.id())){e.use();e.rewards.inBattle(permit,()->{});e.rewards.tick();}p.deliverAll();
  var assets=(Map<String,String>)p.host.world.saved.get(CoopRewardCampaignLedger.ASSETS);assertNotNull(assets);assertTrue(assets.keySet().containsAll(players));assertFalse(assets.containsKey(p.host.id()));
  for(var id:players){var inventory=new CoopRewardJson.ObjectValue(assets.get(id)).getJSONObject("inventory");assertTrue(inventory.has("ships"));assertTrue(inventory.has("cargo"));}
 }finally{Global.setFactory(factory);Global.setSettings(settings);}}
}
