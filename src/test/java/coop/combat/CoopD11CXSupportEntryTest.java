package coop.combat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.compat.*;
import coop.net.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;
/** Actual wrappers/coordinators with API worlds, not four native game processes. */
class CoopD11CXSupportEntryTest {
 final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
 @BeforeEach void setup(){settings.setup();}@AfterEach void reset(){settings.reset();}
 static class UI {
  final CoopBattleBridge bridge;final CoopD11BFContinuationTest.Menu menu;
  final CoopFleetInteractionDialogWrapper wrapper;final InteractionDialogAPI dialog;
  final Set<Object> options=new LinkedHashSet<>(List.of(OptionId.ENGAGE,OptionId.LEAVE));boolean confirm;
  UI(End e,Rig r,String id)throws Exception{
   bridge=CoopD11BQPursuitTest.fresh(e,r);menu=new CoopD11BFContinuationTest.Menu(api(FleetEncounterContextPlugin.class,(m,a)->null));
   var memory=api(com.fs.starfarer.api.campaign.rules.MemoryAPI.class,(m,a)->m.equals("contains")?"$coopNpcFleetId".equals(a[0]):m.equals("get")&&"$coopNpcFleetId".equals(a[0])?id:null);
   var target=api(CampaignFleetAPI.class,(m,a)->m.equals("getId")?id:m.equals("getMemoryWithoutUpdate")?memory:null);
   var panel=api(OptionPanelAPI.class,(m,a)->switch(m){case "hasOption"->options.contains(a[0]);case "optionHasConfirmDelegate"->confirm;case "getSavedOptionList"->new ArrayList<>(options);case "clearOptions"->{options.clear();yield null;}case "addOption"->{options.add(a[1]);yield null;}case "restoreSavedOptions"->{options.addAll((List<?>)a[0]);yield null;}default->null;});
   var plugin=new AtomicReference<InteractionDialogPlugin>();
   dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->plugin.get();case "setPlugin"->{plugin.set((InteractionDialogPlugin)a[0]);yield null;}case "getInteractionTarget"->target;case "getOptionPanel"->panel;default->null;});
   wrapper=CoopFleetInteractionCampaignPlugin.wrap(bridge,menu);plugin.set(wrapper);wrapper.attachExisting(dialog);
  }
  CoopBattleTransition consent(End local,Rig r,boolean accept,boolean started)throws Exception{
   String id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);
   var t=new CoopBattleTransition(r.h.session.sessionId(),"st1."+id,id,r.h.id(),Set.of(local.id()),1);
   t.apply(CoopBattleTransition.Action.OFFER,r.h.id(),"",1);
   if(accept)t.apply(CoopBattleTransition.Action.ACCEPT,local.id(),"",1);
   if(started)t.apply(CoopBattleTransition.Action.START,r.h.id(),"",1);
   set(bridge,"sharedBattleTransition",t);((List<String>)get(bridge,"sharedTransitionNpcFleetIds")).add("npc");
   set(bridge,"consentGrantedTransitionId",accept?t.transitionId():"");return t;
  }
 }
 @TestFactory Stream<DynamicTest> supportingBAndCAutoStageBeforeOrAfterStart(){return IntStream.range(0,4).mapToObj(i->DynamicTest.dynamicTest("support="+(i/2)+" started="+(i%2),()->{try(var r=new Rig()){
  var e=i/2==0?r.b:r.c;var ui=new UI(e,r,"npc");var t=ui.consent(e,r,true,i%2==1);
  assertTrue(ui.bridge.dispatchAcceptedGuestEntry(ui.dialog));assertFalse(ui.bridge.dispatchAcceptedGuestEntry(ui.dialog));
  assertEquals(0,ui.menu.calls);
  if(i%2==0)t.apply(CoopBattleTransition.Action.START,r.h.id(),"simulated START",1);
  ui.wrapper.advance(.016f);
  assertEquals(1,ui.menu.calls);ui.wrapper.advance(.016f);assertEquals(1,ui.menu.calls);
  assertTrue(e.net.wire.stream().noneMatch(w->w.m().type()==CoopMessages.Type.BATTLE_INVITE_REQUEST),"support must not become a new initiator");
  assertEquals("",get(ui.bridge,"pendingEncounterInitiator"));
 }}));}
 @Test void refusedPlayerNeverStagesAnEncounter()throws Exception{try(var r=new Rig()){
  var ui=new UI(r.c,r,"npc");ui.consent(r.c,r,false,false);assertFalse(ui.bridge.dispatchAcceptedGuestEntry(ui.dialog));assertEquals(0,ui.menu.calls);
 }}
 @Test void mismatchedTargetCannotBeAutoJoined()throws Exception{try(var r=new Rig()){
  var ui=new UI(r.c,r,"different");ui.consent(r.c,r,true,true);assertFalse(ui.bridge.dispatchAcceptedGuestEntry(ui.dialog));assertEquals(0,ui.menu.calls);
 }}
 @Test void nativeConfirmationIsNotBypassed()throws Exception{try(var r=new Rig()){
  var ui=new UI(r.c,r,"npc");ui.consent(r.c,r,true,true);ui.confirm=true;assertFalse(ui.bridge.dispatchAcceptedGuestEntry(ui.dialog));assertEquals(0,ui.menu.calls);
 }}
 @Test void pursuitKeepsItsSingleExistingEntry()throws Exception{try(var r=new Rig()){
  var ui=new UI(r.c,r,"npc");var t=ui.consent(r.c,r,true,true);set(ui.bridge,"inheritedPursuitEntry",t.transitionId());
  assertFalse(ui.bridge.dispatchAcceptedGuestEntry(ui.dialog));assertTrue(ui.bridge.dispatchInheritedPursuitEntry(ui.dialog));ui.wrapper.advance(.016f);assertEquals(1,ui.menu.calls);
 }}
 @Test void hostAndCRemainOutsideDelegatedABBattle(){try(var r=new Rig()){
  String id=r.invite();assertEquals(Set.of(r.a.id(),r.b.id()),r.a.binding.players());assertNull(r.h.binding);assertNull(r.c.binding);
  r.active(id);assertNull(r.h.binding);assertNull(r.c.binding);assertEquals(Set.of(r.a.id(),r.b.id()),r.h.rewardPlayers);
 }}
 void shopping(Rig r,End e)throws Exception{
  var market=new CoopD11CSStationInitialTest.UI(e,r,"shop");
  var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?market.dialog:null);
  Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:m.equals("getPersistentData")?r.saved:null));
 }
 @Test void oldStandardInvitationCannotPullPlayerWhoStartedShopping()throws Exception{try(var r=new Rig()){
  var ui=new UI(r.c,r,"npc");var t=ui.consent(r.c,r,false,false);set(ui.bridge,"consentTransitionId",t.transitionId());shopping(r,r.c);
  assertFalse(ui.bridge.acceptBattleInvitation(t.transitionId()));assertEquals(CoopBattleTransition.Phase.ABORTED,t.phase());assertNull(get(ui.bridge,"pendingEngage"));
 }}
 @Test void shoppingCIsAutomaticallyExcludedWhileABJoin()throws Exception{try(var r=new Rig()){
  assertTrue(r.h.co.offer("npc",r.a.id(),1,"enemy","Corvus"));r.deliver(r.h,r.a);r.deliver(r.h,r.b);r.b.co.decide(r.invited(r.b),true);r.deliver(r.b,r.h);
  shopping(r,r.c);r.deliver(r.h,r.c);r.deliver(r.c,r.h);r.deliver(r.h,r.a);r.deliver(r.h,r.b);r.deliver(r.h,r.c);
  assertEquals(Set.of(r.a.id(),r.b.id()),r.a.binding.players());assertNull(r.c.binding);assertNull(r.h.binding);
 }}
 @Test void oldDelegatedInvitationCannotOverrideNewShopping()throws Exception{try(var r=new Rig()){
  assertTrue(r.h.co.offer("npc",r.a.id(),1,"enemy","Corvus"));r.deliver(r.h,r.a);r.deliver(r.h,r.c);String id=r.invited(r.c);
  shopping(r,r.c);r.c.co.decide(id,true);
  assertEquals("0",CoopMessages.payload(r.c.net.wire.get(0).m()).requiredString("accept"));
 }}
}
