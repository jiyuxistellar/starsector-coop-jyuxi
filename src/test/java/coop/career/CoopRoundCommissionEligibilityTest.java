package coop.career;

import coop.compat.CoopNexCommandLedger;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CoopRoundCommissionEligibilityTest {
    @Test void canonicalVictoryKeepsTheOriginalContractAcrossSameTimestampResignationAndSigning() {
        var save = new LinkedHashMap<String, Object>();
        var contracts = CareerBoard.table(save, "commissions");
        contracts.put("A", contract("navy-a", "navy", 10));
        contracts.put("C", contract("world-c", "league", 2));
        CoopEncounterRounds.seal(save, "round", "", "A", "H", Set.of("H", "A", "B"), Set.of("target"));
        assertNull(CoopEncounterRounds.confirmCasualties(save, "round", "A", "target", 20, Set.of("enemy")));
        assertNull(CoopRoundCommissionEligibility.atVictory(save, "round", "target"));
        assertNotNull(CoopEncounterRounds.confirmCasualties(save, "round", "H", "target", 20, Set.of("enemy")));
        assertNull(CoopRoundCommissionEligibility.atVictory(save, "round", "other-target"));
        assertEquals(Set.of("A"), CoopRoundCommissionEligibility.atVictory(save, "round", "target").contracts().keySet());

        var history = CareerBoard.table(save, "commissionHistory");
        history.put("navy-a", archive("navy-a", "A", "navy", 10, 20));
        contracts.put("A", contract("new-a", "league", 20));
        contracts.put("B", contract("new-b", "navy", 20));
        assertNotNull(CoopEncounterRounds.confirmCasualties(save, "round", "H", "target", 45, Set.of("replay")));
        var reloaded = new LinkedHashMap<>(save);
        var victory = CoopRoundCommissionEligibility.atVictory(reloaded, "round", "target");
        assertEquals(20L, victory.timestamp());
        assertEquals("H", victory.authority());
        assertEquals("navy-a", victory.contracts().get("A").id());
        assertEquals("navy", victory.contracts().get("A").faction());
        assertFalse(victory.contracts().containsKey("B"));
        assertFalse(victory.contracts().containsKey("C"));
        assertEquals("navy-a", CoopRoundCommissionEligibility.activeAt(reloaded, "A", 19).id());
        assertEquals("new-a", CoopRoundCommissionEligibility.activeAt(reloaded, "A", 20).id());
        assertNull(CoopRoundCommissionEligibility.activeAt(reloaded, "B", 19));
    }

    @Test void readOnlyLookupLeavesAnUnownedLegacyArchiveUnassigned() {
        var save = new LinkedHashMap<String, Object>();
        assertNull(CoopRoundCommissionEligibility.activeAt(save, "A", 4));
        assertNull(CoopRoundCommissionEligibility.atVictory(save, "f", "x"));
        assertTrue(save.isEmpty());
        CareerBoard.table(save, "commissionHistory").put("unowned", CoopNexCommandLedger.json(
                Map.of("id", "unowned", "faction", "navy", "started", 2, "ended", 8)));
        assertNull(CoopRoundCommissionEligibility.activeAt(save, "A", 4));
        assertNull(CoopRoundCommissionEligibility.activeAt(save, "B", 4));
    }

    private static String contract(String id, String faction, long started) {
        return CoopNexCommandLedger.json(Map.of("id", id, "faction", faction, "started", started));
    }

    private static String archive(String id, String player, String faction, long started, long ended) {
        return CoopNexCommandLedger.json(Map.of("id", id, "player", player, "faction", faction,
                "started", started, "ended", ended));
    }
}
