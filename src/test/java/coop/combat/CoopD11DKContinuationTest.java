package coop.combat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.net.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DKContinuationTest {
 @TestFactory Collection<DynamicTest> eachGuestCanChoosePursuitInsideTheStillOpenEncounter(){
  var tests=new ArrayList<DynamicTest>();for(int index=0;index<3;index++){int n=index;tests.add(DynamicTest.dynamicTest("guest="+n,()->{try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
   var end=List.of(r.a,r.b,r.c).get(n);var menu=new CoopD11BFContinuationTest.UI();var target=api(CampaignFleetAPI.class,(m,a)->m.equals("getId")?"enemy":null);var dismissed=new AtomicInteger();var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->menu.wrapper;case "getOptionPanel"->menu.panel;case "getInteractionTarget"->target;case "dismiss"->{dismissed.incrementAndGet();yield null;}default->null;});
   var current=new AtomicReference<InteractionDialogAPI>(dialog);var ui=api(CampaignUIAPI.class,(m,a)->switch(m){case "isShowingDialog"->true;case "getCurrentInteractionDialog"->current.get();default->null;});var sector=api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:null);
   var c=new CoopEncounterContinuation(end.net,end.session);var body=new org.json.JSONObject(Map.of("action","OFFER","token","pursuit","choices",CoopCombatEngineReplica.pack(List.of("PURSUE","LET_THEM_GO")),"target","enemy"));
   c.handle(new CoopMessages.Message(CoopMessages.Type.ENCOUNTER_CONTINUATION,r.h.session.sessionId(),1,1,body.toString(),r.h.id()));c.tick(sector);
   assertTrue(menu.options.contains("coop.continuation:pursuit:PURSUE"));assertTrue(c.selectInitial(dialog,"coop.continuation:pursuit:PURSUE"));assertEquals(1,dismissed.get());assertEquals(1,end.net.wire.size());assertEquals("PURSUE",CoopMessages.payload(end.net.wire.get(0).m()).requiredString("choices"));assertEquals(0,menu.menu.calls);
  }}));}return tests;
 }
 @Test void replacementPursuitMenuRetainsTheHostAsAnActualRewardParticipant()throws Exception{
  var setup=new CoopD11CSStationInitialTest();setup.setup();try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
   r.h.session.recordSeedLock(123,"seed","fp");var b=CoopD11BQPursuitTest.fresh(r.h,r);String id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);
   CoopDelegatedBattleCoordinatorTest.set(b,"sharedBattleTransition",CoopD11BQPursuitTest.round(r.h.session.sessionId(),id,r.h.id(),r.a.id(),true));CoopDelegatedBattleCoordinatorTest.set(b,"sharedEncounterInitiator",r.a.id());
   ((List<String>)CoopDelegatedBattleCoordinatorTest.get(b,"sharedTransitionNpcFleetIds")).add("npc");((Deque<BattleAPI>)CoopDelegatedBattleCoordinatorTest.get(b,"sharedCampaignBattles")).add(api(BattleAPI.class,(m,a)->null));
   var ui=new CoopD11DFNativePursuitTest.UI(r,false,true);CoopDelegatedBattleCoordinatorTest.set(b,"localBattleId",id);b.onSharedGuestSettlement(ui.dialog,api(com.fs.starfarer.api.combat.EngagementResultAPI.class,(m,a)->null));b.ensureGuestEncounterWrapped(ui.sector);b.refreshEncounterContinuation(ui.dialog);assertEquals(Set.of(r.h.id(),r.a.id()),b.rewardPlayers(ui.dialog));
  }finally{setup.reset();}
 }
 @Test void sameDialogWithNewNativeBattleKeepsActualRewardMembershipInsteadOfFallingBackToVanilla()throws Exception{
  var setup=new CoopD11CSStationInitialTest();setup.setup();try(var r=new CoopDelegatedBattleCoordinatorTest.Rig();var scene=new CoopRewardMembership295Test.Scene(r,4)){
   scene.offer();scene.observe();var actual=Set.of(r.h.id(),r.a.id());scene.commit(actual);scene.closeRound();
   // The permission roster can retain everyone, while this exact dialog has a
   // sealed reward roster from its real COMMIT before native Battle replacement.
   ((Map<InteractionDialogAPI,Set<String>>)CoopDelegatedBattleCoordinatorTest.get(scene.bridge,"encounterDialogPlayers")).put(scene.view.dialog,Set.of(r.h.id(),r.a.id(),r.b.id(),r.c.id()));
   scene.nativeBattle.set(api(BattleAPI.class,(m,a)->m.equals("isInvolved")?true:null));
   scene.observe();assertEquals(actual,scene.bridge.rewardPlayers(scene.view.dialog));assertNotNull(scene.bridge.sharedRewards(scene.view.dialog));
  }finally{setup.reset();}
 }
 @Test void unrelatedShoppingDialogIsNotReplacedByAPursuitOffer(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
  var c=new CoopEncounterContinuation(r.a.net,r.a.session);var d=api(InteractionDialogAPI.class,(m,a)->{if(m.equals("setPlugin"))fail();return null;});var ui=api(CampaignUIAPI.class,(m,a)->switch(m){case "getCurrentInteractionDialog"->d;case "isShowingDialog"->true;case "showInteractionDialog"->throw new AssertionError();default->null;});c.handle(CoopD11CQContinuationTest.control(r,"OFFER","wait"));c.tick(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:null));assertTrue(r.a.net.wire.isEmpty());
 }}
 @Test void runningDarkStopRechecksActualOwnerButLegalCargoInspectionRemains(){
  for(boolean on:List.of(false,true)){var fleet=api(CampaignFleetAPI.class,(m,a)->m.equals("isTransponderOn")?on:null);var sector=api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?fleet:null);assertEquals(on,CoopCustomsDialogStaging.staleRunningDarkStop(sector,CoopMessages.DialogKind.CUSTOMS));assertFalse(CoopCustomsDialogStaging.staleRunningDarkStop(sector,CoopMessages.DialogKind.INSPECTION));}
 }
}
