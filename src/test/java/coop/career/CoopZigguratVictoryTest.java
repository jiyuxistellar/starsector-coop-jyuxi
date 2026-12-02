package coop.career;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoopZigguratVictoryTest {
    @Test
    void requiresTheCommittedInitiatorAndExactFlagshipCasualtyInTheDefeatedTarget() {
        Map<String, Object> save = new HashMap<>();
        CoopEncounterRounds.seal(save, "first", "", "A", "A", Set.of("A", "B"), Set.of("target"));
        CoopEncounterRounds.confirmDefeat(save, "first", "A", "target", 10L);
        assertNull(CoopZigguratVictory.provenOwner(save, "first", "target", "flagship"));

        CoopEncounterRounds.seal(save, "second", "", "A", "A", Set.of("A", "B"), Set.of("target"));
        CoopEncounterRounds.confirmCasualties(save, "second", "A", "target", 20L, Set.of("flagship"));
        assertNull(CoopZigguratVictory.provenOwner(save, "second", "target", "flagship"));
        CoopEncounterRounds.confirmDefeat(save, "second", "A", "target", 20L);
        assertNull(CoopZigguratVictory.provenOwner(save, "second", "another-target", "flagship"));
        assertNull(CoopZigguratVictory.provenOwner(save, "second", "target", "wrong-member"));
        assertEquals("A", CoopZigguratVictory.provenOwner(save, "second", "target", "flagship"));
        assertEquals("A", CoopZigguratVictory.provenOwner(new HashMap<>(save), "second", "target", "flagship"));
    }

    @Test
    void leavesHostAuthorityAndSoloScenesOnTheirExistingNativeCallbacks() {
        Map<String, Object> save = new HashMap<>();
        CoopEncounterRounds.seal(save, "host-battle", "", "A", "H", Set.of("H", "A"), Set.of("target"));
        CoopEncounterRounds.confirmDefeat(save, "host-battle", "H", "target", 30L);
        CoopEncounterRounds.confirmCasualties(save, "host-battle", "H", "target", 30L, Set.of("flagship"));
        assertNull(CoopZigguratVictory.provenOwner(save, "host-battle", "target", "flagship"));
        assertNull(CoopZigguratVictory.provenOwner(save, "native-solo", "target", "flagship"));
    }
}
