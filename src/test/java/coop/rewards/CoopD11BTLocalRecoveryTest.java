package coop.rewards;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11BTLocalRecoveryTest {
 @Test void sameShipLostInAnotherBattleIsNotDeduplicatedAgainstOldRecovery(){try(var r=new CoopSharedRewardServiceTest.Rig()){
  var ship=CoopSharedRewardServiceTest.ship();r.h.setRecoveryOwner(m->new CoopSharedRewardService.RecoveryOwner(r.gs.localPlayerId(),"guest-original"));var calls=new java.util.concurrent.atomic.AtomicInteger();
  java.util.function.Consumer<java.util.List<com.fs.starfarer.api.fleet.FleetMemberAPI>> recover=ships->{calls.incrementAndGet();r.host.ships.addAll(ships);};var players=Set.of(r.hs.localPlayerId(),r.gs.localPlayerId());
  String one=r.h.authorizeSharedBattle("npc",r.hs.localPlayerId(),players,"battle-one");r.h.inBattle(one,()->r.h.captureShips(List.of(ship),recover,players));String first=r.state().getString("id");r.claim(r.gs.localPlayerId(),first,Set.of());assertTrue(r.state().getBoolean("resolved"));
  String two=r.h.authorizeSharedBattle("npc",r.hs.localPlayerId(),players,"battle-two");r.h.inBattle(two,()->r.h.captureShips(List.of(ship),recover,players));String second=r.state().getString("id");assertNotEquals(first,second);assertEquals(2,calls.get());assertFalse(r.state().getBoolean("resolved"));
  r.h.inBattle(two,()->r.h.captureShips(List.of(ship),recover,players));assertEquals(2,calls.get());assertEquals(second,r.state().getString("id"));
 }}
 @Test void localCasualtyWaitsForOwnersChoiceInsteadOfBeingAutomaticallyRestored(){try(var r=new CoopSharedRewardServiceTest.Rig()){
  var ship=CoopSharedRewardServiceTest.ship();r.host.snapshot.add(ship);
  r.h.captureShips(List.of(ship),r.host.ships::addAll,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));
  assertTrue(r.host.ships.isEmpty());var p=r.state();assertFalse(p.getBoolean("resolved"));var item=p.getJSONArray("items").getJSONObject(0);
  assertEquals(r.hs.localPlayerId(),item.getString("fixedOwner"));assertTrue(item.getBoolean("recoveryChoice"));
  assertThrows(IllegalArgumentException.class,()->r.claim(r.gs.localPlayerId(),p.getString("id"),Set.of(item.getString("id"))));
  r.h.submitChoice(p.getString("id"),Set.of());assertTrue(r.state().getBoolean("resolved"));assertTrue(r.host.ships.isEmpty());
 }}
 @Test void remoteOwnerWinsOverCombinedLocalSnapshot(){try(var r=new CoopSharedRewardServiceTest.Rig()){
  var ship=CoopSharedRewardServiceTest.ship();r.host.snapshot.add(ship);r.h.setRecoveryOwner(m->new CoopSharedRewardService.RecoveryOwner(r.gs.localPlayerId(),"guest-real-id"));
  assertEquals(r.gs.localPlayerId(),r.h.recoveryOwnerFor(ship).playerId());assertEquals("guest-real-id",r.h.recoveryOwnerFor(ship).memberId());
 }}
 @Test void enemySalvageDoesNotBecomeLocalRecoveryAfterNativeCallback(){try(var r=new CoopSharedRewardServiceTest.Rig()){
  var ship=CoopSharedRewardServiceTest.ship();r.h.captureShips(List.of(ship),r.host.ships::addAll,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));
  assertFalse(r.state().getJSONArray("items").getJSONObject(0).has("fixedOwner"));assertTrue(r.host.ships.isEmpty());
 }}
 @Test void callbackUpdatingSnapshotCannotReclassifyEnemyAsOwnLoss(){try(var r=new CoopSharedRewardServiceTest.Rig()){
  var ship=CoopSharedRewardServiceTest.ship();r.h.captureShips(List.of(ship),selected->{r.host.ships.addAll(selected);r.host.snapshot.addAll(selected);},Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));
  assertFalse(r.state().getJSONArray("items").getJSONObject(0).has("fixedOwner"));
 }}
 @Test void ownerCanRestoreOnceWithNativePreparedHullAndCr(){var factory=com.fs.starfarer.api.Global.getFactory();var settings=com.fs.starfarer.api.Global.getSettings();try(var r=new CoopSharedRewardServiceTest.Rig()){
  var ship=CoopSharedRewardServiceTest.ship();r.host.snapshot.add(ship);
  com.fs.starfarer.api.Global.setFactory(CoopSharedRewardServiceTest.api(com.fs.starfarer.api.FactoryAPI.class,(m,a)->m.equals("createFleetMember")?ship:null));
  com.fs.starfarer.api.Global.setSettings(CoopSharedRewardServiceTest.api(com.fs.starfarer.api.SettingsAPI.class,(m,a)->m.equals("createEmptyVariant")?ship.getVariant():m.equals("getHullSpec")?ship.getHullSpec():null));
  r.h.captureShips(List.of(ship),r.host.ships::addAll,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));var p=r.state();
  r.h.submitChoice(p.getString("id"),Set.of("ship-captured-ship"));r.h.tick();r.h.tick();assertEquals(List.of(ship),r.host.ships);
  assertEquals(.33f,(float)p.getJSONArray("items").getJSONObject(0).getDouble("hp"));assertEquals(.2f,(float)p.getJSONArray("items").getJSONObject(0).getDouble("cr"));
 }finally{com.fs.starfarer.api.Global.setFactory(factory);com.fs.starfarer.api.Global.setSettings(settings);}}
}
