package coop.career;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class NexSalvationOutcomesTest {
    @Test void onlyTheOriginalPlanetAndSettledFlagshipCasualtyCloseTheAssignedBattle() {
        for (var actor : List.of("A", "B", "C")) {
            var targets = new HashMap<String,String>();
            assertTrue(NexSalvationOutcomes.reservePlanet(targets, "native-planet", "original"));
            assertTrue(NexSalvationOutcomes.reservePlanet(targets, "native-planet", "original"));
            assertFalse(NexSalvationOutcomes.reservePlanet(targets, "native-planet", "another"));
            assertTrue(NexSalvationOutcomes.reservePlanet(targets, "another-planet", "another"));
            var save = new HashMap<String,Object>();
            CoopEncounterRounds.seal(save, "round", "", actor, "H", Set.of("H", actor), Set.of("original-fleet"));
            assertNull(CoopEncounterRounds.confirmCasualties(save, "round", actor, "original-fleet", 12, Set.of("original-flagship")));
            assertNotNull(CoopEncounterRounds.confirmCasualties(save, "round", "H", "original-fleet", 12, Set.of("original-flagship")));
            assertFalse(NexSalvationOutcomes.provenCasualty(save, "original-fleet", "original-flagship", 8, actor));
            CoopEncounterRounds.settleCasualtyReturn(save, "round", "H", "original-fleet");
            assertTrue(NexSalvationOutcomes.provenCasualty(save, "original-fleet", "original-flagship", 8, actor));
            assertFalse(NexSalvationOutcomes.provenCasualty(save, "original-fleet", "later-flagship", 8, actor));
            assertFalse(NexSalvationOutcomes.provenCasualty(save, "original-fleet", "original-flagship", 13, actor));
            var other = actor.equals("A") ? "B" : "A";
            assertFalse(NexSalvationOutcomes.provenCasualty(save, "original-fleet", "original-flagship", 8, other));
        }
    }
}
