package coop.compat;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CoopNexerelinDomainRegistryTest {
    @Test
    void registryHasExactlyOneEntryForEveryNexDomain() {
        var all = CoopNexerelinDomainRegistry.all();
        assertEquals(CoopNexerelinDomainRegistry.Domain.values().length, all.size());
        Set<CoopNexerelinDomainRegistry.Domain> seen = new HashSet<>();
        for (var entry : all) {
            assertTrue(seen.add(entry.domain()), "duplicate domain " + entry.domain());
            assertFalse(entry.evidence().isBlank());
            assertFalse(entry.remainingWork().isBlank());
            assertNotNull(CoopNexerelinDomainRegistry.get(entry.domain()));
        }
    }

    @Test
    void summaryDoesNotOverstateNexerelinCompatibility() {
        var summary = CoopNexerelinDomainRegistry.summary();
        assertEquals(10, summary.total());
        assertEquals(7, summary.partialHooks());
        assertEquals(1, summary.genericOnly());
        assertEquals(0, summary.readOnlyMirror());
        assertEquals(0, summary.notAudited());
        assertEquals(2, summary.runtimeUnverified());
        assertTrue(summary.diagnostic().contains("no domain is certified fully Nexerelin-compatible"));
        var market=CoopNexerelinDomainRegistry.get(CoopNexerelinDomainRegistry.Domain.MARKET_ECONOMY_COLONIES);
        assertEquals(CoopNexerelinDomainRegistry.Coverage.PARTIAL_HOOKS,market.coverage());
        assertTrue(market.evidence().contains("Prism"));assertTrue(market.remainingWork().contains("resource pools"));
    }

    @Test
    void registryExposesSelectedOperationIntelScopeWithoutOverclaimingFullIntelSync() {
        var intel = CoopNexerelinDomainRegistry.get(CoopNexerelinDomainRegistry.Domain.INTEL_MISSIONS_EVENTS);
        var operations = CoopNexerelinDomainRegistry.get(CoopNexerelinDomainRegistry.Domain.HOSTILE_OPERATIONS);
        assertEquals(CoopNexerelinDomainRegistry.Coverage.PARTIAL_HOOKS, intel.coverage());
        assertTrue(intel.evidence().contains("InvasionIntel"));
        assertTrue(intel.remainingWork().contains("reward"));
        assertEquals(CoopNexerelinDomainRegistry.Coverage.PARTIAL_HOOKS, operations.coverage());
        assertTrue(operations.evidence().contains("NexRaidIntel"));
        assertTrue(operations.evidence().contains("GroundBattleIntel"));
        assertTrue(operations.evidence().contains("CovertActionIntel"));
        assertTrue(operations.remainingWork().contains("per-unit movement/combat"));
        assertTrue(operations.remainingWork().contains("covert operations"));
    }

    @Test
    void registryExposesKnownPartialFleetAndDiplomacyBoundaries() {
        var fleet = CoopNexerelinDomainRegistry.get(
                CoopNexerelinDomainRegistry.Domain.FLEET_INTERACTION);
        assertEquals(CoopNexerelinDomainRegistry.Coverage.PARTIAL_HOOKS, fleet.coverage());
        assertEquals(CoopNexerelinDomainRegistry.AuthorityBoundary.HOST_ARBITRATED, fleet.authority());
        assertTrue(fleet.remainingWork().contains("reinforcement"));

        var diplomacy = CoopNexerelinDomainRegistry.get(
                CoopNexerelinDomainRegistry.Domain.DIPLOMACY_ALLIANCES_WAR);
        assertEquals(CoopNexerelinDomainRegistry.Coverage.PARTIAL_HOOKS, diplomacy.coverage());
        assertTrue(diplomacy.evidence().contains("freshness"));
        assertTrue(diplomacy.remainingWork().contains("war weariness"));
    }
}
