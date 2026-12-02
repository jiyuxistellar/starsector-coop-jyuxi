package coop.combat;
import com.fs.starfarer.api.combat.*;
import java.lang.reflect.Proxy;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
/** Engine API simulation, not Windows gameplay. */
class CoopD11BARegressionTest {
 @Test void remoteWeaponsKeepFiringWhenLocalDeploymentUiBlocksInput(){
  var f=new CoopD11AWWeaponsTest.Rig();var old=CoopD11AWWeaponsTest.ownedShip();
  var remote=new CoopCombatAuthorityFrame.EntityState(old.entityId(),"host",old.kind(),old.side(),old.specId(),old.displayName(),0,0,0,0,0,0,1,0,0,true);
  var engine=(CombatEngineAPI)Proxy.newProxyInstance(CombatEngineAPI.class.getClassLoader(),new Class[]{CombatEngineAPI.class},(p,m,a)->m.getName().equals("getPlayerShip")?null:m.invoke(f.engine,a));
  var replica=new CoopCombatEngineReplica(engine,"guest",x->{});replica.offer(CoopD11UNativePresentationTest.frame(1,List.of(remote),List.of(CoopD11AWWeaponsTest.state(true,10,0)),List.of(),List.of()),1000);replica.localPilotReady(false,false);replica.advance(1000);CoopCombat280EffectsTest.nativeStep(f,.016f);assertTrue(f.force,"local UI must not gate remote native fire");replica.cleanup();
 }
 @Test void staleLocalStateMustNotTakeOverNativeTurretAngle(){
  var f=new CoopD11AVRuntimeTest.Rig();int[] angleWrites={0};
  var weapon=(WeaponAPI)Proxy.newProxyInstance(WeaponAPI.class.getClassLoader(),new Class[]{WeaponAPI.class},(p,m,a)->{if(m.getName().equals("setCurrAngle"))angleWrites[0]++;return m.invoke(f.f.weapon,a);});
  var ship=(ShipAPI)Proxy.newProxyInstance(ShipAPI.class.getClassLoader(),new Class[]{ShipAPI.class},(p,m,a)->m.getName().equals("getAllWeapons")?List.of(weapon):m.invoke(f.ship,a));
  var engine=(CombatEngineAPI)Proxy.newProxyInstance(CombatEngineAPI.class.getClassLoader(),new Class[]{CombatEngineAPI.class},(p,m,a)->switch(m.getName()){case "getShips"->List.of(ship);case "getPlayerShip"->ship;case "isEntityInPlay"->a[0]==ship;default->m.invoke(f.engine,a);});
  var replica=new CoopCombatEngineReplica(engine,"host",x->{});replica.offer(CoopD11AERuntimeTest.frame(7,0),1000);replica.advance(1000);angleWrites[0]=0;replica.advance(1400);assertEquals(0,angleWrites[0],"a packet-age gate must not switch turret ownership");replica.cleanup();
 }
 @Test void activelyFiringBurstBeamMustNotLoseItsFiringBit(){
  var spec=api(com.fs.starfarer.api.loading.WeaponSpecAPI.class,(m,a)->m.equals("getBurstSize")?3:null);
  var weapon=api(WeaponAPI.class,(m,a)->switch(m){case "getSpec"->spec;case "isBeam","isFiring"->true;case "isInBurst"->false;default->null;});
  assertTrue(CoopCombatWeaponBits.active(weapon));
 }
}
