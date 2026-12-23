package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.impl.campaign.BaseCustomEntityPlugin;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers.CreateFleetAction;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class AcademyDaudAudienceTest {
    @ParameterizedTest
    @CsvSource({"COMMISSIONED,true,-0.60,true", "NEUTRAL,false,0.2,false", "UNWELCOME,false,-0.6,false"})
    void theStockMissionUsesOriginalPortsAndOnlyTheAttendingGuestChangesStanding(
            String expectedBranch, boolean commissioned, float relation, boolean deliverKey) throws Exception {
        var oldSector = Global.getSector();
        var oldFactory = Global.getFactory();
        var oldSettings = Global.getSettings();
        Global.setFactory(AcademyMainStoryTest.bairdFactory());
        try {
            var f = new AcademyMainStoryTest.Fixture(true);
            f.enableNativeChapterStarts();
            f.sites.entityPlugins.put("galatia-stock-gate", new BaseCustomEntityPlugin());
            var people = f.sector.getImportantPeople();
            var coureuse = people.getPerson(People.COUREUSE);
            var horus = people.getPerson(People.HORUS_YARIBAY);
            var daud = people.getPerson(People.DAUD);
            for (var contact : List.of(coureuse, horus, daud)) f.sites.postholders.put(contact.getMarket().getId(), List.of(contact));
            var academy = f.sector.getEntityById(AcademyMainStory.STATION).getMarket();
            var mission = AcademyMainStory.create("gaATG", "$gaATG_ref", GAAtTheGates.class, academy, people.getPerson(People.BAIRD), f.sector);
            assertNotNull(mission);
            // This fixture has no fleet generator. Keep the stock mission and stage transitions.
            assertTrue(mission.getTriggers().removeIf(trigger -> trigger.getStages().contains(GAAtTheGates.Stage.TALK_TO_HEGEMON)
                    && trigger.getActions().stream().anyMatch(CreateFleetAction.class::isInstance)));
            f.register(mission, "A");
            var transfers = f.transfers;
            var authority = f.authority(transfers);
            f.position("A", coureuse.getMarket().getPrimaryEntity(), coureuse.getMarket().getId());
            f.position("B", coureuse.getMarket().getPrimaryEntity(), coureuse.getMarket().getId());
            authority.scan();
            String id = NativeCareerMissions.savedIdentity(f.sector, mission);
            noChoice(authority, "B", "SCANNER");
            var scanner = f.card(authority, "A", id);
            f.berths.put("A", horus.getMarket().getId());
            assertTrue(f.board(authority).apply("A", "wrong-port", id, scanner.revision(), "ACADEMY_GATE.SCANNER").contains("变化"));
            f.position("A", coureuse.getMarket().getPrimaryEntity(), coureuse.getMarket().getId());
            choose(f, authority, "A", id, "SCANNER");
            assertTrue(f.global.getBoolean("$canScanGates"));
            assertTrue(GateEntityPlugin.isScanned(f.sites.entity("galatia-stock-gate")));
            assertEquals(GAAtTheGates.Stage.TALK_TO_YARIBAY, mission.getCurrentStage());
            f.position("A", horus.getMarket().getPrimaryEntity(), horus.getMarket().getId());
            authority.scan();
            choose(f, authority, "A", id, "YARIBAY");
            assertEquals(GAAtTheGates.Stage.TALK_TO_HEGEMON, mission.getCurrentStage());
            var a = new Seat(f.sector, daud.getMarket(), commissioned, relation);
            var b = new Seat(f.sector, daud.getMarket(), false, -.4f);
            accept(transfers, a, "A", AcademyGateJourney.CREDENTIALS);
            assertTrue(a.personal.getBoolean("$gotYaribayCredentials"));
            assertFalse(b.personal.getBoolean("$gotYaribayCredentials"));
            assertFalse(f.characterMemory.getBoolean("$gotYaribayCredentials"));

            f.position("A", daud.getMarket().getPrimaryEntity(), daud.getMarket().getId());
            f.position("B", daud.getMarket().getPrimaryEntity(), daud.getMarket().getId());
            authority.scan();
            noChoice(authority, "B", "REQUEST_DAUD");
            noChoice(authority, "H", "REQUEST_DAUD");
            choose(f, authority, "A", id, "REQUEST_DAUD");
            assertEquals(GAAtTheGates.Stage.TALK_TO_HEGEMON, mission.getCurrentStage());
            assertTrue(f.card(authority, "A", id).choices().stream().noneMatch(option -> "RELEASE".equals(option.id())));
            var request = transfers.pending("A").get(0);
            assertEquals("APPLIED", a.apply("A", request));
            CoopGuestMirrorHandle.clearIfSame("A", CoopGuestMirrorHandle.current("A"));
            transfers = new CareerTransfers(f.save, "room");
            authority = f.authority(transfers);
            accept(transfers, a, "A", AcademyDaudAudience.KIND);
            authority.scan();
            assertEquals(GAAtTheGates.Stage.MEET_DAUD, mission.getCurrentStage());
            assertEquals(expectedBranch, CoopJson.parseObject(new CareerTransfers(a.save, "room").localReceipt(request)).get("branch"));
            assertEquals("UNWELCOME".equals(expectedBranch) ? -.1f : relation, a.factionRep());
            assertEquals(-.4f, b.factionRep());
            assertFalse(f.characterMemory.getBoolean("$metDaud"));

            f.position("A", daud.getMarket().getPrimaryEntity(), daud.getMarket().getId());
            if (!deliverKey) {
                f.perform(authority, "A", f.card(authority, "A", id), "RELEASE", "已处理");
                authority.scan();
                f.perform(authority, "B", f.card(authority, "B", id), "TAKE", "已处理");
                authority.scan();
            }
            String actor = deliverKey ? "A" : "B";
            Seat pilot = deliverKey ? a : b;
            if (!deliverKey) noChoice(authority, actor, "MEET_DAUD_WITH_KEY");
            choose(f, authority, actor, id, deliverKey ? "MEET_DAUD_WITH_KEY" : "MEET_DAUD");
            assertEquals(GAAtTheGates.Stage.MEET_DAUD, mission.getCurrentStage());
            accept(transfers, pilot, actor, AcademyDaudAudience.KIND);
            authority = f.authority(new CareerTransfers(f.save, "room"));
            authority.scan();
            assertEquals(GAAtTheGates.Stage.DO_SCANS, mission.getCurrentStage());
            assertTrue(f.global.getBoolean("$gaATG_gotDaudDeal"));
            assertFalse(f.global.getBoolean("$gaATG_goToDaudMeeting"));
            assertTrue(pilot.personal.getBoolean("$metDaud"));
            assertEquals(deliverKey, pilot.personal.getBoolean("$gaveDaudYaribayContact"));
            assertEquals(deliverKey ? 0f : .01f, pilot.reputation.getOrDefault(People.DAUD, 0f));
            assertFalse((deliverKey ? b : a).personal.getBoolean("$metDaud"));
            assertFalse(f.characterMemory.getBoolean("$metDaud"));
            assertTrue(AcademyDaudAudience.orders(f.sector).isEmpty());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(oldSector);
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
        }
    }

    private static void noChoice(NativeCareerMissions authority, String actor, String action) {
        assertFalse(authority.cards(actor).stream().flatMap(card -> card.choices().stream())
                .anyMatch(option -> option.id().equals(AcademyGateJourney.PREFIX + action)));
    }

    private static void choose(AcademyMainStoryTest.Fixture f, NativeCareerMissions authority, String actor, String id, String action) {
        f.perform(authority, actor, f.card(authority, actor, id), AcademyGateJourney.PREFIX + action, "已登记");
    }

    static void accept(CareerTransfers transfers, Seat seat, String actor, String kind) {
        var items = transfers.pending(actor);
        assertEquals(1, items.size(), items.toString());
        var effect = items.get(0);
        assertEquals(kind, effect.kind());
        assertEquals("REFUSED", seat.apply("H", effect));
        assertEquals("APPLIED", seat.apply(actor, effect));
        assertEquals("APPLIED", seat.apply(actor, effect));
        transfers.acknowledge(actor, effect.id(), "APPLIED");
    }

    static final class Seat {
        final SectorAPI authority;
        final SectorAPI sector;
        final CampaignFleetAPI fleet;
        final Map<String, Object> save = new HashMap<>();
        final Map<String, Float> reputation = new HashMap<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI personal = memory(new HashMap<>());

        Seat(SectorAPI authority, MarketAPI canonical, boolean commissioned, float relation) {
            this.authority = authority;
            reputation.put(Factions.HEGEMONY, relation);
            if (commissioned) personal.set(MemFlags.FCM_FACTION, Factions.HEGEMONY);
            var character = proxy(CharacterDataAPI.class, (method, args) -> method.startsWith("getMemory") ? personal : null);
            var markets = new MarketAPI[1];
            var daud = proxy(PersonAPI.class, (method, args) -> switch (method) {
                case "getId" -> People.DAUD;
                case "getMarket" -> markets[0];
                case "getRelToPlayer" -> proxy(RelationshipAPI.class, (name, values) ->
                        "getRel".equals(name) ? reputation.getOrDefault(People.DAUD, 0f) : null);
                default -> null;
            });
            markets[0] = proxy(MarketAPI.class, (method, args) -> switch (method) {
                case "getId" -> canonical.getId();
                case "getFactionId" -> Factions.HEGEMONY;
                case "getPrimaryEntity" -> canonical.getPrimaryEntity();
                case "getPeopleCopy" -> List.of(daud);
                default -> null;
            });
            var playerFaction = proxy(FactionAPI.class, (method, args) -> "getRelationship".equals(method) ? factionRep() : null);
            var hegemony = proxy(FactionAPI.class, (method, args) -> "getId".equals(method) ? Factions.HEGEMONY : null);
            var people = proxy(ImportantPeopleAPI.class, (method, args) -> "getPerson".equals(method) ? daud : null);
            var economy = proxy(EconomyAPI.class, (method, args) -> "getMarket".equals(method) ? markets[0] : null);
            fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "isAlive" -> true;
                case "getContainingLocation" -> canonical.getPrimaryEntity().getContainingLocation();
                case "getLocation" -> canonical.getPrimaryEntity().getLocation();
                default -> null;
            });
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getCharacterData" -> character;
                case "getPersistentData" -> save;
                case "getEconomy" -> economy;
                case "getImportantPeople" -> people;
                case "getPlayerFleet" -> fleet;
                case "getPlayerFaction" -> playerFaction;
                case "getFaction" -> hegemony;
                case "adjustPlayerReputation" -> {
                    var impact = (CustomRepImpact) ((RepActionEnvelope) args[0]).param;
                    String subject = args[1] instanceof PersonAPI person ? person.getId() : (String) args[1];
                    float old = reputation.getOrDefault(subject, 0f);
                    float after = Math.min(subject.equals(Factions.HEGEMONY) ? -.1f : 1f, old + impact.delta);
                    reputation.put(subject, after);
                    yield new ReputationAdjustmentResult(after - old);
                }
                default -> null;
            });
        }

        float factionRep() { return reputation.get(Factions.HEGEMONY); }

        String apply(String actor, CareerTransfers.Effect effect) {
            Global.setSector(sector);
            try { return new CareerTransfers(save, "room").apply(actor, effect, fleet); }
            finally { Global.setSector(authority); }
        }
    }
}
