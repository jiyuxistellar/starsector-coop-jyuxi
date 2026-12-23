package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.compat.CoopNexPublicAccess;
import exerelin.campaign.intel.groundbattle.GroundBattleIntel;
import exerelin.campaign.intel.groundbattle.GroundBattleSide;
import exerelin.campaign.intel.groundbattle.GroundUnit;
import exerelin.campaign.intel.groundbattle.GroundUnitDef;
import exerelin.campaign.intel.groundbattle.plugins.EWAbilityPlugin;
import exerelin.campaign.intel.groundbattle.plugins.IgnisPluviaAbilityPlugin;
import exerelin.campaign.intel.invasion.InvasionIntel;
import org.junit.jupiter.api.Test;

import static coop.career.NexGroundFormation.*;
import static org.junit.jupiter.api.Assertions.*;

class NexGroundFormationTest {
    @Test
    void nativeDDeploymentAndSupportSignaturesAreActuallyCallable() throws Exception {
        assertTrue(CoopNexPublicAccess.has(NexOwnedGroundUnit.class, true, "create", GroundBattleIntel.class,
                String.class, FactionAPI.class, boolean.class, int.class, CampaignFleetAPI.class, String.class, String.class));
        assertTrue(CoopNexPublicAccess.has(GroundBattleIntel.class, false, "getCustomData"));
        assertTrue(CoopNexPublicAccess.has(GroundUnit.class, false, "getEquipmentMap"));
        assertTrue(CoopNexPublicAccess.has(GroundUnitDef.class, true, "getUnitDef", String.class));
        assertTrue(CoopNexPublicAccess.has(NexOwnedGroundUnit.class, true, "formation", Object.class, Object.class,
                String.class, String.class, int.class));
        assertTrue(CoopNexPublicAccess.has(NexOwnedGroundUnit.class, true, "applyFormation", Object.class, Object.class,
                String.class, String.class, int.class, String.class, Layout.class));
        assertTrue(CoopNexPublicAccess.has(GroundBattleSide.class, false, "getAbilityById", String.class));
        assertTrue(CoopNexPublicAccess.has(EWAbilityPlugin.class, false, "getSupplyCost"));
        assertTrue(CoopNexPublicAccess.has(IgnisPluviaAbilityPlugin.class, false, "getOlympi", CampaignFleetAPI.class));
        assertTrue(CoopNexPublicAccess.has(IgnisPluviaAbilityPlugin.class, false, "haveEnoughCR", FleetMemberAPI.class));
        assertTrue(CoopNexPublicAccess.has(IgnisPluviaAbilityPlugin.class, false, "isValidOlympusConfig", FleetMemberAPI.class));
        assertEquals(InvasionIntel.MAX_MARINES_TOTAL, CoopNexPublicAccess.staticField(InvasionIntel.class, "MAX_MARINES_TOTAL"));
    }

    @Test
    void splitAndMergeNeverGenerateEquipmentOrReplaceExistingLosses() {
        var live = new Stock(69, 13);
        var funded = new Stock(80, 20);
        var split = plan(SPLIT, live, null, 5, 20, 5, 1);
        assertNotNull(split);
        assertEquals(new Stock(34, 6), split.first());
        assertEquals(new Stock(35, 7), split.second());
        var newCap = funded.minus(split.second());
        assertEquals(funded, newCap.plus(split.second()));
        assertEquals(new Stock(11, 7), newCap.minus(split.first()));
        var merge = plan(MERGE, split.first(), split.second(), 5, 20, 5, 1);
        assertEquals(live, merge.first());
        assertNull(merge.second());
        assertNull(plan(SPLIT, live, null, 7, 20, 5, 1));
        assertNull(plan(MERGE, live, new Stock(100, 12), 5, 20, 5, 1));
    }

    @Test
    void rebalancingCarriesOriginalLossLimitsWithTheSameTwoOrders() {
        var first = new Stock(32, 4);
        var second = new Stock(59, 11);
        var originalA = new Stock(45, 6);
        var originalB = new Stock(70, 14);
        var result = plan(REBALANCE, first, second, 2, 20, 5, 1);
        assertNotNull(result);
        var capA = revisedLimit(originalA, first, result.first());
        var capB = revisedLimit(originalB, second, result.second());
        assertEquals(first.plus(second), result.first().plus(result.second()));
        assertEquals(originalA.plus(originalB), capA.plus(capB));
        assertEquals(originalA.minus(first), capA.minus(result.first()));
        assertEquals(originalB.minus(second), capB.minus(result.second()));
        assertNull(plan(REBALANCE, result.first(), result.second(), 2, 20, 5, 1));
        assertThrows(IllegalArgumentException.class, () -> revisedLimit(new Stock(30, 3), first, result.first()));
    }

    @Test
    void exactTransfersMoveOnlyTheChosenPersonnelAndWeapons() {
        var first = new Stock(72, 13);
        var second = new Stock(38, 7);
        var selected = plan(TRANSFER + 3, first, second, 5, 15, 5, 1);
        assertNotNull(selected);
        assertEquals(new Stock(57, 10), selected.first());
        assertEquals(new Stock(53, 10), selected.second());
        assertEquals(first.plus(second), selected.first().plus(selected.second()));
        assertNull(plan(TRANSFER + 9, first, second, 5, 15, 5, 1));
        assertNull(plan(TRANSFER + 0, first, second, 5, 15, 5, 1));
        assertEquals(new Layout(new Stock(37, 0), new Stock(51, 0)),
                plan(TRANSFER + 13, new Stock(50, 0), new Stock(38, 0), 25, 75, 1, 0));
    }
}
