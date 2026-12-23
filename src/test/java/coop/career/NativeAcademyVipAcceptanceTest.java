package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.campaign.PersonImportance;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionCreator;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers;
import com.fs.starfarer.api.util.MutableValue;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativeAcademyVipAcceptanceTest {
    @ParameterizedTest @ValueSource(strings = {"BASIC", "BASIC_AMBUSH", "KANTA", "KANTA_AMBUSH"})
    void exactNativeMissionIsCreatedAcceptedByTheGuestAndDeliveredAtItsOriginalPort(String branch) {
        var previousSector = Global.getSector();
        var previousSettings = Global.getSettings();
        var previousFactory = Global.getFactory();
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
            case "getCurrentState" -> GameState.CAMPAIGN;
            case "getColor" -> java.awt.Color.WHITE;
            case "getFloat" -> "unitsPerLightYear".equals(args[0]) ? 2000f : 0f;
            default -> null;
        }));
        float kantaRoll = GADeliverVIP.PROB_KANTA;
        float pirates = GADeliverVIP.PROB_PIRATE_KIDNAPPER;
        float mercenaries = GADeliverVIP.PROB_MERC_KIDNAPPER;
        try {
            var f = new World();
            Global.setSector(f.sector);
            Global.setFactory(proxy(FactoryAPI.class, (name, args) ->
                    name.equals("createMemory") ? ApiProxies.memory(new HashMap<>()) : null));
            boolean kanta = branch.startsWith("KANTA");
            boolean ambush = branch.endsWith("AMBUSH");
            GADeliverVIP.PROB_KANTA = kanta ? 1f : 0f;
            GADeliverVIP.PROB_PIRATE_KIDNAPPER = ambush ? 1f : 0f;
            GADeliverVIP.PROB_MERC_KIDNAPPER = ambush ? 1f : 0f;

            var mission = new GADeliverVIP();
            mission.setMissionId("gaVIP");
            mission.setGenRandom(new Random(93));
            mission.setPersonOverride(f.officer);
            mission.setCreator(proxy(HubMissionCreator.class, (name, args) -> switch (name) {
                case "getSpecId" -> "gaVIP";
                case "getAcceptedTimeoutDuration" -> 40f;
                default -> null;
            }));
            mission.createAndAbortIfFailed(f.academy.market, false);
            assertFalse(mission.isMissionCreationAborted());
            assertSame(mission, f.memory.get(CoopAcademyVipDelivery.REFERENCE));
            var originalPort = kanta ? f.kantaDen : f.colony;
            assertSame(originalPort.market, CoopAcademyVipDelivery.destination(mission));
            assertEquals(ambush ? 1 : 0, mission.getTriggers().size());
            if (ambush) assertTrue(mission.getTriggers().get(0).getActions().stream().anyMatch(
                    HubMissionWithTriggers.SpawnFleetAtPickedLocationAction.class::isInstance));
            f.hub.getOfferedMissions().add(mission);

            var authority = f.authority();
            var displayed = authority.cards("A").stream()
                    .filter(card -> card.choices().stream().anyMatch(choice -> AcademyResearchOffers.ACCEPT.equals(choice.id())))
                    .findFirst().orElseThrow();
            assertFalse(authority.execute("B", displayed, AcademyResearchOffers.ACCEPT).contains("已接取"));
            assertNull(mission.getCurrentStage());
            assertTrue(authority.execute("A", displayed, AcademyResearchOffers.ACCEPT).contains("已接取"));
            assertEquals(List.of(mission), f.intel);
            assertEquals(List.of(mission), f.scripts);
            assertTrue(f.hub.getOfferedMissions().isEmpty());
            assertEquals(GADeliverVIP.Stage.DELIVER_VIP, mission.getCurrentStage());
            assertEquals(kanta, f.memory.getBoolean("$gaVIP_workingForKanta"));
            var id = NativeCareerMissions.savedIdentity(f.sector, mission);
            var custody = new ResearchCustody(f.save);
            assertEquals("A", custody.get(id).executor());
            assertEquals("HELD", custody.get(id).state());
            assertEquals(0f, mission.getRepPenaltyFailurePerson(), "first acceptance must bind the guest's failure standing");
            if (ambush) {
                var trigger = mission.getTriggers().get(0);
                var range = assertInstanceOf(CoopKallichorePatrol.GuestRange.class, trigger.getCondition());
                assertTrue(range.follows("A"));
                assertFalse(range.conditionsMet());
                f.position = originalPort.position;
                f.here = f.hyperspace;
                assertTrue(range.conditionsMet());
                f.position = f.academy.position;
                f.here = f.academy.system;
            }
            assertTrue(f.ledger.pending("A").isEmpty());
            f.position = originalPort.position;
            f.here = originalPort.system;
            f.dock = originalPort.market.getId();
            var restored = f.authority();
            restored.scan();
            if (kanta) {
                var pirate = f.pirate("kanta-route-pirate", originalPort, 45f);
                var unapproached = f.pirate("another-pirate", originalPort, 2500f);
                String prefix = "VIP_KEEP_PASSENGER:KANTA_INFO.";
                var choices = restored.cards("A").stream().filter(card -> id.equals(card.id())).findFirst().orElseThrow();
                var inform = choices.choices().stream().map(CareerBoard.Choice::id).filter(value -> value.startsWith(prefix)).toList();
                assertEquals(1, inform.size());
                assertFalse(restored.execute("B", choices, inform.get(0)).contains("已向"));
                assertFalse(pirate.getMemoryWithoutUpdate().getBoolean(MemFlags.MEMORY_KEY_AVOID_PLAYER_SLOWLY));
                assertTrue(restored.execute("A", choices, inform.get(0)).contains("已向"));
                assertTrue(pirate.getMemoryWithoutUpdate().getBoolean(MemFlags.MEMORY_KEY_AVOID_PLAYER_SLOWLY));
                assertTrue(pirate.getMemoryWithoutUpdate().getBoolean(MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE));
                assertFalse(unapproached.getMemoryWithoutUpdate().getBoolean(MemFlags.MEMORY_KEY_AVOID_PLAYER_SLOWLY));
                assertTrue(custody.deliverable(custody.get(id), "A"));
                assertFalse(restored.execute("A", choices, inform.get(0)).contains("已向"));
            }
            var delivery = restored.cards("A").stream().filter(card -> id.equals(card.id())
                    && card.choices().stream().anyMatch(choice -> CoopAcademyVipDelivery.CHOICE.equals(choice.id())))
                    .findFirst().orElseThrow();
            assertTrue(restored.execute("A", delivery, CoopAcademyVipDelivery.CHOICE).contains("已交接"));
            assertEquals(GADeliverVIP.Stage.COMPLETED, mission.getCurrentStage());
            assertTrue(mission.getResult().success);
            assertEquals(mission.getCreditsReward(), mission.getResult().reward);
            assertEquals(mission.getCreditsReward(), f.hostCredits.get());
            var guest = f.ledger.pending("A");
            var deliveredTo = kanta ? "kanta" : "native-vip-contact";
            assertTrue(guest.stream().anyMatch(effect -> effect.payload().contains(deliveredTo)));
            assertEquals(4, guest.stream().filter(effect -> PersonalStoryStanding.KIND.equals(effect.kind())).count());
            assertTrue(f.ledger.pending("H").isEmpty());
            assertTrue(f.ledger.pending("B").isEmpty());
            restored.scan();
            assertEquals(guest, f.ledger.pending("A"));
        } finally {
            GADeliverVIP.PROB_KANTA = kantaRoll;
            GADeliverVIP.PROB_PIRATE_KIDNAPPER = pirates;
            GADeliverVIP.PROB_MERC_KIDNAPPER = mercenaries;
            CoopGuestMirrorHandle.clear();
            Global.setSector(previousSector);
            Global.setSettings(previousSettings);
            Global.setFactory(previousFactory);
        }
    }

    record Port(MarketAPI market, StarSystemAPI system, Vector2f position) {}

    static final class World {
        final Map<String, Object> save = new HashMap<>();
        final Map<String, PersonAPI> people = new HashMap<>();
        final Map<String, Port> ports = new HashMap<>();
        final Map<String, FactionAPI> factions = new HashMap<>();
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final List<Object> scripts = new ArrayList<>();
        final Map<LocationAPI, List<CampaignFleetAPI>> piratesByLocation = new HashMap<>();
        final MemoryAPI memory = ApiProxies.memory(new HashMap<>());
        final MutableValue hostCredits = new MutableValue(0);
        final CareerTransfers ledger = new CareerTransfers(save, "H");
        final LocationAPI hyperspace = proxy(LocationAPI.class, (name, args) -> name.equals("getFleets") ? List.of() : null);
        final Port academy, colony, kantaDen;
        final PersonAPI officer, nativeClient;
        final BaseMissionHub hub;
        final SectorAPI sector;
        Vector2f position;
        LocationAPI here;
        String dock = "";

        World() {
            for (String id : List.of("independent", "hegemony", "pirates", "tritachyon", "persean", "player")) {
                factions.put(id, proxy(FactionAPI.class, (name, args) -> switch (name) {
                    case "getId", "getDisplayNameWithArticle" -> id;
                    case "createRandomPerson" -> people.get("kanta");
                    default -> null;
                }));
            }
            academy = port("galatia_academy", "galatia", "independent", 10);
            academy.market.getMemoryWithoutUpdate().set(BaseMissionHub.MISSION_ANGLE_KEY, 0f);
            colony = port("original-colony", "actual-system", "hegemony", 200_000);
            kantaDen = port("kantas_den", "kanta-system", "pirates", 300_000);
            officer = person(People.SEBESTYEN, academy.market);
            nativeClient = person("native-vip-contact", colony.market);
            person("kanta", kantaDen.market);
            hub = new BaseMissionHub(officer);
            BaseMissionHub.set(officer, hub);
            position = academy.position;
            here = academy.system;
            var hostFleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId" -> "H"; case "isAlive" -> true;
                case "getLocation", "getLocationInHyperspace" -> new Vector2f(-200_000, 0);
                case "getCargo" -> proxy(CargoAPI.class, (method, values) -> method.equals("getCredits") ? hostCredits : null);
                case "getLogistics" -> proxy(com.fs.starfarer.api.fleet.FleetLogisticsAPI.class,
                        (method, values) -> method.equals("getFuelCostPerLightYear") ? 1f : null);
                case "getContainingLocation" -> hyperspace;
                default -> null;
            });
            var guest = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId" -> "A"; case "isAlive" -> true;
                case "isInHyperspace" -> here == hyperspace;
                case "getLocation", "getLocationInHyperspace" -> position;
                case "getContainingLocation" -> here;
                default -> null;
            });
            CoopGuestMirrorHandle.publish("A", guest);
            CoopGuestMirrorHandle.publish("B", hostFleet);
            var personData = proxy(ImportantPeopleAPI.PersonDataAPI.class, (name, args) ->
                    name.equals("getPerson") ? people.get(nativeClient.getId()) : null);
            var kantaData = proxy(ImportantPeopleAPI.PersonDataAPI.class, (name, args) ->
                    name.equals("getPerson") ? people.get("kanta") : null);
            var registry = proxy(ImportantPeopleAPI.class, (name, args) -> switch (name) {
                case "getPerson" -> args.length == 1 ? people.get(args[0]) : personData;
                case "getData" -> "kanta".equals(args[0]) ? kantaData : personData;
                case "isLastGetPersonResultWasExistingPerson" -> true;
                default -> null;
            });
            var economy = proxy(EconomyAPI.class, (name, args) -> switch (name) {
                case "getMarket" -> ports.containsKey(args[0]) ? ports.get(args[0]).market : null;
                case "getMarketsCopy" -> ports.values().stream().map(Port::market).toList();
                default -> null;
            });
            var stock = CareerEngineFixture.sector(save, intel);
            var clock = proxy(CampaignClockAPI.class, (name, args) -> switch (name) {
                case "getTimestamp" -> 100L;
                case "convertToDays" -> args[0];
                default -> null;
            });
            var character = proxy(CharacterDataAPI.class, (name, args) -> name.startsWith("getMemory")
                    ? ApiProxies.memory(new HashMap<>(Map.of("$metBaird", true))) : null);
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getEconomy" -> economy;
                case "getHyperspace", "getCurrentLocation" -> hyperspace;
                case "getStarSystem" -> "galatia".equals(args[0]) ? academy.system : null;
                case "getEntityById" -> ports.containsKey(args[0]) ? ports.get(args[0]).market.getPrimaryEntity() : null;
                case "getIntelManager" -> stock.getIntelManager();
                case "getCampaignUI" -> stock.getCampaignUI();
                case "getListenerManager" -> stock.getListenerManager();
                case "getMemoryWithoutUpdate", "getPlayerMemoryWithoutUpdate" -> memory;
                case "getPlayerFleet" -> hostFleet;
                case "getImportantPeople" -> registry;
                case "getFaction" -> factions.get(args[0]);
                case "getPlayerFaction" -> factions.get("player");
                case "getCharacterData" -> character;
                case "getClock" -> clock;
                case "getScripts" -> List.copyOf(scripts);
                case "addScript" -> { scripts.add(args[0]); yield null; }
                case "adjustPlayerReputation" -> throw new AssertionError("guest standing was applied to the host");
                default -> null;
            });
        }

        Port port(String id, String systemName, String faction, float coordinate) {
            var location = new Vector2f(coordinate, 0);
            var marketMemory = ApiProxies.memory(new HashMap<>());
            var anchor = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getLocation", "getLocationInHyperspace" -> location;
                case "getContainingLocation" -> hyperspace;
                default -> null;
            });
            var system = proxy(StarSystemAPI.class, (name, args) -> switch (name) {
                case "getId", "getName", "getNameWithNoType", "getNameWithLowercaseTypeShort" -> systemName;
                case "getLocation" -> location;
                case "getHyperspaceAnchor" -> anchor;
                case "getFleets" -> piratesByLocation.getOrDefault(ports.get(id).system, List.of());
                default -> null;
            });
            var target = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id;
                case "isAlive" -> true;
                case "getContainingLocation", "getStarSystem" -> system;
                case "getLocation", "getLocationInHyperspace" -> location;
                case "getMarket" -> ports.get(id).market;
                case "getMemoryWithoutUpdate" -> marketMemory;
                default -> null;
            });
            var entry = proxy(CommDirectoryEntryAPI.class, (name, args) -> null);
            var directory = proxy(CommDirectoryAPI.class, (name, args) -> name.equals("getEntryForPerson") ? entry : null);
            var market = proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id;
                case "getFaction" -> factions.get(faction); case "getFactionId" -> faction;
                case "getStarSystem", "getContainingLocation" -> system;
                case "getPrimaryEntity" -> target;
                case "getLocationInHyperspace" -> location;
                case "getMemoryWithoutUpdate" -> marketMemory;
                case "getCommDirectory" -> directory;
                case "getPeopleCopy" -> people.values().stream().filter(p -> p.getMarket() == ports.get(id).market).toList();
                case "isInEconomy" -> true;
                default -> null;
            });
            var port = new Port(market, system, location);
            ports.put(id, port);
            return port;
        }

        PersonAPI person(String id, MarketAPI market) {
            var contactMemory = ApiProxies.memory(new HashMap<>());
            var rel = proxy(RelationshipAPI.class, (name, args) -> null);
            var person = proxy(PersonAPI.class, (name, args) -> switch (name) {
                case "getId", "getNameString" -> id;
                case "getName" -> new FullName("Original", id, FullName.Gender.FEMALE);
                case "getGender" -> FullName.Gender.FEMALE;
                case "getHisOrHer" -> "her";
                case "getMarket" -> market;
                case "getFaction" -> market.getFaction();
                case "getFactionId" -> market.getFactionId();
                case "getMemoryWithoutUpdate" -> contactMemory;
                case "getPost", "getPostId", "getRankId" -> "administrator";
                case "getPostArticle" -> "an";
                case "getTags" -> java.util.Set.of();
                case "getRelToPlayer" -> rel;
                case "getImportance" -> PersonImportance.HIGH;
                default -> null;
            });
            people.put(id, person);
            return person;
        }

        CampaignFleetAPI pirate(String id, Port port, float distance) {
            var flags = ApiProxies.memory(new HashMap<>());
            var point = new Vector2f(port.position.x + distance, 0);
            var fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id;
                case "isAlive" -> true;
                case "getLocation", "getLocationInHyperspace" -> point;
                case "getFaction" -> factions.get("pirates");
                case "getContainingLocation" -> port.system;
                case "getMemoryWithoutUpdate" -> flags;
                case "isHostileTo" -> !flags.getBoolean(MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE);
                default -> null;
            });
            piratesByLocation.computeIfAbsent(port.system, unused -> new ArrayList<>()).add(fleet);
            return fleet;
        }

        NativeCareerMissions authority() {
            var latest = new CareerTransfers(save, "H");
            return new NativeCareerMissions(sector, "H", actor -> true, () -> 100, () -> 20,
                    latest, new CareerEntitlements(save, latest, null), (actor, market) -> "A".equals(actor) && dock.equals(market));
        }
    }
}
