package coop.compat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import org.junit.jupiter.api.*;
import java.util.*;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DWRecoveryTest {
 @BeforeAll static void init()throws Exception{CoopD11BDRecoveryTest.initialize();}
 @TestFactory Collection<DynamicTest> realEligibleFriendlyHullEntersItsOwnersPoolForTwoToFourPlayers(){var tests=new ArrayList<DynamicTest>();for(int n=2;n<=4;n++)for(int i=0;i<n;i++){int count=n,who=i;tests.add(DynamicTest.dynamicTest("players="+n+" owner="+i,()->{try(var w=new CoopD11BDRecoveryTest.World()){
  var names=List.of(w.session.localPlayerId(),"g","g2","g3");var players=new LinkedHashSet<>(names.subList(0,count));var hull=w.ship("friendly-"+who,false,false);var normal=new ArrayList<FleetMemberAPI>();var story=new ArrayList<>(List.of(hull));CoopD11DLFreeRecoveryTest.lists(w.menu,normal,story);w.rewards.setRecoveryOwner(m->new coop.rewards.CoopSharedRewardService.RecoveryOwner(names.get(who),"original-"+who));
  assertEquals(List.of(hull),coop.presence.CoopRecoveryAccess.initializedCandidates(w.menu));var real=api(InteractionDialogAPI.class,(m,a)->{if(m.equals("showFleetMemberRecoveryDialog"))fail("eligible hull must go to owner pool");return null;});var wrapped=CoopNativeRewardHooks.bind(w.menu,real);
  CoopNativeRewardHooks.run(w.menu,real,w.rewards,players,OptionId.RECOVERY_SELECT,"",()->wrapped.showFleetMemberRecoveryDialog("恢复",normal,story,new FleetMemberPickerListener(){public void pickedFleetMembers(List<FleetMemberAPI>s){w.owned.addAll(s);}public void cancelledFleetMemberPicking(){}}));assertEquals(1,w.pools());assertTrue(w.owned.isEmpty());assertTrue(story.isEmpty());
 }}));}return tests;}
 @Test void noEligibleFriendlyLossDoesNotCreateAFakeRepairPool()throws Exception{try(var w=new CoopD11BDRecoveryTest.World()){
  CoopD11DLFreeRecoveryTest.lists(w.menu,new ArrayList<>(),new ArrayList<>());assertTrue(coop.presence.CoopRecoveryAccess.initializedCandidates(w.menu).isEmpty());CoopNativeRewardHooks.run(w.menu,api(InteractionDialogAPI.class,(m,a)->null),w.rewards,w.players(),OptionId.HARRY_PURSUE,"",()->{});assertEquals(0,w.pools());
 }}
 @Test void damagedPoolFailureDoesNotAbortTheNativeSettlement(){try(var w=new CoopD11BDRecoveryTest.World()){
  var c=new com.fs.starfarer.api.impl.campaign.FleetEncounterContext(){
   @Override public com.fs.starfarer.api.campaign.FleetEncounterContextPlugin.EngagementOutcome getLastEngagementOutcome(){return com.fs.starfarer.api.campaign.FleetEncounterContextPlugin.EngagementOutcome.values()[0];}
   @Override public boolean didPlayerWinLastEngagement(){return false;}
  };c.setBattle(w.battle);var menu=new CoopD11BDRecoveryTest.Menu(c,w.player,w.enemy);var calls=new java.util.concurrent.atomic.AtomicInteger();var nativeCalls=new java.util.concurrent.atomic.AtomicInteger();
  w.owned.add(api(FleetMemberAPI.class,(method,args)->{if(method.equals("getStatus")){calls.incrementAndGet();throw new IllegalStateException("injected malformed hull status");}return method.equals("getId")?"broken-status":null;}));
  var rewards=w.rewards;
  assertDoesNotThrow(()->CoopNativeRewardHooks.run(menu,api(InteractionDialogAPI.class,(m,a)->null),rewards,w.players(),OptionId.HARRY_PURSUE,"",nativeCalls::incrementAndGet));assertEquals(1,calls.get());assertEquals(1,nativeCalls.get());
 }}

}
