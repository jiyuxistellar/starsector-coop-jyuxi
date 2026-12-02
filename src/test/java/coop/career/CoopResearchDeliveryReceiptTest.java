package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import coop.career.fixtures.CareerEngineFixture;
import coop.seed.CoopSeedSync;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoopResearchDeliveryReceiptTest {
    private final Map<String, Object> save = new HashMap<>();
    private final ArrayList<IntelInfoPlugin> visible = new ArrayList<>();
    private FactoryAPI previousFactory;
    private SectorAPI previousSector;
    private SectorAPI sector;

    @BeforeEach
    void setUp() {
        previousSector = Global.getSector();
        previousFactory = Global.getFactory();
        Global.setFactory(CareerEngineFixture.factory());
        sector = CareerEngineFixture.sector(save, visible);
        Global.setSector(sector);
        save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
    }

    @AfterEach
    void restore() {
        Global.setSector(previousSector);
        Global.setFactory(previousFactory);
    }

    @Test
    void reloadReconcilesOnlyTheEscrowExecutorsOriginalPassengerWithoutReplayingIt() {
        var original = new Vip();
        register("vip", original);
        var custody = new ResearchCustody(save);
        custody.observe("vip", "DELIVER_VIP", true, true, "A");
        var offline = custody.presence("vip", false, 1);
        assertTrue(custody.take("vip", offline.version(), "B", 6, 5));
        assertFalse(custody.beginDelivery("vip", "A"));
        assertFalse(custody.beginDelivery("vip", "C"));
        assertTrue(custody.beginDelivery("vip", "B"));
        long submission = custody.get("vip").version();

        var retired = new HashMap<>(save);
        retired.put(ResearchCustody.KEY, new LinkedHashMap<>(CareerBoard.table(save, "research")));
        retired.put(NativeCareerMissions.REFERENCES, new LinkedHashMap<>(Map.of("vip", original)));
        sector = CareerEngineFixture.sector(retired, visible);
        Global.setSector(sector);
        var restored = new ResearchCustody(retired);
        restored.rejectDelivery("vip", "A");
        assertFalse(restored.beginDelivery("vip", "B"));

        var replacement = new Vip();
        replacement.completed(true);
        visible.add(replacement);
        sector.getMemoryWithoutUpdate().set(CoopAcademyVipDelivery.REFERENCE, replacement);
        original.completed(false);
        var controller = controller(retired);
        controller.scan();
        assertTrue(restored.deliveryPending("vip"));
        assertEquals(submission, restored.get("vip").version());
        assertEquals("vip", NativeCareerMissions.savedIdentity(sector, original));

        original.completed(true);
        controller.scan();
        var receipt = restored.get("vip");
        assertEquals("DELIVERED", receipt.state());
        assertEquals("A", receipt.holder());
        assertEquals("B", receipt.executor());
        assertEquals(submission + 1, receipt.version());
        assertFalse(receipt.deliveryPending());
        for (String player : new String[]{"A", "B", "C", "H"}) {
            assertFalse(restored.beginDelivery("vip", player));
        }
        controller.scan();
        assertEquals(receipt, restored.get("vip"));
    }

    @Test
    void stockArtifactProofSurvivesGlobalFlagCleanupAndPendingBlocksNativeGreeting() {
        var artifact = new Artifact();
        register("artifact", artifact);
        var memory = sector.getMemoryWithoutUpdate();
        memory.set("$gaDA_ref", artifact);
        var custody = new ResearchCustody(save);
        custody.observe("artifact", "RETURN_TO_ACADEMY", true, true, "H");
        assertFalse(CoopAcademyArtifactReturn.blocksLocalGreeting(sector));
        assertTrue(custody.beginDelivery("artifact", "H"));
        assertTrue(CoopAcademyArtifactReturn.blocksLocalGreeting(sector));
        custody.rejectDelivery("artifact", "H");
        assertFalse(CoopAcademyArtifactReturn.blocksLocalGreeting(sector));

        artifact.completed();
        memory.unset("$gaDA_ref");
        memory.unset("$gaDA_returnedWidget");
        controller(save).scan();
        assertEquals("DELIVERED", custody.get("artifact").state());
        assertEquals("H", custody.get("artifact").executor());
    }

    @Test
    void successfulNativeStageWithoutAuthorizedSubmissionCannotCloseGuestEscrow() {
        var vip = new Vip();
        register("vip", vip);
        sector.getMemoryWithoutUpdate().set(CoopAcademyVipDelivery.REFERENCE, vip);
        var custody = new ResearchCustody(save);
        custody.observe("vip", "DELIVER_VIP", true, true, "H");
        assertFalse(CoopAcademyVipDelivery.blocksLocalCompletion(sector));
        var offline = custody.presence("vip", false, 1);
        assertTrue(custody.take("vip", offline.version(), "B", 6, 5));
        assertTrue(CoopAcademyVipDelivery.blocksLocalCompletion(sector));
        vip.completed(true);
        controller(save).scan();
        assertEquals("ESCROW", custody.get("vip").state());
        assertEquals("B", custody.get("vip").executor());
    }

    @Test
    void verifiedVipFailureRetiresEscrowDeliveryAndPreservesTheOriginalReceipt() {
        for (GADeliverVIP.Stage failed : new GADeliverVIP.Stage[]{
                GADeliverVIP.Stage.FAILED, GADeliverVIP.Stage.FAILED_DECIV}) {
            var vip = new Vip();
            register("vip", vip);
            var custody = new ResearchCustody(save);
            CareerBoard.table(save, "research").clear();
            CareerBoard.table(save, ResearchCustody.VIP_FAILURE_ORIGINS).clear();
            custody.observe("vip", "DELIVER_VIP", true, true, "A");
            var absent = custody.presence("vip", false, 1);
            assertTrue(custody.take("vip", absent.version(), "B", 6, 5));
            assertTrue(custody.beginDelivery("vip", "B"));
            var original = custody.get("vip");

            vip.failed(failed, false);
            controller(save).scan();
            assertEquals(original, custody.get("vip"));
            assertFalse(CareerBoard.table(save, ResearchCustody.VIP_FAILURE_ORIGINS).containsKey("vip"));

            vip.failed(failed, true);
            controller(save).scan();
            var retired = custody.get("vip");
            assertEquals(failed.name(), retired.stage());
            assertEquals("FAILED", retired.state());
            assertEquals("A", retired.holder());
            assertEquals("B", retired.executor());
            assertFalse(retired.deliveryPending());
            assertFalse(custody.beginDelivery("vip", "A"));
            assertFalse(custody.beginDelivery("vip", "B"));
            assertFalse(custody.canTake(retired, "C", 100, 5));
            assertEquals(original, ResearchCustody.Entry.from(
                    CareerBoard.table(save, ResearchCustody.VIP_FAILURE_ORIGINS).get("vip")));
            controller(save).scan();
            assertEquals(retired, new ResearchCustody(save).get("vip"));
        }
    }

    private NativeCareerMissions controller(Map<String, Object> state) {
        return new NativeCareerMissions(sector, "H", player -> false, () -> 6, () -> 5,
                new CareerTransfers(state, "fixture"), null, (player, market) -> false);
    }

    private void register(String id, IntelInfoPlugin mission) {
        save.put(NativeCareerMissions.REFERENCES, new LinkedHashMap<>(Map.of(id, mission)));
    }

    private static final class Vip extends GADeliverVIP {
        Vip() {
            currentStage = Stage.DELIVER_VIP;
        }

        void completed(boolean nowEnding) {
            currentStage = Stage.COMPLETED;
            result = new HubMissionResult();
            result.success = true;
            ending = nowEnding;
        }

        void failed(Stage stage, boolean nowEnding) {
            currentStage = stage;
            result = new HubMissionResult();
            result.success = false;
            ending = nowEnding;
        }
    }

    private static final class Artifact extends GADerelictArtifact {
        void completed() {
            currentStage = Stage.COMPLETED;
            result = new HubMissionResult();
            result.success = true;
            ended = true;
        }
    }
}
