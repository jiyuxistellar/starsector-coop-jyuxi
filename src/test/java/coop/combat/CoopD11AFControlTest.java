package coop.combat;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.input.InputEventAPI;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.lwjgl.util.vector.Vector2f;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
class CoopD11AFControlTest {
 @Test void explicitAutopilotRoundTripsAndAdvancesHostAi(){var n=new AtomicInteger();var ship=api(ShipAPI.class,(m,a)->m.equals("isAlive")?true:null);var ai=api(ShipAIPlugin.class,(m,a)->{if(m.equals("advance"))n.incrementAndGet();return null;});var pilot=new CoopCombatPilotShipAI(ship,ai);var cmd=new CoopCombatInputCommand("s","b","guest",1,1,"e",0,0,0,0,-1,false,false,"").withAutopilot(true);assertTrue(CoopCombatInputCommand.decodeBody(cmd.encodeBody()).autopilot());pilot.setInput(cmd);pilot.advance(.1f);assertEquals(1,n.get());pilot.setInput(cmd.withAutopilot(false));pilot.advance(.1f);assertEquals(1,n.get());}
 @Test void consumedMouseReleaseCannotLatchFire(){var collector=new CoopCombatPilotInputCollector();collector.capture(List.of(api(InputEventAPI.class,(m,a)->m.equals("isLMBDownEvent")?true:null)));assertNotEquals(0,collector.state().weaponGroupMask());collector.capture(List.of(api(InputEventAPI.class,(m,a)->m.equals("isLMBUpEvent")||m.equals("isConsumed")?true:null)));assertEquals(0,collector.state().weaponGroupMask());}
 @Test void pendingNativeDeploymentsReserveDistinctSlotsBeforeGetShipsUpdates(){var engine=api(CombatEngineAPI.class,(m,a)->m.equals("getMapWidth")||m.equals("getMapHeight")?10000f:m.equals("getShips")?List.of():null);var reserved=new ArrayList<CoopCombatSpawnPlacement.Reserved>();var a=CoopCombatSpawnPlacement.find(engine,new Vector2f(),300,reserved);assertNotNull(a);reserved.add(new CoopCombatSpawnPlacement.Reserved(a,300));var b=CoopCombatSpawnPlacement.find(engine,new Vector2f(),300,reserved);assertNotNull(b);assertTrue(Vector2f.sub(a,b,null).length()>=750);}
 @Test void aLiveShipCanDisappearAndReturnWithoutReceivingAPermanentTombstone(){var f=new CoopCombatRemovalJournalTest.Fixture();var first=f.frame(1);f.ships.clear();assertTrue(f.frame(2).removals().isEmpty());f.ships.add(f.ship);var returned=f.frame(3);assertTrue(returned.removals().isEmpty());assertEquals(first.entities().get(0).entityId(),returned.entities().get(0).entityId());}
 @Test void knownStockSystemPresentationFollowsAuthorityStateOnlyOnNewTicks(){var states=new ArrayList<Object>();var system=api(ShipSystemAPI.class,(m,a)->{if(m.equals("getId"))return "damper";if(m.equals("forceState"))states.add(a[0]);return null;});var ship=api(ShipAPI.class,(m,a)->m.equals("getSystem")?system:null);var v=new CoopCombatShipVisuals();var detail=CoopD11YVisualStateTest.withVisual(CoopCombatEngineReplicaTest.frame().shipStates().get(0),false);v.apply(ship,detail,true);assertEquals(List.of(ShipSystemAPI.SystemState.ACTIVE),states);v.apply(ship,detail,false);assertEquals(1,states.size());v.cleanup();assertEquals(ShipSystemAPI.SystemState.IDLE,states.get(1));}
 @Test void nativeCommandTransferToOwnedReplicaIsNotPulledBackToOriginalFlagship() throws Exception {
  var original=api(ShipAPI.class,(m,a)->m.equals("getFleetMemberId")?"a":m.equals("isAlive")?true:null);
  var transferred=api(ShipAPI.class,(m,a)->m.equals("isAlive")?true:null);
  var current=new ShipAPI[]{original};var engine=api(CombatEngineAPI.class,(m,a)->{if(m.equals("getPlayerShip"))return current[0];if(m.equals("setPlayerShipExternal"))current[0]=(ShipAPI)a[0];return null;});
  var replica=new CoopCombatEngineReplica(engine,"host",r->{});var bind=CoopCombatEngineReplica.class.getDeclaredMethod("bind",String.class,ShipAPI.class);bind.setAccessible(true);
  var state=CoopCombatEngineReplicaTest.frame().entities().get(0);bind.invoke(replica,state.entityId(),original);bind.invoke(replica,new CoopBattleEntityId("host","fleet-member:b").wireKey(),transferred);
  current[0]=transferred;var control=CoopCombatEngineReplica.class.getDeclaredMethod("bindPlayerShip",ShipAPI.class,CoopCombatAuthorityFrame.EntityState.class);control.setAccessible(true);control.invoke(replica,original,state);assertSame(transferred,current[0]);
 }
}
