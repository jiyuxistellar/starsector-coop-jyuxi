package coop.combat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.net.*;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;
/** Actual consent handlers and option callbacks with API worlds; not Windows game acceptance. */
class CoopD11DCInitiatorStartTest {
 final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();SectorAPI previous;
 @BeforeEach void init(){previous=Global.getSector();settings.setup();}@AfterEach void close(){settings.reset();Global.setSector(previous);}
 static void visible(Rig r,InteractionDialogAPI dialog){var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?dialog:null);Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:m.equals("getPersistentData")?r.saved:null));}
 static CoopBattleTransition arm(Rig r,CoopD11CSStationInitialTest.UI ui,End owner)throws Exception{
  ui.arm(owner);set(ui.bridge,"acceptedHostEntryDialog",ui.dialog);set(ui.bridge,"acceptedHostEntryTarget","station-market:jangala");set(ui.bridge,"acceptedHostEntryOwner",owner.id());set(ui.bridge,"acceptedHostEntryDeadline",Long.MAX_VALUE);
  visible(r,ui.dialog);ui.bridge.refreshEncounterContinuation(ui.dialog);return (CoopBattleTransition)get(ui.bridge,"sharedBattleTransition");
 }
 static void accept(Rig r,CoopBattleBridge bridge,CoopBattleTransition t,String player){bridge.handle(CoopMessages.battleTransition(r.h.session.sessionId(),100,100,t.transitionId(),t.battleId(),CoopMessages.BattleTransitionAction.ACCEPT,"explicit Join","enemy","Corvus","station-market:jangala").withSenderId(player));}
 @TestFactory Stream<DynamicTest> hostJoinNeverReplacesEachGuestsFinalContinue(){return IntStream.range(0,3).mapToObj(i->DynamicTest.dynamicTest("initiator="+i,()->{try(var r=new Rig()){
  var owner=List.of(r.a,r.b,r.c).get(i);var ui=new CoopD11CSStationInitialTest.UI(r.h,r,"host-station");var t=arm(r,ui,owner);assertNotNull(t);
  for(String player:t.participantPlayerIds())accept(r,ui.bridge,t,player);
  assertEquals(CoopBattleTransition.Phase.ACCEPTED,t.phase(),"Join must not release START before initiator Continue");assertTrue(ui.nativeCalls.isEmpty());
  var offer=r.h.net.wire.stream().filter(w->w.to().equals(owner.id())&&w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION&&CoopMessages.payload(w.m()).requiredString("action").equals("OFFER")).reduce((a,b)->b).orElseThrow();String token=CoopMessages.payload(offer.m()).requiredString("token");
  ui.wrapper.optionSelected("host tries to take over","mktEngage");assertEquals(CoopBattleTransition.Phase.ACCEPTED,t.phase());
  var wrong=owner==r.a?r.b:r.a;ui.bridge.handle(CoopD11BFContinuationTest.choice(r,wrong.id(),token,"ENGAGE"));assertEquals(CoopBattleTransition.Phase.ACCEPTED,t.phase());
  ui.bridge.handle(CoopD11BFContinuationTest.choice(r,owner.id(),token,"ENGAGE"));assertEquals(CoopBattleTransition.Phase.STARTING,t.phase());
  ui.wrapper.advance(.016f);ui.wrapper.advance(.016f);assertEquals(List.of("mktEngage"),ui.nativeCalls);assertEquals(owner.id(),get(ui.bridge,"pendingEncounterInitiator"));
  ui.bridge.handle(CoopD11BFContinuationTest.choice(r,owner.id(),token,"ENGAGE"));assertEquals(1,ui.nativeCalls.size());
 }}));}
 @Test void stationMarketTokenKeepsItsNativeEngageUntilStart()throws Exception{try(var r=new Rig()){
  var ui=new CoopD11CSStationInitialTest.UI(r.a,r,"guest-station");ui.wrapper.optionSelected("攻击空间站","mktEngage");assertTrue(ui.nativeCalls.isEmpty());
  String id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),10);var t=new CoopBattleTransition(r.h.session.sessionId(),"st1."+id,id,r.h.id(),Set.of(r.a.id()),1);
  t.apply(CoopBattleTransition.Action.OFFER,r.h.id(),"",1);t.apply(CoopBattleTransition.Action.ACCEPT,r.a.id(),"",1);t.apply(CoopBattleTransition.Action.START,r.h.id(),"",1);
  set(ui.bridge,"sharedBattleTransition",t);((List<String>)get(ui.bridge,"sharedTransitionNpcFleetIds")).add("station-market:jangala");set(ui.bridge,"requestedGuestFleetId","");set(ui.bridge,"consentGrantedTransitionId",t.transitionId());
  visible(r,ui.dialog);assertEquals(coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.READY,ui.bridge.guestNativeEngageGateState(ui.dialog));ui.wrapper.advance(.016f);assertEquals(List.of("mktEngage"),ui.nativeCalls);
 }}
 @Test void initiatorCanCancelAfterEveryoneAcceptedWithoutStarting()throws Exception{try(var r=new Rig()){
  var ui=new CoopD11CSStationInitialTest.UI(r.h,r,"h");var t=arm(r,ui,r.a);for(String player:t.participantPlayerIds())accept(r,ui.bridge,t,player);
  var offer=r.h.net.wire.stream().filter(w->w.to().equals(r.a.id())&&w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION&&CoopMessages.payload(w.m()).requiredString("action").equals("OFFER")).reduce((a,b)->b).orElseThrow();
  ui.bridge.handle(CoopD11BFContinuationTest.choice(r,r.a.id(),CoopMessages.payload(offer.m()).requiredString("token"),"LEAVE"));assertEquals(CoopBattleTransition.Phase.ABORTED,t.phase());assertFalse(ui.nativeCalls.contains("mktEngage"));
 }}
 @TestFactory Stream<DynamicTest> ordinaryGuestInitiatorsRetainTheSameContinueGate(){return IntStream.range(0,3).mapToObj(i->DynamicTest.dynamicTest("ordinary-initiator="+i,()->{try(var r=new Rig()){
  r.h.session.recordSeedLock(123,"seed","fp");var owner=List.of(r.a,r.b,r.c).get(i);var ui=new CoopD11CXSupportEntryTest.UI(r.h,r,"npc");
  set(ui.bridge,"initialInitiatorTarget","npc");set(ui.bridge,"pendingEncounterInitiator",owner.id());set(ui.bridge,"acceptedHostEntryDialog",ui.dialog);set(ui.bridge,"acceptedHostEntryTarget","npc");set(ui.bridge,"acceptedHostEntryOwner",owner.id());set(ui.bridge,"acceptedHostEntryDeadline",Long.MAX_VALUE);
  visible(r,ui.dialog);ui.bridge.refreshEncounterContinuation(ui.dialog);var t=(CoopBattleTransition)get(ui.bridge,"sharedBattleTransition");assertNotNull(t);
  for(String player:t.participantPlayerIds())accept(r,ui.bridge,t,player);assertEquals(CoopBattleTransition.Phase.ACCEPTED,t.phase());assertEquals(0,ui.menu.calls);
  var offer=r.h.net.wire.stream().filter(w->w.to().equals(owner.id())&&w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION&&CoopMessages.payload(w.m()).requiredString("action").equals("OFFER")).reduce((a,b)->b).orElseThrow();
  ui.bridge.handle(CoopD11BFContinuationTest.choice(r,owner.id(),CoopMessages.payload(offer.m()).requiredString("token"),"ENGAGE"));assertEquals(CoopBattleTransition.Phase.STARTING,t.phase());ui.wrapper.advance(.016f);assertEquals(1,ui.menu.calls);assertEquals(owner.id(),get(ui.bridge,"pendingEncounterInitiator"));
 }}));}
 @Test void guestAuthorityWaitsForItsOwnContinueWhenHostStaysOutside()throws Exception{try(var r=new Rig()){
  String id=r.invite();var ui=new CoopD11CXSupportEntryTest.UI(r.a,r,"npc");set(ui.bridge,"delegated",r.a.co);
  var t=new CoopBattleTransition(r.h.session.sessionId(),"st1."+id,id,r.a.id(),Set.of(r.b.id()),1);t.apply(CoopBattleTransition.Action.OFFER,r.a.id(),"",1);
  set(ui.bridge,"sharedBattleTransition",t);((List<String>)get(ui.bridge,"sharedTransitionNpcFleetIds")).add("npc");((CoopBattleEntryState<?,?>)get(ui.bridge,"battleEntryState")).requireInitialStart(r.a.id());
  set(ui.bridge,"pendingPreEngageBattleId",id);set(ui.bridge,"pendingPreEngageTargetId","npc");set(ui.bridge,"delegatedDispatch",true);visible(r,ui.dialog);
  ui.bridge.handle(CoopMessages.battleTransition(r.h.session.sessionId(),100,100,t.transitionId(),id,CoopMessages.BattleTransitionAction.ACCEPT,"B joined","enemy","Corvus","npc").withSenderId(r.b.id()));
  assertEquals(CoopBattleTransition.Phase.ACCEPTED,t.phase());var choice=ui.options.stream().filter(x->x.toString().startsWith("coop.localInitialEngage:")).findFirst().orElseThrow();
  assertTrue(ui.bridge.selectInitiatorEngage(ui.dialog,choice));assertEquals(CoopBattleTransition.Phase.STARTING,t.phase());assertEquals(r.a.id(),t.authorityPlayerId());assertNull(r.h.binding);assertNull(r.c.binding);
 }}

 @Test void stationContinueTravelsThroughTheActualGuestOptionAndStartsBothHeldCallbacks()throws Exception{try(var r=new Rig()){
  var host=new CoopD11CSStationInitialTest.UI(r.h,r,"host-station");var guest=new CoopD11CSStationInitialTest.UI(r.a,r,"guest-station");
  guest.wrapper.optionSelected("攻击空间站","mktEngage");var t=arm(r,host,r.a);
  var battleOffer=r.h.net.wire.stream().filter(w->w.to().equals(r.a.id())&&w.m().type()==CoopMessages.Type.BATTLE_TRANSITION).map(Wire::m).findFirst().orElseThrow();
  visible(r,guest.dialog);guest.bridge.handle(battleOffer);assertEquals("station-market:jangala",get(guest.bridge,"initiatorGuestTarget"));
  visible(r,host.dialog);for(String player:t.participantPlayerIds())accept(r,host.bridge,t,player);
  assertEquals(CoopBattleTransition.Phase.ACCEPTED,t.phase());
  var controlOffer=r.h.net.wire.stream().filter(w->w.to().equals(r.a.id())&&w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION).map(Wire::m).reduce((a,b)->b).orElseThrow();
  visible(r,guest.dialog);guest.bridge.handle(controlOffer);guest.wrapper.advance(.016f);
  var button=guest.options.stream().filter(x->x.toString().startsWith("coop.initialEngage:")).findFirst().orElseThrow();guest.wrapper.optionSelected("继续交战",button);
  var select=r.a.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION).map(Wire::m).reduce((a,b)->b).orElseThrow();
  visible(r,host.dialog);host.bridge.handle(select);assertEquals(CoopBattleTransition.Phase.STARTING,t.phase());host.wrapper.advance(.016f);assertEquals(List.of("mktEngage"),host.nativeCalls);
  for(var w:r.h.net.wire)if(w.to().equals(r.a.id())&&(w.m().type()==CoopMessages.Type.BATTLE_TRANSITION&&CoopMessages.parseBattleTransition(w.m()).action()==CoopMessages.BattleTransitionAction.START||w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION&&CoopMessages.payload(w.m()).requiredString("action").equals("CANCEL")))guest.bridge.handle(w.m());
  visible(r,guest.dialog);guest.wrapper.advance(.016f);assertEquals(List.of("mktEngage"),guest.nativeCalls);
 }}
 @TestFactory Stream<DynamicTest> supportingPlayersCanJoinOrDeclineWithoutTakingTheInitiatorsContinue(){
  return IntStream.range(0,12).mapToObj(index->DynamicTest.dynamicTest("owner="+(index/4)+" supportMask="+(index%4),()->{try(var r=new Rig()){
   var guests=List.of(r.a,r.b,r.c);var owner=guests.get(index/4);var ui=new CoopD11CSStationInitialTest.UI(r.h,r,"station");var t=arm(r,ui,owner);
   int bit=0;for(var e:guests){boolean joins=e==owner||((index%4)&(1<<bit++))!=0;
    if(joins)accept(r,ui.bridge,t,e.id());else ui.bridge.handle(CoopMessages.battleTransition(r.h.session.sessionId(),101,100,t.transitionId(),t.battleId(),CoopMessages.BattleTransitionAction.ABORT,"participant declined battle invitation","enemy","Corvus","station-market:jangala").withSenderId(e.id()));
   }
   assertEquals(CoopBattleTransition.Phase.ACCEPTED,t.phase());assertTrue(t.acceptedParticipantPlayerIds().contains(owner.id()));assertTrue(ui.nativeCalls.isEmpty());
   var offer=r.h.net.wire.stream().filter(w->w.to().equals(owner.id())&&w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION).map(Wire::m).reduce((a,b)->b).orElseThrow();
   assertTrue(r.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION).allMatch(w->w.to().equals(owner.id())));
   ui.bridge.handle(CoopD11BFContinuationTest.choice(r,owner.id(),CoopMessages.payload(offer).requiredString("token"),"ENGAGE"));assertEquals(CoopBattleTransition.Phase.STARTING,t.phase());
  }}));
 }
 @Test void supportingGuestReceivesTheRealInitiatorsNameWhileHostRemainsAuthority()throws Exception{try(var r=new Rig()){
  var host=new CoopD11CSStationInitialTest.UI(r.h,r,"station");arm(r,host,r.a);
  var offer=r.h.net.wire.stream().filter(w->w.to().equals(r.b.id())&&w.m().type()==CoopMessages.Type.BATTLE_TRANSITION).map(Wire::m).findFirst().orElseThrow();
  assertEquals(r.a.id(),CoopMessages.payload(offer).requiredString("encounterInitiator"));var bridge=CoopD11BQPursuitTest.fresh(r.b,r);visible(r,null);bridge.handle(offer);
  assertEquals(r.a.id(),get(bridge,"sharedEncounterInitiator"));assertEquals(r.h.id(),((CoopBattleTransition)get(bridge,"sharedBattleTransition")).authorityPlayerId());
  assertFalse(((String)get(bridge,"consentTransitionId")).isBlank());assertTrue(r.b.net.wire.isEmpty(),"support must explicitly choose Join");
 }}

}
