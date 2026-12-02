package coop.combat;
import com.fs.starfarer.api.combat.*;
import org.junit.jupiter.api.Test;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopD11AWWeaponsTest.state;
import static org.junit.jupiter.api.Assertions.*;
/** Deterministic API simulation, not a Windows rendering or gameplay test. */
class CoopD11BDWeaponsTest {
 @Test void remotePacketsCannotRefillTheSameRoundEverySnapshot(){
  var r=new CoopD11AWWeaponsTest.Rig();r.local=false;var n=r.registry();
  n.sync(r.ship,r.weapon,state(true,10,0),1);r.ammo=9;
  for(int i=2;i<=20;i++)n.sync(r.ship,r.weapon,state(true,10,0),i);
  assertEquals(9,r.ammo);n.sync(r.ship,r.weapon,state(false,9,1000),21);assertEquals(9,r.ammo);
  n.sync(r.ship,r.weapon,state(false,10,0),22);assertEquals(10,r.ammo);
 }
 @Test void coolingRemoteWeaponKeepsAuthorityCooldownAndDoesNotRewindOnDuplicateTick(){
  var r=new CoopD11AWWeaponsTest.Rig();r.local=false;var n=r.registry();
  // A real cooling projectile has a positive spec delay. The old zero-total mock
  // hid the native setter's division by zero.
  var weapon=(WeaponAPI)java.lang.reflect.Proxy.newProxyInstance(WeaponAPI.class.getClassLoader(),new Class[]{WeaponAPI.class},(p,m,args)->m.getName().equals("getCooldown")?5f:m.invoke(r.weapon,args));
  n.sync(r.ship,weapon,state(false,10,3000),1);assertEquals(3,r.cooldown);
  r.cooldown=2.5f;n.sync(r.ship,weapon,state(false,10,3000),1);assertEquals(2.5f,r.cooldown);
  n.sync(r.ship,weapon,state(false,10,0),2);assertEquals(2.5f,r.cooldown);
 }
 @Test void burstBeamCooldownIsNotErasedEveryVisualFrame(){
  var r=new CoopD11AWWeaponsTest.Rig();r.local=false;float[] cooldown={3};
  var weapon=api(WeaponAPI.class,(m,a)->switch(m){case "isBeam","isBurstBeam"->true;
   case "setRemainingCooldownTo"->{cooldown[0]=(float)a[0];yield null;}default->null;});
  var n=r.registry();for(int i=0;i<120;i++)n.drive(r.ship,weapon,state(true,-1,3000),true,true,1000+i*16);
  assertEquals(3,cooldown[0]);
 }
 @Test void emptyMagazineRemainsEmptyUnderBurstArrivalAndFiringLatch(){
  var r=new CoopD11AWWeaponsTest.Rig();r.local=false;r.ammo=0;var n=r.registry();
  for(int i=0;i<120;i++){n.drive(r.ship,r.weapon,state(true,0,0),true,false,1000+i*16);r.stepWeapon();}
  assertEquals(0,r.ammo);assertEquals(0,r.nativeSpawns);
 }
}
