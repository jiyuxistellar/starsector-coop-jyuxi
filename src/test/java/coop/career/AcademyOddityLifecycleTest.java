package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADetectHyperspaceOddity;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADetectHyperspaceOddity.Stage;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMission;
import com.fs.starfarer.api.impl.campaign.world.NamelessRock;
import com.fs.starfarer.api.loading.PersonMissionSpec;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import org.junit.jupiter.api.Test;
import org.json.JSONObject;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;

import java.util.*;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class AcademyOddityLifecycleTest {
    @Test
    void lateSeatTakesTheSameQuestWithoutTakingTheFirstTravelersPayOrPromise() throws Exception {
        var oldSector = Global.getSector();
        var oldFactory = Global.getFactory();
        var oldSettings = Global.getSettings();
        try {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            Global.setFactory(CareerEngineFixture.factory());
            var world = new World();
            world.load();
            world.position(world.array);
            CoopGuestMirrorHandle.clearIfSame("B", world.captain);
            var discovery = world.discovery();
            discovery.observe("A", Map.of("oddityArrayFirst", 1));
            var offer = discovery.cards("A").get(0);
            assertTrue(discovery.execute("A", offer, "ask-elek").startsWith("已接续"));
            var quest = assertInstanceOf(GADetectHyperspaceOddity.class, world.global.get("$gaDHO_ref"));
            String id = NativeCareerMissions.savedIdentity(world.sector, quest);
            world.position(world.port);
            CoopGuestMirrorHandle.clearIfSame("B", world.captain);
            world.perform(quest, "ODDITY_ARRAY_50");
            world.perform(quest, "ODDITY_PROMISE_LIE");
            var ledger = new CareerTransfers(world.save, "H");
            assertEquals(List.of(50_000), credits(ledger, "A"));
            assertEquals(1, ledger.pending("A").stream().filter(e -> NativeIndependentStory.ODDITY_PROMISE.equals(e.kind())).count());
            var oldBoard = world.newAuthority();
            oldBoard.scan();
            var release = card(oldBoard, "A", id);
            assertTrue(release.choices().stream().anyMatch(choice -> "RELEASE".equals(choice.id())));
            assertEquals("已处理", oldBoard.execute("A", release, "RELEASE"));
            CoopGuestMirrorHandle.clearIfSame("A", world.captain);

            world.position(world.rock);
            var board = world.newAuthority();
            board.scan();
            var take = card(board, "B", id);
            assertTrue(take.choices().stream().anyMatch(choice -> "TAKE".equals(choice.id())));
            assertEquals("已处理", board.execute("B", take, "TAKE"));
            assertSame(quest, board.activeIntel().get(id));
            assertEquals("B", CareerBoard.table(world.save, "owners").get(id));
            var next = world.waypoints().choice(quest, "B", "B", null);
            assertNotNull(next);
            assertNull(world.waypoints().choice(quest, "B", "A", null));
            world.waypoints().execute(quest, "B", "B", next.id(), null);
            world.position(world.hull);
            world.perform(quest, "B", "ODDITY_HULL");
            world.position(world.port);
            world.perform(quest, "B", "ODDITY_HAZARD");
            assertEquals(Stage.COMPLETED, quest.getCurrentStage());
            board.scan();
            assertEquals(List.of(50_000), credits(ledger, "A"));
            assertEquals(List.of(25_000), credits(ledger, "B"));
            assertTrue(ledger.pending("B").stream().noneMatch(e -> NativeIndependentStory.ODDITY_PROMISE.equals(e.kind())));
            assertTrue(ledger.pending("H").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(oldSector);
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
        }
    }

    private static List<Integer> credits(CareerTransfers ledger, String actor) {
        return ledger.pending(actor).stream().filter(e -> "CREDITS".equals(e.kind()))
                .map(CareerTransfers.Effect::quantity).toList();
    }

    private static CareerBoard.Card card(NativeCareerMissions board, String actor, String id) {
        return board.cards(actor).stream().filter(row -> row.id().equals(id)).findFirst().orElseThrow();
    }

    @ParameterizedTest
    @ValueSource(strings = {"answer-elek", "ask-elek", "enter-abyss", "decline-twice"})
    void actualNativeAcceptanceContinuesToTheCreditOrRefusalAfterReload(String scenario) throws Exception {
        var oldSector = Global.getSector();
        var oldFactory = Global.getFactory();
        var oldSettings = Global.getSettings();
        try {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            Global.setFactory(CareerEngineFixture.factory());
            var world = new World();
            world.load();
            boolean decline = "decline-twice".equals(scenario);
            String route = decline ? "answer-elek" : scenario;
            var discovery = world.discovery();
            boolean invite = route.equals("answer-elek");
            if ("enter-abyss".equals(route)) {
                world.position(world.rock);
                world.rock.getMemoryWithoutUpdate().set("$visited", true);
                assertTrue(discovery.cards("A").isEmpty());
                assertNull(world.global.get("$gaDHO_ref"));
            }
            world.position(invite ? world.port : world.array);
            discovery.observe("A", invite ? Map.of("oddityInvitationPort", "academy") : Map.of("oddityArrayFirst", 1));
            var offer = discovery.cards("A").get(0);
            assertTrue(discovery.cards("B").isEmpty());
            assertTrue(discovery.execute("A", offer, route).startsWith("已接"));
            var mission = assertInstanceOf(GADetectHyperspaceOddity.class, world.global.get("$gaDHO_ref"));
            assertEquals(GADetectHyperspaceOddity.class, mission.getClass());
            assertTrue(world.intel.contains(mission));
            String id = NativeCareerMissions.savedIdentity(world.sector, mission);
            assertEquals("A", CareerBoard.table(world.save, "owners").get(id));
            assertNotNull(id);
            world.discovery().advance();

            if (invite) {
                assertEquals(Stage.VISIT_ELEK, mission.getCurrentStage());
                if (decline) {
                    world.perform(mission, "ODDITY_START_DECLINE");
                    assertEquals(Stage.VISIT_ELEK, mission.getCurrentStage());
                    world.discovery().advance();
                    assertTrue(world.global.getBoolean("$gaDHO_rejectedOffer"));
                    world.perform(mission, "ODDITY_START_DECLINE_AGAIN");
                    assertEquals(Stage.FAILED, mission.getCurrentStage());
                    assertFalse(mission.getResult().success);
                    assertTrue(new CareerTransfers(world.save, "H").pending("A").stream().noneMatch(e -> "CREDITS".equals(e.kind())));
                    return;
                }
                world.perform(mission, "ODDITY_START_100");
                assertEquals(Stage.GO_TO_ARRAY, mission.getCurrentStage());
                world.position(world.array);
                world.waypoint(mission);
                assertEquals(Stage.GO_TO_LOCATION, mission.getCurrentStage());
            } else if (route.equals("ask-elek")) {
                assertEquals(Stage.ARRAY_THEN_ELEK, mission.getCurrentStage());
                world.position(world.port);
                world.perform(mission, "ODDITY_ARRAY_DECLINE");
                world.perform(mission, "ODDITY_PROMISE_TRUTH");
                assertEquals(Stage.GO_TO_LOCATION, mission.getCurrentStage());
            } else {
                assertEquals(Stage.ARRAY_THEN_ABYSS, mission.getCurrentStage());
            }

            world.position(world.rock);
            world.waypoint(mission);
            assertEquals(Stage.INVESTIGATE_SHIP, mission.getCurrentStage());
            world.position(world.hull);
            world.perform(mission, "ODDITY_HULL");
            assertEquals(Stage.RETURN_TO_ELEK, mission.getCurrentStage());
            world.position(world.port);
            var finalChoice = invite ? "ODDITY_HAZARD" : route.equals("ask-elek") ? "ODDITY_REPORT" : "ODDITY_ABYSS_100";
            world.perform(mission, finalChoice);
            assertEquals(Stage.COMPLETED, mission.getCurrentStage());
            assertTrue(mission.getResult().success);
            world.waypoints().reconcile(Map.of(id, mission), Map.of(id, "A"));
            var ledger = new CareerTransfers(world.save, "H");
            var expected = invite ? List.of(125_000) : route.equals("ask-elek") ? List.<Integer>of() : List.of(100_000);
            assertEquals(expected, ledger.pending("A").stream().filter(e -> "CREDITS".equals(e.kind()))
                    .map(CareerTransfers.Effect::quantity).toList());
            assertTrue(ledger.pending("B").isEmpty());
            assertTrue(ledger.pending("H").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(oldSector);
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
        }
    }

    static final class World {
        final Map<String,Object> save = new HashMap<>();
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final SectorAPI engine = CareerEngineFixture.sector(save, intel);
        final MemoryAPI global = engine.getMemoryWithoutUpdate();
        final MemoryAPI character = memory(new HashMap<>());
        final Map<String,SectorEntityToken> sites = new HashMap<>();
        final StarSystemAPI settled = system("settled");
        final StarSystemAPI sensor = system("sensor");
        final StarSystemAPI abyss = system(NamelessRock.NAMELESS_ROCK_LOCATION_ID);
        final SectorEntityToken port = entity("academy-berth", settled);
        final SectorEntityToken array = entity("native-array", sensor);
        final SectorEntityToken rock = entity("nameless_rock", abyss);
        final SectorEntityToken hull = entity("native-onslaught", abyss);
        final PersonAPI elek = proxy(PersonAPI.class, this::elek);
        final MarketAPI academy = market("academy", port);
        final MarketAPI planet = market("rock", rock);
        final SectorAPI sector = proxy(SectorAPI.class, this::query);
        final Map<String,IntelInfoPlugin> references = new HashMap<>();
        final NativeCareerMissions authority;
        CampaignFleetAPI captain;
        String dock = "";

        World() {
            save.put(NativeCareerMissions.REFERENCES, references);
            save.put(NamelessRock.ONESLAUGHT_SENSOR_ARRAY, array);
            array.getMemoryWithoutUpdate().set(NamelessRock.ONESLAUGHT_SENSOR_ARRAY, true);
            rock.getMemoryWithoutUpdate().set("$namelessRock", true);
            hull.getMemoryWithoutUpdate().set("$onslaughtMkI", true);
            global.set("$daysSinceStart", 400f, 0);
            authority = newAuthority();
        }

        NativeCareerMissions newAuthority() {
            var ledger = new CareerTransfers(save, "H");
            return new NativeCareerMissions(sector, "H", actor -> CoopGuestMirrorHandle.current(actor) != null,
                    () -> 100L, () -> 1000L, ledger,
                    new CareerEntitlements(save, ledger, null), this::docked);
        }

        void load() throws Exception {
            Global.setSector(sector);
            var spec = new PersonMissionSpec(new JSONObject().put("mission id", "gaDHO").put("plugin", "fixture")) {
                @Override public HubMission createMission() {
                    var mission = new GADetectHyperspaceOddity();
                    mission.setMissionId("gaDHO");
                    return mission;
                }
            };
            Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
                case "getMissionSpec" -> "gaDHO".equals(args[0]) ? spec : null;
                case "getColor" -> java.awt.Color.WHITE;
                case "getAllBarEventSpecs" -> List.of();
                default -> null;
            }));
            new BarEventManager();
        }

        NativeOddityDiscovery discovery() {
            return new NativeOddityDiscovery(sector, "H", (mission, actor) -> {
                // The original trigger has already found its entrance. This fixture has no campaign fleet generator.
                mission.getTriggers().removeIf(trigger -> trigger.getStages().contains(Stage.VISIT_ELEK));
                return authority.registerOddityDiscovery(mission, actor);
            }, this::docked);
        }

        NativeStoryWaypoints waypoints() {
            return new NativeStoryWaypoints(sector, "H", CoopGuestMirrorHandle::current, this::docked,
                    new CareerTransfers(save, "H"));
        }

        private boolean docked(String actor, String market) {
            return CoopGuestMirrorHandle.current(actor) == captain && dock.equals(market);
        }

        void position(SectorEntityToken target) {
            dock = target == port ? "academy" : "";
            captain = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getContainingLocation" -> target.getContainingLocation();
                case "getLocation" -> target.getLocation();
                case "isAlive", "isTransponderOn" -> true;
                default -> null;
            });
            CoopGuestMirrorHandle.publish("A", captain);
            CoopGuestMirrorHandle.publish("B", captain);
        }

        void waypoint(GADetectHyperspaceOddity mission) {
            var steps = waypoints();
            assertNull(steps.choice(mission, "A", "B", null));
            var choice = steps.choice(mission, "A", "A", null);
            assertNotNull(choice);
            steps.execute(mission, "A", "A", choice.id(), null);
        }

        void perform(GADetectHyperspaceOddity mission, String choice) {
            perform(mission, "A", choice);
        }

        void perform(GADetectHyperspaceOddity mission, String actor, String choice) {
            var steps = waypoints();
            var option = steps.choices(mission, actor, actor, null).stream()
                    .filter(row -> row.id().endsWith(choice)).findFirst().orElseThrow();
            assertTrue(steps.choices(mission, actor, "A".equals(actor) ? "B" : "A", null).isEmpty());
            steps.execute(mission, actor, actor, option.id(), null);
        }

        private Object query(String method, Object[] args) {
            return switch (method) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> global;
                case "getIntelManager" -> engine.getIntelManager();
                case "getListenerManager" -> engine.getListenerManager();
                case "getCampaignUI" -> engine.getCampaignUI();
                case "getStarSystem" -> NamelessRock.NAMELESS_ROCK_LOCATION_ID.equals(args[0]) ? abyss : sensor;
                case "getEntityById" -> sites.get(args[0]);
                case "getImportantPeople" -> proxy(ImportantPeopleAPI.class, (name, values) -> switch (name) {
                    case "getPerson" -> People.ELEK.equals(values[0]) ? elek : null;
                    case "getData" -> proxy(ImportantPeopleAPI.PersonDataAPI.class, (key, supplied) -> elek);
                    default -> null;
                });
                case "getCharacterData" -> proxy(CharacterDataAPI.class, (name, values) -> switch (name) {
                    case "getAbilities" -> Set.of(Abilities.TRANSVERSE_JUMP);
                    case "getMemoryWithoutUpdate" -> character;
                    default -> null;
                });
                case "getEconomy" -> proxy(EconomyAPI.class, (name, values) -> "getMarket".equals(name) && "academy".equals(values[0])
                        ? academy : null);
                default -> null;
            };
        }

        private Object elek(String method, Object[] args) {
            return switch (method) {
                case "getId" -> People.ELEK;
                case "getMarket" -> academy;
                case "getNameString" -> "Elek";
                case "getMemoryWithoutUpdate" -> global;
                default -> null;
            };
        }

        private StarSystemAPI system(String id) {
            var point = proxy(JumpPointAPI.class, (name, args) -> "getLocation".equals(name) ? new Vector2f(5000f, 0f) : null);
            return proxy(StarSystemAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id;
                case "getLocation" -> new Vector2f();
                case "getJumpPoints" -> List.of(point);
                case "getAllEntities" -> NamelessRock.NAMELESS_ROCK_LOCATION_ID.equals(id) ? List.of(rock, hull) : List.of();
                case "getEntityById" -> sites.get(args[0]);
                default -> null;
            });
        }

        private SectorEntityToken entity(String id, StarSystemAPI system) {
            var flags = memory(new HashMap<>());
            var entity = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getId", "getName" -> id;
                case "getMemoryWithoutUpdate" -> flags;
                case "getStarSystem", "getContainingLocation" -> system;
                case "getLocation" -> new Vector2f();
                case "getMarket" -> "nameless_rock".equals(id) ? planet : "academy-berth".equals(id) ? academy : null;
                default -> null;
            });
            sites.put(id, entity);
            return entity;
        }

        private MarketAPI market(String id, SectorEntityToken site) {
            return proxy(MarketAPI.class, (method, args) -> switch (method) {
                case "getId", "getName" -> id;
                case "getFactionId" -> "independent";
                case "getSize" -> 5;
                case "getDaysInExistence" -> 180f;
                case "getPrimaryEntity" -> site;
                case "isInEconomy" -> true;
                case "getPeopleCopy" -> List.of(elek);
                case "hasCondition" -> Conditions.COMM_RELAY.equals(args[0]);
                case "isPlanetConditionMarketOnly" -> "rock".equals(id);
                default -> null;
            });
        }
    }
}
