package coop.compat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin.Status;
import coop.combat.CoopBattleEntityId;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.compat.CoopD11AMLateRewardTest.api;

/** Actual native recoverShips path with engine API fixtures, never a live-game FPS claim. */
class Coop274TacticalRecoveryTest {
 @BeforeAll static void initialize()throws Exception{CoopD11BDRecoveryTest.initialize();}
 static ShipAPI dead(FleetMemberAPI member){return api(ShipAPI.class,(m,a)->switch(m){case "isHulk"->true;case "getFleetMember"->member;case "getMaxHitpoints","getCurrentCR"->throw new IllegalStateException("disposed survivor getters");default->null;});}
 static void bind(CoopD11BDRecoveryTest.World w,FleetMemberAPI member){w.rewards.bindRecoveryEncounter(w.battle,"round-A",w.players(),"");w.rewards.observeRecoveryParticipant(w.battle,"round-A",new CoopBattleEntityId("g","9a99").wireKey(),dead(member));w.rewards.finishRecoveryRound(w.battle);}
 @Test void authoritativeHulkWithoutNativeCasualtyReachesOwnerOnlyNativeEscrow(){try(var w=new CoopD11BDRecoveryTest.World()){
  var member=w.ship("native-9a99",false,false);bind(w,member);assertTrue(w.side.getOwnCasualties().isEmpty());
  w.rewards.inNativeEncounter(w.battle,"",()->assertTrue(CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT)));
  assertEquals(1,w.pools());assertTrue(w.owned.isEmpty());assertEquals(Status.REPAIRED,w.side.getOwnCasualties().get(0).getStatus());
  String raw=((Map<?,?>)w.saved.get("coop.sharedRewardPools.v1")).values().iterator().next().toString();
  assertTrue(raw.contains("shared:round-A:g"));assertTrue(raw.contains("9a99"));assertTrue(raw.contains("fixedOwner"));
  w.rewards.inNativeEncounter(w.battle,"",()->assertFalse(CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT)));assertEquals(1,w.pools());
 }}
 @Test void firstNativeReturnFreezesBeforeDelegateChangesTheCombatShip(){try(var w=new CoopD11BDRecoveryTest.World()){
  var member=w.ship("native",false,false);boolean[] hulk={true};w.rewards.bindRecoveryEncounter(w.battle,"first-return",w.players(),"");
  w.rewards.observeRecoveryParticipant(w.battle,"first-return",new CoopBattleEntityId("g","9a99").wireKey(),api(ShipAPI.class,(m,a)->switch(m){case "getFleetMember"->member;case "isHulk"->hulk[0];case "getHitpoints","getMaxHitpoints"->100f;case "getCurrentCR"->.7f;default->null;}));
  assertNull(w.context.getLastEngagementOutcome());
  CoopNativeRewardHooks.run(w.menu,api(InteractionDialogAPI.class,(m,a)->null),w.rewards,w.players(),null,"",()->hulk[0]=false);
  assertEquals(List.of(member),w.rewards.tacticalRecoveryCandidates(w.battle));
  w.rewards.inNativeEncounter(w.battle,"",()->assertTrue(CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT)));assertEquals(1,w.pools());
 }}
 @Test void exactNativeAndTacticalCasualtyAreRecoveredOnce(){try(var w=new CoopD11BDRecoveryTest.World()){
  var member=w.ship("same",false,false);w.side.addOwn(member,Status.DESTROYED);bind(w,member);
  w.rewards.inNativeEncounter(w.battle,"",()->assertTrue(CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT)));
  assertEquals(1,w.pools());assertEquals(1,w.side.getOwnCasualties().size());assertTrue(w.owned.isEmpty());
 }}
 @Test void sameNativeIdDifferentBodyCannotTakeTheTacticalCasualty(){try(var w=new CoopD11BDRecoveryTest.World()){
  var member=w.ship("same",false,false);bind(w,member);w.side.addOwn(w.ship("same",false,false),Status.DESTROYED);
  assertThrows(IllegalStateException.class,()->w.rewards.inNativeEncounter(w.battle,"",()->CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT)));assertEquals(0,w.pools());
 }}
 @Test void nativeLossIsStillAvailableAfterLegitimateChannelDisconnect(){try(var w=new CoopD11BDRecoveryTest.World()){
  var member=w.ship("remote",false,false);bind(w,member);assertTrue(w.session.onChannelDisconnected());
  assertEquals(w.players(),w.rewards.boundRecoveryPlayers(w.battle));
  w.rewards.inNativeEncounter(w.battle,"",()->CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT));assertEquals(1,w.pools());
  assertFalse(w.saved.keySet().stream().anyMatch(k->k.contains("null")));assertTrue(((Map<?,?>)w.saved.get("coop.ownerLossOutbox.v1")).size()>0);
 }}
 @Test void fullResetReadoptSameOwnerCannotReuseOldEncounter(){try(var w=new CoopD11BDRecoveryTest.World()){
  String owner=w.session.localPlayerId();bind(w,w.ship("x",false,false));w.session.reset();w.session.startHost("H");w.session.adoptLocalPlayerId(owner);
  w.session.hostAcceptGuest(new coop.session.CoopPlayerInfo("g","G"));w.session.hostAcceptHandshake();
  assertTrue(w.rewards.hasRecoveryBinding(w.battle));assertTrue(w.rewards.boundRecoveryPlayers(w.battle).isEmpty());
  assertThrows(IllegalStateException.class,()->w.rewards.inNativeEncounter(w.battle,"",()->fail("expired native action")));assertEquals(0,w.pools());
 }}
 @Test void retiredEncountersRejectLateCallbacksWithoutExhaustingCapacity(){try(var w=new CoopD11BDRecoveryTest.World()){
  var old=new ArrayList<BattleAPI>();for(int i=0;i<80;i++){var b=api(BattleAPI.class,(m,a)->null);old.add(b);w.rewards.bindRecoveryEncounter(b,"round"+i,w.players(),"");w.rewards.releaseRecoveryEncounter(b);}
  for(var b:old){assertTrue(w.rewards.hasRecoveryBinding(b));assertTrue(w.rewards.boundRecoveryPlayers(b).isEmpty());assertThrows(IllegalStateException.class,()->w.rewards.inNativeEncounter(b,"",()->fail("retired")));}
 }}
}
