package coop.combat;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DWBeamTest {
 @Test void remoteContinuousBeamBridgesOneNegativeSampleButStopsWithinOneHundredMillis(){
  var f=new CoopD11AWWeaponsTest.Rig();f.local=false;f.beam=true;var n=f.registry();
  assertTrue(n.drive(f.ship,f.weapon,CoopD11AWWeaponsTest.state(true,10,0),true,false,1000));
  assertTrue(n.drive(f.ship,f.weapon,CoopD11AWWeaponsTest.state(false,10,0),true,false,1050));assertTrue(f.force);
  assertFalse(n.drive(f.ship,f.weapon,CoopD11AWWeaponsTest.state(false,10,0),true,false,1101));assertFalse(f.force);
 }
 @Test void localReleaseStaleOrDisabledNeverUsesTheRemoteGrace(){
  var f=new CoopD11AWWeaponsTest.Rig();f.beam=true;var n=f.registry();n.drive(f.ship,f.weapon,CoopD11AWWeaponsTest.state(true,10,0),true,false,1000);f.mask=0;assertFalse(n.drive(f.ship,f.weapon,CoopD11AWWeaponsTest.state(true,10,0),true,false,1010));
  f.local=false;n.drive(f.ship,f.weapon,CoopD11AWWeaponsTest.state(true,10,0),true,false,1020);assertFalse(n.drive(f.ship,f.weapon,CoopD11AWWeaponsTest.state(true,10,0),false,false,1030));f.disabled=true;assertFalse(n.drive(f.ship,f.weapon,CoopD11AWWeaponsTest.state(true,10,0),true,false,1040));
 }
 @Test void continuousBeamDoesNotResetOrExtendItsNativeCooldownEveryRenderFrame(){
  var f=new CoopD11AWWeaponsTest.Rig();f.local=false;f.beam=true;f.cooldown=.4f;var n=f.registry();n.sync(f.ship,f.weapon,CoopD11AWWeaponsTest.state(false,10,1500),1);
  for(int i=0;i<100;i++)n.drive(f.ship,f.weapon,CoopD11AWWeaponsTest.state(true,10,0),true,false,1000+i*10);
  assertEquals(.4f,f.cooldown);
 }
 @Test void burstBeamDoesNotUseContinuousBeamGrace(){
  var f=new CoopD11AWWeaponsTest.Rig();f.local=false;f.beam=true;var original=f.weapon;
  var weapon=(com.fs.starfarer.api.combat.WeaponAPI)java.lang.reflect.Proxy.newProxyInstance(original.getClass().getClassLoader(),new Class[]{com.fs.starfarer.api.combat.WeaponAPI.class},(p,m,a)->m.getName().equals("isBurstBeam")?true:m.invoke(original,a));
  var n=f.registry();assertTrue(n.drive(f.ship,weapon,CoopD11AWWeaponsTest.state(true,10,0),true,false,1000));assertFalse(n.drive(f.ship,weapon,CoopD11AWWeaponsTest.state(false,10,0),true,false,1010));
 }

}
