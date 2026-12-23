package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers;
import com.fs.starfarer.api.impl.campaign.world.TTBlackSite;
import coop.fleet.CoopGuestMirrorHandle;
import coop.seed.CoopSeedSync;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat.Stage;
import static coop.compat.CoopNexCommandLedger.json;
import static org.junit.jupiter.api.Assertions.*;

class ZigguratInvestigationTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void guestFollowsTheOriginalCulannLeadAndOnlyTheExactFlagshipCanRestoreItsScan(boolean legacyReceipt) throws Exception {
        var oldSector = Global.getSector();
        var oldFactory = Global.getFactory();
        var oldSettings = Global.getSettings();
        Global.setFactory(AcademyMainStoryTest.bairdFactory());
        try {
            var f = new AcademyMainStoryTest.Fixture(true);
            f.enableNativeChapterStarts();
            f.save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
            f.global.set("$gaKA_missionCompleted", true);
            f.global.set("$gaFC_missionCompleted", true);
            var flagship = new AcademyMainStoryTest.ArchivePatrol("black-site-fleet");
            flagship.flagship = CoopZigguratEncounterTest.stockFlagship("xenorphica-native-member");
            flagship.flags.set("$ziggurat", true);
            flagship.flags.set(MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN, new TTBlackSite.ZigFIDConfig());
            var well = f.enableNativeBlackSite(flagship.api);
            var fake = new AcademyMainStoryTest.ArchivePatrol("unrelated-flagged-fleet");
            fake.flags.set("$ziggurat", true);
            f.sites.alphaSite.addEntity(fake.api);

            f.position("A", f.sector.getEntityById(AcademyMainStory.STATION), "ga_market");
            var authority = f.authority(f.transfers);
            f.perform(authority, "A", f.choice(authority, "A", "ZIGGURAT"), "ZIGGURAT", "已接取");
            var mission = assertInstanceOf(GAProjectZiggurat.class, f.global.get("$gaPZ_ref"));
            String id = NativeCareerMissions.savedIdentity(f.sector, mission);
            assertEquals("A", CareerBoard.table(f.save, "owners").get(id));
            var culann = f.sites.port("culann").getPrimaryEntity();
            f.position("A", culann, "culann");
            f.position("B", culann, "culann");
            authority.scan();
            f.withoutChoice(authority, "B", id, action("BAR"));
            f.perform(authority, "A", f.card(authority, "A", id), action("BAR"), "已登记");
            assertTrue(f.global.getBoolean("$gaPZ_pointedToCulannAdmin"));
            var card = f.card(authority, "A", id);
            String quote = card.choices().stream().filter(choice -> choice.id().startsWith(action("CULANN.")))
                    .findFirst().orElseThrow().id();
            int price = Integer.parseInt(quote.substring(action("CULANN.").length()));
            assertTrue(price >= 20_000 && price <= 30_000);
            f.perform(authority, "A", card, quote, "已登记");
            assertEquals(Stage.GET_KELISE_LEAD, mission.getCurrentStage());
            var debit = f.transfers.pending("A").get(0);
            assertEquals(-price, debit.quantity());
            var seat = new AcademyMainStoryTest.ArchiveSeat(f);
            seat.credits.set(45_000);
            assertEquals("REFUSED", seat.apply("B", debit));
            assertEquals("APPLIED", seat.apply("A", debit));
            assertEquals("APPLIED", seat.apply("A", debit));
            assertEquals(45_000 - price, seat.credits.get());

            var restoredTransfers = new CareerTransfers(f.save, "room");
            var restored = f.authority(restoredTransfers);
            restoredTransfers.acknowledge("A", debit.id(), "APPLIED");
            restored.scan();
            assertEquals(Stage.TALK_TO_CALLISTO, mission.getCurrentStage());
            assertTrue(restoredTransfers.pending("A").isEmpty());
            var agreus = f.sector.getImportantPeople().getPerson(People.IBRAHIM).getMarket().getPrimaryEntity();
            f.position("A", agreus, "agreus");
            f.position("B", agreus, "agreus");
            f.withoutChoice(restored, "B", id, action("CALLISTO"));
            f.perform(restored, "A", f.card(restored, "A", id), action("CALLISTO"), "已登记");
            assertEquals(Stage.GO_TO_RELAY_SYSTEM, mission.getCurrentStage());
            assertTrue(f.global.getBoolean("$metCallisto"));

            prepareMercenary(mission);
            var relay = mission.getData(Stage.GO_TO_RELAY_SYSTEM).important.stream()
                    .filter(marker -> "$gaPZ_relayImportant".equals(marker.flag)).findFirst().orElseThrow().entity;
            var decoy = f.sites.entity("copied-relay-flag");
            decoy.getMemoryWithoutUpdate().set("$gaPZ_relayImportant", true);
            relay.setLocation(3000f, 0);
            f.position("A", decoy, "");
            String investigate = action("RELAY." + CareerBoard.hash(relay.getId()));
            f.withoutChoice(restored, "A", id, investigate);
            f.position("A", relay, "");
            f.perform(restored, "A", f.card(restored, "A", id), investigate, "已登记");
            assertTrue(f.global.getBoolean("$gaPZ_goToWell"));
            assertEquals(Stage.GO_TO_NASCENT_WELL, mission.getCurrentStage());
            f.position("A", well, "");
            f.position("B", fake.api, "");
            mission.checkStageChangesAndTriggers(null, null);
            assertEquals(Stage.GO_TO_NASCENT_WELL, mission.getCurrentStage());
            flagship.position.set(3000, 0);
            f.position("A", fake.api, "");
            mission.checkStageChangesAndTriggers(null, null);
            assertEquals(Stage.INVESTIGATE_SITE, mission.getCurrentStage());
            restored.scan();
            f.withoutChoice(restored, "A", id, CoopZigguratEncounter.SCAN);

            f.position("A", flagship.api, "");
            f.position("B", flagship.api, "");
            var records = CareerBoard.table(f.save, "zigguratScans");
            records.put(fake.api.getId(), json(List.of("A", id, "INVESTIGATE_SITE", "wrong-fleet", fake.api.getId())));
            var cold = f.authority(new CareerTransfers(f.save, "room"));
            cold.scan();
            assertEquals(Stage.INVESTIGATE_SITE, mission.getCurrentStage());
            records.put(flagship.api.getId(), json(List.of("A", id, "INVESTIGATE_SITE", "wrong-member", flagship.api.getId(), "another-ship")));
            cold.scan();
            assertEquals(Stage.INVESTIGATE_SITE, mission.getCurrentStage());
            records.remove(flagship.api.getId());
            f.withoutChoice(cold, "B", id, CoopZigguratEncounter.SCAN);
            if (legacyReceipt) {
                records.put(flagship.api.getId(), json(List.of("A", id, "INVESTIGATE_SITE", "old-request", flagship.api.getId())));
                cold.scan();
            } else {
                f.perform(cold, "A", f.card(cold, "A", id), CoopZigguratEncounter.SCAN, "已交给学院");
                assertTrue(records.get(flagship.api.getId()).contains(flagship.flagship.getId()));
            }
            assertEquals(Stage.RETURN_TO_ACADEMY, mission.getCurrentStage());
            assertFalse(f.global.getBoolean(GAProjectZiggurat.SCANNED_ZIGGURAT));
            assertFalse(f.global.getBoolean("$gaPZ_missionCompleted"));
            var rejoined = f.authority(new CareerTransfers(f.save, "room"));
            rejoined.scan();
            assertSame(mission, f.global.get("$gaPZ_ref"));
            assertEquals(Stage.RETURN_TO_ACADEMY, mission.getCurrentStage());
            f.withoutChoice(rejoined, "A", id, CoopZigguratEncounter.SCAN);
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(oldSector);
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
        }
    }

    static void prepareMercenary(GAProjectZiggurat mission) {
        var trigger = mission.getTriggers().stream().filter(entry -> entry.getStages().contains(Stage.GO_TO_RELAY_SYSTEM))
                .filter(entry -> CoopKallichorePatrol.uniqueAction(entry, HubMissionWithTriggers.CreateFleetAction.class) >= 0)
                .findFirst().orElseThrow();
        int buildFleet = CoopKallichorePatrol.uniqueAction(trigger, HubMissionWithTriggers.CreateFleetAction.class);
        var mercenary = new AcademyMainStoryTest.ArchivePatrol("native-relay-mercenary");
        trigger.getActions().set(buildFleet, context -> {
            context.fleet = mercenary.api;
            context.allFleets.add(mercenary.api);
        });
    }

    private static String action(String action) { return ZigguratInvestigation.PREFIX + action; }
}
