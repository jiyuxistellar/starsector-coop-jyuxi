package coop.combat;
import com.fs.starfarer.api.combat.*;
import java.lang.reflect.Proxy;
import java.util.*;
import org.junit.jupiter.api.Test;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
/** API simulations of the native HUD inputs, not a Windows/OpenGL screenshot test. */
class CoopD11COHudTest {
 static class Rig {
  final CoopCombatEngineReplicaTest.Fixture base=new CoopCombatEngineReplicaTest.Fixture();
  float hullMax=1000,fluxMax=1000;
  final StatBonus hullBonus=new StatBonus();
  final MutableShipStatsAPI mutable=(MutableShipStatsAPI)Proxy.newProxyInstance(MutableShipStatsAPI.class.getClassLoader(),new Class[]{MutableShipStatsAPI.class},(p,m,a)->m.getName().equals("getHullBonus")?hullBonus:m.invoke(base.mutable,a));
  final FluxTrackerAPI flux=api(FluxTrackerAPI.class,(m,a)->{if(m.equals("getMaxFlux"))return fluxMax;if(m.startsWith("set"))base.writes.put(m,a[0]);return null;});
  final ShipAPI ship=(ShipAPI)Proxy.newProxyInstance(ShipAPI.class.getClassLoader(),new Class[]{ShipAPI.class},(p,m,a)->switch(m.getName()){
   case "getMutableStats"->mutable;case "getMaxHitpoints"->hullMax;case "getMaxFlux"->fluxMax;case "getFluxTracker"->flux;case "setMaxHitpoints"->null;
   default->m.invoke(base.ship,a);
  });
  final CombatEngineAPI engine=(CombatEngineAPI)Proxy.newProxyInstance(CombatEngineAPI.class.getClassLoader(),new Class[]{CombatEngineAPI.class},(p,m,a)->switch(m.getName()){
   case "getShips"->List.of(ship);case "isEntityInPlay"->a[0]==ship;default->m.invoke(base.engine,a);
  });
  CoopCombatEngineReplica replica(){return new CoopCombatEngineReplica(engine,"guest",r->fail());}
 }
 static CoopCombatAuthorityFrame frame(float hp,float flux,float hard,CoopCombatNativeRuntime.Limits limits){
  var old=CoopCombatEngineReplicaTest.frame();var d=old.shipStates().get(0);
  var detail=new CoopCombatAuthorityFrame.ShipState(d.entityId(),d.variantId(),hp,flux,hard,.7f,d.armorWidth(),d.armorHeight(),d.armor(),d.vents(),d.capacitors(),d.hullMods(),d.wings());
  return new CoopCombatAuthorityFrame(old.sessionId(),old.battleId(),old.authorityPlayerId(),old.authorityTick(),old.simulationMillis(),old.entities(),old.weapons(),List.of(),List.of(detail),List.of());
 }
 @Test void legacyAbsoluteValuesCannotStretchNativeHullAndFluxBars(){var r=new Rig();var p=r.replica();p.offer(frame(14000,9000,8000,null),1000);p.advance(1000);assertEquals(1000f,r.base.writes.get("setHitpoints"));assertEquals(1000f,r.base.writes.get("setCurrFlux"));assertEquals(1000f,r.base.writes.get("setHardFlux"));p.cleanup();}
 @Test void remoteLimitsAreMappedToActualNativeCapsWhileEngineCacheCatchesUp(){var r=new Rig();var p=r.replica();p.nativeStates(Map.of(CoopCombatEngineReplicaTest.frame().entities().get(0).entityId(),new CoopCombatNativeRuntime.State(0,false,"",0,0,0,0,0,List.of(),List.of(),CoopCombatNativeRuntime.NORMAL,CoopCombatNativeRuntime.NO_TARGET,new CoopCombatNativeRuntime.Limits(14000,18000),CoopCombatNativeRuntime.DETACHED)));p.offer(frame(7000,9000,4500,null),1000);p.advance(1000);assertEquals(500f,r.base.writes.get("setHitpoints"));assertEquals(500f,r.base.writes.get("setCurrFlux"));assertEquals(250f,r.base.writes.get("setHardFlux"));r.hullMax=14000;r.fluxMax=18000;p.advance(1016);assertEquals(7000f,r.base.writes.get("setHitpoints"));assertEquals(9000f,r.base.writes.get("setCurrFlux"));p.cleanup();}
 @Test void unchangedCapsDoNotReapplyOldFluxEveryRenderFrame(){var r=new Rig();var p=r.replica();p.offer(frame(123,400,200,null),1000);p.advance(1000);r.base.writes.put("setCurrFlux",399f);p.advance(1016);assertEquals(399f,r.base.writes.get("setCurrFlux"));p.cleanup();}
 @Test void zeroNativeCapacityCannotReceivePositiveFlux(){var r=new Rig();r.fluxMax=0;var p=r.replica();p.offer(frame(123,400,200,null),1000);p.advance(1000);assertEquals(0f,r.base.writes.get("setCurrFlux"));assertEquals(0f,r.base.writes.get("setHardFlux"));p.cleanup();}
 @Test void nativeWeaponsCannotReceiveMoreAmmoOrCooldownThanTheirOwnCapacity(){var f=new CoopD11AWWeaponsTest.Rig();var w=(WeaponAPI)Proxy.newProxyInstance(WeaponAPI.class.getClassLoader(),new Class[]{WeaponAPI.class},(p,m,a)->switch(m.getName()){case "getMaxAmmo"->10;case "getCooldown"->1f;default->m.invoke(f.weapon,a);});var n=f.registry();n.sync(f.ship,w,CoopD11AWWeaponsTest.state(false,1000,900000),1);assertEquals(10,f.ammo);assertEquals(1f,f.cooldown);n.cleanup();}

 @Test void systemAndPhaseCooldownsCannotOverflowTheirNativeBars(){
  var writes=new HashMap<String,Float>();var sys=api(ShipSystemAPI.class,(m,a)->switch(m){case "getId"->"test";case "getCooldown"->2f;case "setCooldownRemaining"->{writes.put("system",(float)a[0]);yield null;}default->null;});
  var phase=api(ShipSystemAPI.class,(m,a)->switch(m){case "getCooldown"->1f;case "setCooldownRemaining"->{writes.put("phase",(float)a[0]);yield null;}default->null;});
  var ship=api(ShipAPI.class,(m,a)->m.equals("getSystem")?sys:m.equals("getPhaseCloak")?phase:null);
  var state=new CoopCombatNativeRuntime.State(0,false,"test",9000,0,.5f,9000,0,List.of(),List.of());CoopCombatNativeRuntime.apply(ship,state);assertEquals(2f,writes.get("system"));assertEquals(1f,writes.get("phase"));
 }
}
