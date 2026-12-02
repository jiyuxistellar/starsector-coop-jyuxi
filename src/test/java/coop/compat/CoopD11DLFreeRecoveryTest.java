package coop.compat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.rewards.CoopSharedRewardService;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DLFreeRecoveryTest {
 @BeforeAll static void setup()throws Exception{CoopD11BDRecoveryTest.initialize();}
 static void lists(Object plugin,List<FleetMemberAPI> normal,List<FleetMemberAPI> story)throws Exception{
  for(var e:Map.of("recoverableShips",normal,"storyRecoverableShips",story).entrySet()){var f=FleetInteractionDialogPluginImpl.class.getDeclaredField(e.getKey());f.setAccessible(true);f.set(plugin,e.getValue());}
 }
 @Test void nativeEligibleStoryCandidatesBecomeFreeExactlyOnce()throws Exception{try(var w=new CoopD11BDRecoveryTest.World()){
  var ship=w.ship("friendly-story",false,false);var normal=new ArrayList<FleetMemberAPI>();var story=new ArrayList<>(List.of(ship,ship));lists(w.menu,normal,story);
  assertTrue(coop.presence.CoopRecoveryAccess.waiveStoryCost(w.menu));assertEquals(List.of(ship),normal);assertTrue(story.isEmpty());assertFalse(coop.presence.CoopRecoveryAccess.waiveStoryCost(w.menu));
 }}
 @TestFactory Collection<DynamicTest> twoAndThreeParticipantsPutStoryRecoveryIntoTheOwnersPoolWithoutNativePaidPicker(){
  var cases=new ArrayList<DynamicTest>();for(int count:List.of(2,3))cases.add(DynamicTest.dynamicTest(count+" players",()->{try(var w=new CoopD11BDRecoveryTest.World()){
   var hull=w.ship("guest-story",false,false);var normal=new ArrayList<FleetMemberAPI>();var story=new ArrayList<>(List.of(hull));lists(w.menu,normal,story);w.rewards.setRecoveryOwner(m->new CoopSharedRewardService.RecoveryOwner("g","original-guest"));var participants=count==2?w.players():Set.of(w.session.localPlayerId(),"g","g2");
   var real=api(InteractionDialogAPI.class,(m,a)->{if(m.equals("showFleetMemberRecoveryDialog"))fail("shared eligible hull must enter no-point owner pool");return null;});var wrapped=CoopNativeRewardHooks.bind(w.menu,real);
   var listener=new FleetMemberPickerListener(){public void pickedFleetMembers(List<FleetMemberAPI> s){w.owned.addAll(s);}public void cancelledFleetMemberPicking(){}};
   CoopNativeRewardHooks.run(w.menu,real,w.rewards,participants,OptionId.RECOVERY_SELECT,"",()->wrapped.showFleetMemberRecoveryDialog("恢复",normal,story,listener));
   assertTrue(story.isEmpty());assertTrue(normal.isEmpty());assertTrue(w.owned.isEmpty());assertEquals(1,w.pools());assertTrue(w.saved.get("coop.sharedRewardPools.v1").toString().contains("original-guest"));
  }}));return cases;
 }
 @Test void soloNativePickerReceivesAnEmptyStoryPointList()throws Exception{try(var w=new CoopD11BDRecoveryTest.World()){
  var hull=w.ship("story",false,false);var normal=new ArrayList<FleetMemberAPI>();var story=new ArrayList<>(List.of(hull));lists(w.menu,normal,story);var calls=new AtomicInteger();
  var real=api(InteractionDialogAPI.class,(m,a)->{if(m.equals("showFleetMemberRecoveryDialog")){calls.incrementAndGet();assertEquals(List.of(hull),a[1]);assertEquals(List.of(),a[2]);}return null;});var wrapped=CoopNativeRewardHooks.bind(w.menu,real);
  CoopNativeRewardHooks.run(w.menu,real,w.rewards,Set.of(w.session.localPlayerId()),OptionId.RECOVERY_SELECT,"",()->wrapped.showFleetMemberRecoveryDialog("恢复",normal,story,new FleetMemberPickerListener(){public void pickedFleetMembers(List<FleetMemberAPI>s){}public void cancelledFleetMemberPicking(){}}));assertEquals(1,calls.get());assertEquals(0,w.pools());
 }}
 @Test void noCoopRewardScopeRetainsVanillaStoryPointCandidates()throws Exception{try(var w=new CoopD11BDRecoveryTest.World()){
  var normal=new ArrayList<FleetMemberAPI>();var story=new ArrayList<>(List.of(w.ship("story",false,false)));lists(w.menu,normal,story);var real=api(InteractionDialogAPI.class,(m,a)->{if(m.equals("showFleetMemberRecoveryDialog"))assertSame(story,a[2]);return null;});var wrapped=CoopNativeRewardHooks.bind(w.menu,real);
  CoopNativeRewardHooks.run(w.menu,real,null,Set.of(),OptionId.RECOVERY_SELECT,"",()->wrapped.showFleetMemberRecoveryDialog("恢复",normal,story,new FleetMemberPickerListener(){public void pickedFleetMembers(List<FleetMemberAPI>s){}public void cancelledFleetMemberPicking(){}}));assertEquals(1,story.size());
 }}
}
