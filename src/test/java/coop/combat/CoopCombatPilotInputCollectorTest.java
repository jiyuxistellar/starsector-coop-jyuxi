package coop.combat;

import com.fs.starfarer.api.input.InputEventAPI;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CoopCombatPilotInputCollectorTest {
    @Test void shiftSteersToCursorWhileADBecomeStrafeAndReleaseRestoresManualTurn() {
        var collector=new CoopCombatPilotInputCollector();
        collector.capture(List.of(event(Set.of("SHIP_STRAFE_KEY","SHIP_TURN_LEFT"),Set.of(),Set.of())));
        assertTrue(collector.state().turnToCursor());assertEquals(-1,collector.state().strafe());assertEquals(0,collector.state().turn());
        collector.capture(List.of(event(Set.of(),Set.of("SHIP_STRAFE_KEY"),Set.of())));
        assertFalse(collector.state().turnToCursor());assertEquals(-1,collector.state().turn());
        collector.reset();assertFalse(collector.state().turnToCursor());
    }

    @Test
    void holdsMovementAndFireControlsUntilTheirReleaseEvents() {
        CoopCombatPilotInputCollector collector = new CoopCombatPilotInputCollector();
        collector.capture(List.of(event(Set.of("SHIP_ACCELERATE", "SHIP_TURN_LEFT", "SHIP_FIRE", "SHIP_SHIELDS"),
                Set.of(), Set.of("SHIP_SELECT_GROUP_3"))));
        var held = collector.state();
        assertEquals(1f, held.throttle());
        assertEquals(-1f, held.turn());
        assertEquals(1L << 2, held.weaponGroupMask());
        assertEquals(-1, held.shieldCommand(), "unverified shield-toggle semantics must not be guessed");

        collector.capture(List.of(event(Set.of(), Set.of("SHIP_ACCELERATE", "SHIP_TURN_LEFT", "SHIP_FIRE", "SHIP_SHIELDS"), Set.of())));
        var released = collector.state();
        assertEquals(0f, released.throttle());
        assertEquals(0f, released.turn());
        assertEquals(0L, released.weaponGroupMask());
        assertEquals(-1, released.shieldCommand());
    }

    @Test
    void transientActionsAreConsumedOnceAndResetClearsHeldState() {
        CoopCombatPilotInputCollector collector = new CoopCombatPilotInputCollector();
        collector.capture(List.of(event(Set.of("SHIP_ACCELERATE"), Set.of(),
                Set.of("SHIP_VENT_FLUX", "SHIP_USE_SYSTEM"))));
        var first = collector.snapshotAndClearTransientRequests();
        assertTrue(first.ventRequested());
        assertTrue(first.systemActivationRequested());
        var second = collector.snapshotAndClearTransientRequests();
        assertFalse(second.ventRequested());
        assertFalse(second.systemActivationRequested());
        assertEquals(1f, second.throttle());
        collector.reset();
        assertEquals(0f, collector.state().throttle());
    }

    private static InputEventAPI event(Set<String> downs, Set<String> ups, Set<String> activated) {
        return (InputEventAPI) Proxy.newProxyInstance(InputEventAPI.class.getClassLoader(),
                new Class<?>[]{InputEventAPI.class}, (proxy, method, args) -> {
                    String name = method.getName();
                    if (name.equals("isConsumed")) return false;
                    if (name.equals("isControlDownEvent")) return downs.contains(args[0]) || activated.contains(args[0]);
                    if (name.equals("isControlUpEvent")) return ups.contains(args[0]);
                    if (name.equals("isControlActivated")) return activated.contains(args[0]);
                    if (name.equals("toString")) return "TestInputEvent";
                    Class<?> type = method.getReturnType();
                    if (type == boolean.class) return false;
                    if (type == int.class) return 0;
                    if (type == long.class) return 0L;
                    if (type == float.class) return 0f;
                    if (type == double.class) return 0d;
                    if (type == char.class) return '\0';
                    return null;
                });
    }
}
