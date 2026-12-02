package coop.compat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoopNexerelinCompatTest {
    @Test
    void identifiesNexFleetInteractionDialogWithoutLinkingNexClasses() {
        assertEquals(CoopNexerelinCompat.DialogKind.NEXERELIN_FLEET_INTERACTION,
                CoopNexerelinCompat.classifyDialogPluginName(
                        "exerelin.campaign.battle.NexFleetInteractionDialogPluginImpl"));
        assertEquals(CoopNexerelinCompat.DialogKind.NEXERELIN_FLEET_INTERACTION,
                CoopNexerelinCompat.classifyDialogPluginName(
                        "exerelin.campaign.battle.NexFleetInteractionDialogPluginImpl$Inner"));
    }

    @Test
    void classifiesOtherNexDialogsSeparatelyFromFleetInteraction() {
        assertEquals(CoopNexerelinCompat.DialogKind.NEXERELIN_OTHER,
                CoopNexerelinCompat.classifyDialogPluginName("exerelin.campaign.SomeOtherPlugin"));
        assertEquals(CoopNexerelinCompat.DialogKind.VANILLA_OR_OTHER,
                CoopNexerelinCompat.classifyDialogPluginName("com.fs.starfarer.api.impl.SomePlugin"));
        assertEquals(CoopNexerelinCompat.DialogKind.NONE,
                CoopNexerelinCompat.classifyDialogPluginName(null));
    }

    @Test
    void recognizesOnlyNativeInitialEngageChoices() {
        assertTrue(CoopNexerelinCompat.isPrimaryEngageOption(
                com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE));
        assertTrue(CoopNexerelinCompat.isPrimaryEngageOption(
                com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.FORCE_ENGAGE));
        assertFalse(CoopNexerelinCompat.isPrimaryEngageOption(
                com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.DISENGAGE));
        assertFalse(CoopNexerelinCompat.isPrimaryEngageOption("ENGAGE"));
        assertFalse(CoopNexerelinCompat.isPrimaryEngageOption(null));
    }


    @Test
    void recognizesOnlyExplicitNativeChoicesThatCanCancelAnUnstartedEncounter() {
        assertTrue(CoopNexerelinCompat.isPreBattleCancellationOption(
                com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.LEAVE));
        assertTrue(CoopNexerelinCompat.isPreBattleCancellationOption(
                com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.DISENGAGE));
        assertTrue(CoopNexerelinCompat.isPreBattleCancellationOption(
                com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.CLEAN_DISENGAGE));
        assertTrue(CoopNexerelinCompat.isPreBattleCancellationOption(
                com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.CONTINUE_LEAVE));
        assertFalse(CoopNexerelinCompat.isPreBattleCancellationOption(
                com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE));
        assertFalse(CoopNexerelinCompat.isPreBattleCancellationOption(
                com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.CONTINUE));
        assertFalse(CoopNexerelinCompat.isPreBattleCancellationOption("LEAVE"));
        assertFalse(CoopNexerelinCompat.isPreBattleCancellationOption(null));
    }

    @Test
    void operationReadSurfaceRequiresTheAuditedRaidStrengthGetter() {
        var surface = CoopNexerelinCompat.inspectNexApiSurface(
                Thread.currentThread().getContextClassLoader());
        // The optional mod may be absent from a developer's test classpath; when present, its
        // common OffensiveFleetIntel getter contract must include every method the capture invokes.
        if (surface.offensiveFleetIntel() && surface.invasionIntel() && surface.nexRaidIntel()) {
            assertTrue(surface.operationReadMethods(), surface.diagnostic());
            assertTrue(surface.operationIntelReadSurfaceReady(), surface.diagnostic());
        }
    }

    @Test
    void groundBattleReadSurfaceRequiresEveryUsedPublicGetterWhenNexerelinIsPresent() {
        var surface = CoopNexerelinCompat.inspectNexApiSurface(Thread.currentThread().getContextClassLoader());
        if (surface.groundBattleIntel()) {
            assertTrue(surface.groundBattleReadMethods(), surface.diagnostic());
            assertTrue(surface.groundBattleIntelReadSurfaceReady(), surface.diagnostic());
        }
    }

    @Test
    void missingDependenciesAreReportedOnlyWhenNexerelinIsEnabled() {
        var disabled = new CoopNexerelinCompat.RuntimeStatus(
                new CoopNexerelinCompat.ModPresence(false, "not-enabled"),
                new CoopNexerelinCompat.ModPresence(false, "not-enabled"),
                new CoopNexerelinCompat.ModPresence(false, "not-enabled"));
        assertTrue(disabled.dependenciesPresent());

        var incomplete = new CoopNexerelinCompat.RuntimeStatus(
                new CoopNexerelinCompat.ModPresence(true, "0.12.2d"),
                new CoopNexerelinCompat.ModPresence(true, "3.0.0"),
                new CoopNexerelinCompat.ModPresence(false, "not-enabled"));
        assertFalse(incomplete.dependenciesPresent());
        assertTrue(incomplete.diagnostic().contains("0.12.2d"));
        assertTrue(incomplete.diagnostic().contains("MagicLib=disabled"));

        var complete = new CoopNexerelinCompat.RuntimeStatus(
                new CoopNexerelinCompat.ModPresence(true, "0.12.2d"),
                new CoopNexerelinCompat.ModPresence(true, "3.0.0"),
                new CoopNexerelinCompat.ModPresence(true, "1.5.6"));
        assertTrue(complete.dependenciesPresent());
    }
}
