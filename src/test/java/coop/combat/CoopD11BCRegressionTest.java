package coop.combat;
import com.fs.starfarer.api.combat.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;

/** Headless API simulation, not Windows multiplayer validation. */
class CoopD11BCRegressionTest {
 @Test void selectedAutomaticGroupIsManualOnAuthorityAndRestoredAfterSelectionChanges(){
  boolean[] flags={true,true};var groups=new ArrayList<WeaponGroupAPI>();
  for(int j=0;j<2;j++){final int i=j;groups.add(api(WeaponGroupAPI.class,(m,a)->switch(m){
   case "isAutofiring"->flags[i];case "toggleOn"->{flags[i]=true;yield null;}case "toggleOff"->{flags[i]=false;yield null;}
   case "getWeaponsCopy"->List.of();default->null;}));}
  var ship=api(ShipAPI.class,(m,a)->switch(m){case "isAlive"->true;case "getWeaponGroupsCopy"->groups;case "getAllWeapons"->List.of();default->null;});
  var ai=new CoopCombatPilotShipAI(ship,null);ai.setInput(CoopD11ASControlTest.input(1,0).withWeaponControl(3,0));ai.advance(.016f);
  assertArrayEquals(new boolean[]{false,true},flags);
  ai.setInput(CoopD11ASControlTest.input(2,0).withWeaponControl(3,1));ai.advance(.016f);
  assertArrayEquals(new boolean[]{true,false},flags);
 }
 @Test void confirmedAutomaticBeamIsReplayedOnLocalOwnersOtherGroup(){
  var f=new CoopD11AWWeaponsTest.Rig();f.beam=true;
  var g=api(WeaponGroupAPI.class,(m,a)->switch(m){case "isAutofiring"->true;case "getWeaponsCopy"->List.of(f.weapon);default->null;});
  var ship=api(ShipAPI.class,(m,a)->switch(m){case "getWeaponGroupsCopy"->List.of(g);case "getAllWeapons"->List.of(f.weapon);default->null;});
  var n=new CoopCombatNativeWeapons(f.engine,s->true,s->true,()->0);
  n.drive(ship,f.weapon,CoopD11AWWeaponsTest.state(true,10,0),true,true,1000);
  assertTrue(f.force);assertFalse(f.noFire);n.cleanup();
 }
 @Test void releasedSelectedGroupCannotReplayOldAuthorityFire(){
  var f=new CoopD11AWWeaponsTest.Rig();f.beam=true;
  var g=api(WeaponGroupAPI.class,(m,a)->switch(m){case "isAutofiring"->true;case "getWeaponsCopy"->List.of(f.weapon);default->null;});
  var ship=api(ShipAPI.class,(m,a)->switch(m){case "getSelectedGroupAPI"->g;case "getWeaponGroupsCopy"->List.of(g);case "getAllWeapons"->List.of(f.weapon);default->null;});
  var n=new CoopCombatNativeWeapons(f.engine,s->true,s->true,()->0);
  n.drive(ship,f.weapon,CoopD11AWWeaponsTest.state(true,10,0),true,true,1000);
  assertFalse(f.force);assertTrue(f.noFire);n.cleanup();
 }
 @Test void continuousBeamStopsOnMouseReleaseEvenIfNativeBurstFlagRemainsSet(){
  var f=new CoopD11AWWeaponsTest.Rig();f.beam=true;f.burst=true;long[] mask={1};
  var n=new CoopCombatNativeWeapons(f.engine,s->true,s->true,()->mask[0]);
  n.drive(f.ship,f.weapon,CoopD11AWWeaponsTest.state(true,10,0),true,true,1000);assertTrue(f.force);
  mask[0]=0;n.drive(f.ship,f.weapon,CoopD11AWWeaponsTest.state(true,10,0),true,true,1016);
  assertFalse(f.force);assertTrue(f.noFire);n.cleanup();
 }
 @Test void shortJitterRunsButMissingStreamHoldsUntilFreshData(){
  var h=new CoopCombatStreamHealth();assertFalse(h.update(true,true,1000,1000));
  assertFalse(h.update(true,true,1000,1600));assertTrue(h.update(true,true,1000,3000));
  assertTrue(h.update(true,true,1000,100000));assertFalse(h.update(true,true,100001,100001));
 }
 @Test void disconnectedSocketAndReturnTransitionHaveDistinctOutcomes(){
  var h=new CoopCombatStreamHealth();assertTrue(h.update(true,false,1000,1010));
  assertFalse(h.update(false,false,1000,1020));assertFalse(h.update(true,true,0,20000));
  assertTrue(h.update(true,true,0,22000));
 }
 @Test void expensiveAuthoritySamplingHasNoCatchupBurstAtHighRenderRates(){
  var c=new CoopCombatFrameCadence(1,33);int count=0;
  for(int t=0;t<1000;t++)if(c.due(t,false,false))count++;
  assertEquals(31,count);assertTrue(c.due(5000,false,false));assertFalse(c.due(5001,false,false));
 }
}
