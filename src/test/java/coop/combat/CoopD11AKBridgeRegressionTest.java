package coop.combat;
import com.fs.starfarer.api.combat.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11AKBridgeRegressionTest {
 @Test void systemAndVentArrivingBeforeMovementInOneFrameStillReachRealPilotOnce()throws Exception{
  try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
   String battle=r.invite();r.active(battle);var bridge=CoopDelegatedBattleCoordinatorTest.bridge(r.a,r.now);String entity=new CoopBattleEntityId(r.b.id(),"member").wireKey();
   var commands=new ArrayList<ShipCommand>();ShipAIPlugin[] ai={null};var at=new Vector2f();var velocity=new Vector2f();
   var ship=api(ShipAPI.class,(m,a)->switch(m){case "isAlive"->true;case "getLocation"->at;case "getVelocity"->velocity;case "getFleetMemberId"->"member";case "getShipAI"->ai[0];case "setShipAI"->{ai[0]=(ShipAIPlugin)a[0];yield null;}case "giveCommand"->{commands.add((ShipCommand)a[0]);yield null;}case "getWeaponGroupsCopy"->List.of();default->null;});
   var engine=api(CombatEngineAPI.class,(m,a)->m.equals("getShips")?List.of(ship):m.equals("isEntityInPlay")?Boolean.TRUE:(Object)null);
   bridge.setCombatEntityMapper(s->entity);((Set<String>)CoopDelegatedBattleCoordinatorTest.get(bridge,"deployedRemoteEntityIds")).add(entity);
   var drive=CoopBattleBridge.class.getDeclaredMethod("applyQueuedCombatInputs",CombatEngineAPI.class,long.class,String.class);drive.setAccessible(true);drive.invoke(bridge,engine,1L,battle);
   var event=new CoopCombatInputCommand(r.h.session.sessionId(),battle,r.b.id(),r.b.session.peerSessionId(),1,1,entity,0,0,0,0,-1,true,true,"");
   var movement=new CoopCombatInputCommand(r.h.session.sessionId(),battle,r.b.id(),r.b.session.peerSessionId(),2,2,entity,1,0,0,0,-1,false,false,"");
   bridge.enqueueCombatInput(r.b.id(),event,10);bridge.enqueueCombatInput(r.b.id(),movement,11);drive.invoke(bridge,engine,20L,battle);assertNotNull(ai[0]);ai[0].advance(.016f);ai[0].advance(.016f);
   assertEquals(1,Collections.frequency(commands,ShipCommand.USE_SYSTEM));assertEquals(1,Collections.frequency(commands,ShipCommand.VENT_FLUX));assertTrue(commands.contains(ShipCommand.ACCELERATE));
   bridge.enqueueCombatInput(r.b.id(),event,21);drive.invoke(bridge,engine,22L,battle);ai[0].advance(.016f);assertEquals(1,Collections.frequency(commands,ShipCommand.USE_SYSTEM));
  }
 }
 @Test void firstCommittedFrameKeepsAlreadyAuthenticatedInputs()throws Exception{
  try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
   String battle=r.invite();r.active(battle);var bridge=CoopDelegatedBattleCoordinatorTest.bridge(r.a,r.now);String entity=new CoopBattleEntityId(r.b.id(),"member").wireKey();
   var commands=new ArrayList<ShipCommand>();ShipAIPlugin[] ai={null};var at=new Vector2f();var velocity=new Vector2f();
   var ship=api(ShipAPI.class,(m,a)->switch(m){case "isAlive"->true;case "getLocation"->at;case "getVelocity"->velocity;case "getFleetMemberId"->"member";case "getShipAI"->ai[0];case "setShipAI"->{ai[0]=(ShipAIPlugin)a[0];yield null;}case "giveCommand"->{commands.add((ShipCommand)a[0]);yield null;}case "getWeaponGroupsCopy"->List.of();default->null;});
   var engine=api(CombatEngineAPI.class,(m,a)->m.equals("getShips")?List.of(ship):m.equals("isEntityInPlay")?Boolean.TRUE:(Object)null);
   bridge.setCombatEntityMapper(s->entity);((Set<String>)CoopDelegatedBattleCoordinatorTest.get(bridge,"deployedRemoteEntityIds")).add(entity);
   var drive=CoopBattleBridge.class.getDeclaredMethod("applyQueuedCombatInputs",CombatEngineAPI.class,long.class,String.class);drive.setAccessible(true);
   var event=new CoopCombatInputCommand(r.h.session.sessionId(),battle,r.b.id(),r.b.session.peerSessionId(),1,1,entity,0,0,0,0,-1,true,true,"");
   var movement=new CoopCombatInputCommand(r.h.session.sessionId(),battle,r.b.id(),r.b.session.peerSessionId(),2,2,entity,1,0,0,0,-1,false,false,"");
   bridge.enqueueCombatInput(r.b.id(),event,10);bridge.enqueueCombatInput(r.b.id(),movement,11);drive.invoke(bridge,engine,20L,battle);assertNotNull(ai[0]);ai[0].advance(.016f);ai[0].advance(.016f);
   assertEquals(1,Collections.frequency(commands,ShipCommand.USE_SYSTEM));assertEquals(1,Collections.frequency(commands,ShipCommand.VENT_FLUX));assertTrue(commands.contains(ShipCommand.ACCELERATE));
   bridge.enqueueCombatInput(r.b.id(),event,21);drive.invoke(bridge,engine,22L,battle);ai[0].advance(.016f);assertEquals(1,Collections.frequency(commands,ShipCommand.USE_SYSTEM));
  }
 }
}
