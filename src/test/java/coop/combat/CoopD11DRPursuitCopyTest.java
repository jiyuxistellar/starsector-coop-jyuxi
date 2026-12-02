package coop.combat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.net.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
/** Control-message and Swing-free campaign UI simulation, not live multiplayer acceptance. */
class CoopD11DRPursuitCopyTest {
 @TestFactory Collection<DynamicTest> twoToFourPlayersOnlyInitiatorGetsCopyAndChoosesOnce(){
  var tests=new ArrayList<DynamicTest>();for(int total=2;total<=4;total++)for(int owner=0;owner<total-1;owner++)for(var choice:List.of(OptionId.PURSUE,OptionId.LET_THEM_GO)){
   int n=total,index=owner;tests.add(DynamicTest.dynamicTest("players="+total+" owner="+owner+" choice="+choice,()->{try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
    var end=List.of(r.a,r.b,r.c).get(index);var hostUI=new CoopD11BFContinuationTest.UI();hostUI.wrapper.attachExisting(hostUI.dialog);var original=Set.copyOf(hostUI.options);var initiator=new AtomicReference<String>("");
    var host=new CoopEncounterContinuation(r.h.net,r.h.session,initiator::set);assertTrue(host.offerCopy(hostUI.dialog,end.id()));assertEquals(Set.of("coop.awaitInitiator"),hostUI.options);assertEquals(0,hostUI.restored);assertTrue(host.blocks(hostUI.dialog));
    assertEquals(1,r.h.net.wire.size());var offer=r.h.net.wire.get(0);assertEquals(end.id(),offer.to());
    var guest=new CoopEncounterContinuation(end.net,end.session);guest.handle(offer.m());var popup=new AtomicReference<InteractionDialogPlugin>();var guestOptions=new LinkedHashSet<Object>();
    var panel=api(OptionPanelAPI.class,(m,a)->{if(m.equals("addOption"))guestOptions.add(a[1]);return null;});var text=api(TextPanelAPI.class,(m,a)->null);var dismiss=new AtomicInteger();
    var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->popup.get();case "getOptionPanel"->panel;case "getTextPanel"->text;case "dismiss"->{dismiss.incrementAndGet();yield null;}default->null;});
    var campaign=api(CampaignUIAPI.class,(m,a)->switch(m){case "showInteractionDialog"->{popup.set((InteractionDialogPlugin)a[0]);popup.get().init(dialog);yield true;}case "getCurrentInteractionDialog"->popup.get()==null?null:dialog;default->null;});var sector=api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?campaign:null);
    guest.tick(sector);assertNotNull(popup.get());assertTrue(guestOptions.contains(choice));popup.get().optionSelected("选择",choice);assertEquals(1,end.net.wire.size());assertEquals(1,dismiss.get());
    var select=end.net.wire.get(0).m();host.handle(select);host.handle(select);assertEquals(1,hostUI.menu.calls);assertEquals(1,hostUI.restored);assertEquals(original,hostUI.options);assertEquals(choice==OptionId.PURSUE?end.id():"",initiator.get());
    assertFalse(host.offerCopy(hostUI.dialog,end.id()),"same menu cannot offer again after native dispatch");
   }}));
  }return tests;
 }
 @Test void postbattleCopyCanRecoverWhenNativeReturnSkippedInitialBarrierCallback(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
  var ui=new CoopD11BFContinuationTest.UI();ui.wrapper.attachExisting(ui.dialog);var host=new CoopEncounterContinuation(r.h.net,r.h.session);host.waitForInitialParticipants(ui.dialog);
  ui.options.clear();ui.options.addAll(List.of(OptionId.PURSUE,OptionId.LET_THEM_GO));assertTrue(host.offerCopy(ui.dialog,r.a.id()));assertEquals(Set.of("coop.awaitInitiator"),ui.options);assertEquals(0,ui.restored);assertEquals(1,r.h.net.wire.size());
 }}
 @Test void removedNativeOptionCannotBeDispatchedFromAStaleGuestCopy(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
  var ui=new CoopD11BFContinuationTest.UI();ui.wrapper.attachExisting(ui.dialog);var host=new CoopEncounterContinuation(r.h.net,r.h.session);host.offerCopy(ui.dialog,r.a.id());var offer=r.h.net.wire.get(0).m();ui.options.clear();ui.options.add("unrelated");
  host.handle(CoopD11BFContinuationTest.choice(r,r.a.id(),CoopMessages.payload(offer).requiredString("token"),"PURSUE"));assertEquals(0,ui.menu.calls);assertEquals(Set.of("unrelated"),ui.options);
 }}
 @Test void unrelatedShoppingWaitsUntilClosedBeforeShowingAdditionalPanel(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
  var ui=new CoopD11BFContinuationTest.UI();ui.wrapper.attachExisting(ui.dialog);var host=new CoopEncounterContinuation(r.h.net,r.h.session);host.offerCopy(ui.dialog,r.a.id());var guest=new CoopEncounterContinuation(r.a.net,r.a.session);guest.handle(r.h.net.wire.get(0).m());var shopping=new AtomicBoolean(true);var shown=new AtomicInteger();
  var current=new AtomicReference<InteractionDialogAPI>();var page=new CoopRemoteHostMenu288Test.Page(current);
  var campaign=api(CampaignUIAPI.class,(m,a)->switch(m){case "getCurrentInteractionDialog"->current.get();case "isShowingDialog"->shopping.get()||current.get()!=null;case "showInteractionDialog"->{shown.incrementAndGet();page.plugin.set((InteractionDialogPlugin)a[0]);current.set(page.dialog);page.plugin.get().init(page.dialog);yield true;}default->null;});var sector=api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?campaign:null);
  guest.tick(sector);assertEquals(0,shown.get());shopping.set(false);guest.tick(sector);guest.tick(sector);assertEquals(1,shown.get());
 }}
 @Test void hostInitiatorAndInitialEngageAreNotReplacedByCopy(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
  var ui=new CoopD11BFContinuationTest.UI();ui.wrapper.attachExisting(ui.dialog);var host=new CoopEncounterContinuation(r.h.net,r.h.session);assertFalse(host.offerCopy(ui.dialog,r.h.id()));ui.options.clear();ui.options.addAll(List.of(OptionId.ENGAGE,OptionId.LEAVE));assertFalse(host.offerCopy(ui.dialog,r.a.id()));assertEquals(Set.of(OptionId.ENGAGE,OptionId.LEAVE),ui.options);assertTrue(r.h.net.wire.isEmpty());
 }}
}
