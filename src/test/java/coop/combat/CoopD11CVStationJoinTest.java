package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.net.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.stream.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopD11CSStationInitialTest.*;
/** Real wrappers and message handlers with simulated native API; no Windows gameplay. */
class CoopD11CVStationJoinTest {
 private final CoopD11CSStationInitialTest fixture=new CoopD11CSStationInitialTest();
 @BeforeEach void setup(){fixture.setup();}
 @AfterEach void restore(){fixture.reset();}
 private static CoopEncounterContinuation continuation(CoopBattleBridge b)throws Exception{
  var m=CoopBattleBridge.class.getDeclaredMethod("continuation");m.setAccessible(true);return (CoopEncounterContinuation)m.invoke(b);
 }
 @TestFactory Stream<DynamicTest> hostAcceptanceStagesAttackForEveryGuestWithoutTakingTheDecision(){
  return IntStream.range(0,3).mapToObj(i->DynamicTest.dynamicTest("accepted-guest-"+i,()->{try(var r=new Rig()){
   var e=List.of(r.a,r.b,r.c).get(i);var host=new UI(r.h,r,"h");host.arm(e);
   assertTrue(continuation(host.bridge).startAcceptedInitial(host.dialog,e.id()));
   assertTrue(host.nativeCalls.isEmpty(),"must wait for START, not bypass barrier");
   assertFalse(r.h.net.wire.stream().anyMatch(w->w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION));
   var t=(CoopBattleTransition)get(host.bridge,"sharedBattleTransition");assertNotNull(t);
   assertEquals(e.id(),get(host.bridge,"pendingEncounterInitiator"));
   for(var player:t.participantPlayerIds())t.apply(CoopBattleTransition.Action.ACCEPT,player,"simulated consent",1);
   t.apply(CoopBattleTransition.Action.START,r.h.id(),"simulated START",1);
   host.wrapper.advance(.01f);host.wrapper.advance(.01f);
   assertEquals(List.of("mktEngage"),host.nativeCalls);
   assertFalse(continuation(host.bridge).startAcceptedInitial(host.dialog,e.id()));
  }}));
 }
 @TestFactory Stream<DynamicTest> initiatingGuestInsideStationMenuAcceptsMatchingOffer(){
  return IntStream.range(0,3).mapToObj(i->DynamicTest.dynamicTest("station-initiator-"+i,()->{try(var r=new Rig()){
   var e=List.of(r.a,r.b,r.c).get(i);var host=new UI(r.h,r,"h");var guest=new UI(e,r,"g");
   guest.wrapper.optionSelected("攻击空间站","mktEngage");
   assertEquals("station-market:jangala",get(guest.bridge,"requestedGuestFleetId"));
   var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?guest.dialog:null);
   Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:m.equals("getPersistentData")?r.saved:null));
   assertTrue(coop.time.CoopMarketTradePolicy.localDeclinesBattleInvitation());
   host.arm(e); // This fixture represents the host accepting this guest's original attack request.
   host.bridge.onHostFleetEngageSelected(host.dialog,"attack","mktEngage","test");
   var offer=r.h.net.wire.stream().filter(w->w.to().equals(e.id())&&w.m().type()==CoopMessages.Type.BATTLE_TRANSITION).findFirst().orElseThrow().m();
   guest.bridge.handle(offer);var t=(CoopBattleTransition)get(guest.bridge,"sharedBattleTransition");
   assertEquals(CoopBattleTransition.Phase.ACCEPTED,t.phase());
   assertTrue(e.net.wire.stream().anyMatch(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION&&CoopMessages.parseBattleTransition(w.m()).action()==CoopMessages.BattleTransitionAction.ACCEPT));
   assertTrue(guest.nativeCalls.isEmpty());
  }}));
 }
 @Test void uninvolvedShopperStillDeclinesStationOffer()throws Exception{try(var r=new Rig()){
  var host=new UI(r.h,r,"h");var guest=new UI(r.a,r,"g");
  var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?guest.dialog:null);
  Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:m.equals("getPersistentData")?r.saved:null));
  host.bridge.onHostFleetEngageSelected(host.dialog,"attack","mktEngage","test");
  var offer=r.h.net.wire.stream().filter(w->w.to().equals(r.a.id())&&w.m().type()==CoopMessages.Type.BATTLE_TRANSITION).findFirst().orElseThrow().m();
  guest.bridge.handle(offer);assertEquals(CoopBattleTransition.Phase.ABORTED,((CoopBattleTransition)get(guest.bridge,"sharedBattleTransition")).phase());
 }}
 @Test void acceptedSupportCannotBypassStationConfirmation()throws Exception{try(var r=new Rig()){
  var host=new UI(r.h,r,"h");host.arm(r.a);host.confirmAttack=true;
  assertFalse(continuation(host.bridge).startAcceptedInitial(host.dialog,r.a.id()));assertTrue(host.nativeCalls.isEmpty());assertTrue(r.h.net.wire.isEmpty());
 }}
 @Test void fleetSupportEntryIsSingleUseAndNeverOpensAnotherChoice(){try(var r=new Rig()){
  var ui=new CoopD11BFContinuationTest.UI();ui.options.clear();ui.options.add(OptionId.ENGAGE);ui.wrapper.attachExisting(ui.dialog);
  var c=new CoopEncounterContinuation(r.h.net,r.h.session);
  assertTrue(c.startAcceptedInitial(ui.dialog,r.a.id()));assertFalse(c.startAcceptedInitial(ui.dialog,r.a.id()));
  assertEquals(1,ui.menu.calls);assertTrue(r.h.net.wire.isEmpty());
 }}
}
