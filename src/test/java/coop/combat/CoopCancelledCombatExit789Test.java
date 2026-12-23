package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.input.InputEventAPI;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.input.Keyboard.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;

class CoopCancelledCombatExit789Test {
    @Test void packagedRequestAvoidsMethodsForbiddenToCampaignScripts() throws Exception {
        try(var stream=CoopCancelledCombatExit.class.getResourceAsStream("CoopCancelledCombatExit.class")) {
            var bytes=new String(stream.readAllBytes(),java.nio.charset.StandardCharsets.ISO_8859_1);
            for(String disallowed:java.util.List.of("java/lang/reflect/","setAccessible","getDeclaredField","getDeclaredMethod","com/fs/starfarer/combat/CombatState"))
                assertFalse(bytes.contains(disallowed),disallowed);
        }
        assertFalse(new CoopCancelledCombatExit().request(null));
    }

    @Test void onlyNativeCancelAndCompletedReturnAreGranted() {
        for(int bits=0; bits<16;bits++) {
            boolean panel=(bits&1)!=0,over=(bits&2)!=0,dialog=(bits&4)!=0,command=(bits&8)!=0;
            for(int key:new int[]{KEY_TAB,KEY_ESCAPE,KEY_SPACE,KEY_RETURN,KEY_D,KEY_1,KEY_Q}) {
                boolean allowed=CoopCancelledCombatExit.returnKey(panel,over,dialog,command,key);
                assertEquals((panel||command) && key==KEY_ESCAPE
                        || (!panel&&!command&&!dialog&&over&&key==KEY_TAB),allowed);
            }
        }
        var exit=new CoopCancelledCombatExit();
        assertFalse(exit.permits(null,KEY_ESCAPE));
        var foreign=api(CombatEngineAPI.class,(m,a)->null);
        assertFalse(exit.request(foreign));
        assertFalse(exit.permits(foreign, KEY_TAB));
    }
}
