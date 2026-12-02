package coop.combat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.net.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DPPursuitTest {
 @TestFactory Collection<DynamicTest> combatReturnReleasesInitialWaitWithoutRestoringPrebattleOptions(){
  var cases=new ArrayList<DynamicTest>();for(int i=0;i<3;i++){int index=i;cases.add(DynamicTest.dynamicTest("guest="+i,()->{try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
   var ui=new CoopD11BFContinuationTest.UI();var c=new CoopEncounterContinuation(r.h.net,r.h.session);ui.wrapper.attachExisting(ui.dialog);
   c.waitForInitialParticipants(ui.dialog);assertTrue(c.blocks(ui.dialog));
   ui.options.clear();ui.options.addAll(List.of(OptionId.PURSUE,OptionId.LET_THEM_GO));
   c.onBattleReturned(ui.dialog);assertFalse(c.blocks(ui.dialog));assertEquals(0,ui.restored,"must not restore prebattle UI over results");
   var guest=List.of(r.a,r.b,r.c).get(index);c.offer(ui.dialog,guest.id());assertTrue(c.blocks(ui.dialog));
   var packet=r.h.net.wire.get(0);assertEquals(guest.id(),packet.to());String token=CoopMessages.payload(packet.m()).requiredString("token");
   c.handle(CoopD11BFContinuationTest.choice(r,guest.id(),token,"LET_THEM_GO"));assertFalse(c.blocks(ui.dialog));assertEquals(1,ui.menu.calls);
  }}));}return cases;
 }
 @TestFactory Collection<DynamicTest> nativeLeaveAliasStillGivesRemoteInitiatorAnExit(){
  var cases=new ArrayList<DynamicTest>();for(int i=0;i<3;i++){int index=i;cases.add(DynamicTest.dynamicTest("native leave owner="+i,()->{try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
   var ui=new CoopD11BFContinuationTest.UI();ui.options.clear();ui.options.addAll(List.of(OptionId.PURSUE,OptionId.LEAVE));
   Object[] selected={null};var nativeMenu=new CoopD11BFContinuationTest.Menu(ui.menu.getContext()){@Override public void optionSelected(String text,Object id){selected[0]=id;super.optionSelected(text,id);}};
   var wrapper=new coop.compat.CoopFleetInteractionDialogWrapper(nativeMenu,null);
   var panel=api(OptionPanelAPI.class,(m,a)->switch(m){case "hasOption"->ui.options.contains(a[0]);case "optionHasConfirmDelegate"->a[0]==OptionId.PURSUE;case "getSavedOptionList"->new ArrayList<>(ui.options);case "clearOptions"->{ui.options.clear();yield null;}case "addOption"->{ui.options.add(a[1]);yield null;}case "restoreSavedOptions"->{ui.options.addAll((List<?>)a[0]);yield null;}default->null;});
   var d=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->wrapper;case "getOptionPanel"->panel;default->null;});wrapper.attachExisting(d);
   var c=new CoopEncounterContinuation(r.h.net,r.h.session);var guest=List.of(r.a,r.b,r.c).get(index);c.offer(d,guest.id());
   assertEquals(1,r.h.net.wire.size());var p=CoopMessages.payload(r.h.net.wire.get(0).m());assertEquals(List.of("LET_THEM_GO"),CoopCombatEngineReplica.unpack(p.requiredString("choices")),"do not bypass native pursuit confirmation");
   c.handle(CoopD11BFContinuationTest.choice(r,guest.id(),p.requiredString("token"),"LET_THEM_GO"));assertEquals(OptionId.LEAVE,selected[0]);assertFalse(c.blocks(d));
  }}));}return cases;
 }
 @Test void returnedInitialOfferCannotRemainHeldInsteadOfPursuit(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig(2)){
  var ui=new CoopD11BFContinuationTest.UI();ui.options.clear();ui.options.addAll(List.of(OptionId.ENGAGE,OptionId.LEAVE));ui.wrapper.attachExisting(ui.dialog);
  var c=new CoopEncounterContinuation(r.h.net,r.h.session);c.offerInitialStart(ui.dialog,r.a.id(),choice->{});assertTrue(c.blocks(ui.dialog));
  ui.options.clear();ui.options.addAll(List.of(OptionId.PURSUE,OptionId.LET_THEM_GO));c.onBattleReturned(ui.dialog);
  assertEquals(Set.of(OptionId.PURSUE,OptionId.LET_THEM_GO),ui.options);assertFalse(c.blocks(ui.dialog));c.offer(ui.dialog,r.a.id());assertEquals(3,r.h.net.wire.size());
 }}
 @Test void menuClickDoesNotMasqueradeAsACombatReturn()throws Exception{try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
  var ui=new CoopD11BFContinuationTest.UI();var c=new CoopEncounterContinuation(r.h.net,r.h.session);c.waitForInitialParticipants(ui.dialog);
  r.h.session.recordSeedLock(123,"seed","fp");var b=CoopD11BQPursuitTest.fresh(r.h,r);CoopDelegatedBattleCoordinatorTest.set(b,"continuation",c);
  String scene=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);CoopDelegatedBattleCoordinatorTest.set(b,"sharedBattleTransition",CoopD11BQPursuitTest.round(r.h.session.sessionId(),scene,r.h.id(),r.a.id(),true));CoopDelegatedBattleCoordinatorTest.set(b,"localBattleId",scene);
  var campaign=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?ui.dialog:null);com.fs.starfarer.api.Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?campaign:m.equals("getPersistentData")?r.saved:null));
  b.onSharedGuestSettlement(ui.dialog,null);assertTrue(c.blocks(ui.dialog),"ordinary option checks must retain the initial wait");
  b.onSharedGuestSettlement(ui.dialog,api(com.fs.starfarer.api.combat.EngagementResultAPI.class,(m,a)->null));assertFalse(c.blocks(ui.dialog),"real result releases initial wait");
 }}
}
