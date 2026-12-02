package coop.rewards;
import com.fs.starfarer.api.Global;
import coop.rewards.CoopRewardJson.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DBRecoveryRegressionTest {
 com.fs.starfarer.api.FactoryAPI oldFactory;com.fs.starfarer.api.SettingsAPI oldSettings;
 @org.junit.jupiter.api.BeforeEach void setup(){oldFactory=Global.getFactory();oldSettings=Global.getSettings();var template=ship();
  Global.setFactory(api(com.fs.starfarer.api.FactoryAPI.class,(m,a)->m.equals("createFleetMember")?CoopD11DBRepairMatrixTest.hull("prepared"):null));
  Global.setSettings(api(com.fs.starfarer.api.SettingsAPI.class,(m,a)->m.equals("createEmptyVariant")?template.getVariant():m.equals("getHullSpec")?template.getHullSpec():null));
 }
 @org.junit.jupiter.api.AfterEach void reset(){Global.setFactory(oldFactory);Global.setSettings(oldSettings);}

 @Test void repeatedSubmitAfterOwnerOnlyRecoveryResolvesIsHarmless(){try(var r=new Rig()){
  var ship=ship();r.host.snapshot.add(ship);r.h.captureShips(List.of(ship),r.host.ships::addAll,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));
  var ui=new CoopD11BUPassDialogTest.Ui(r.host.sector);ui.use();r.h.tick();var panel=ui.shown;assertNotNull(panel);
  ui.click("ship-captured-ship");Object submit=ui.keys.get("submit");ui.click("submit");
  assertDoesNotThrow(()->panel.optionSelected("重复回调",submit));assertTrue(r.state().getBoolean("resolved"));
 }}
 @Test void lateResolvedStateCannotMakeOldGuestSubmitThrow(){try(var r=new Rig()){
  r.h.captureCargo(loot(new ArrayList<>(List.of(stack("supplies",20)))),()->{},Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));String id=r.state().getString("id");
  CoopD11BUPassDialogTest.stateToGuest(r);var ui=new CoopD11BUPassDialogTest.Ui(r.guest.sector);ui.use();r.g.tick();var panel=ui.shown;Object submit=ui.keys.get("submit");
  Global.setSector(r.host.sector);r.h.submitChoice(id,Set.of());r.claim(r.gs.localPlayerId(),id,Set.of());CoopD11BUPassDialogTest.stateToGuest(r);ui.use();
  assertDoesNotThrow(()->panel.optionSelected("旧提交按钮",submit));
 }}
 @Test void failedNativeRecoveryCannotBecomeReadyOnReentry(){try(var r=new Rig()){
  var ship=ship();r.host.snapshot.add(ship);var players=Set.of(r.hs.localPlayerId(),r.gs.localPlayerId());
  assertThrows(IllegalStateException.class,()->r.h.captureShips(List.of(ship),selected->{throw new IllegalStateException("injected native failure");},players));
  var map=(Map<String,String>)r.host.saved.get("coop.sharedRewardPools.v1");var before=new ObjectValue(map.values().iterator().next());assertEquals("CAPTURING",before.getString("escrow"));
  assertThrows(IllegalStateException.class,()->r.h.captureShips(List.of(ship),selected->fail("must not replay uncertain callback"),players));
  var after=new ObjectValue(map.values().iterator().next());assertFalse(after.getBoolean("resolved"));assertEquals("CAPTURING",after.getString("escrow"));
  assertTrue(r.hn.sent.isEmpty());assertTrue(r.host.ships.isEmpty());
 }}
 @Test void oldUnresolvedStateCannotOverwriteResolvedRecovery(){try(var r=new Rig()){
  CoopD11BIRecoveryChoiceTest.capture(r);String id=r.state().getString("id");var old=r.hn.sent.get(r.hn.sent.size()-1);
  CoopD11BUPassDialogTest.stateToGuest(r);r.claim(r.gs.localPlayerId(),id,Set.of());CoopD11BUPassDialogTest.stateToGuest(r);
  Global.setSector(r.guest.sector);r.g.handle(old);
  var map=(Map<String,String>)r.guest.saved.get("coop.sharedRewardPools.v1");assertTrue(new ObjectValue(map.get(id)).getBoolean("resolved"));
 }}
 @Test void sealedClaimsCannotBeErasedByAnOlderUnresolvedState(){try(var r=new Rig()){
  r.h.captureCargo(loot(new ArrayList<>(List.of(stack("supplies",20)))),()->{},Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));String id=r.state().getString("id");var old=r.hn.sent.get(r.hn.sent.size()-1);
  r.h.submitChoice(id,Set.of());CoopD11BUPassDialogTest.stateToGuest(r);Global.setSector(r.guest.sector);r.g.handle(old);
  var map=(Map<String,String>)r.guest.saved.get("coop.sharedRewardPools.v1");assertTrue(new ObjectValue(map.get(id)).getJSONObject("claims").has(r.hs.localPlayerId()));
 }}
 @Test void staleReplayStillAcknowledgesAnAlreadySeenResult(){try(var r=new Rig()){
  CoopD11BIRecoveryChoiceTest.capture(r);String id=r.state().getString("id");var old=r.hn.sent.get(r.hn.sent.size()-1);CoopD11BUPassDialogTest.stateToGuest(r);
  r.claim(r.gs.localPlayerId(),id,Set.of());CoopD11BUPassDialogTest.stateToGuest(r);Global.setSector(r.guest.sector);r.g.tick();int before=r.gn.sent.size();r.g.handle(old);
  assertTrue(r.gn.sent.size()>before);var body=new ObjectValue(coop.net.CoopMessages.payload(r.gn.sent.get(r.gn.sent.size()-1)).requiredString("body"));assertEquals("ACK",body.getString("action"));
 }}
 @Test void repeatedSubmitWhileWaitingKeepsTheSealedChoice(){try(var r=new Rig()){
  r.h.captureCargo(loot(new ArrayList<>(List.of(stack("supplies",20)))),()->{},Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));var ui=new CoopD11BUPassDialogTest.Ui(r.host.sector);ui.use();r.h.tick();var panel=ui.shown;
  ui.click("cargo-0");Object submit=ui.keys.get("submit");ui.click("submit");assertDoesNotThrow(()->panel.optionSelected("再次提交",submit));ui.click("later");
  assertEquals(Set.of("cargo-0"),CoopRewardCampaignLedger.strings(r.state().getJSONObject("claims").getJSONArray(r.hs.localPlayerId())));assertFalse(r.state().getBoolean("resolved"));
 }}
 @Test void partiallyCompletedCallbackIsNotRunTwice(){try(var r=new Rig()){
  var ship=ship();r.host.snapshot.add(ship);var players=Set.of(r.hs.localPlayerId(),r.gs.localPlayerId());var calls=new java.util.concurrent.atomic.AtomicInteger();
  java.util.function.Consumer<java.util.List<com.fs.starfarer.api.fleet.FleetMemberAPI>> callback=selected->{calls.incrementAndGet();r.host.ships.addAll(selected);throw new IllegalStateException("interrupted after mutation");};
  assertThrows(IllegalStateException.class,()->r.h.captureShips(List.of(ship),callback,players));assertThrows(IllegalStateException.class,()->r.h.captureShips(List.of(ship),callback,players));
  assertEquals(1,calls.get());assertEquals(1,r.host.ships.size());assertTrue(r.hn.sent.isEmpty());
 }}
 @Test void fullJournalRejectsNewRecoveryBeforeNativeMutation(){try(var r=new Rig()){
  var first=ship();r.host.snapshot.add(first);r.h.captureShips(List.of(first),r.host.ships::addAll,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));r.h.submitChoice(r.state().getString("id"),Set.of());
  var saved=(Map<String,String>)r.host.saved.get("coop.sharedRewardPools.v1");String template=saved.values().iterator().next();for(int n=1;n<256;n++){String id="old-pool-"+n;saved.put(id,new ObjectValue(template).put("id",id).toString());}
  var another=CoopD11DBRepairMatrixTest.hull("unseen-new-loss");r.host.snapshot.add(another);
  assertThrows(IllegalStateException.class,()->r.h.captureShips(List.of(another),selected->fail("must reject before callback"),Set.of(r.hs.localPlayerId(),r.gs.localPlayerId())));
  assertTrue(r.host.ships.isEmpty());assertEquals(256,saved.size());
 }}

}
