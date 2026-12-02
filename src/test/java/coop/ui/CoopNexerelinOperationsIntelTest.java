package coop.ui;

import coop.compat.CoopNexerelinOperationFixtures;
import coop.compat.CoopNexerelinOperationSnapshot;
import coop.compat.CoopNexerelinGroundBattleFixtures;
import coop.compat.CoopNexerelinGroundBattleSnapshot;
import coop.compat.CoopNexerelinCovertActionFixtures;
import coop.compat.CoopNexerelinCovertActionSnapshot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoopNexerelinOperationsIntelTest {
    @AfterEach
    void clearStaticSupplier() { CoopNexerelinOperationsIntel.clearSource(); }

    @Test
    void pageIsHiddenUntilAReadableSnapshotExists() {
        var page = new CoopNexerelinOperationsIntel();
        assertTrue(page.isHidden());
        assertEquals("联机军事行动", page.getName());
        CoopNexerelinOperationsIntel.setSource(() -> null);
        assertTrue(page.isHidden());
    }

    @Test
    void pageCanShowGroundBattleSnapshotEvenIfOffensiveIntelSnapshotIsUnavailable() {
        CoopNexerelinOperationsIntel.setGroundBattleSource(() ->
                new CoopNexerelinGroundBattleSnapshot(88,
                        java.util.List.of(CoopNexerelinGroundBattleFixtures.battle(
                                "NEXGB-1", CoopNexerelinGroundBattleSnapshot.Status.ACTIVE))));
        var page = new CoopNexerelinOperationsIntel();
        assertFalse(page.isHidden());
        var facts = page.intelFacts();
        assertEquals(true, facts.get("installed"));
        assertEquals(true, facts.get("freshSnapshot"));
        assertEquals(88L, facts.get("groundBattleAuthorityTick"));
        assertEquals(1, facts.get("groundBattleCount"));
        @SuppressWarnings("unchecked")
        var battles = (java.util.List<java.util.Map<String, Object>>) facts.get("groundBattles");
        assertEquals("苍蓝港", battles.get(0).get("marketName"));
        assertEquals(5, battles.get(0).get("attackerUnitCount"));
        assertEquals(true, battles.get(0).get("resolving"));
    }

    @Test
    void pageCanShowCovertActionSnapshotWhenOtherNexSnapshotsAreUnavailable() {
        CoopNexerelinOperationsIntel.setCovertActionSource(() -> CoopNexerelinCovertActionFixtures.sample(91));
        var page = new CoopNexerelinOperationsIntel();
        assertFalse(page.isHidden());
        var facts = page.intelFacts();
        assertEquals(true, facts.get("installed"));
        assertEquals(true, facts.get("freshSnapshot"));
        assertEquals(91L, facts.get("covertActionAuthorityTick"));
        assertEquals(2, facts.get("covertActionCount"));
        @SuppressWarnings("unchecked")
        var actions = (java.util.List<java.util.Map<String, Object>>) facts.get("covertActions");
        assertEquals("sabotage_industry", actions.get(0).get("definitionId"));
        assertEquals("IN_PROGRESS", actions.get(0).get("actionStatus"));
        CoopNexerelinOperationsIntel.clearSource();
        assertTrue(page.isHidden());
    }

    @Test
    void exposesOnlyTheSnapshotFactsAndMarksThePageAsReadOnly() {
        var snapshot = CoopNexerelinOperationFixtures.sample(12);
        CoopNexerelinOperationsIntel.setSource(() -> snapshot);
        var page = new CoopNexerelinOperationsIntel();
        assertFalse(page.isHidden());
        var facts = page.intelFacts();
        assertEquals(true, facts.get("installed"));
        assertEquals(true, facts.get("freshSnapshot"));
        assertEquals(12L, facts.get("authorityTick"));
        assertEquals(3, facts.get("operationCount"));
        assertEquals(1L, facts.get("invasions"));
        assertEquals(1L, facts.get("raids"));
        assertEquals(1L, facts.get("offensiveFleets"));
        // The UI is a static snapshot reader: setting/clearing the source never invokes a campaign mutator.
        CoopNexerelinOperationsIntel.clearSource();
        assertTrue(page.isHidden());
    }
}
