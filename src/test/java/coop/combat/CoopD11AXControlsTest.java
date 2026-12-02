package coop.combat;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.input.InputEventAPI;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
class CoopD11AXControlsTest {
 @Test void allSevenAutomaticGroupsRoundTripSeparatelyFromManualFire(){
  for(int i=0;i<7;i++){var original=CoopD11ASControlTest.input(1,1).withWeaponControl(1L<<i,i);
   var decoded=CoopCombatInputCommand.decodeBody(original.encodeBody());assertEquals(original,decoded);assertEquals(1,decoded.weaponGroupMask());assertEquals(1L<<i,decoded.autofireGroupMask());assertEquals(i,decoded.selectedWeaponGroup());}
 }
 @Test void weaponControlSurvivesAllCopyHelpers(){var a=CoopD11ASControlTest.input(1,0).withWeaponControl(126,3);var b=a.withAutopilot(true).withTurnToCursor(true).withAim(new org.lwjgl.util.vector.Vector2f(4,5)).withDeployment(List.of("member"));assertEquals(126,b.autofireGroupMask());assertEquals(3,b.selectedWeaponGroup());}
 @Test void truncatedAndExtraI7FieldsAreRejected(){var raw=CoopD11ASControlTest.input(1,0).withWeaponControl(4,2).encodeBody();assertEquals(25,coop.campaign.CoopDelimited.split(raw).size());assertThrows(IllegalArgumentException.class,()->CoopCombatInputCommand.decodeBody(raw.substring(0,raw.lastIndexOf('|'))));assertThrows(IllegalArgumentException.class,()->CoopCombatInputCommand.decodeBody(raw+"|0"));}
 @Test void legacyI6LeavesAutofireSelectionUnspecified(){var raw=CoopD11ASControlTest.input(1,0).encodeBody();raw=raw.substring(0,raw.lastIndexOf('|'));raw=raw.substring(0,raw.lastIndexOf('|')).replaceFirst("I\\|7\\|","I|6|");var old=CoopCombatInputCommand.decodeBody(raw);assertEquals(-1,old.autofireGroupMask());assertEquals(-1,old.selectedWeaponGroup());}
 @Test void invalidAutomaticMasksAndSelectionsFail(){for(long mask:new long[]{-2,128,Long.MAX_VALUE})assertThrows(IllegalArgumentException.class,()->CoopD11ASControlTest.input(1,0).withWeaponControl(mask,0));assertThrows(IllegalArgumentException.class,()->CoopD11ASControlTest.input(1,0).withWeaponControl(0,7));}
 @Test void nativeAutomaticGroupUsesItsOwnFireDecisionRatherThanManualButton(){
  var w=api(WeaponAPI.class,(m,a)->null);var group=api(WeaponGroupAPI.class,(m,a)->switch(m){case "isAutofiring"->true;case "getWeaponsCopy"->List.of(w);default->null;});var ship=api(ShipAPI.class,(m,a)->m.equals("getWeaponGroupsCopy")?List.of(group):null);
  assertTrue(CoopCombatNativeWeapons.automatic(ship,w));assertFalse(CoopCombatNativeWeapons.selected(ship,w,0));
 }
 @Test void authorityAppliesAutomaticFlagsAndSelectedGroupIndependently(){
  boolean[] flags={false,true,false};List<Integer> selected=new ArrayList<>();List<WeaponGroupAPI> groups=new ArrayList<>();
  for(int n=0;n<3;n++){final int i=n;groups.add(api(WeaponGroupAPI.class,(m,a)->switch(m){case "isAutofiring"->flags[i];case "toggleOn"->{flags[i]=true;yield null;}case "toggleOff"->{flags[i]=false;yield null;}case "getWeaponsCopy"->List.of();default->null;}));}
  var ship=api(ShipAPI.class,(m,a)->switch(m){case "isAlive"->true;case "getWeaponGroupsCopy"->groups;case "getAllWeapons"->List.of();case "giveCommand"->{if(a[0]==ShipCommand.SELECT_GROUP)selected.add((int)a[2]);yield null;}default->null;});
  var pilot=new CoopCombatPilotShipAI(ship,null);pilot.setInput(CoopD11ASControlTest.input(1,0).withWeaponControl(5,1));pilot.advance(.016f);assertArrayEquals(new boolean[]{true,false,true},flags);assertEquals(List.of(1),selected);
 }
 @Test void collectorSamplesFlagsWithoutTreatingThemAsHeldManualFire(){var c=new CoopCombatPilotInputCollector();var group=api(WeaponGroupAPI.class,(m,a)->m.equals("isAutofiring")?true:null);var ship=api(ShipAPI.class,(m,a)->m.equals("getWeaponGroupsCopy")?List.of(group,group,group):null);c.sampleWeaponGroups(ship);assertEquals(7,c.autofireMask());assertEquals(0,c.state().weaponGroupMask());}
 @Test void targetKeyIsConsumedOnceSoNativeCoreCannotToggleItOffAgain(){boolean[] consumed={false};var event=api(InputEventAPI.class,(m,a)->switch(m){case "isControlDownEvent"->a[0].equals("SHIP_TARGET_SHIP");case "consume"->{consumed[0]=true;yield null;}default->null;});var c=new CoopCombatPilotInputCollector();c.capture(List.of(event));assertTrue(consumed[0]);assertTrue(c.takeTargetRequest());assertFalse(c.takeTargetRequest());}
 @Test void hugeLocalDriftDoesNotBecomeRepeatedHardTeleports(){var r=new CoopD11AVRuntimeTest.Rig();var p=new CoopCombatLocalMotion();p.apply(r.ship,CoopD11AVMotionTest.sample(1,0,1000),CoopD11AVMotionTest.target(0),1000);r.f.location.x=1200;p.apply(r.ship,CoopD11AVMotionTest.sample(2,0,1016),CoopD11AVMotionTest.target(0),1016);assertTrue(r.f.location.x>900);assertTrue(r.f.location.x<1200);assertTrue(p.statistics().contains("nativePilotHardCorrections=1"));}
 @Test void remoteJitterIsContinuousButLargeTeleportsStillApply(){var p=new CoopCombatRemoteMotion();p.sample(new CoopCombatVisualMotion.Pose(0,0,0),1,1000,0,0,0);assertEquals(0,p.sample(new CoopCombatVisualMotion.Pose(100,0,0),2,1016,0,0,0).x());float mid=p.sample(new CoopCombatVisualMotion.Pose(100,0,0),2,1076,0,0,0).x();assertTrue(mid>0&&mid<100);assertEquals(100,p.sample(new CoopCombatVisualMotion.Pose(100,0,0),2,1136,0,0,0).x());assertEquals(2000,p.sample(new CoopCombatVisualMotion.Pose(2000,0,0),3,1152,0,0,0).x());}
 @Test void localTurretIsNotFrozenAndRemoteTurretIsReleasedOnCleanup(){var r=new CoopD11AVRuntimeTest.Rig();var replica=r.replica("host");replica.offer(CoopD11AERuntimeTest.frame(7,0),1000);replica.advance(1000);assertEquals(false,r.f.writes.get("setSuspendAutomaticTurning"));replica.cleanup();assertEquals(false,r.f.writes.get("setSuspendAutomaticTurning"));}
}
