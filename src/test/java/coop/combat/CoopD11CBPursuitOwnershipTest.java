package coop.combat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.net.*;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.stream.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CBPursuitOwnershipTest {
 @TestFactory Stream<DynamicTest> firstHostClickCannotStealAnyGuestsPursuitDecision(){
  return IntStream.range(0,3).mapToObj(i->DynamicTest.dynamicTest("guest initiator="+i,()->{
   try(var r=new Rig()){
    End owner=List.of(r.a,r.b,r.c).get(i);var h=new CoopBattleBridge(r.h.net,r.h.session,r.now::get,new CoopSharedPauseCoordinator());
    var ui=new CoopD11BFContinuationTest.UI();ui.wrapper.attachExisting(ui.dialog);
    ((Map<BattleAPI,String>)get(h,"encounterInitiators")).put(ui.battle,owner.id());
    assertTrue(h.blockSharedGuestSettlementOption(ui.dialog,OptionId.PURSUE));
    assertEquals(0,ui.menu.calls);assertEquals(owner.id(),r.h.net.wire.get(0).to());
    var c=(CoopEncounterContinuation)get(h,"continuation");String token=CoopMessages.payload(r.h.net.wire.get(0).m()).requiredString("token");
    c.handle(CoopD11BFContinuationTest.choice(r,owner.id(),token,"PURSUE"));assertEquals(1,ui.menu.calls);
    assertEquals(owner.id(),get(h,"pendingEncounterInitiator"));
   }
  }));
 }
 @Test void sameNativeMenuCannotReofferAfterGuestAlreadySelectedPursuit(){try(var r=new Rig()){
  var ui=new CoopD11BFContinuationTest.UI();ui.wrapper.attachExisting(ui.dialog);var c=new CoopEncounterContinuation(r.h.net,r.h.session);
  c.offer(ui.dialog,r.a.id());String token=CoopMessages.payload(r.h.net.wire.get(0).m()).requiredString("token");
  c.handle(CoopD11BFContinuationTest.choice(r,r.a.id(),token,"PURSUE"));
  for(int i=0;i<120;i++)c.offer(ui.dialog,r.a.id());
  assertEquals(1,r.h.net.wire.stream().filter(x->CoopMessages.payload(x.m()).requiredString("action").equals("OFFER")).count());assertEquals(1,ui.menu.calls);
  c.onBattleReturned(ui.dialog);c.offer(ui.dialog,r.a.id());
  assertEquals(2,r.h.net.wire.stream().filter(x->CoopMessages.payload(x.m()).requiredString("action").equals("OFFER")).count());
 }}
 @Test void onlyLetThemGoStillBelongsToGuestRatherThanFallingBackToHost(){try(var r=new Rig()){
  var ui=new CoopD11BFContinuationTest.UI();ui.options.remove(OptionId.PURSUE);ui.wrapper.attachExisting(ui.dialog);
  var c=new CoopEncounterContinuation(r.h.net,r.h.session);c.offer(ui.dialog,r.b.id());assertTrue(c.blocks(ui.dialog));
  assertEquals(r.b.id(),r.h.net.wire.get(0).to());String token=CoopMessages.payload(r.h.net.wire.get(0).m()).requiredString("token");
  c.handle(CoopD11BFContinuationTest.choice(r,r.b.id(),token,"LET_THEM_GO"));assertEquals(1,ui.menu.calls);
 }}
 @Test void commitKeepsAnAlreadySealedInitiatorEvenAfterTemporaryFieldWasCleared()throws Exception {try(var r=new Rig()){
  var h=new CoopBattleBridge(r.h.net,r.h.session,r.now::get,new CoopSharedPauseCoordinator());var ui=new CoopD11BFContinuationTest.UI();
  var player=api(CampaignFleetAPI.class,(m,a)->m.equals("getBattle")?ui.battle:null);
  Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?player:m.equals("getPersistentData")?r.saved:null));
  ((Map<BattleAPI,String>)get(h,"encounterInitiators")).put(ui.battle,r.c.id());
  var remember=CoopBattleBridge.class.getDeclaredMethod("rememberSharedCampaignBattle");remember.setAccessible(true);remember.invoke(h);
  assertEquals(r.c.id(),((Map<?,?>)get(h,"encounterInitiators")).get(ui.battle));
 }}
}
