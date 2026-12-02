package coop.compat;

import com.fs.starfarer.api.campaign.FactionAPI;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Modifier;

import static org.junit.jupiter.api.Assertions.*;

class CoopNexerelinDiplomacyCaptureTest {
    @Test
    void failsClosedWithoutLiveSector() {
        assertThrows(IllegalArgumentException.class,
                () -> new CoopNexerelinDiplomacyCapture().capture(null, 1, getClass().getClassLoader()));
    }

    @Test
    void auditedNexerelinJarExposesOnlyTheExpectedReadApiForThisPhase() throws Exception {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        Class<?> allianceManager;
        Class<?> diplomacyManager;
        try {
            allianceManager = Class.forName("exerelin.campaign.AllianceManager", false, loader);
            diplomacyManager = Class.forName("exerelin.campaign.DiplomacyManager", false, loader);
        } catch (ClassNotFoundException | LinkageError absent) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "Nexerelin is not on this test classpath");
            return;
        }
        assertTrue(Modifier.isStatic(allianceManager.getMethod("getAllianceList").getModifiers()));
        assertTrue(Modifier.isStatic(diplomacyManager.getMethod("getWarWeariness", String.class).getModifiers()));
        assertTrue(Modifier.isStatic(diplomacyManager.getMethod("getBadboy", FactionAPI.class).getModifiers()));
        Class<?> alliance = Class.forName("exerelin.campaign.alliances.Alliance", false, loader);
        assertTrue(Modifier.isPublic(alliance.getField("uuId").getModifiers()));
        assertNotNull(alliance.getMethod("getMembersSorted"));
        assertNotNull(alliance.getMethod("getAlignment"));
        assertNotNull(alliance.getMethod("getName"));
    }
}
