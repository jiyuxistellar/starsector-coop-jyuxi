package coop.combat;

import com.fs.starfarer.api.combat.ShipAIConfig;
import com.fs.starfarer.api.combat.ShipAIPlugin;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipCommand;
import com.fs.starfarer.api.combat.ShipwideAIFlags;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CoopCombatPilotShipAITest {
    @Test
    void appliesPilotCommandsOnlyInsideAiAdvanceAndDelegatesWhenInputExpires() {
        List<String> commands = new ArrayList<>();
        int[] fallbackAdvances = {0};
        ShipAIPlugin fallback = (ShipAIPlugin) Proxy.newProxyInstance(ShipAIPlugin.class.getClassLoader(),
                new Class<?>[]{ShipAIPlugin.class}, (proxy, method, args) -> {
                    if (method.getName().equals("advance")) { fallbackAdvances[0]++; return null; }
                    if (method.getName().equals("getAIFlags")) return new ShipwideAIFlags();
                    if (method.getName().equals("getConfig")) return new ShipAIConfig();
                    if (method.getName().equals("needsRefit")) return false;
                    if (method.getReturnType() == boolean.class) return false;
                    if (method.getReturnType() == float.class) return 0f;
                    return null;
                });
        ShipAPI ship = (ShipAPI) Proxy.newProxyInstance(ShipAPI.class.getClassLoader(),
                new Class<?>[]{ShipAPI.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "isAlive" -> { return true; }
                        case "isHulk" -> { return false; }
                        case "giveCommand" -> { assertNotNull(args[1], "commands must carry a point; FIRE is deferred by native WeaponGroup"); commands.add(args[0] + ":" + args[2]); return null; }
                        case "setShipAI" -> { return null; }
                        default -> {
                            if (method.getReturnType() == boolean.class) return false;
                            if (method.getReturnType() == int.class) return 0;
                            if (method.getReturnType() == float.class) return 0f;
                            return null;
                        }
                    }
                });
        CoopCombatPilotShipAI adapter = new CoopCombatPilotShipAI(ship, fallback);
        adapter.setInput(new CoopCombatInputCommand("s", "b", "guest", 1, 1, "entity",
                1f, -1f, .5f, 1, -1, true, true, ""));
        adapter.advance(.016f);
        assertTrue(commands.contains(ShipCommand.ACCELERATE + ":0"));
        assertTrue(commands.contains(ShipCommand.STRAFE_LEFT + ":0"));
        assertTrue(commands.contains(ShipCommand.TURN_RIGHT + ":0"));
        assertTrue(commands.contains(ShipCommand.FIRE + ":0"));
        assertTrue(commands.contains(ShipCommand.VENT_FLUX + ":0"));
        assertTrue(commands.contains(ShipCommand.USE_SYSTEM + ":0"));
        int firstCount = commands.size();
        adapter.advance(.016f);
        assertFalse(commands.subList(firstCount, commands.size()).contains(ShipCommand.VENT_FLUX + ":0"));
        assertFalse(commands.subList(firstCount, commands.size()).contains(ShipCommand.USE_SYSTEM + ":0"));
        assertEquals(0, fallbackAdvances[0]);

        int beforeNeutral = commands.size();
        adapter.setInput(null);
        adapter.advance(.016f);
        assertEquals(0, fallbackAdvances[0]);
        assertEquals(beforeNeutral, commands.size(), "stale input must produce neutral control, not hand back to AI");
    }
}
