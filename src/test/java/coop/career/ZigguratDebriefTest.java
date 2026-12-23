package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepRewards;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat;
import com.fs.starfarer.api.impl.campaign.world.TTBlackSite;
import coop.fleet.CoopGuestMirrorHandle;
import coop.seed.CoopSeedSync;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat.Stage;
import static org.junit.jupiter.api.Assertions.*;

class ZigguratDebriefTest {
    @ParameterizedTest
    @ValueSource(strings = {"FREE", "PRESSURE", "STORY_POINT"})
    void originalArroyoRouteReachesTheSameDebriefAndPaysTheInvestigatorExactlyOnce(String deal) throws Exception {
        var oldSector = Global.getSector();
        var oldFactory = Global.getFactory();
        var oldSettings = Global.getSettings();
        Global.setFactory(AcademyMainStoryTest.bairdFactory());
        try {
            var f = new AcademyMainStoryTest.Fixture(true);
            f.enableNativeChapterStarts();
            f.addNativePirateContact();
            var academy = f.sector.getEntityById(AcademyMainStory.STATION);
            f.sector.getImportantPeople().getPerson(People.COUREUSE).setMarket(academy.getMarket());
            f.sector.getImportantPeople().getPerson(People.GARGOYLE).setMarket(academy.getMarket());
            f.hiddenContact.set(false);
            f.save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
            f.global.set("$gaKA_missionCompleted", true);
            f.global.set("$gaFC_missionCompleted", true);
            var flagship = new AcademyMainStoryTest.ArchivePatrol("native-black-site");
            flagship.flagship = CoopZigguratEncounterTest.stockFlagship("member-xenorphica");
            flagship.flags.set("$ziggurat", true);
            flagship.flags.set(MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN, new TTBlackSite.ZigFIDConfig());
            f.enableNativeBlackSite(flagship.api);

            f.position("A", academy, "ga_market");
            var authority = f.authority(f.transfers);
            f.perform(authority, "A", f.choice(authority, "A", "ZIGGURAT"), "ZIGGURAT", "已接取");
            var mission = assertInstanceOf(GAProjectZiggurat.class, f.global.get("$gaPZ_ref"));
            String id = NativeCareerMissions.savedIdentity(f.sector, mission);
            authority.scan();
            f.perform(authority, "A", f.card(authority, "A", id), investigation("GARGOYLE"), "已登记");
            var arroyo = f.sector.getImportantPeople().getPerson(People.ARROYO).getMarket().getPrimaryEntity();
            f.position("A", arroyo, "eochu_bres");
            f.perform(authority, "A", f.card(authority, "A", id), investigation("ARROYO"), "已登记");
            assertEquals(Stage.SELL_BLACKMAIL_MATERIAL, mission.getCurrentStage());
            var donn = f.sites.port("donn").getPrimaryEntity();
            f.fleetPoints.put("A", "PRESSURE".equals(deal) ? 120 : 20);
            f.position("A", donn, "donn");
            f.position("B", donn, "donn");
            authority.scan();
            var seat = new AcademyMainStoryTest.ArchiveSeat(f);
            var offers = CoopZigguratBlackmail.guestOffers(f.sector, mission, id, "A", CoopGuestMirrorHandle.current("A"),
                    (actor, port) -> port.equals(f.berths.get(actor)));
            assertEquals("PRESSURE".equals(deal) ? 3 : 2, offers.size());
            var offer = switch (deal) {
                case "FREE" -> offers.get(0);
                case "PRESSURE" -> offers.get(1);
                default -> offers.get(offers.size() - 1);
            };
            f.withoutChoice(authority, "B", id, offer.choice());
            f.perform(authority, "A", f.card(authority, "A", id), offer.choice(), "已登记谈判");
            if ("STORY_POINT".equals(deal)) {
                assertEquals(Stage.SELL_BLACKMAIL_MATERIAL, mission.getCurrentStage());
                var fee = f.transfers.pending("A").get(0);
                assertEquals(CoopZigguratBlackmail.KIND, fee.kind());
                assertEquals("REFUSED", seat.apply("B", fee));
                assertEquals("APPLIED", seat.apply("A", fee));
                assertEquals("APPLIED", seat.apply("A", fee));
                assertEquals(4, seat.points.get());
                assertEquals(500L, seat.bonusXp.get());
                assertEquals(1100L, seat.deferredXp.get());
                f.transfers.acknowledge("A", fee.id(), "APPLIED");
                authority.scan();
            }
            assertEquals(Stage.SOLD_BLACKMAIL_MATERIAL, mission.getCurrentStage());
            assertTrue(f.global.getBoolean("$gaPZ_soldBlackmail"));
            var salePayments = f.transfers.pending("A");
            assertEquals(offer.price() == 0 ? 0 : 1, salePayments.size());
            for (var payment : salePayments) {
                assertEquals(offer.price(), payment.quantity());
                pay(f.transfers, seat, payment);
            }

            f.position("A", arroyo, "eochu_bres");
            f.perform(authority, "A", f.card(authority, "A", id), investigation("RETURN_ARROYO"), "已登记");
            assertTrue(f.transfers.pending("A").stream().anyMatch(effect -> effect.kind().equals(CoopKallichoreAction.CONTACT_EFFECT)
                    && effect.item().equals(People.ARROYO)));
            var callisto = f.sector.getImportantPeople().getPerson(People.IBRAHIM).getMarket();
            f.position("A", callisto.getPrimaryEntity(), callisto.getId());
            f.perform(authority, "A", f.card(authority, "A", id), investigation("CALLISTO"), "已登记");
            ZigguratInvestigationTest.prepareMercenary(mission);
            var relay = mission.getData(Stage.GO_TO_RELAY_SYSTEM).important.stream()
                    .filter(marker -> "$gaPZ_relayImportant".equals(marker.flag)).findFirst().orElseThrow().entity;
            f.position("A", relay, "");
            f.perform(authority, "A", f.card(authority, "A", id), investigation("RELAY." + CareerBoard.hash(relay.getId())), "已登记");
            f.position("A", flagship.api, "");
            mission.checkStageChangesAndTriggers(null, null);
            authority.scan();
            f.perform(authority, "A", f.card(authority, "A", id), CoopZigguratEncounter.SCAN, "已交给学院");
            f.position("A", academy, "ga_market");
            f.position("B", academy, "ga_market");
            authority.scan();
            f.withoutChoice(authority, "B", id, ZigguratDebrief.REPORT);
            f.withoutChoice(authority, "A", id, "GATES");

            if ("STORY_POINT".equals(deal)) {
                mission.beginStageTrigger(Stage.COMPLETED);
                mission.triggerCustomAction(context -> { throw new IllegalStateException("interrupted after stock completion"); });
                mission.endTrigger();
                assertThrows(IllegalStateException.class, () -> f.perform(authority, "A", f.card(authority, "A", id),
                        ZigguratDebrief.REPORT, "已向拜尔德"));
            } else {
                f.perform(authority, "A", f.card(authority, "A", id), ZigguratDebrief.REPORT, "已向拜尔德");
            }
            f.visible.remove(mission);
            var nextTransfers = new CareerTransfers(f.save, "room");
            var reopened = f.authority(nextTransfers);
            reopened.scan();
            reopened.scan();
            assertEquals(Stage.COMPLETED, mission.getCurrentStage());
            assertTrue(mission.getResult().success);
            assertTrue(f.global.getBoolean("$gaPZ_missionCompleted"));
            assertTrue(f.global.getBoolean(GAProjectZiggurat.SCANNED_ZIGGURAT));
            assertTrue(nextTransfers.pending("B").isEmpty());
            assertTrue(nextTransfers.pending("H").isEmpty());
            var awards = nextTransfers.pending("A").stream().filter(effect -> !effect.id().endsWith(".arroyo")).toList();
            assertEquals(5, awards.size());
            for (var effect : awards) pay(nextTransfers, seat, effect);
            assertEquals(150_000f + offer.price(), seat.credits.get());
            assertEquals("STORY_POINT".equals(deal) ? 5 : 6, seat.points.get());
            assertEquals(Map.of(People.BAIRD, RepRewards.HIGH, People.COUREUSE, .05f, Factions.INDEPENDENT, RepRewards.MEDIUM),
                    seat.reputation);
            assertNotNull(f.choice(reopened, "B", "GATES"));
            assertFalse(f.global.getBoolean("$bairdToldPlayerToKeepZig"));
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(oldSector);
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
        }
    }

    private static void pay(CareerTransfers transfers, AcademyMainStoryTest.ArchiveSeat seat, CareerTransfers.Effect effect) {
        for (String other : List.of("H", "B", "C")) assertEquals("REFUSED", seat.apply(other, effect));
        assertEquals("APPLIED", seat.apply("A", effect), effect.kind());
        assertEquals("APPLIED", seat.apply("A", effect), effect.kind());
        transfers.acknowledge("A", effect.id(), "APPLIED");
    }

    private static String investigation(String option) { return ZigguratInvestigation.PREFIX + option; }
}
