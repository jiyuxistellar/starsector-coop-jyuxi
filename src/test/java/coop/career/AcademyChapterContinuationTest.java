package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat;
import com.fs.starfarer.api.impl.campaign.world.TTBlackSite;
import coop.fleet.CoopGuestMirrorHandle;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static coop.testing.ApiProxies.proxy;

class AcademyChapterContinuationTest {
    @Test
    void resumesAnOriginalAcademySaveAndCreatesEachStockChapterForTheAcceptingGuest() throws Exception {
        var sector = Global.getSector();
        var factory = Global.getFactory();
        var settings = Global.getSettings();
        Global.setFactory(AcademyMainStoryTest.bairdFactory());
        try {
            var f = new AcademyMainStoryTest.Fixture(true);
            f.enableNativeChapterStarts();
            var academy = f.sector.getEntityById(AcademyMainStory.STATION);
            var hostSite = f.sites.entity("coatl");
            f.hostView = proxy(InteractionDialogAPI.class,
                    (name, args) -> "getInteractionTarget".equals(name) ? hostSite : null);
            assertNotSame(academy.getContainingLocation(), f.sector.getPlayerFleet().getContainingLocation());
            f.position("A", academy, "ga_market");
            f.position("B", academy, "ga_market");
            f.position("C", hostSite, "");
            var authority = f.authority(f.transfers);
            f.global.set("$gaKA_missionCompleted", true);
            assertFalse(offered(authority, "A", "ZIGGURAT"));
            f.global.set("$gaFC_missionCompleted", true);

            // Old campaign copies can retain the chapter results without the personal introduction flag.
            var a = f.choice(authority, "A", "ZIGGURAT");
            assertFalse(offered(authority, "C", "ZIGGURAT"));
            f.perform(authority, "A", a, "ZIGGURAT", "暂无法生成");
            assertFalse(f.global.contains("$gaPZ_ref"));
            assertFalse(f.global.getBoolean("$gaPZ_missionGiven"));
            var zig = new AcademyMainStoryTest.ArchivePatrol("stock-black-site-flagship");
            zig.flagship = CoopZigguratEncounterTest.stockFlagship("stock-native-member");
            zig.flags.set("$ziggurat", true);
            zig.flags.set(MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN, new TTBlackSite.ZigFIDConfig());
            var well = f.enableNativeBlackSite(zig.api);
            var b = f.choice(authority, "B", "ZIGGURAT");
            f.perform(authority, "A", a, "ZIGGURAT", "已接取");
            assertTrue(f.board(authority).apply("B", "concurrent-ziggurat", b.id(), b.revision(), "ZIGGURAT").contains("变化"));
            var project = assertInstanceOf(GAProjectZiggurat.class, f.global.get("$gaPZ_ref"));
            assertEquals(GAProjectZiggurat.class, project.getClass());
            assertEquals(GAProjectZiggurat.Stage.GET_KELISE_LEAD, project.getCurrentStage());
            assertTrue(f.visible.contains(project));
            assertEquals("A", owner(f, project));
            assertSame(zig.api, CoopZigguratEncounter.exactTarget(f.sector, project));
            assertTrue(project.getData(GAProjectZiggurat.Stage.GO_TO_NASCENT_WELL).important.stream()
                    .anyMatch(marker -> marker.entity == well));
            assertTrue(project.getData(GAProjectZiggurat.Stage.GO_TO_RELAY_SYSTEM).important.stream()
                    .anyMatch(marker -> "$gaPZ_relayImportant".equals(marker.flag) && marker.entity.getStarSystem() == f.sites.investigationSystem));
            assertFalse(offered(authority, "A", "GATES"));

            // Resume the stock debrief from its prior chapter's saved stage. The stock stage trigger writes
            // the same two global completion predicates consumed at the next Academy conversation.
            project.setCurrentStage(GAProjectZiggurat.Stage.INVESTIGATE_SITE, null, null);
            f.global.set(GAProjectZiggurat.SCANNED_ZIGGURAT, true);
            assertFalse(offered(authority, "A", "GATES"));
            project.checkStageChangesAndTriggers(null, null);
            assertEquals(GAProjectZiggurat.Stage.RETURN_TO_ACADEMY, project.getCurrentStage());
            assertFalse(f.global.getBoolean(GAProjectZiggurat.SCANNED_ZIGGURAT));
            f.global.set("$gaPZ_completed", true);
            project.checkStageChangesAndTriggers(null, null);
            assertEquals(GAProjectZiggurat.Stage.COMPLETED, project.getCurrentStage());
            assertTrue(project.getResult().success);
            assertTrue(f.global.getBoolean("$gaPZ_missionCompleted"));
            assertTrue(f.global.getBoolean(GAProjectZiggurat.SCANNED_ZIGGURAT));

            var restored = f.authority(new CareerTransfers(f.save, "room"));
            restored.scan();
            f.perform(restored, "B", f.choice(restored, "B", "GATES"), "GATES", "已接取");
            var gates = assertInstanceOf(GAAtTheGates.class, f.global.get("$gaATG_ref"));
            assertEquals(GAAtTheGates.class, gates.getClass());
            assertEquals(GAAtTheGates.Stage.TALK_TO_COUREUSE, gates.getCurrentStage());
            assertEquals("B", owner(f, gates));
            assertTrue(gates.getData(GAAtTheGates.Stage.TALK_TO_COUREUSE).important.stream()
                    .anyMatch(marker -> marker.person == f.sector.getImportantPeople().getPerson(People.COUREUSE)));
            assertTrue(gates.getData(GAAtTheGates.Stage.GO_TO_MAGEC_GATE).important.stream()
                    .anyMatch(marker -> marker.entity == f.sites.entity("magec-stock-gate")));
            var rejoined = f.authority(new CareerTransfers(f.save, "room"));
            rejoined.scan();
            assertFalse(offered(rejoined, "A", "GATES"));
            assertFalse(offered(rejoined, "B", "GATES"));
            assertSame(gates, f.global.get("$gaATG_ref"));
            assertEquals("B", owner(f, gates));
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(sector);
            Global.setFactory(factory);
            Global.setSettings(settings);
        }
    }

    private static boolean offered(NativeCareerMissions authority, String seat, String action) {
        return authority.cards(seat).stream().flatMap(card -> card.choices().stream())
                .anyMatch(choice -> action.equals(choice.id()));
    }

    private static String owner(AcademyMainStoryTest.Fixture f, Object mission) {
        String identity = NativeCareerMissions.savedIdentity(f.sector, mission);
        assertNotNull(identity);
        return CareerBoard.table(f.save, "owners").get(identity);
    }
}
