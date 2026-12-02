package coop.combat;
import org.junit.jupiter.api.Test;
import static coop.combat.CoopD11AWWeaponsTest.state;
import static org.junit.jupiter.api.Assertions.*;
/** Weapon API timeline simulation, not Windows rendered acceptance. */
class CoopD11CVWeaponsTest {
 @Test void decreasingDelayedCooldownDoesNotRepeatedlyResetNativeTracker(){
  var f=new CoopD11CRWeaponsTest.Rig();var n=f.registry();f.cooldown=.1f;
  n.sync(f.ship,f.tracked,state(false,10,400),1);assertEquals(1,f.writes);
  for(int t=2;t<20;t++){f.cooldown=.01f;n.sync(f.ship,f.tracked,state(false,10,400-t*10),t);}
  assertEquals(1,f.writes);
 }
 @Test void heldLocalFireNeverRewritesItsNativeCycle(){
  var f=new CoopD11CRWeaponsTest.Rig();f.cooldown=.01f;var n=f.registry();
  for(int t=1;t<20;t++)n.sync(f.ship,f.tracked,state(true,10,400),t);
  assertEquals(0,f.writes);
 }
 @Test void newIdleCycleMayStillCorrectCooldownOnce(){
  var f=new CoopD11CRWeaponsTest.Rig();var n=f.registry();f.cooldown=.1f;
  n.sync(f.ship,f.tracked,state(false,10,400),1);f.cooldown=.01f;
  n.sync(f.ship,f.tracked,state(false,10,0),2);n.sync(f.ship,f.tracked,state(false,10,400),3);
  assertEquals(2,f.writes);
 }
 @Test void remoteReleaseLetsAuthorizedBurstCompleteWithoutStartingANewBurst(){
  var f=new CoopD11AWWeaponsTest.Rig();f.local=false;var n=f.registry();
  n.drive(f.ship,f.weapon,state(true,10,0),true,false,1);assertTrue(f.force);
  f.burst=true;n.drive(f.ship,f.weapon,state(false,10,100),true,false,2);
  assertFalse(f.noFire);assertFalse(f.force);
  f.burst=false;n.drive(f.ship,f.weapon,state(false,10,100),true,false,3);assertTrue(f.noFire);
 }
 @Test void staleOrDisabledRemoteCannotKeepBurstFiring(){
  var f=new CoopD11AWWeaponsTest.Rig();f.local=false;var n=f.registry();
  n.drive(f.ship,f.weapon,state(true,10,0),true,false,1);f.burst=true;
  n.drive(f.ship,f.weapon,state(false,10,100),false,false,1000);assertTrue(f.noFire);assertFalse(f.force);
 }
}
