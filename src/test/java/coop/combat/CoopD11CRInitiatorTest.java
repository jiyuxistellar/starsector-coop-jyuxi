package coop.combat;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CRInitiatorTest {
 @Test
 void nativeHostDialogInitializationDoesNotOfferAnUnpreparedStart() throws Exception {
  try (var room = new CoopDelegatedBattleCoordinatorTest.Rig(2)) {
   room.h.session.recordSeedLock(123, "seed", "fp");
   var bridge = CoopD11BQPursuitTest.fresh(room.h, room);
   var menu = new CoopD11BFContinuationTest.UI();
   menu.options.clear();
   menu.options.addAll(List.of(OptionId.ENGAGE, OptionId.LEAVE));
   var target = CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.campaign.CampaignFleetAPI.class,
           (method, args) -> method.equals("getId") ? "npc" : null);
   var dialog = CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.campaign.InteractionDialogAPI.class,
           (method, args) -> switch (method) {
            case "getPlugin" -> menu.wrapper;
            case "getOptionPanel" -> menu.panel;
            case "getInteractionTarget" -> target;
            default -> null;
           });
   menu.wrapper.attachExisting(dialog);
   CoopDelegatedBattleCoordinatorTest.set(bridge, "initialInitiatorTarget", "npc");
   CoopDelegatedBattleCoordinatorTest.set(bridge, "pendingEncounterInitiator", room.a.id());

   // showInteractionDialog can refresh the wrapper before completePendingEngageDialog
   // records the accepted native dialog, while the stock options are visible.
   bridge.runNativeEncounterCall(dialog, false, () -> bridge.refreshEncounterContinuation(dialog));

   assertTrue(room.h.net.wire.stream().noneMatch(packet ->
           packet.m().type() == CoopMessages.Type.ENCOUNTER_CONTINUATION));
   assertEquals(0, menu.menu.calls);
  }
 }

 @Test void initialEngageDecisionGoesBackToGuestAndExecutesOnlyOnce(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig(2)){
  var ui=new CoopD11BFContinuationTest.UI();ui.options.clear();ui.options.add(OptionId.ENGAGE);ui.wrapper.attachExisting(ui.dialog);var host=new CoopEncounterContinuation(r.h.net,r.h.session);var starts=new java.util.concurrent.atomic.AtomicInteger();assertTrue(host.offerInitialStart(ui.dialog,r.a.id(),choice->starts.incrementAndGet()));assertTrue(host.blocks(ui.dialog));
  var sent=r.h.net.wire.get(0);assertEquals(r.a.id(),sent.to());assertEquals(List.of("ENGAGE"),CoopCombatEngineReplica.unpack(CoopMessages.payload(sent.m()).requiredString("choices")));
  var guest=new CoopEncounterContinuation(r.a.net,r.a.session);guest.handle(sent.m());var local=new CoopD11BFContinuationTest.UI();local.options.clear();local.options.add(OptionId.ENGAGE);guest.presentInitial(local.dialog);
  String token=CoopMessages.payload(sent.m()).requiredString("token");assertTrue(local.options.contains("coop.initialEngage:"+token));assertFalse(guest.selectInitial(local.dialog,"coop.initialEngage:wrong"));assertTrue(guest.selectInitial(local.dialog,"coop.initialEngage:"+token));assertTrue(local.options.contains(OptionId.ENGAGE));
  host.handle(r.a.net.wire.get(0).m());host.handle(r.a.net.wire.get(0).m());assertEquals(1,starts.get());assertEquals(0,ui.menu.calls);
 }}
 @Test void initialDecisionDoesNotSealLaterPursuitOnTheSameNativeDialog(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig(2)){
  var ui=new CoopD11BFContinuationTest.UI();ui.options.clear();ui.options.add(OptionId.ENGAGE);ui.wrapper.attachExisting(ui.dialog);var c=new CoopEncounterContinuation(r.h.net,r.h.session);c.offerInitialStart(ui.dialog,r.a.id(),choice->{});String token=CoopMessages.payload(r.h.net.wire.get(0).m()).requiredString("token");c.handle(CoopD11BFContinuationTest.choice(r,r.a.id(),token,"ENGAGE"));ui.options.clear();ui.options.addAll(List.of(OptionId.PURSUE,OptionId.LET_THEM_GO));c.offer(ui.dialog,r.a.id());assertTrue(c.blocks(ui.dialog));
 }}
 @Test void initialOfferIsNotAnUnsolicitedPursuitOrLootChoice(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig(3)){
  var ui=new CoopD11BFContinuationTest.UI();ui.options.add(OptionId.ENGAGE);ui.wrapper.attachExisting(ui.dialog);var c=new CoopEncounterContinuation(r.h.net,r.h.session);c.offerInitialStart(ui.dialog,r.a.id(),choice->{});String token=CoopMessages.payload(r.h.net.wire.get(0).m()).requiredString("token");c.handle(CoopD11BFContinuationTest.choice(r,r.b.id(),token,"ENGAGE"));c.handle(CoopD11BFContinuationTest.choice(r,r.a.id(),token,"PURSUE"));assertEquals(0,ui.menu.calls);assertTrue(c.blocks(ui.dialog));
 }}
 @Test void waitingWrapperStillPresentsAndRoutesTheGuestDecision(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig(2)){
  var hostUI=new CoopD11BFContinuationTest.UI();hostUI.options.clear();hostUI.options.add(OptionId.ENGAGE);hostUI.wrapper.attachExisting(hostUI.dialog);var host=new CoopEncounterContinuation(r.h.net,r.h.session);var starts=new java.util.concurrent.atomic.AtomicInteger();host.offerInitialStart(hostUI.dialog,r.a.id(),choice->starts.incrementAndGet());
  var guest=new CoopEncounterContinuation(r.a.net,r.a.session);var ui=new CoopD11BFContinuationTest.UI();ui.options.clear();ui.options.add(OptionId.ENGAGE);
  var wrapper=new coop.compat.CoopFleetInteractionDialogWrapper(ui.menu,new coop.compat.CoopFleetInteractionDialogWrapper.EngageOptionListener(){
   public boolean onEngage(com.fs.starfarer.api.campaign.InteractionDialogAPI d,String t,Object o,String p){return true;}
   public boolean shouldDeferNativeEngage(com.fs.starfarer.api.campaign.InteractionDialogAPI d,String t,Object o,String p){return true;}
   public coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState deferredEngageState(com.fs.starfarer.api.campaign.InteractionDialogAPI d,String t,Object o,String p){return coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING;}
   public void refreshContinuation(com.fs.starfarer.api.campaign.InteractionDialogAPI d){guest.presentInitial(d);}
   public boolean relayContinuationChoice(com.fs.starfarer.api.campaign.InteractionDialogAPI d,Object o){return guest.selectInitial(d,o);}
  });
  var dialog=CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.campaign.InteractionDialogAPI.class,(m,a)->m.equals("getPlugin")?wrapper:m.equals("getOptionPanel")?ui.panel:null);wrapper.attachExisting(dialog);wrapper.optionSelected("交战",OptionId.ENGAGE);assertEquals(0,ui.menu.calls);
  var offer=r.h.net.wire.get(0).m();guest.handle(offer);wrapper.advance(.016f);String token=CoopMessages.payload(offer).requiredString("token");assertTrue(ui.options.contains("coop.initialEngage:"+token));wrapper.optionSelected("继续交战","coop.initialEngage:"+token);assertEquals(1,r.a.net.wire.size());assertEquals(0,ui.menu.calls);host.handle(r.a.net.wire.get(0).m());assertEquals(1,starts.get());assertEquals(0,hostUI.menu.calls);
 }}
 @Test void cancelledInitialOfferRestoresOriginalGuestOptions(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig(2)){
  var ui=new CoopD11BFContinuationTest.UI();ui.options.clear();ui.options.add(OptionId.ENGAGE);ui.wrapper.attachExisting(ui.dialog);var host=new CoopEncounterContinuation(r.h.net,r.h.session);host.offerInitialStart(ui.dialog,r.a.id(),choice->{});var offer=r.h.net.wire.get(0).m();var guest=new CoopEncounterContinuation(r.a.net,r.a.session);guest.handle(offer);var local=new CoopD11BFContinuationTest.UI();guest.presentInitial(local.dialog);String token=CoopMessages.payload(offer).requiredString("token");guest.handle(CoopD11CQContinuationTest.control(r,"CANCEL",token));assertFalse(guest.initialPresented(local.dialog));assertTrue(local.options.contains(OptionId.PURSUE));assertFalse(local.options.contains("coop.initialEngage:"+token));
 }}
 @Test void guestMayStillCancelBeforeTheInitialEngage(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig(2)){
  var ui=new CoopD11BFContinuationTest.UI();ui.options.clear();ui.options.addAll(List.of(OptionId.ENGAGE,OptionId.LEAVE));ui.wrapper.attachExisting(ui.dialog);var host=new CoopEncounterContinuation(r.h.net,r.h.session);host.offerInitialStart(ui.dialog,r.a.id(),choice->{});var offer=r.h.net.wire.get(0).m();var guest=new CoopEncounterContinuation(r.a.net,r.a.session);guest.handle(offer);var local=new CoopD11BFContinuationTest.UI();local.wrapper.attachExisting(local.dialog);guest.presentInitial(local.dialog);String token=CoopMessages.payload(offer).requiredString("token");assertTrue(guest.selectInitial(local.dialog,"coop.initialLeave:"+token));assertEquals("LEAVE",CoopMessages.payload(r.a.net.wire.get(0).m()).requiredString("choices"));host.handle(r.a.net.wire.get(0).m());assertEquals(1,ui.menu.calls);assertFalse(host.blocks(ui.dialog));assertEquals(1,local.menu.calls);
 }}
 @Test void cancellingTheInitialEncounterCannotLeakGuestOwnershipIntoTheNextFight()throws Exception{try(var r=new CoopDelegatedBattleCoordinatorTest.Rig(2)){
  var bridge=CoopD11BQPursuitTest.fresh(r.h,r);CoopDelegatedBattleCoordinatorTest.set(bridge,"initialInitiatorTarget","npc");CoopDelegatedBattleCoordinatorTest.set(bridge,"pendingEncounterInitiator",r.a.id());
  var target=CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.campaign.CampaignFleetAPI.class,(m,a)->m.equals("getId")?"npc":null);
  var dialog=CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.campaign.InteractionDialogAPI.class,(m,a)->m.equals("getInteractionTarget")?target:null);
  bridge.onHostPreBattleCancellationSelected(dialog,"离开",OptionId.LEAVE,"test");assertEquals("",CoopDelegatedBattleCoordinatorTest.get(bridge,"initialInitiatorTarget"));assertEquals("",CoopDelegatedBattleCoordinatorTest.get(bridge,"pendingEncounterInitiator"));
 }}
}
