package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.input.InputEventAPI;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopPilotHandoffTest {
    private static InputEventAPI edge(String name, boolean down, boolean consumed) {
        return api(InputEventAPI.class, (method, args) -> switch (method) {
            case "isControlDownEvent" -> down && name.equals(args[0]);
            case "isControlUpEvent" -> !down && name.equals(args[0]);
            case "isConsumed" -> consumed;
            default -> null;
        });
    }

    @ParameterizedTest
    @ValueSource(strings={"SHIP_ACCELERATE","SHIP_ACCELERATE_BACKWARDS","SHIP_DECELERATE",
        "SHIP_TURN_LEFT","SHIP_TURN_RIGHT","SHIP_STRAFE_KEY","SHIP_STRAFE_LEFT_NOTURN",
        "SHIP_STRAFE_RIGHT_NOTURN","SHIP_FIRE"})
    void consumedReleaseDuringAutomaticControlCannotMoveManualPilot(String name) {
        var ctrl = new CoopCombatPilotInputCollector();
        var idle = ctrl.state();
        ctrl.capture(List.of(edge(name, true, true)));
        assertEquals(idle, ctrl.state(), "consumed press stays blocked");
        ctrl.capture(List.of(edge(name, true, false)));
        assertNotEquals(idle, ctrl.state());
        ctrl.afterNativeUi(api(CombatEngineAPI.class, (m,a) -> "isUIAutopilotOn".equals(m) ? false : null));
        assertTrue(ctrl.autopilot());
        ctrl.capture(List.of(edge(name, false, true)));
        ctrl.afterNativeUi(api(CombatEngineAPI.class, (m,a) -> "isUIAutopilotOn".equals(m) ? true : null));
        assertFalse(ctrl.autopilot());
        assertEquals(idle, ctrl.state());
    }

    @ParameterizedTest
    @ValueSource(strings={"automatic","preAuto","lateReliable","earlyReliable","splitReliable","futureReliable","manual"})
    void manualResumeMustNotFireFromRetiredOrAutomaticInput(String cut) throws Exception {
        try (var r = new CoopCombatInputFlow306Test.Rig(2)) {
            var a = r.add(r.id("p0","m"));
            var b = r.add(r.id("p1","m"));
            r.frame(98);
            var authority = (CoopCombatAuthorityModel)CoopDelegatedBattleCoordinatorTest.get(r.bridge,"combatAuthorityModel");
            boolean reliable = cut.endsWith("Reliable");
            if (reliable) authority.reliableActions();
            boolean positive = Set.of("splitReliable","futureReliable","manual").contains(cut);
            var agent = r.input("p0","m",2,1).withAutopilot(true);
            var fire = new CoopCombatInputCommand("session","battle","p0",agent.peerSessionId(),
                    positive?3:cut.equals("automatic")?2:1,100,agent.controlledEntityId(),
                    -1,0,-1,1,-1,true,true,"").withAutopilot(cut.equals("automatic"));
            if (reliable && !cut.equals("lateReliable")) assertTrue(authority.submitReliableAction(fire,"p0",99).accepted());
            if (cut.equals("preAuto")) r.queue(fire,99);
            r.queue(cut.equals("automatic")?fire:agent,100);
            if(cut.equals("splitReliable")){r.frame(100);r.advance();assertEquals(1,a.nativeAdvances);}
            if (cut.equals("manual")) r.queue(fire,100);
            r.queue(r.input("p0","m",4,1),101);
            r.queue(r.input("p1","m",1,-1),101);
            r.frame(101);
            if (cut.equals("lateReliable")) {
                assertTrue(authority.submitReliableAction(fire,"p0",102).accepted());
                r.frame(102);
            }
            r.advance();
            assertEquals(cut.equals("splitReliable")?1:0,a.nativeAdvances);
            assertTrue(a.commands.contains(ShipCommand.ACCELERATE));
            assertTrue(b.commands.contains(ShipCommand.ACCELERATE_BACKWARDS));
            for(var edge:List.of(ShipCommand.FIRE,ShipCommand.VENT_FLUX,ShipCommand.USE_SYSTEM)){
                assertEquals(positive?1:0, Collections.frequency(a.commands,edge), edge.toString());
                assertFalse(b.commands.contains(edge));
            }
            a.commands.clear();
            r.frame(103);r.advance();
            assertFalse(a.commands.contains(ShipCommand.FIRE));
            assertFalse(a.commands.contains(ShipCommand.VENT_FLUX));
            assertFalse(a.commands.contains(ShipCommand.USE_SYSTEM));
        }
    }
}
