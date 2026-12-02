package coop.combat;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.input.InputEventAPI;
import coop.net.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
class CoopD11TRegressionTest {
 @Test void mouseFireAndShieldAreCapturedAndShieldPulseIsConsumedOnce() {
  var collector=new CoopCombatPilotInputCollector();
  collector.capture(List.of(api(InputEventAPI.class,(m,a)->m.equals("isLMBDownEvent")||m.equals("isRMBDownEvent")?true:null)));
  assertEquals(1,collector.state().weaponGroupMask());assertTrue(collector.snapshotAndClearTransientRequests().shieldToggleRequested());
  assertFalse(collector.snapshotAndClearTransientRequests().shieldToggleRequested());
  collector.capture(List.of(api(InputEventAPI.class,(m,a)->m.equals("isLMBUpEvent")?true:null)));
  assertEquals(0,collector.state().weaponGroupMask());
 }
 @Test void consumedMouseClickDoesNotFire() {
  var collector=new CoopCombatPilotInputCollector();collector.capture(List.of(api(InputEventAPI.class,(m,a)->true)));
  assertEquals(0,collector.state().weaponGroupMask());assertFalse(collector.state().shieldToggleRequested());
 }
 @Test void hostShieldIntentIsDesiredStateRatherThanRepeatedToggle() {
  boolean[] on={false};int[] count={0};
  ShieldAPI shield=api(ShieldAPI.class,(m,a)->m.equals("isOn")?on[0]:null);
  ShipAPI ship=api(ShipAPI.class,(m,a)->switch(m){
   case "isAlive"->true;case "getShield"->shield;case "getLocation"->new Vector2f();
   case "giveCommand"->{if(a[0]==ShipCommand.TOGGLE_SHIELD_OR_PHASE_CLOAK){on[0]=!on[0];count[0]++;}yield null;}default->null;});
  var ai=new CoopCombatPilotShipAI(ship,null);
  ai.setInput(new CoopCombatInputCommand("s","b","guest",1,1,"e",0,0,0,0,1,false,false,""));
  ai.advance(.1f);ai.advance(.1f);assertTrue(on[0]);assertEquals(1,count[0]);
  ai.setInput(new CoopCombatInputCommand("s","b","guest",2,2,"e",0,0,0,0,0,false,false,""));
  ai.advance(.1f);assertFalse(on[0]);assertEquals(2,count[0]);
 }
 @Test void cleanupSurvivesDisposedEngineAndCanRunAgain() {
  var f=new CoopCombatEngineReplicaTest.Fixture();
  CombatEngineAPI engine=api(CombatEngineAPI.class,(m,a)->switch(m){
   case "getPlayerShip"->f.ship;case "getShips"->List.of(f.ship);
   case "isEntityInPlay"->throw new NullPointerException("disposed entity lists");default->null;});
  var replica=new CoopCombatEngineReplica(engine,"guest",r->{});replica.advance(0);
  assertDoesNotThrow(replica::cleanup);assertDoesNotThrow(replica::cleanup);assertSame(f.ai,f.currentAi);
 }
 @Test void beamAndWeaponAngleRoundTripInAuthorityFrame() {
  var base=CoopCombatEngineReplicaTest.frame();String id=base.entities().get(0).entityId();
  var beam=new CoopCombatAuthorityFrame.BeamState(1,2,300,400,5,0xff00ffff,.8f);
  var weapon=new CoopCombatAuthorityFrame.WeaponState(id,"slot","laser",0,12,true,false,67);
  var frame=new CoopCombatAuthorityFrame("s","b","host",7,700,base.entities(),List.of(weapon),List.of(),base.shipStates(),List.of(),List.of(beam));
  assertEquals(frame,CoopCombatAuthorityFrame.decodeBody(frame.encodeBody()));
  assertThrows(IllegalArgumentException.class,()->new CoopCombatAuthorityFrame.BeamState(Float.NaN,0,0,0,1,0,1));
 }
 @Test void deploymentPageRoundTripsAndFitsDatagram() {
  var ids=java.util.stream.IntStream.range(0,12).mapToObj(i->"member-"+i).toList();
  var input=new CoopCombatInputCommand("campaign-session","shared-battle","guest",1,1,"e",1,0,0,1,1,false,false,"").withDeployment(ids).withAim(new Vector2f(5,6));
  assertEquals(input,CoopCombatInputCommand.decodeBody(input.encodeBody()));
  String packet=CoopMessages.datagram("s","guest",CoopMessages.Type.COMBAT_INPUT,1,1,input.encodeBody());
  assertTrue(CoopMessages.utf8Length(packet)<=CoopNetService.MAX_DATAGRAM_BYTES);
  assertThrows(IllegalArgumentException.class,()->input.withDeployment(java.util.Collections.nCopies(13,"ship")));
 }
 @Test void resultContainsOnlyObservedMembersAndDoesNotInferRetreatLoss() {
  var journal=new CoopCombatParticipantJournal();
  ShipAPI survivor=api(ShipAPI.class,(m,a)->switch(m){case "getHitpoints"->300f;case "getMaxHitpoints"->1000f;case "getCurrentCR"->.5f;default->null;});
  ShipAPI destroyed=api(ShipAPI.class,(m,a)->m.equals("isHulk")?true:null);
  journal.observe(List.of(survivor,destroyed),ship->new CoopBattleEntityId("guest",ship==survivor?"a":"b").wireKey());
  journal.observe(List.of(),ship->null); // leaving the current engine roster does not imply death
  var result=journal.finish().get(0);
  assertEquals(List.of("b"),result.destroyedMemberIds());assertEquals(List.of(new CoopAllyBattleOutcome.Survivor("a",.3f,.5f)),result.survivors());
  journal.clear();assertTrue(journal.finish().isEmpty());
 }
 @Test void unreadableResultFailsWithoutInventingLosses() {
  var journal=new CoopCombatParticipantJournal();
  ShipAPI ship=api(ShipAPI.class,(m,a)->switch(m){case "getHitpoints"->100f;case "getMaxHitpoints"->Float.NaN;default->null;});
  journal.observe(List.of(ship),s->new CoopBattleEntityId("guest","a").wireKey());
  assertThrows(IllegalStateException.class,journal::finish);
 }
}
