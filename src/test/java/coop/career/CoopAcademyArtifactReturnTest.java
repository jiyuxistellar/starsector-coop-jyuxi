package coop.career;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopAcademyArtifactHeldElsewhere;
import coop.campaign.CoopStoryChainGate;
import coop.career.fixtures.CareerEngineFixture;
import coop.seed.CoopSeedSync;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoopAcademyArtifactReturnTest {
    private final SectorAPI previousSector = Global.getSector();
    private com.fs.starfarer.api.FactoryAPI previousFactory;
    private final Map<String, Object> save = new HashMap<>();
    private SectorAPI sector;
    private GADerelictArtifact artifact;
    private final CoopAcademyArtifactHeldElsewhere guard = new CoopAcademyArtifactHeldElsewhere();

    @BeforeEach
    void bindGameState() {
        previousFactory = Global.getFactory();
        Global.setFactory(CareerEngineFixture.factory());
        sector = CareerEngineFixture.sector(save, new ArrayList<>());
        Global.setSector(sector);
        artifact = new GADerelictArtifact();
        sector.getMemoryWithoutUpdate().set("$gaDA_ref", artifact);
        save.put(NativeCareerMissions.REFERENCES, Map.of("m", artifact));
    }

    @AfterEach
    void restoreGameState() {
        Global.setSector(previousSector);
        Global.setFactory(previousFactory);
    }

    @Test
    void unrelatedLocalHostCannotUseTheGreetingAfterTransferToAnotherPlayer() {
        save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
        var custody = new ResearchCustody(save);
        custody.observe("m", "RETURN_TO_ACADEMY", true, true, "H");
        assertFalse(blocks());
        var offline = custody.presence("m", false, 10);
        assertTrue(custody.take("m", offline.version(), "B", 15, 5));
        assertTrue(blocks());
        assertTrue(blocks());
        assertTrue(custody.deliverable(custody.get("m"), "B"));
        custody.delivered("m");
        assertTrue(blocks());
    }

    @Test
    void guestCopyCannotUseTheNativeGreetingEvenWithStaleOrAbsentCustody() {
        sector.getMemoryWithoutUpdate().set(CoopStoryChainGate.GUEST_MEMORY_FLAG, true);
        assertTrue(blocks());
        save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
        new ResearchCustody(save).observe("m", "RETURN_TO_ACADEMY", true, true, "H");
        assertTrue(blocks());
    }

    @Test
    void unrelatedNativeInstanceOrOldUntrackedSoloCampaignKeepsItsStockGreeting() {
        assertFalse(blocks());
        new ResearchCustody(save).observe("m", "RETURN_TO_ACADEMY", true, true, "A");
        sector.getMemoryWithoutUpdate().set("$gaDA_ref", new GADerelictArtifact());
        assertFalse(blocks());
    }

    private boolean blocks() {
        return guard.execute("coopAcademyArtifactReturnGuard", null, List.of(), Map.of());
    }
}
