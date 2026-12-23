package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CustomCampaignEntityAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAFindingCoureuse;
import com.fs.starfarer.api.impl.campaign.missions.academy.GACelestialObject;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.GateExplosionScript;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.lwjgl.util.vector.Vector2f;

import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class AcademyJourneyVisitsTest {
    private com.fs.starfarer.api.FactoryAPI factory;
    private com.fs.starfarer.api.SettingsAPI settings;

    @BeforeEach void installNativeFixtures() {
        factory = Global.getFactory();
        settings = Global.getSettings();
        Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
        Global.setSettings(ApiProxies.whiteSettings());
    }

    @AfterEach void restoreNativeFixtures() {
        Global.setFactory(factory);
        Global.setSettings(settings);
    }

    @Test void embassyShipyardAndTokenUseTheOriginalMarkersForEveryGuest() throws Exception {
        var before = Global.getSector();
        try {
            for (String actor : List.of("A", "B", "C")) {
                var world = new FourPlayerFieldReviewTest.World();
                var people = new java.util.ArrayList<PersonAPI>();
                var market = proxy(MarketAPI.class, (method, args) -> switch (method) {
                    case "isInEconomy" -> true;
                    case "getId" -> "original-port";
                    case "getPrimaryEntity" -> world.array;
                    case "getMemoryWithoutUpdate" -> world.marker;
                    case "getPeopleCopy" -> List.copyOf(people);
                    default -> null;
                });
                var contact = proxy(PersonAPI.class, (method, args) -> switch (method) {
                    case "getId" -> "original-contact";
                    case "getMarket" -> market;
                    case "getMemoryWithoutUpdate" -> world.marker;
                    default -> null;
                });
                people.add(contact);
                var sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                    case "getPersistentData" -> world.save;
                    case "getMemoryWithoutUpdate" -> world.global;
                    case "getImportantPeople" -> proxy(ImportantPeopleAPI.class, (m, a) -> "getPerson".equals(m) ? contact : null);
                    case "getEconomy" -> proxy(EconomyAPI.class, (m, a) -> "getMarket".equals(m) ? market : null);
                    default -> null;
                });
                Global.setSector(sector);
                var mission = new GAAtTheGates();
                mission.setMissionId("gaATG");
                FourPlayerFieldReviewTest.field(mission, "doNotEndMission", true);
                FourPlayerFieldReviewTest.field(mission, "currentStage", GAAtTheGates.Stage.TALK_TO_HEGEMON);
                var stages = GAAtTheGates.Stage.class;
                var request = Enum.valueOf(stages, "TALK_TO_HEGEMON");
                var meeting = Enum.valueOf(stages, "MEET_DAUD");
                var scans = Enum.valueOf(stages, "DO_SCANS");
                var token = Enum.valueOf(stages, "COUREUSE_MISSION");
                var kanta = Enum.valueOf(stages, "TALK_TO_KANTA");
                var npc = new BaseHubMission.ImportanceData(); npc.person = contact; npc.memory = world.marker;
                var yard = new BaseHubMission.ImportanceData(); yard.market = market; yard.memory = world.marker;
                mission.getData(request).important.add(npc);
                mission.getData(meeting).important.add(yard);
                mission.getData(token).important.add(npc);
                mission.connectWithGlobalFlag(request, meeting, "$gaATG_goToDaudMeeting");
                mission.connectWithGlobalFlag(meeting, scans, "$gaATG_gotDaudDeal");
                mission.connectWithGlobalFlag(token, kanta, "$gaATG_gotKantaToken");
                world.global.set("$gaATG_ref", mission);
                world.global.set("$gaATG_goTalkToDaud", true);
                var transfers = new CareerTransfers(world.save, "H");
                var journey = new AcademyGateJourney(sector, transfers, (player, id) -> actor.equals(player));
                var near = world.fleet(world.destination);
                var distant = world.fleet(new Vector2f(20_000, 0));
                assertFalse(journey.choose("gates", mission, actor, distant, "ACADEMY_GATE.REQUEST_DAUD"));
                assertFalse(journey.choose("gates", mission, "H", near, "ACADEMY_GATE.REQUEST_DAUD"));
                assertTrue(journey.choose("gates", mission, actor, near, "ACADEMY_GATE.REQUEST_DAUD"));
                assertEquals(request, mission.getCurrentStage());
                transfers.acknowledge(actor, transfers.pending(actor).get(0).id(), "APPLIED");
                journey.resumeDiplomacy("gates", mission, actor);
                assertEquals(meeting, mission.getCurrentStage());
                assertFalse(world.global.getBoolean("$gaATG_goTalkToDaud"));
                assertTrue(journey.choose("gates", mission, actor, near, "ACADEMY_GATE.MEET_DAUD"));
                transfers.acknowledge(actor, transfers.pending(actor).get(0).id(), "APPLIED");
                journey.resumeDiplomacy("gates", mission, actor);
                assertEquals(scans, mission.getCurrentStage());
                FourPlayerFieldReviewTest.field(mission, "currentStage", token);
                world.global.set("$gaATG_getMissionFromCoureuse", true);
                assertTrue(journey.choose("gates", mission, actor, near, "ACADEMY_GATE.KANTA_TOKEN"));
                assertFalse(journey.choose("gates", mission, actor, near, "ACADEMY_GATE.KANTA_TOKEN"));
                assertEquals(kanta, mission.getCurrentStage());
            }
        } finally { Global.setSector(before); }
    }

    @Test void onlyTheThreeOriginalReadableProbesAdvanceTheSharedLeadOnce() throws Exception {
        var before = Global.getSector();
        try {
            for (String actor : List.of("A", "B", "C")) {
                var world = new FourPlayerFieldReviewTest.World();
                Global.setSector(world.sector);
                var mission = new GAFindingCoureuse();
                mission.setMissionId("gaFC");
                var stage = GAFindingCoureuse.Stage.FOLLOW_THE_EXPERIMENTS;
                FourPlayerFieldReviewTest.field(mission, "currentStage", stage);
                FourPlayerFieldReviewTest.field(mission, "doNotEndMission", true);
                mission.connectWithGlobalFlag(stage, GAFindingCoureuse.Stage.SEARCH_ISIRAH, "$gaFC_searchIsirah");
                world.global.set("$gaFC_ref", mission);
                for (int i = 1; i <= 3; i++) {
                    String probeId = "probe-" + i;
                    var values = new HashMap<String, Object>();
                    values.put("$gaProbeGeneric", true);
                    var flags = ApiProxies.memory(values);
                    var probe = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                        case "isAlive" -> true;
                        case "getId" -> probeId;
                        case "getMemoryWithoutUpdate" -> flags;
                        case "getLocation" -> world.destination;
                        case "getContainingLocation" -> world.loc;
                        default -> null;
                    });
                    var mark = new BaseHubMission.ImportanceData(); mark.flag = "$gaFC_probe"; mark.entity = probe; mark.memory = flags;
                    mission.getData(stage).important.add(mark);
                }
                var leads = new AcademyCoureuseLeads(world.sector, new CareerTransfers(world.save, "H"), (player, id) -> false);
                var atSite = world.fleet(world.destination);
                assertFalse(leads.choose("chapter", mission, actor, atSite, "COUREUSE.PROBE.counterfeit"));
                for (int i = 1; i <= 3; i++) {
                    String key = "COUREUSE.PROBE.probe-" + i;
                    assertTrue(leads.choose("chapter", mission, actor, atSite, key));
                    assertFalse(leads.choose("chapter", mission, actor, atSite, key));
                }
                assertTrue(world.global.getBoolean("$gaFC_gotIsirahLeadFromProbes"));
                assertEquals(GAFindingCoureuse.Stage.SEARCH_ISIRAH, mission.getCurrentStage());
            }
        } finally { Global.setSector(before); }
    }

    @Test void prototypeResumesOnTheSameUnpopulatedGateAfterAnInterruptedWorldWrite() throws Exception {
        var previous = Global.getSector();
        try {
            var save = new HashMap<String, Object>();
            var memory = ApiProxies.memory(new HashMap<>());
            var gateMemory = ApiProxies.memory(new HashMap<>(Map.of(GateEntityPlugin.GATE_SCANNED, true)));
            var position = new Vector2f(10, 10);
            var scripts = new ArrayList<com.fs.starfarer.api.EveryFrameScript>();
            var entities = new ArrayList<CustomCampaignEntityAPI>();
            boolean[] blocked = {true};
            boolean[] populated = {true};
            var location = proxy(LocationAPI.class, (name, args) -> switch (name) {
                case "hasTag" -> populated[0];
                case "getCustomEntities" -> entities;
                case "getScripts" -> scripts;
                case "addScript" -> {
                    scripts.add((com.fs.starfarer.api.EveryFrameScript) args[0]);
                    if (blocked[0]) throw new IllegalStateException("interrupted after scheduling the native explosion");
                    yield null;
                }
                default -> null;
            });
            var plugin = new GateEntityPlugin();
            var gate = proxy(CustomCampaignEntityAPI.class, (name, args) -> switch (name) {
                case "getId" -> "prototype-site";
                case "isAlive" -> true;
                case "getCustomPlugin" -> plugin;
                case "getContainingLocation" -> location;
                case "getLocation" -> position;
                case "getLocationInHyperspace" -> new Vector2f(30_000f, 0f);
                case "getMemoryWithoutUpdate" -> gateMemory;
                default -> null;
            });
            entities.add(gate);
            var academy = proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getId" -> "academy";
                case "isInEconomy" -> true;
                case "getPrimaryEntity" -> gate;
                default -> null;
            });
            var economy = proxy(EconomyAPI.class, (name, args) -> switch (name) {
                case "getMarkets" -> List.of();
                case "getMarket" -> "academy".equals(args[0]) ? academy : null;
                default -> null;
            });
            var sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> memory;
                case "getEconomy" -> economy;
                case "getEntityById" -> "prototype-site".equals(args[0]) ? gate : null;
                case "getStarSystem" -> proxy(StarSystemAPI.class, (access, ignored) -> "getLocation".equals(access) ? new Vector2f() : null);
                default -> null;
            });
            Global.setSector(sector);
            var actor = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getContainingLocation" -> location;
                case "getLocation" -> position;
                default -> null;
            });
            var mission = new GAAtTheGates();
            mission.setMissionId("gaATG");
            FourPlayerFieldReviewTest.field(mission, "doNotEndMission", true);
            FourPlayerFieldReviewTest.field(mission, "currentStage", GAAtTheGates.Stage.FIRST_JANUS_EXPERIMENT);
            mission.connectWithGlobalFlag(GAAtTheGates.Stage.FIRST_JANUS_EXPERIMENT, GAAtTheGates.Stage.FIRST_JANUS_RESULTS,
                    "$gaATG_firstJanusResults");
            mission.connectWithGlobalFlag(GAAtTheGates.Stage.FIRST_JANUS_RESULTS, GAAtTheGates.Stage.COUREUSE_MISSION,
                    "$gaATG_getMissionFromCoureuse");
            var marker = new BaseHubMission.ImportanceData();
            marker.market = academy;
            marker.memory = memory;
            mission.getData(GAAtTheGates.Stage.FIRST_JANUS_RESULTS).important.add(marker);
            save.put(NativeCareerMissions.REFERENCES, Map.of("gate-mission", mission));
            memory.set("$gaATG_ref", mission);
            memory.set("$gaATG_useJanusPrototype", true);
            var journey = new AcademyGateJourney(sector, new CareerTransfers(save, "H"), (player, port) -> false);
            assertTrue(journey.choices(mission, "A", actor).isEmpty());
            populated[0] = false;
            var choice = journey.choices(mission, "A", actor).get(0);
            assertThrows(IllegalStateException.class, () -> journey.choose("gate-mission", mission, "A", actor, choice.id()));
            assertEquals(1, scripts.size());
            assertInstanceOf(GateExplosionScript.class, scripts.get(0));
            assertFalse(gateMemory.getBoolean("$gateExploded"));
            assertFalse(memory.getBoolean("$gaATG_didRemoteFirstJanusTest"));

            blocked[0] = false;
            var restored = new AcademyGateJourney(sector, new CareerTransfers(save, "H"), (player, port) -> "A".equals(player));
            restored.resumePrototype("wrong-mission", mission);
            assertEquals(GAAtTheGates.Stage.FIRST_JANUS_EXPERIMENT, mission.getCurrentStage());
            restored.resumePrototype("gate-mission", mission);
            assertEquals(GAAtTheGates.Stage.FIRST_JANUS_RESULTS, mission.getCurrentStage());
            assertTrue(gateMemory.getBoolean("$gateExploded"));
            assertTrue(memory.getBoolean("$gaATG_didRemoteFirstJanusTest"));
            assertFalse(memory.getBoolean("$gaATG_useJanusPrototype"));
            assertEquals(1, scripts.size());
            assertFalse(restored.choose("gate-mission", mission, "A", actor, choice.id()));
            assertFalse(restored.choose("gate-mission", mission, "B", actor, "ACADEMY_GATE.REPORT_EXPERIMENT"));
            assertTrue(restored.choose("gate-mission", mission, "A", actor, "ACADEMY_GATE.REPORT_EXPERIMENT"));
            assertEquals(GAAtTheGates.Stage.COUREUSE_MISSION, mission.getCurrentStage());
        } finally { Global.setSector(previous); }
    }

    @Test void theGuestTakesThePrototypeFromBairdTestsAnOriginalGateAndReportsOnTheSameMission() throws Exception {
        var previous = Global.getSector();
        Global.setFactory(AcademyMainStoryTest.bairdFactory());
        try {
            var f = new AcademyMainStoryTest.Fixture(true);
            f.enableNativeChapterStarts();
            f.sites.system("askonia", new Vector2f(), Set.of());
            var remote = f.sites.system("unpopulated-prototype-system", new Vector2f(26_000, 0), Set.of());
            var flags = ApiProxies.memory(new HashMap<>());
            var plugin = new GateEntityPlugin();
            var gate = proxy(CustomCampaignEntityAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getId", "getName" -> "prototype-original-gate";
                case "getContainingLocation", "getStarSystem" -> remote;
                case "getLocation" -> new Vector2f();
                case "getLocationInHyperspace" -> remote.getLocation();
                case "getCustomPlugin" -> plugin;
                case "getMemoryWithoutUpdate" -> flags;
                default -> null;
            });
            f.sites.entities.put(gate.getId(), gate);
            f.sites.entityPlugins.put(gate.getId(), plugin);
            var academy = f.sector.getEntityById(AcademyMainStory.STATION);
            var baird = f.sector.getImportantPeople().getPerson(People.BAIRD);
            f.position("A", academy, "ga_market");
            f.position("B", academy, "ga_market");
            f.global.set("$gaKA_missionCompleted", true);
            f.global.set("$gaFC_missionCompleted", true);
            f.global.set("$gaPZ_missionCompleted", true);
            f.global.set(GAProjectZiggurat.SCANNED_ZIGGURAT, true);
            var authority = f.authority(f.transfers);
            f.perform(authority, "A", f.choice(authority, "A", "GATES"), "GATES", "已接取");
            var mission = assertInstanceOf(GAAtTheGates.class, f.global.get("$gaATG_ref"));
            String id = NativeCareerMissions.savedIdentity(f.sector, mission);
            mission.setCurrentStage(GAAtTheGates.Stage.DO_SCANS, null, null);
            f.global.set("$gaATG_gotDaudDeal", true);
            f.global.set("$numGatesScanned", 6);
            f.global.set("$gaATG_scannedSixGates", true);
            mission.checkStageChangesAndTriggers(null, null);
            assertEquals(GAAtTheGates.Stage.RETURN_WITH_DEAL_AND_SCANS, mission.getCurrentStage());
            assertTrue(mission.getData(mission.getCurrentStage()).important.stream().anyMatch(marker -> marker.person == baird));

            var market = baird.getMarket();
            f.sites.postholders.put(market.getId(), List.of(baird));
            String receive = "ACADEMY_GATE.PROTOTYPE";
            authority.scan();
            f.withoutChoice(authority, "B", id, receive);
            f.perform(authority, "A", f.card(authority, "A", id), receive, "已登记");
            assertEquals(GAAtTheGates.Stage.FIRST_JANUS_EXPERIMENT, mission.getCurrentStage());

            f.position("A", gate, "");
            f.position("B", gate, "");
            String test = "ACADEMY_GATE.TEST." + CareerBoard.hash(gate.getId());
            f.withoutChoice(authority, "A", id, test);
            flags.set(GateEntityPlugin.GATE_SCANNED, true);
            f.withoutChoice(authority, "B", id, test);
            f.perform(authority, "A", f.card(authority, "A", id), test, "已登记");
            assertEquals(GAAtTheGates.Stage.FIRST_JANUS_RESULTS, mission.getCurrentStage());
            assertFalse(f.global.getBoolean("$gaATG_useJanusPrototype"));
            assertTrue(f.global.getBoolean("$gaATG_didRemoteFirstJanusTest"));
            assertTrue(flags.getBoolean("$gateExploded"));
            assertEquals(1, f.sites.locationScripts.get(remote).stream().filter(GateExplosionScript.class::isInstance).count());

            var recovered = f.authority(new CareerTransfers(f.save, "room"));
            recovered.scan();
            String report = "ACADEMY_GATE.REPORT_EXPERIMENT";
            f.withoutChoice(recovered, "A", id, report);
            f.position("A", academy, "ga_market");
            f.position("B", academy, "ga_market");
            f.withoutChoice(recovered, "B", id, report);
            f.perform(recovered, "A", f.card(recovered, "A", id), report, "已登记");
            assertEquals(GAAtTheGates.Stage.COUREUSE_MISSION, mission.getCurrentStage());
            assertSame(mission, f.global.get("$gaATG_ref"));
            f.withoutChoice(recovered, "A", id, report);
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
        }
    }

    @Test void celestialPatrolRemembersItsOriginalFleetAndActualPayerBeforeAndAfterTheScan() throws Exception {
        var before = Global.getSector();
        try {
            for (String actor : List.of("A", "B", "C")) {
                var world = new FourPlayerFieldReviewTest.World();
                Global.setSector(world.sector);
                var patrolMemory = ApiProxies.memory(new HashMap<>(java.util.Map.of("$gaCO_patherPermanentFlag", true)));
                var fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                    case "getId" -> "native-pather";
                    case "getName" -> "Left Path";
                    case "isAlive" -> true;
                    case "getContainingLocation" -> world.loc;
                    case "getLocation" -> world.destination;
                    case "getMemoryWithoutUpdate" -> patrolMemory;
                    case "getFaction" -> proxy(FactionAPI.class, (m, a) -> "getId".equals(m) ? "luddic_path" : null);
                    default -> null;
                });
                var mission = new GACelestialObject();
                mission.setMissionId("gaCO");
                FourPlayerFieldReviewTest.field(mission, "currentStage", GACelestialObject.Stage.GO_TO_OBJECT);
                world.global.set("$gaCO_ref", mission);
                var marker = new BaseHubMission.ImportanceData(); marker.flag = "$gaCO_patherMissionInProgress"; marker.entity = fleet;
                marker.memory = patrolMemory;
                mission.getData(mission.getCurrentStage()).important.add(marker);
                NativeIndependentStory.field(GACelestialObject.class, "patherTithe", int.class).set(mission, 12_500);
                var fares = new CareerTransfers(world.save, "H");
                var visitor = world.fleet(world.destination);
                var ops = new AcademyCelestialPatrol(world.sector, fares, player -> actor.equals(player) ? visitor : null);
                ops.observe("scan", mission, actor);
                var beforeScan = ops.cards(actor).get(0);
                assertEquals(List.of("EJECT", "CONVINCE", "RESIST"), beforeScan.choices().stream().map(CareerBoard.Choice::id).toList());
                assertTrue(ops.cards("H").isEmpty());
                FourPlayerFieldReviewTest.field(mission, "currentStage", GACelestialObject.Stage.COMPLETED);
                world.global.unset("$gaCO_ref");
                var afterScan = ops.cards(actor).get(0);
                assertEquals(List.of("TITHE", "RESIST"), afterScan.choices().stream().map(CareerBoard.Choice::id).toList());
                ops.choose(beforeScan, actor, "CONVINCE");
                assertTrue(fares.pending(actor).isEmpty());
                ops.choose(afterScan, actor, "TITHE");
                ops.choose(afterScan, actor, "TITHE");
                assertEquals(List.of(-12_500), fares.pending(actor).stream().map(CareerTransfers.Effect::quantity).toList());
                assertTrue(fares.pending("H").isEmpty());
            }
        } finally { Global.setSector(before); }
    }
}
