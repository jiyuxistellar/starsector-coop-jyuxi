package coop.rewards;
import com.fs.starfarer.api.*;
import coop.rewards.CoopRewardJson.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.stream.*;
import static coop.rewards.CoopD11AHRewardAuthorityTest.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Actual reward service handlers with four separate in-memory wallets, inventories and journals. */
class CoopD11BSFourPlayerRewardsMatrixTest {
 @TestFactory Stream<DynamicTest> cargoShipsAndExperienceAcrossEveryRosterAndInitiator(){
  var tests=new ArrayList<DynamicTest>();for(int mask=1;mask<16;mask++)for(int init=0;init<4;init++)if((mask&(1<<init))!=0){int m=mask,i=init;tests.add(DynamicTest.dynamicTest("reward-mask="+mask+" initiator="+List.of("H","A","B","C").get(init),()->run(m,i)));}return tests.stream();
 }
 @SuppressWarnings("unchecked") static List<ObjectValue> pools(End host){return ((Map<String,String>)host.world.saved.get("coop.sharedRewardPools.v1")).values().stream().map(ObjectValue::new).toList();}
 static void run(int mask,int init){run(mask,init,4);}
 static void run(int mask,int init,int seats){var factory=Global.getFactory();var settings=Global.getSettings();try(var p=new CoopD11BKExperienceTest.Game(seats)){
  var all=p.all;var players=new LinkedHashSet<String>();for(int n=0;n<seats;n++)if((mask&(1<<n))!=0)players.add(all.get(n).id());
  End producer=(mask&1)!=0?p.host:all.get(init);String permit="";
  var ship=ship();Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createFleetMember")?ship:null));Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("createEmptyVariant")?ship.getVariant():m.equals("getHullSpec")?ship.getHullSpec():null));
  if(producer!=p.host){p.host.use();permit=p.host.rewards.authorizeSharedBattle("npc",producer.id(),players,"matrix-battle");p.host.rewards.commitBattleSettlement(permit);p.deliverAll();}
  final String ticket=permit;producer.use();var stock=new ArrayList<>(List.of(stack("supplies",20)));
  producer.rewards.inBattle(ticket,()->{producer.rewards.captureCargo(loot(stock),()->{},players);producer.rewards.captureShips(List.of(ship),producer.world.ships::addAll,players);});assertTrue(stock.isEmpty());p.deliverAll();
  var poolIds=pools(p.host).stream().map(v->v.getString("id")).toList();assertEquals(2,poolIds.size());
  for(String id:poolIds){var current=pools(p.host).stream().filter(v->v.getString("id").equals(id)).findFirst().orElseThrow();assertEquals(players,CoopRewardCampaignLedger.strings(current.getJSONArray("players")));
   var items=current.getJSONArray("items");Set<String> wanted=new LinkedHashSet<>();for(int n=0;n<items.length();n++)wanted.add(items.getJSONObject(n).getString("id"));
   for(End e:all)if(!players.contains(e.id())){e.use();assertThrows(IllegalArgumentException.class,()->e.rewards.submitChoice(id,wanted));}
   if(players.size()>1){for(End e:all)if(players.contains(e.id())){e.use();e.rewards.submitChoice(id,wanted);}p.deliverAll();}
  }
  for(var pool:pools(p.host)){assertTrue(pool.getBoolean("resolved"));var awards=pool.getJSONArray("awards");assertEquals(1,awards.length());var award=awards.getJSONObject(0);assertTrue(players.contains(award.getString("winner")));var rolls=award.getJSONObject("rolls");for(var names=rolls.keys();names.hasNext();){String name=(String)names.next();int value=rolls.getInt(name);assertTrue(value>=0&&value<=100);}}
  assertEquals(20,all.stream().mapToDouble(e->e.world.cargoItems.getOrDefault("supplies",0f)).sum());assertEquals(1,all.stream().mapToInt(e->e.world.ships.size()).sum());
  p.gain(producer,"matrix-encounter",ticket,players,1200);p.deliverAll();p.gain(producer,"matrix-encounter",ticket,players,400);p.deliverAll();
  for(End e:all){assertEquals(players.contains(e.id())?1600:0,p.xp(e).xp);if(!players.contains(e.id())){assertTrue(e.world.cargoItems.isEmpty());assertTrue(e.world.ships.isEmpty());}}
  // Deliver the final state twice after controller recreation: no second inventory award.
  var states=pools(p.host);for(End e:all)if(e!=p.host&&players.contains(e.id())){e.rewards=new CoopSharedRewardService(e.net,e.session);e.use();for(var state:states){var message=new coop.net.CoopMessages.Message(coop.net.CoopMessages.Type.REWARD_POOL,e.session.sessionId(),100,1,new ObjectValue().put("body",new ObjectValue().put("action","STATE").put("pool",state).toString()).toString(),p.host.id());e.rewards.handle(message);e.rewards.handle(message);}}
  assertEquals(20,all.stream().mapToDouble(e->e.world.cargoItems.getOrDefault("supplies",0f)).sum());assertEquals(1,all.stream().mapToInt(e->e.world.ships.size()).sum());
 }finally{Global.setFactory(factory);Global.setSettings(settings);}}
}
