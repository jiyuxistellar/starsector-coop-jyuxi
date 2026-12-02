package coop.compat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import org.junit.jupiter.api.*;
import java.util.*;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Native recovery APIs backed by mock campaign objects, not live engine battles. */
class CoopD11BQEncounterSalvageTest {
 @BeforeAll static void init()throws Exception{CoopD11BDRecoveryTest.initialize();}
 static String pool(CoopD11BDRecoveryTest.World w){return ((Map<?,?>)w.saved.get("coop.sharedRewardPools.v1")).values().toString();}
 @Test void firstBattleAndPursuitLossesBothReachOneFinalShipPool(){try(var w=new CoopD11BDRecoveryTest.World()){
  var first=w.ship("first",false,false);var last=w.ship("pursuit",false,false);
  var dialog=api(InteractionDialogAPI.class,(m,a)->null);
  CoopNativeRewardHooks.run(w.menu,dialog,w.rewards,w.players(),null,"",()->w.side.addEnemy(first,Status.DESTROYED));
  w.side.removeEnemyCasualty(first);w.side.addEnemy(last,Status.DISABLED);
  assertTrue(CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT));
  assertEquals(1,w.pools());assertTrue(pool(w).contains("ship-first"));assertTrue(pool(w).contains("ship-pursuit"));assertTrue(w.owned.isEmpty());
  assertFalse(CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.LOOT_THEN_LEAVE));assertEquals(1,w.pools());
 }}
 @Test void multiplePursuitsDeduplicateRepeatedCasualtyAndExcludeSurvivors(){try(var w=new CoopD11BDRecoveryTest.World()){
  var first=w.ship("first",false,false);var second=w.ship("second",false,false);var third=w.ship("third",false,false);
  w.side.addEnemy(first,Status.DISABLED);CoopFullShipRecovery.remember(w.menu);CoopFullShipRecovery.remember(w.menu);
  w.side.removeEnemyCasualty(first);w.side.addEnemy(second,Status.DESTROYED);CoopFullShipRecovery.remember(w.menu);
  w.side.removeEnemyCasualty(second);w.side.addEnemy(third,Status.DESTROYED);w.side.addEnemy(w.ship("escaped",false,false),Status.NORMAL);w.side.addOwn(w.ship("friendly",false,false),Status.DISABLED);
  assertTrue(CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.RECOVERY_CONTINUE));assertEquals(1,w.pools());
  var encoded=pool(w);for(String id:List.of("first","second","third"))assertTrue(encoded.contains("ship-"+id));assertFalse(encoded.contains("ship-escaped"));assertFalse(encoded.contains("ship-friendly"));
 }}
 @Test void temporarySideViewDoesNotResetTheEarlierRoundJournal(){try(var w=new CoopD11BDRecoveryTest.World()){
  var first=w.ship("first",false,false);w.side.addEnemy(first,Status.DESTROYED);CoopFullShipRecovery.remember(w.menu);w.side.removeEnemyCasualty(first);
  w.context.setBattle(new CoopBattleSideSnapshotView(w.battle,List.of(w.player),List.of(w.enemy)));w.side.addEnemy(w.ship("last",false,false),Status.DESTROYED);
  assertTrue(CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT));assertTrue(pool(w).contains("ship-first"));assertTrue(pool(w).contains("ship-last"));
 }}
 @Test void reusedPluginForAnotherBattleCannotLeakEarlierSalvage(){try(var w=new CoopD11BDRecoveryTest.World()){
  var first=w.ship("old",false,false);w.side.addEnemy(first,Status.DESTROYED);CoopFullShipRecovery.remember(w.menu);w.side.removeEnemyCasualty(first);
  w.context.setBattle(api(BattleAPI.class,(m,a)->null));w.side.addEnemy(w.ship("new",false,false),Status.DESTROYED);
  assertTrue(CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT));assertFalse(pool(w).contains("ship-old"));assertTrue(pool(w).contains("ship-new"));
 }}
 @Test void journalNeverAwardsBeforeTerminalSettlementAndDoesNotRewardLoss(){try(var w=new CoopD11BDRecoveryTest.World()){
  w.side.addEnemy(w.ship("first",false,false),Status.DESTROYED);CoopFullShipRecovery.remember(w.menu);assertEquals(0,w.pools());
  assertFalse(CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.PURSUE));assertEquals(0,w.pools());w.won=false;
  assertFalse(CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT));assertEquals(0,w.pools());
 }}
 @Test void alreadyRecoveredHullIsNotMintedAgainFromTheJournal(){try(var w=new CoopD11BDRecoveryTest.World()){
  var first=w.ship("already-recovered",false,false);w.side.addEnemy(first,Status.DISABLED);CoopFullShipRecovery.remember(w.menu);
  w.side.changeEnemy(first,Status.REPAIRED);w.side.addEnemy(w.ship("last",false,false),Status.DISABLED);
  assertTrue(CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT));assertFalse(pool(w).contains("ship-already-recovered"));assertTrue(pool(w).contains("ship-last"));
 }}
}
