package coop.rewards;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import coop.combat.CoopBattleBridge;
import coop.compat.CoopStationMarketDialog;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.*;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CGMultiStationPoolTest {
 @org.junit.jupiter.api.BeforeAll static void initializeNativeColors()throws Exception{
  var old=Global.getSettings();try{Global.setSettings(coop.testing.ApiProxies.whiteSettings());
   Class.forName("com.fs.starfarer.api.util.Misc");Class.forName("com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl");
  }finally{Global.setSettings(old);}
 }

 @Test void marketDefenseSettlesOnlyTheSealedParticipantsAndReturnsToTheSamePort() throws Exception {
  var oldFactory = Global.getFactory();
  Global.setFactory(api(FactoryAPI.class, (name, args) -> name.equals("createCargo")
      ? loot(new ArrayList<>()) : null));
  try (var game = new CoopD11BKExperienceTest.Game()) {
   var host = game.host;
   var ally = game.a;
   var observer = game.b;
   host.session.peerRegistry().remove(game.c.id());
   var players = Set.of(host.id(), ally.id());
   var port = api(SectorEntityToken.class, (name, args) -> name.equals("getId") ? "defended-port" : null);
   var hostHull = new CoopSelectedOwnerRepairTest.Ship("host-original");
   var allyHull = new CoopSelectedOwnerRepairTest.Ship("ally-original");
   var allyMirror = new CoopSelectedOwnerRepairTest.Ship("ally-mirror");
   var observerHull = new CoopSelectedOwnerRepairTest.Ship("observer-original");
   host.world.ships.add(hostHull.member);
   ally.world.ships.add(allyHull.member);
   observer.world.ships.add(observerHull.member);
   var representedFleets = new World();
   representedFleets.ships.addAll(List.of(allyMirror.member, observerHull.member));
   host.rewards.setRecoveryOwner(member -> member == allyMirror.member
       ? new CoopSharedRewardService.RecoveryOwner(ally.id(), allyHull.member.getId())
       : member == observerHull.member
         ? new CoopSharedRewardService.RecoveryOwner(observer.id(), observerHull.member.getId()) : null);
   var battle = api(BattleAPI.class, (name, args) -> switch (name) {
    case "getPlayerSide" -> List.of(representedFleets.fleet);
    case "getSeed" -> 7039L;
    default -> null;
   });
   var defendingFleet = api(CampaignFleetAPI.class, (name, args) -> switch (name) {
    case "getBattle" -> battle;
    case "getFleetData" -> host.world.fleetData;
    case "getCargo" -> host.world.cargo;
    default -> null;
   });
   var hostMarket = new Market(host, port, defendingFleet);
   var allyMarket = new Market(ally, port, ally.world.fleet);
   var observerMarket = new Market(observer, port, observer.world.fleet);
   hostMarket.use();
   String permit = host.rewards.authorizeSharedBattle("attacker-at-defended-port", host.id(), players, "defended-port-round");
   host.rewards.sealBattleParticipants(permit, players);
   host.rewards.commitBattleSettlement(permit);
   host.rewards.bindRecoveryEncounter(battle, "defended-port-round", players, permit);
   game.deliverAll();

   hostMarket.use();
   host.world.credits.set(1000f);
   ally.world.credits.set(2000f);
   observer.world.credits.set(3000f);
   var salvage = new ArrayList<>(List.of(stack("supplies", 20)));
   var generated = new AtomicInteger();
   var context = new FleetEncounterContext() {
    @Override public EngagementOutcome getLastEngagementOutcome() { return EngagementOutcome.BATTLE_PLAYER_WIN; }
    @Override public boolean didPlayerWinLastEngagement() { return true; }
    @Override public int getCreditsLooted() { return generated.get(); }
   };
   context.setBattle(battle);
   var fleetDialog = new RuleBasedInteractionDialogPluginImpl() {
    @Override public FleetEncounterContext getContext() { return context; }
   };
   hostMarket.current.set(fleetDialog);
   var rewardHooks = Class.forName("coop.compat.CoopNativeRewardHooks");
   var bind = rewardHooks.getDeclaredMethod("bind", InteractionDialogPlugin.class, InteractionDialogAPI.class);
   var run = rewardHooks.getDeclaredMethod("run", InteractionDialogPlugin.class, InteractionDialogAPI.class,
       CoopSharedRewardService.class, Set.class, Object.class, String.class, Runnable.class);
   bind.setAccessible(true);
   run.setAccessible(true);
   var nativeDialog = (InteractionDialogAPI) bind.invoke(null, fleetDialog, hostMarket.dialog);
   var nativeClaims = new AtomicInteger();
   run.invoke(null, fleetDialog, hostMarket.dialog, host.rewards, players, OptionId.CONTINUE_LOOT, permit, (Runnable) () -> {
    host.world.credits.add(150f);
    generated.set(150);
    game.xp(host).xp += 250;
    nativeDialog.getVisualPanel().showLoot("salvage", loot(salvage), false, nativeClaims::incrementAndGet);
   });
   assertEquals(1, nativeClaims.get());
   assertTrue(salvage.isEmpty());
   assertEquals(1000f, host.world.credits.get(), "native funds enter escrow before distribution");
   run.invoke(null, fleetDialog, hostMarket.dialog, host.rewards, players, OptionId.LEAVE, permit,
       (Runnable) () -> hostMarket.current.set(hostMarket.wrapper));
   assertSame(port, hostMarket.dialog.getInteractionTarget());
   assertSame(hostMarket.wrapper, hostMarket.current.get());
   game.deliverAll();
   assertEquals(250, game.xp(host).xp);
   assertEquals(250, game.xp(ally).xp);
   assertEquals(0, game.xp(observer).xp);

   hostMarket.use();
   var pools = CoopCrossRoundRecovery285Test.pools(host);
   assertEquals(3, pools.size(), "one materials, one credit, and one surviving hull repair pool");
   for (var pool : pools) {
    assertEquals(players, CoopCrossRoundRecovery285Test.players(pool));
    assertEquals(permit, pool.getString("permit"));
    String id = pool.getString("id");
    String kind = pool.getJSONArray("items").getJSONObject(0).getString("kind");
    hostMarket.choose(id, !kind.equals("CARGO"));
    game.deliverAll();
    allyMarket.choose(id, !kind.equals("CREDITS"));
    game.deliverAll();
    hostMarket.showResult(id);
    allyMarket.showResult(id);
    game.deliverAll();
   }
   observerMarket.use();
   observer.rewards.tick();
   assertSame(observerMarket.wrapper, observerMarket.current.get());
   assertTrue(observer.rewards.pendingPools().isEmpty());
   assertTrue(CoopCrossRoundRecovery285Test.pools(observer).isEmpty());
   assertEquals(Map.of("supplies", 20f), ally.world.cargoItems);
   assertTrue(host.world.cargoItems.isEmpty());
   assertTrue(observer.world.cargoItems.isEmpty());
   assertEquals(1150f, host.world.credits.get());
   assertEquals(2000f, ally.world.credits.get());
   assertEquals(3000f, observer.world.credits.get());
   for (var hull : List.of(hostHull, allyHull)) {
    assertEquals(1f, hull.hull.get());
    assertFalse(hull.armorDamaged.get());
    assertEquals(.7f, hull.tracker.getBaseCR());
    assertEquals(1, hull.repairs.get());
   }
   assertEquals(.6f, allyMirror.hull.get());
   assertEquals(.6f, observerHull.hull.get());
   assertSame(hostHull.member, host.world.ships.get(0));
   assertSame(allyHull.member, ally.world.ships.get(0));
   assertEquals(1, host.world.ships.size());
   assertEquals(1, ally.world.ships.size());

   // Reconstruct the receiver from its saved ledgers, then replay authoritative states.
   allyHull.hull.set(.42f);
   ally.rewards = new CoopSharedRewardService(ally.net, ally.session);
   allyMarket.use();
   for (var pool : CoopCrossRoundRecovery285Test.pools(host)) {
    var state = new CoopRewardJson.ObjectValue().put("action", "STATE").put("pool", pool);
    ally.rewards.handle(CoopD11BKExperienceTest.message(host, state));
   }
   ally.rewards.tick();
   assertEquals(.42f, allyHull.hull.get());
   assertEquals(Map.of("supplies", 20f), ally.world.cargoItems);
   assertEquals(2000f, ally.world.credits.get());
   hostMarket.leave();
   allyMarket.leave();
   assertSame(observerMarket.wrapper, observerMarket.current.get());
  } finally {
   Global.setFactory(oldFactory);
  }
 }

 private static final class Market {
  final CoopD11AHRewardAuthorityTest.End end;
  final AtomicReference<InteractionDialogPlugin> current = new AtomicReference<>();
  final Map<String, Object> keys = new LinkedHashMap<>();
  final AtomicInteger exits = new AtomicInteger();
  final OptionPanelAPI options = api(OptionPanelAPI.class, (name, args) -> switch (name) {
   case "addOption" -> { keys.put(args[1].toString(), args[1]); yield null; }
   case "clearOptions" -> { keys.clear(); yield null; }
   case "hasOption" -> keys.containsKey(args[0]);
   default -> null;
  });
  final InteractionDialogAPI dialog;
  final SectorAPI sector;
  final CoopStationMarketDialog wrapper;

  Market(CoopD11AHRewardAuthorityTest.End end, SectorEntityToken port, CampaignFleetAPI fleet) {
   this.end = end;
   var text = api(TextPanelAPI.class, (name, args) -> null);
   var visual = api(VisualPanelAPI.class, (name, args) -> {
    if (name.equals("showLoot")) fail("the shared native loot picker must enter escrow");
    return null;
   });
   dialog = api(InteractionDialogAPI.class, (name, args) -> switch (name) {
    case "getPlugin" -> current.get();
    case "setPlugin" -> { current.set((InteractionDialogPlugin) args[0]); yield null; }
    case "getInteractionTarget" -> port;
    case "getOptionPanel" -> options;
    case "getTextPanel" -> text;
    case "getVisualPanel" -> visual;
    case "dismiss" -> { current.set(null); exits.incrementAndGet(); yield null; }
    default -> null;
   });
   var ui = api(CampaignUIAPI.class, (name, args) -> name.equals("getCurrentInteractionDialog") && current.get() != null
       ? dialog : null);
   sector = api(SectorAPI.class, (name, args) -> switch (name) {
    case "getCampaignUI" -> ui;
    case "getPersistentData" -> end.world.saved;
    case "getPlayerFleet" -> fleet;
    case "getPlayerStats" -> end.world.characterStats;
    default -> null;
   });
   var nativeMarket = new RuleBasedInteractionDialogPluginImpl() {
    @Override public void optionSelected(String text, Object data) { keys.put("marketLeave", "marketLeave"); }
   };
   wrapper = new CoopStationMarketDialog(nativeMarket,
       new CoopBattleBridge(end.net, end.session, () -> 100L, new CoopSharedPauseCoordinator()), dialog);
   current.set(wrapper);
   wrapper.markBattleReturn();
  }

  void use() { Global.setSector(sector); }

  void click(String option) {
   assertTrue(keys.containsKey(option), () -> option + " absent from " + keys.keySet());
   current.get().optionSelected(option, keys.get(option));
  }

  void choose(String pool, boolean select) {
   use();
   assertTrue(end.rewards.requestPendingPool(pool));
   end.rewards.tick();
   assertNotSame(wrapper, current.get());
   if (select) {
    click("selectAll");
    click("submit");
    click(keys.containsKey("close") ? "close" : "later");
   } else {
    click("abandon");
   }
   assertSame(wrapper, current.get());
   assertEquals(0, exits.get());
  }

  void showResult(String pool) {
   use();
   if (!end.rewards.requestPendingPool(pool)) return;
   end.rewards.tick();
   assertNotSame(wrapper, current.get());
   click("close");
   assertSame(wrapper, current.get());
  }

  void leave() {
   use();
   click("marketLeave");
   assertNull(current.get());
   assertEquals(1, exits.get());
  }
 }

 @TestFactory Collection<DynamicTest> twoThreeFourParticipantsCanChooseOrPassBeforeLeavingTheMarket(){
  var cases=new ArrayList<DynamicTest>();
  for(int count:List.of(2,3,4))for(int chooser=-1;chooser<count;chooser++){
   final int size=count,winner=chooser;
   cases.add(DynamicTest.dynamicTest("station participants="+size+" sole chooser="+winner,()->{
    try(var game=new CoopD11BKExperienceTest.Game()){
     var all=List.of(game.host,game.a,game.b,game.c);var players=new LinkedHashSet<String>();all.subList(0,size).forEach(e->players.add(e.id()));
     game.host.use();game.host.rewards.captureCargo(loot(new ArrayList<>(List.of(stack("supplies",20)))),()->{},players);game.deliverAll();
     for(int n=0;n<size;n++){
      var e=all.get(n);var current=new AtomicReference<InteractionDialogPlugin>();var restored=new AtomicInteger();var nativeCalls=new AtomicInteger();
      var saved=List.of("market military options");
      var keys=new HashMap<String,Object>();var options=api(OptionPanelAPI.class,(m,a)->switch(m){case "addOption"->{keys.put(a[1].toString(),a[1]);yield null;}case "clearOptions"->{keys.clear();yield null;}case "getSavedOptionList"->saved;case "restoreSavedOptions"->{assertSame(saved,a[0]);restored.incrementAndGet();yield null;}default->null;});
      var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->current.get();case "setPlugin"->{current.set((InteractionDialogPlugin)a[0]);yield null;}case "getOptionPanel"->options;case "getTextPanel"->api(TextPanelAPI.class,(k,b)->null);case "dismiss"->throw new AssertionError("must return to market");default->null;});
      var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?dialog:null);
      var sector=(SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},(p,m,a)->m.getName().equals("getCampaignUI")?ui:m.invoke(e.world.sector,a));Global.setSector(sector);
      var raw=new RuleBasedInteractionDialogPluginImpl(){public void optionSelected(String t,Object data){nativeCalls.incrementAndGet();}};
      var market=new CoopStationMarketDialog(raw,new CoopBattleBridge(e.net,e.session,()->100L,new CoopSharedPauseCoordinator()),dialog);market.markBattleReturn();current.set(market);
      e.rewards.tick();assertNotSame(market,current.get());
      if(n==winner){current.get().optionSelected("select",keys.get("cargo-0"));current.get().optionSelected("submit",keys.get("submit"));current.get().optionSelected("close",keys.get("later"));}
      else current.get().optionSelected("pass",keys.get("abandon"));
      assertSame(market,current.get());assertEquals(0,restored.get());assertEquals(1,nativeCalls.get());game.deliverAll();
     }
     assertTrue(game.pool().getBoolean("resolved"));assertEquals(winner<0?0:1,game.pool().getJSONArray("awards").length());
     for(int n=0;n<4;n++)assertEquals(n==winner?20f:0f,all.get(n).world.cargoItems.getOrDefault("supplies",0f));
    }
   }));
  }
  return cases;
 }
}
