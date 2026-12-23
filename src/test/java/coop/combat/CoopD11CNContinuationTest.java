package coop.combat;
import org.junit.jupiter.api.*;
import coop.net.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopD11BFContinuationTest.*;
/** Disconnect and lease-rotation simulations on the actual continuation controller. */
class CoopD11CNContinuationTest {
 @TestFactory Collection<DynamicTest> expiredUnverifiedMenuCannotActOrTakeAnotherDialog(){
  var tests=new ArrayList<DynamicTest>();for(int i=0;i<3;i++){int index=i;tests.add(DynamicTest.dynamicTest("initiator "+i,()->{try(var r=new Rig()){
   var owner=List.of(r.a,r.b,r.c).get(index);var ui=new UI();ui.wrapper.attachExisting(ui.dialog);var c=new CoopEncounterContinuation(r.h.net,r.h.session);
   c.hostClock(r.now::get,1000);c.settlementRound(d->"round");c.offer(ui.dialog,owner.id());assertTrue(c.blocks(ui.dialog));r.h.session.removePeer(owner.id());c.tick(null);
   assertTrue(c.blocks(ui.dialog));assertEquals(0,ui.menu.calls);
   r.now.addAndGet(1001);c.tick(null);
   assertTrue(c.blocks(ui.dialog));assertFalse(c.blocks(new UI().dialog));assertEquals(0,ui.menu.calls);
   assertTrue(String.valueOf(r.saved.get(CoopHostPursuitWindow.KEY)).contains("REVIEW"));
   assertFalse(c.offerCopy(ui.dialog,owner.id()),"retired menu cannot reopen");
  }}));}return tests;
 }
 @Test void rotatedReconnectLeaseReoffersAndAcceptsOnlyTheNewDecision(){try(var r=new Rig()){
  var ui=new UI();ui.wrapper.attachExisting(ui.dialog);var c=new CoopEncounterContinuation(r.h.net,r.h.session);c.offer(ui.dialog,r.a.id());
  String old=CoopMessages.payload(r.h.net.wire.get(0).m()).requiredString("token");
  r.h.session.hostAcceptHandshakeForPeer(r.a.id());r.h.session.peerRegistry().recordSeedLock(r.a.id(),123,"seed","fp");c.tick(null);
  assertTrue(r.h.net.wire.size()>=2);String fresh=CoopMessages.payload(r.h.net.wire.get(r.h.net.wire.size()-1).m()).requiredString("token");assertNotEquals(old,fresh);
  c.handle(choice(r,r.a.id(),old,"LET_THEM_GO"));assertEquals(0,ui.menu.calls);
  c.handle(choice(r,r.a.id(),fresh,"LET_THEM_GO"));assertEquals(1,ui.menu.calls);assertFalse(c.blocks(ui.dialog));
 }}
 @Test void transientReconnectingPlayerRetainsDecisionOwnership(){try(var r=new Rig()){
  var ui=new UI();ui.wrapper.attachExisting(ui.dialog);var c=new CoopEncounterContinuation(r.h.net,r.h.session);c.offer(ui.dialog,r.b.id());
  r.h.session.peerRegistry().markReconnecting(r.b.id());c.tick(null);assertTrue(c.blocks(ui.dialog));assertEquals(0,ui.menu.calls);
 }}
 @Test void endingTheWholeSessionRestoresTheHeldNativeMenuInsteadOfLeavingADeadWaitScreen(){try(var r=new Rig()){
  var ui=new UI();ui.wrapper.attachExisting(ui.dialog);var c=new CoopEncounterContinuation(r.h.net,r.h.session);c.offer(ui.dialog,r.a.id());
  c.clear();c.clear();assertFalse(c.blocks(ui.dialog));
  assertTrue(ui.options.contains(com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.LET_THEM_GO));assertEquals(0,ui.menu.calls);
 }}

}
