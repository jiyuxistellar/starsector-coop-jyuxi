package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.input.InputEventAPI;
import coop.net.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;

class CoopD11ALControlRegressionTest {
    static InputEventAPI key(String name){return api(InputEventAPI.class,(m,a)->m.equals("isControlDownEvent")&&name.equals(a[0])?true:null);}
    static void drive(CoopBattleBridge b,CombatEngineAPI e)throws Exception{var m=CoopBattleBridge.class.getDeclaredMethod("driveCombatPause",CombatEngineAPI.class);m.setAccessible(true);m.invoke(b,e);}
    @Test void nativeManualUiFlagCannotTurnRemoteManualInputIntoAutopilot()throws Exception{
        var r=new CoopD11AJFirstPacketRegressionTest.Rig();
        var ship=api(ShipAPI.class,(m,a)->switch(m){case "isAlive"->true;case "getFleetMemberId"->"ship";case "getWeaponGroupsCopy"->List.of();default->null;});
        try(var deployment=new CoopD11CJReservedFlagshipTest.NativePilot(ship,true)){
        var engine=deployment.engine;
        CoopCombatPause280Test.resumed(r.bridge);
        r.bridge.captureCombatInputEvents(engine,List.of(CoopD11AJFirstPacketRegressionTest.moveAndFire()));
        var send=CoopBattleBridge.class.getDeclaredMethod("sendLocalCombatInput",CombatEngineAPI.class,long.class,String.class);send.setAccessible(true);send.invoke(r.bridge,engine,100L,r.transition.battleId());
        var input=CoopCombatInputCommand.decodeBody(CoopMessages.parseDatagram(r.net.packets.get(0)).sections().get(0).body());assertFalse(input.autopilot());
        var commands=new ArrayList<ShipCommand>();var realShip=api(ShipAPI.class,(m,a)->{if(m.equals("isAlive"))return true;if(m.equals("getWeaponGroupsCopy"))return List.of();if(m.equals("giveCommand"))commands.add((ShipCommand)a[0]);return null;});
        var pilot=new CoopCombatPilotShipAI(realShip,null);pilot.setInput(input);pilot.advance(.016f);assertTrue(commands.contains(ShipCommand.ACCELERATE));assertTrue(commands.contains(ShipCommand.FIRE));
        }
    }
    @Test void explicitNativeUKeyTogglesOnlyTheOwnersAutopilot(){var c=new CoopCombatPilotInputCollector();assertFalse(c.autopilot());c.capture(List.of(key("C2_TOGGLE_AUTOPILOT")));assertTrue(c.autopilot());c.capture(List.of(key("SHIP_ACCELERATE")));assertTrue(c.autopilot());c.capture(List.of(key("C2_TOGGLE_AUTOPILOT")));assertFalse(c.autopilot());}
    @Test void uiControlReleasePreservesExplicitAutopilotButNewBattleResetsIt(){var c=new CoopCombatPilotInputCollector();c.capture(List.of(key("C2_TOGGLE_AUTOPILOT"),key("SHIP_ACCELERATE")));c.releaseControls();assertTrue(c.autopilot());assertEquals(0,c.state().throttle());c.reset();assertFalse(c.autopilot());}
    @Test void consumedUKeyDoesNotToggleAutopilot(){var c=new CoopCombatPilotInputCollector();c.capture(List.of(api(InputEventAPI.class,(m,a)->m.equals("isConsumed")||m.equals("isControlDownEvent")?true:null)));assertFalse(c.autopilot());}
    @Test void reinforcementsSpawnBeyondLowerEdgeWithSeparateReservedSlots(){var engine=api(CombatEngineAPI.class,(m,a)->m.equals("getMapWidth")||m.equals("getMapHeight")?10000f:m.equals("getShips")?List.of():null);var reserved=new ArrayList<CoopCombatSpawnPlacement.Reserved>();var a=CoopCombatSpawnPlacement.entry(engine,300,reserved);assertNotNull(a);assertTrue(a.y<-5300);reserved.add(new CoopCombatSpawnPlacement.Reserved(a,300));var b=CoopCombatSpawnPlacement.entry(engine,300,reserved);assertNotNull(b);assertTrue(Vector2f.sub(a,b,null).length()>=750);assertTrue(Math.abs(b.x)<4600);}
    @Test void occupiedEntrySlotIsSkippedAndTinyMapCannotOverlap(){var ship=api(ShipAPI.class,(m,a)->m.equals("getLocation")?new Vector2f(0,-5500):m.equals("getCollisionRadius")?300f:null);var engine=api(CombatEngineAPI.class,(m,a)->m.equals("getMapWidth")||m.equals("getMapHeight")?10000f:m.equals("getShips")?List.of(ship):m.equals("isEntityInPlay")?Boolean.TRUE:null);var at=CoopCombatSpawnPlacement.entry(engine,300,List.of());assertNotNull(at);assertTrue(Vector2f.sub(at,ship.getLocation(),null).length()>=750);var tiny=api(CombatEngineAPI.class,(m,a)->m.equals("getMapWidth")?500f:null);assertNull(CoopCombatSpawnPlacement.entry(tiny,300,List.of()));}
    @Test void authorityOrdersConcurrentPauseTogglesAndDeduplicatesRetries(){var p=new CoopCombatPauseState();assertTrue(p.toggle("a",1));assertTrue(p.paused());assertFalse(p.toggle("a",1));assertFalse(p.toggle("a",0));assertTrue(p.paused());assertTrue(p.toggle("b",1));assertFalse(p.paused());assertEquals(2,p.revision());}
    @Test void delayedPauseStateCannotUndoNewerResume(){var p=new CoopCombatPauseState();assertTrue(p.accept(2,false));assertFalse(p.accept(1,true));assertFalse(p.accept(2,true));assertFalse(p.paused());}
    @Test void authorityPauseAppliesAndNativeDialogsKeepTheirOwnPause()throws Exception{
        var r=new CoopD11AJFirstPacketRegressionTest.Rig();boolean[] paused={true},dialog={false};var e=api(CombatEngineAPI.class,(m,a)->{if(m.equals("isInCampaign"))return true;if(m.equals("isPaused"))return paused[0];if(m.equals("isUIShowingDialog"))return dialog[0];if(m.equals("setPaused"))paused[0]=(boolean)a[0];return null;});
        CoopCombatPause280Test.hello(r.bridge,"epoch",true);r.bridge.handle(CoopCombatPause280Test.state(r.bridge,"epoch",1,true));drive(r.bridge,e);assertTrue(paused[0]);
        r.bridge.handle(CoopCombatPause280Test.state(r.bridge,"epoch",2,false));drive(r.bridge,e);assertFalse(paused[0]);
        dialog[0]=true;paused[0]=true;drive(r.bridge,e);assertTrue(paused[0]);
    }
    @Test void forgedAndWrongBattlePauseStateAreRejected()throws Exception{var r=new CoopD11AJFirstPacketRegressionTest.Rig();r.bridge.handle(CoopMessages.combatPause("session",2,1,r.transition.battleId(),true,true,1).withSenderId("intruder"));r.bridge.handle(CoopMessages.combatPause("session",3,1,"other",true,true,2).withSenderId("host"));assertFalse(((CoopCombatPauseState)get(r.bridge,"combatPause")).paused());}
    @Test void nativeConsumedPauseIsReleasedWhenPreCoreIsSkipped()throws Exception{
        var r=new CoopD11AJFirstPacketRegressionTest.Rig();boolean[] paused={true};var e=api(CombatEngineAPI.class,(m,a)->{if(m.equals("isInCampaign"))return true;if(m.equals("isPaused"))return paused[0];if(m.equals("setPaused"))paused[0]=(boolean)a[0];return null;});
        CoopCombatPause280Test.resumed(r.bridge);r.bridge.captureCombatInputEvents(e,List.of(api(InputEventAPI.class,(m,a)->m.equals("isConsumed")?true:null)));assertFalse(paused[0]);
    }
    @Test void spaceIsConsumedWithoutChangingTheSharedBattle()throws Exception{var r=new CoopD11AJFirstPacketRegressionTest.Rig();boolean[] consumed={false};var key=api(InputEventAPI.class,(m,a)->{if(m.equals("isControlDownEvent"))return "GENERAL_PAUSE".equals(a[0]);if(m.equals("isConsumed"))return consumed[0];if(m.equals("consume"))consumed[0]=true;return null;});r.bridge.captureCombatInputEvents(api(CombatEngineAPI.class,(m,a)->m.equals("isInCampaign")?true:null),List.of(key));assertTrue(consumed[0]);assertFalse(((CoopCombatPauseState)get(r.bridge,"combatPause")).paused(),"replica waits for authority state");}
    @Test void delegatedPauseRelaysOnlyBetweenParticipantsAndRejectsForgedState(){try(var r=new Rig()){String battle=r.invite();r.active(battle);r.h.net.wire.clear();var toggle=CoopMessages.combatPause(r.h.session.sessionId(),11,1,battle,false,false,0).withSenderId(r.b.id());assertThrows(IllegalArgumentException.class,()->r.h.co.relayControl(toggle));assertTrue(r.h.net.wire.isEmpty());r.h.net.wire.clear();assertThrows(IllegalArgumentException.class,()->r.h.co.relayControl(CoopMessages.combatPause(r.h.session.sessionId(),12,1,battle,true,true,1).withSenderId(r.b.id())));assertTrue(r.h.net.wire.isEmpty());assertTrue(r.h.co.relayControl(CoopMessages.combatPause(r.h.session.sessionId(),13,1,battle,true,1,"epoch",r.b.id(),r.b.session.peerSessionId()).withSenderId(r.a.id())));assertEquals(Set.of(r.b.id()),r.h.net.wire.stream().map(Wire::to).collect(java.util.stream.Collectors.toSet()));}}
}
