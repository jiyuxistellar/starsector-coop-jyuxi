package coop.combat;

import com.fs.starfarer.api.combat.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;

/** Regressions first exercised against the unchanged delivered 0.1.57 source. */
class CoopD11YRegressionTest {
 @Test void shiftCursorIntentSurvivesWireAndTurnsAuthorityShipTowardCursor(){
  var input=new CoopCombatInputCommand("s","b","g",1,1,"entity",0,0,0,0,-1,false,false,"").withAim(new Vector2f(0,100));
  String v5=input.withTurnToCursor(true).encodeBody();
  var commands=new ArrayList<ShipCommand>();
  ShipAPI ship=api(ShipAPI.class,(m,a)->switch(m){case "isAlive"->true;case "getLocation","getMouseTarget"->new Vector2f();case "giveCommand"->{commands.add((ShipCommand)a[0]);yield null;}default->null;});
  var pilot=new CoopCombatPilotShipAI(ship,null);pilot.setInput(CoopCombatInputCommand.decodeBody(v5));pilot.advance(.016f);
  assertTrue(commands.contains(ShipCommand.TURN_LEFT),"positive Y cursor should turn CCW from facing zero");
 }
 @Test void destroyedEntityRetiresFromCombatButLeavesVisibleInertHulk(){
  var f=new CoopCombatEngineReplicaTest.Fixture();f.ships.add(f.ship);var replica=new CoopCombatEngineReplica(f.engine,"guest",r->{});
  replica.remove(f.ship,true);
  assertTrue(f.ships.contains(f.ship),"a death tombstone must not erase the visible wreck");
  assertFalse(replica.present(f.ship),"the wreck must no longer count as a live combat entity");
  assertEquals(true,f.writes.get("setHulk"));
 }
 @Test void captureCarriesPhaseOpacityAndSystemPresentationInsteadOfOnlyBaseAlpha(){
  ShipSystemAPI system=api(ShipSystemAPI.class,(m,a)->switch(m){case "getId"->"phasecloak";case "getState"->ShipSystemAPI.SystemState.ACTIVE;case "getEffectLevel"->.8f;default->null;});
  ShipHullSpecAPI hull=api(ShipHullSpecAPI.class,(m,a)->m.equals("getHullId")?"shade":null);
  ShipAPI ship=api(ShipAPI.class,(m,a)->switch(m){case "getId","getFleetMemberId"->"phase-member";case "getHullSpec"->hull;case "getLocation","getVelocity"->new Vector2f();case "getSystem","getPhaseCloak"->system;case "isAlive","isPhased"->true;case "getAlphaMult","getExtraAlphaMult2"->1f;case "getExtraAlphaMult"->.37f;default->null;});
  CombatEngineAPI engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "getShips"->List.of(ship);case "getPlayerShip"->ship;default->null;});
  String wire=new CoopCombatAuthorityCapture().capture(engine,"s","b","host",1,x->null).encodeBody();
  assertTrue(wire.contains("phasecloak"),"snapshot must identify the active system");
  assertTrue(wire.contains("0.37"),"native extra alpha is separate from base alpha");
 }
}
