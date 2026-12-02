package coop.rewards;
import com.fs.starfarer.api.*;
import coop.rewards.CoopRewardJson.ObjectValue;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopD11BUFourPlayerPassTest {
 @TestFactory Stream<DynamicTest> everyFourPlayerSelectionSubsetForHostAndGuestProducedShipAndCargo(){
  var tests=new ArrayList<DynamicTest>();for(boolean guest:List.of(false,true))for(int mask=0;mask<16;mask++){int m=mask;tests.add(DynamicTest.dynamicTest((guest?"guest":"host")+"-producer/select="+mask,()->run(guest,m)));}return tests.stream();
 }
 @TestFactory Stream<DynamicTest> fourPlayersUseActualPassButtonsWithEachPossibleSoleChooser(){
  var tests=new ArrayList<DynamicTest>();for(int chooser=-1;chooser<4;chooser++){int chosen=chooser;tests.add(DynamicTest.dynamicTest("actual-ui/sole-chooser="+chooser,()->{
   try(var p=new CoopD11BKExperienceTest.Game()){
    var all=List.of(p.host,p.a,p.b,p.c);var players=new LinkedHashSet<String>();all.forEach(e->players.add(e.id()));p.host.use();p.host.rewards.captureCargo(loot(new ArrayList<>(List.of(stack("supplies",20)))),()->{},players);String id=p.pool().getString("id");p.deliverAll();
    for(int n=0;n<4;n++){var e=all.get(n);if(n==chosen){e.use();e.rewards.submitChoice(id,Set.of("cargo-0"));}else{var ui=new CoopD11BUPassDialogTest.Ui(e.world.sector);ui.use();e.rewards.tick();assertNotNull(ui.shown);ui.pass();}p.deliverAll();}
    assertTrue(p.pool().getBoolean("resolved"));assertEquals(chosen<0?0:1,p.pool().getJSONArray("awards").length());for(int n=0;n<4;n++)assertEquals(n==chosen?20f:0f,all.get(n).world.cargoItems.getOrDefault("supplies",0f));
   }
  }));}return tests.stream();
 }
 static void run(boolean guest,int mask){var factory=Global.getFactory();var settings=Global.getSettings();try(var p=new CoopD11BKExperienceTest.Game()){
  var all=List.of(p.host,p.a,p.b,p.c);var players=new LinkedHashSet<String>();all.forEach(e->players.add(e.id()));var producer=guest?p.a:p.host;String ticket=guest?p.permit(players):"";
  var ship=ship();Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createFleetMember")?ship:null));Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("createEmptyVariant")?ship.getVariant():m.equals("getHullSpec")?ship.getHullSpec():null));
  producer.use();producer.rewards.inBattle(ticket,()->{producer.rewards.captureShips(List.of(ship),producer.world.ships::addAll,players);producer.rewards.captureCargo(loot(new ArrayList<>(List.of(stack("supplies",20)))),()->{},players);});p.deliverAll();
  var ids=CoopD11BSFourPlayerRewardsMatrixTest.pools(p.host).stream().map(v->v.getString("id")).toList();assertEquals(2,ids.size());
  for(String id:ids){ObjectValue pool=CoopD11BSFourPlayerRewardsMatrixTest.pools(p.host).stream().filter(v->v.getString("id").equals(id)).findFirst().orElseThrow();String item=pool.getJSONArray("items").getJSONObject(0).getString("id");
   for(int n=0;n<4;n++){var e=all.get(n);e.use();e.rewards.submitChoice(id,(mask&(1<<n))!=0?Set.of(item):Set.of());}p.deliverAll();
   pool=CoopD11BSFourPlayerRewardsMatrixTest.pools(p.host).stream().filter(v->v.getString("id").equals(id)).findFirst().orElseThrow();assertTrue(pool.getBoolean("resolved"));var awards=pool.getJSONArray("awards");assertEquals(mask==0?0:1,awards.length());
   if(mask!=0){var a=awards.getJSONObject(0);assertTrue(java.util.stream.IntStream.range(0,4).anyMatch(n->(mask&(1<<n))!=0&&all.get(n).id().equals(a.getString("winner"))));assertEquals(Integer.bitCount(mask)==1,!a.getJSONObject("rolls").keys().hasNext());}
  }
  assertEquals(mask==0?0:1,all.stream().mapToInt(e->e.world.ships.size()).sum());assertEquals(mask==0?0:20,all.stream().mapToDouble(e->e.world.cargoItems.getOrDefault("supplies",0f)).sum());
  for(var e:all){e.use();e.rewards.tick();}p.deliverAll();
  if(mask==0)for(var pool:CoopD11BSFourPlayerRewardsMatrixTest.pools(p.host))assertEquals(players,CoopRewardCampaignLedger.strings(pool.getJSONArray("acks")));
 }finally{Global.setFactory(factory);Global.setSettings(settings);}}
}
