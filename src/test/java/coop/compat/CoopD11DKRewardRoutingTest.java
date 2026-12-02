package coop.compat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.rewards.CoopSharedRewardService;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;
/** Actual reward wrappers plus native API fixtures; not Windows acceptance. */
class CoopD11DKRewardRoutingTest {
 @BeforeAll static void init()throws Exception{CoopD11BDRecoveryTest.initialize();}
 @Test void loneParticipantUsesNativeCargoPickerAndIsProtectedUntilThePickerCloses(){try(var w=new CoopD11BDRecoveryTest.World()){
  var opened=new AtomicInteger();var ended=new AtomicInteger();var listener=new AtomicReference<CoreInteractionListener>();
  var visual=api(VisualPanelAPI.class,(m,a)->{if(m.equals("showLoot")){opened.incrementAndGet();listener.set((CoreInteractionListener)a[a.length-1]);}return null;});
  var real=api(InteractionDialogAPI.class,(m,a)->m.equals("getVisualPanel")?visual:null);var wrapped=CoopNativeRewardHooks.bind(w.menu,real);
  CoopNativeRewardHooks.run(w.menu,real,w.rewards,Set.of(w.session.localPlayerId()),OptionId.CONTINUE_LOOT,"",()->wrapped.getVisualPanel().showLoot("战利品",w.cargo,true,ended::incrementAndGet));
  assertEquals(1,opened.get());assertEquals(0,w.pools());assertEquals(0,ended.get());assertTrue(CoopRewardUiGuard.active(real));listener.get().coreUIDismissed();assertEquals(1,ended.get());assertFalse(CoopRewardUiGuard.active(real));
 }}
 @Test void loneParticipantChoosesShipsInsteadOfAutomaticallyReceivingThem(){try(var w=new CoopD11BDRecoveryTest.World()){
  var selected=new AtomicReference<List<FleetMemberAPI>>();var picker=new AtomicReference<FleetMemberPickerListener>();var real=api(InteractionDialogAPI.class,(m,a)->{if(m.equals("showFleetMemberRecoveryDialog"))picker.set((FleetMemberPickerListener)a[a.length-1]);return null;});var wrapped=CoopNativeRewardHooks.bind(w.menu,real);var hull=w.ship("own",false,false);
  CoopNativeRewardHooks.run(w.menu,real,w.rewards,Set.of(w.session.localPlayerId()),OptionId.RECOVERY_SELECT,"",()->wrapped.showFleetMemberRecoveryDialog("恢复舰船",new ArrayList<>(List.of(hull)),new FleetMemberPickerListener(){public void pickedFleetMembers(List<FleetMemberAPI> s){selected.set(s);}public void cancelledFleetMemberPicking(){selected.set(List.of());}}));
  assertNull(selected.get());assertTrue(CoopRewardUiGuard.active(real));picker.get().cancelledFleetMemberPicking();assertEquals(List.of(),selected.get());assertFalse(CoopRewardUiGuard.active(real));assertEquals(0,w.pools());
 }}
 @Test void sharedFriendlyRecoveryConsumesTheNativeListAndRetainsTheRealOwner(){try(var w=new CoopD11BDRecoveryTest.World()){
  var real=api(InteractionDialogAPI.class,(m,a)->{if(m.equals("showFleetMemberRecoveryDialog"))fail("shared recovery must not reopen the native list");return null;});var wrapped=CoopNativeRewardHooks.bind(w.menu,real);var hull=w.ship("guest",false,false);var candidates=new ArrayList<>(List.of(hull));w.rewards.setRecoveryOwner(m->new CoopSharedRewardService.RecoveryOwner("g","source-id"));
  CoopNativeRewardHooks.run(w.menu,real,w.rewards,w.players(),OptionId.RECOVERY_SELECT,"",()->wrapped.showFleetMemberRecoveryDialog("恢复舰船",candidates,new FleetMemberPickerListener(){public void pickedFleetMembers(List<FleetMemberAPI> s){w.owned.addAll(s);}public void cancelledFleetMemberPicking(){}}));
  assertTrue(candidates.isEmpty());assertTrue(w.owned.isEmpty());assertEquals(1,w.pools());var saved=w.saved.get("coop.sharedRewardPools.v1").toString();assertTrue(saved.contains("source-id"));assertTrue(saved.contains("recoveryChoice"));
 }}
 @Test void normalAndStoryCandidatesAreNeverDuplicatedOrConvertedFromStoryToFree()throws Exception{try(var w=new CoopD11BDRecoveryTest.World()){
  var normal=new ArrayList<FleetMemberAPI>();var story=new ArrayList<FleetMemberAPI>();var a=w.ship("normal",false,false);var b=w.ship("story",false,false);var c=w.ship("extra",false,false);normal.add(a);story.add(b);
  for(var entry:Map.of("recoverableShips",normal,"storyRecoverableShips",story).entrySet()){var f=com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.class.getDeclaredField(entry.getKey());f.setAccessible(true);f.set(w.menu,entry.getValue());}
  assertTrue(coop.presence.CoopRecoveryAccess.addEnemyCandidates(w.menu,List.of(a,b,c)));assertEquals(List.of(a,c),normal);assertEquals(List.of(b),story);assertFalse(coop.presence.CoopRecoveryAccess.addEnemyCandidates(w.menu,List.of(a,b,c)));
 }}
}
