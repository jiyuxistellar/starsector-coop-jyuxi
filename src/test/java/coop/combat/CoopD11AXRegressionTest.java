package coop.combat;
import com.fs.starfarer.api.combat.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
class CoopD11AXRegressionTest {
 @Test void legacyPilotDoesNotSilentlyDisableOtherAutofireGroups(){
  boolean[] auto={true};
  var group=api(WeaponGroupAPI.class,(m,a)->switch(m){case "isAutofiring"->auto[0];case "toggleOff"->{auto[0]=false;yield null;}case "getWeaponsCopy"->List.of();default->null;});
  var ship=api(ShipAPI.class,(m,a)->switch(m){case "isAlive"->true;case "getWeaponGroupsCopy"->List.of(group);case "getAllWeapons"->List.of();default->null;});
  var ai=new CoopCombatPilotShipAI(ship,null);ai.setInput(CoopD11ASControlTest.input(1,0));ai.advance(.016f);assertTrue(auto[0]);
 }
 @Test void selectingAnEnemyRefreshesNativeTargetInformation(){
  int[] refresh={0};ShipAPI[] locked={null};
  var ui=api(CombatUIAPI.class,(m,a)->{if(m.equals("reFanOutShipInfo"))refresh[0]++;return null;});
  var enemy=api(ShipAPI.class,(m,a)->switch(m){case "isAlive"->true;case "getOwner"->1;case "getLocation"->new Vector2f(5,0);default->null;});
  var pilot=api(ShipAPI.class,(m,a)->switch(m){case "getOwner"->0;case "getMouseTarget"->new Vector2f(5,0);case "getShipTarget"->locked[0];case "setShipTarget"->{locked[0]=(ShipAPI)a[0];yield null;}default->null;});
  var engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "getShips"->List.of(pilot,enemy);case "getCombatUI"->ui;default->null;});
  assertSame(enemy,CoopCombatTargeting.select(engine,pilot));assertSame(enemy,locked[0]);assertEquals(1,refresh[0]);
 }
 @Test void remoteReplicaSuspendsTheNativeAutomaticTurretTurner(){
  var r=new CoopCombatEngineReplicaTest.Fixture();r.ships.add(r.ship);var replica=new CoopCombatEngineReplica(r.engine,"guest",x->{});replica.offer(CoopD11AERuntimeTest.frame(7,0),1000);replica.advance(1000);
  assertEquals(Boolean.TRUE,r.writes.get("setSuspendAutomaticTurning"));replica.cleanup();
 }
}
