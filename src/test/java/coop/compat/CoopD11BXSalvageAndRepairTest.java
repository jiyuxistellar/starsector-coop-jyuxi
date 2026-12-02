package coop.compat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin.Status;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;
/** Native casualty API / hook simulation; not a Windows battle. */
class CoopD11BXSalvageAndRepairTest {
 @BeforeAll static void init()throws Exception{CoopD11AMLateRewardTest.initialize();}
 @TestFactory Stream<DynamicTest> enemyRecoveryDoesNotEraseNativeSalvageInput(){
  return Stream.of(Status.DISABLED,Status.DESTROYED).flatMap(status->Stream.of(2,4).flatMap(players->Stream.of(false,true).map(bound->DynamicTest.dynamicTest(status+" players="+players+" bound="+bound,()->{
   try(var w=new CoopD11BDRecoveryTest.World()){
    var enemy=w.ship("enemy",false,false);w.side.addEnemy(enemy,status);w.loser.addOwn(enemy,status);
    var own=w.ship("own",false,false);w.side.addOwn(own,Status.REPAIRED);
    var recipients=new LinkedHashSet<>(w.players());if(players==4){recipients.add("B");recipients.add("C");}
    var dialog=api(InteractionDialogAPI.class,(m,a)->null);if(bound)CoopNativeRewardHooks.bind(w.menu,dialog);
    int[] calls={0};
    CoopNativeRewardHooks.run(w.menu,dialog,w.rewards,recipients,OptionId.RECOVERY_CONTINUE,"",()->{
     calls[0]++;assertEquals(status,w.side.getEnemyCasualties().get(0).getStatus(),"native generatePlayerLoot excludes REPAIRED enemies");
     assertEquals(Status.REPAIRED,w.side.getOwnCasualties().get(0).getStatus(),"friendly repair must stay repaired");
    });
    assertEquals(1,calls[0]);assertEquals(Status.REPAIRED,w.side.getEnemyCasualties().get(0).getStatus());
    assertEquals(1,w.pools());assertTrue(w.owned.isEmpty());
   }
  }))));
 }
 @Test void casualtyStatusIsRestoredIfNativeContinuationFails(){try(var w=new CoopD11BDRecoveryTest.World()){
  var ship=w.ship("enemy",false,false);w.side.addEnemy(ship,Status.DISABLED);w.loser.addOwn(ship,Status.DISABLED);
  var dialog=api(InteractionDialogAPI.class,(m,a)->null);
  CoopNativeRewardHooks.run(w.menu,dialog,w.rewards,w.players(),OptionId.RECOVERY_CONTINUE,"",()->{assertEquals(Status.DISABLED,w.side.getEnemyCasualties().get(0).getStatus());throw new IllegalStateException("native failure");});
  assertEquals(Status.REPAIRED,w.side.getEnemyCasualties().get(0).getStatus());assertEquals(1,w.pools());
 }}
 @TestFactory Stream<DynamicTest> boundNativeRecoveryPreservesEachFriendlyOwnersRepairPool(){
  return Stream.of("H","A","B","C").map(owner->DynamicTest.dynamicTest(owner,()->{try(var w=new CoopD11BDRecoveryTest.World()){
   var friendly=w.ship("friend",false,false);var enemy=w.ship("enemy",false,false);
   String id=owner.equals("H")?w.session.localPlayerId():owner;var players=new LinkedHashSet<>(List.of(w.session.localPlayerId(),"A","B","C"));
   w.rewards.setRecoveryOwner(m->m==friendly?new coop.rewards.CoopSharedRewardService.RecoveryOwner(id,"friend"):null);
   var real=api(InteractionDialogAPI.class,(m,a)->null);var dialog=new CoopRewardDialog(real);dialog.scope=new CoopNativeRewardHooks.Scope(w.rewards,players);
   List<com.fs.starfarer.api.fleet.FleetMemberAPI> selected=new ArrayList<>();
   assertTrue(dialog.captureShips(List.of(friendly,enemy),new FleetMemberPickerListener(){public void cancelledFleetMemberPicking(){} public void pickedFleetMembers(List<com.fs.starfarer.api.fleet.FleetMemberAPI> ships){selected.addAll(ships);w.owned.addAll(ships);}}));
   assertEquals(List.of(friendly),selected,"enemy recovery is handled by the complete ship pool after native salvage");
   var pools=(Map<?,?>)w.saved.get("coop.sharedRewardPools.v1");assertEquals(1,pools.size());var body=pools.values().iterator().next().toString();
   assertTrue(body.contains("\"fixedOwner\":\""+id+"\""));assertTrue(body.contains("ship-friend"));assertFalse(body.contains("ship-enemy"));assertTrue(w.owned.isEmpty());
  }}));
 }
 @TestFactory Stream<DynamicTest> oneSettlementKeepsShipsCreditsAndMaterialsWithNoDoubleCapture(){
  return Stream.of(false,true).flatMap(bound->Stream.of(2,4).map(count->DynamicTest.dynamicTest("loot-pipeline bound="+bound+" players="+count,()->{try(var w=new CoopD11BDRecoveryTest.World()){
   var wallet=new com.fs.starfarer.api.util.MutableValue(0);var lootCredits=new com.fs.starfarer.api.util.MutableValue(0);var stacks=new ArrayList<CargoStackAPI>();
   var cargo=api(CargoAPI.class,(m,a)->m.equals("getCredits")?wallet:null);
   var player=api(CampaignFleetAPI.class,(m,a)->switch(m){case "isPlayerFleet"->true;case "getCargo"->cargo;case "getFleetData"->w.data;case "getStats"->w.stats;default->null;});
   var generatedCargo=api(CargoAPI.class,(m,a)->switch(m){case "getCredits"->lootCredits;case "getStacksCopy"->new ArrayList<>(stacks);case "clear"->{stacks.clear();yield null;}default->null;});
   com.fs.starfarer.api.Global.setSector(api(SectorAPI.class,(m,a)->switch(m){case "getPlayerFleet"->player;case "getPersistentData"->w.saved;default->null;}));
   int[] generated={0},nativeEnd={0};var context=new com.fs.starfarer.api.impl.campaign.FleetEncounterContext(){
    public boolean didPlayerWinLastEngagement(){return true;}public DataForEncounterSide getWinnerData(){return w.side;}public DataForEncounterSide getLoserData(){return w.loser;}
    public DataForEncounterSide getDataFor(CampaignFleetAPI f){return f==w.enemy?w.loser:w.side;}public CargoAPI getLoot(){return generatedCargo;}public int getCreditsLooted(){return generated[0];}
   };context.setBattle(w.battle);
   var menu=new CoopD11BDRecoveryTest.Menu(context,player,w.enemy){public void optionSelected(String text,Object option){if(option==OptionId.CONTINUE_LEAVE)nativeEnd[0]++;}};
   var enemy=w.ship("enemy",false,false);w.side.addEnemy(enemy,Status.DISABLED);w.loser.addOwn(enemy,Status.DISABLED);
   var recipients=new LinkedHashSet<>(w.players());if(count==4){recipients.add("B");recipients.add("C");}
   var dialog=api(InteractionDialogAPI.class,(m,a)->null);if(bound)CoopNativeRewardHooks.bind(menu,dialog);
   CoopNativeRewardHooks.run(menu,dialog,w.rewards,recipients,OptionId.RECOVERY_CONTINUE,"",()->{
    assertEquals(Status.DISABLED,w.side.getEnemyCasualties().get(0).getStatus());generated[0]=150;wallet.add(150);
    stacks.add(api(CargoStackAPI.class,(m,a)->switch(m){case "getSize"->20f;case "getData","getDisplayName"->"supplies";case "getType"->CargoAPI.CargoItemType.RESOURCES;default->null;}));
   });
   assertEquals(3,w.pools(),w.saved.toString()+" wallet="+wallet.get()+" generated="+generated[0]);assertEquals(0,wallet.get());assertTrue(stacks.isEmpty());assertEquals(1,nativeEnd[0]);
   String bodies=w.saved.get("coop.sharedRewardPools.v1").toString();assertTrue(bodies.contains("CARGO"));assertTrue(bodies.contains("CREDITS"));assertTrue(bodies.contains("ship-enemy"));
   CoopNativeRewardHooks.run(menu,dialog,w.rewards,recipients,OptionId.CONTINUE_LOOT,"",()->fail("already escrowed loot must not reopen native picker"));
   assertEquals(3,w.pools());assertEquals(1,nativeEnd[0]);
  }})));
 }

}
