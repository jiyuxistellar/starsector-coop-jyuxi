package coop.compat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoopNexerelinApiSurfaceTest {
    @Test
    void probeIsSafeWhenOptionalNexClassesAreUnavailable() {
        ClassLoader noNex = new ClassLoader(null) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("exerelin.")) {
                    throw new ClassNotFoundException("Nexerelin intentionally hidden for test");
                }
                return super.loadClass(name, resolve);
            }
        };

        var surface = CoopNexerelinCompat.inspectNexApiSurface(noNex);
        assertFalse(surface.fleetInteractionDialog());
        assertFalse(surface.allianceManager());
        assertFalse(surface.allianceReadSurfaceReady());
        assertFalse(surface.diplomacyReadSurfaceReady());
        assertFalse(surface.strategicAi());
        assertFalse(surface.groundBattleIntel());
        assertFalse(surface.covertActionIntel());
        assertFalse(surface.covertActionIntelReadSurfaceReady());
        assertFalse(surface.invasionIntel());
        assertFalse(surface.nexRaidIntel());
        assertFalse(surface.operationIntelReadSurfaceReady());
        assertFalse(surface.groundBattleIntelReadSurfaceReady());
    }

    @Test
    void probeOnlyReportsSymbolsAndDoesNotCallDomainMutators() {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        var surface = CoopNexerelinCompat.inspectNexApiSurface(loader);
        boolean nexVisible;
        try {
            Class.forName(CoopNexerelinCompat.NEX_FLEET_DIALOG_CLASS, false, loader);
            nexVisible = true;
        } catch (ClassNotFoundException | LinkageError ex) {
            nexVisible = false;
        }
        assertEquals(nexVisible, surface.fleetInteractionDialog());
        if (nexVisible) {
            assertTrue(surface.allianceManager());
            assertTrue(surface.allianceReadSurfaceReady());
            assertTrue(surface.diplomacyManager());
            assertTrue(surface.diplomacyReadSurfaceReady());
            assertTrue(surface.strategicAi());
            assertTrue(surface.offensiveFleetIntel());
            assertTrue(surface.hostileActivityIntel());
            assertTrue(surface.groundBattleIntel());
            assertTrue(surface.invasionIntel());
            assertTrue(surface.nexRaidIntel());
            assertTrue(surface.operationIntelReadSurfaceReady());
            assertTrue(surface.groundBattleReadMethods(), surface.diagnostic());
            assertTrue(surface.groundBattleIntelReadSurfaceReady(), surface.diagnostic());
            assertTrue(surface.covertActionIntel(), surface.diagnostic());
            assertTrue(surface.covertActionReadMethods(), surface.diagnostic());
            assertTrue(surface.covertActionIntelReadSurfaceReady(), surface.diagnostic());
        }
    }
}
