package coop.combat;
import com.fs.starfarer.api.combat.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
/** Headless API simulation of X/hold fire, not Windows keyboard acceptance. */
class CoopD11BNHoldFireTest {
 @Test void holdFireCommandIsAllowedOnlyForLocalManualPilot(){
  for(String owner:List.of("host","guest")){
   var r=new CoopD11AVRuntimeTest.Rig();var replica=r.replica(owner);
   replica.offer(CoopD11AERuntimeTest.frame(7,0),1000);replica.advance(1000);r.blocked.clear();replica.advance(1016);
   assertEquals(!owner.equals("host"),r.blocked.contains(ShipCommand.HOLD_FIRE));replica.cleanup();
  }
 }
 @Test void holdSendsZeroMaskAndResumePreservesGroupPreferences(){
  boolean[] hold={false};var group=api(WeaponGroupAPI.class,(m,a)->m.equals("isAutofiring")?true:null);
  var ship=api(ShipAPI.class,(m,a)->switch(m){case "isHoldFire"->hold[0];case "getWeaponGroupsCopy"->List.of(group,group);default->null;});
  var c=new CoopCombatPilotInputCollector();c.sampleWeaponGroups(ship);assertEquals(3,c.autofireMask());
  hold[0]=true;c.sampleWeaponGroups(ship);assertEquals(0,c.autofireMask());assertTrue(group.isAutofiring());
  hold[0]=false;c.sampleWeaponGroups(ship);assertEquals(3,c.autofireMask());assertEquals(0,c.state().weaponGroupMask());
 }
 static class Rig {
  final CoopD11AWWeaponsTest.Rig f=new CoopD11AWWeaponsTest.Rig();
  boolean hold=true,oneFrame;
  final WeaponGroupAPI group=api(WeaponGroupAPI.class,(m,a)->switch(m){case "isAutofiring"->true;case "getWeaponsCopy"->List.of(f.weapon);default->null;});
  final ShipAPI ship=api(ShipAPI.class,(m,a)->switch(m){case "isHoldFire"->hold;case "isHoldFireOneFrame"->oneFrame;case "getWeaponGroupsCopy"->List.of(group);case "getAllWeapons"->List.of(f.weapon);default->null;});
  CoopCombatNativeWeapons weapons(boolean local,long mask){return new CoopCombatNativeWeapons(f.engine,s->true,s->local,()->mask);}
 }
 @Test void holdBlocksStaleAutomaticBeamAndBallisticForceFire(){
  for(boolean beam:List.of(false,true)){var r=new Rig();r.f.beam=beam;var n=r.weapons(true,0);
   n.drive(r.ship,r.f.weapon,CoopD11AWWeaponsTest.state(true,10,0),true,beam,1000);
   assertFalse(r.f.force);assertTrue(r.f.noFire);n.cleanup();}
 }
 @Test void manualLeftClickStillWorksWhileHoldingAutomaticFire(){
  var r=new Rig();var n=r.weapons(true,1);
  n.drive(r.ship,r.f.weapon,CoopD11AWWeaponsTest.state(false,10,0),true,false,1000);
  assertTrue(r.f.force);assertFalse(r.f.noFire);n.cleanup();
 }
 @Test void effectiveMaskStopsAndRestoresAuthorityThroughExistingCodec(){
  var r=new Rig();boolean[] flags={false,false};var groups=new ArrayList<WeaponGroupAPI>();
  for(int i=0;i<2;i++){int j=i;groups.add(api(WeaponGroupAPI.class,(m,a)->switch(m){case "isAutofiring"->flags[j];case "toggleOn"->{flags[j]=true;yield null;}case "toggleOff"->{flags[j]=false;yield null;}default->null;}));}
  var remote=api(ShipAPI.class,(m,a)->switch(m){case "isAlive"->true;case "getWeaponGroupsCopy"->groups;case "getAllWeapons"->List.of();default->null;});
  var local=api(ShipAPI.class,(m,a)->switch(m){case "isHoldFire"->r.hold;case "getWeaponGroupsCopy"->List.of(r.group,r.group);default->null;});
  var c=new CoopCombatPilotInputCollector();var ai=new CoopCombatPilotShipAI(remote,null);
  for(int i=0;i<3;i++){r.hold=i==1;c.sampleWeaponGroups(local);
   var command=CoopD11ASControlTest.input(i+1,0).withWeaponControl(c.autofireMask(),0);
   ai.setInput(CoopCombatInputCommand.decodeBody(command.encodeBody()));ai.advance(.016f);
   assertArrayEquals(r.hold?new boolean[]{false,false}:new boolean[]{false,true},flags);}
 }
 @Test void automaticFireResumesAndOneFrameSuppressionIsRespected(){
  var r=new Rig();var n=r.weapons(true,0);
  n.drive(r.ship,r.f.weapon,CoopD11AWWeaponsTest.state(true,10,0),true,true,1000);assertFalse(r.f.force);
  r.hold=false;n.drive(r.ship,r.f.weapon,CoopD11AWWeaponsTest.state(true,10,0),true,true,1016);assertTrue(r.f.force);
  r.oneFrame=true;n.drive(r.ship,r.f.weapon,CoopD11AWWeaponsTest.state(true,10,0),true,true,1032);assertFalse(r.f.force);assertTrue(r.f.noFire);n.cleanup();
 }
 @Test void remoteWeaponsContinueToFollowAuthority(){
  var r=new Rig();var n=r.weapons(false,0);
  n.drive(r.ship,r.f.weapon,CoopD11AWWeaponsTest.state(true,10,0),true,true,1000);assertTrue(r.f.force);n.cleanup();
 }
}
