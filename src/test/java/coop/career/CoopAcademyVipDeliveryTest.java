package coop.career;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.MissionCompletionRep;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActions;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission.ImportanceData;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopAcademyVipHeldElsewhere;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import coop.career.fixtures.CareerEngineFixture;
import coop.campaign.CoopStoryChainGate;
import coop.fleet.CoopGuestMirrorHandle;
import coop.rewards.NativeMissionRewardFixture;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;

import static org.junit.jupiter.api.Assertions.*;

class CoopAcademyVipDeliveryTest {
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void twoOfflinesReachTheOriginalPortAndAwardStandingToTheLastCustodian(boolean interrupted) throws Exception {
        var previous = Global.getSector();
        var previousSettings = Global.getSettings();
        var previousFactory = Global.getFactory();
        try {
            var world = new DeliveryWorld();
            Global.setSector(world.sector);
            Global.setSettings(DeliveryWorld.settings());
            Global.setFactory(ApiProxies.proxy(FactoryAPI.class, (name, args) ->
                    name.equals("createMemory") ? ApiProxies.memory(new HashMap<>()) : null));
            var mission = world.original();
            var rewards = new NativeMissionRewardFixture(actor -> world.local = actor);
            rewards.tick();
            var ledger = new CareerTransfers(world.saved, "H");
            var custody = new ResearchCustody(world.saved);
            custody.confirmAcquisition("vip", "DELIVER_VIP", "A");
            var authority = world.authority(ledger);
            authority.scan();
            world.present.remove("A");
            world.now = 5;
            authority.scan();
            world.now = 10;
            var first = world.card(authority, "B", "ESCROW");
            assertTrue(authority.execute("B", first, "ESCROW").contains("托管"));
            world.present.remove("B");
            world.now = 15;
            authority.scan();
            world.now = 20;

            var restarted = world.authority(new CareerTransfers(world.saved, "H"));
            restarted.scan();
            var second = world.card(restarted, "C", "ESCROW");
            assertTrue(restarted.execute("C", second, "ESCROW").contains("托管"));
            restarted.scan();
            var actions = world.actions(new CareerTransfers(world.saved, "H"));
            var current = new ArrayList<CareerBoard.Choice>();
            actions.addChoices("vip", "C", mission, custody.get("vip"), current);
            assertTrue(current.isEmpty());
            world.dock = "C";
            var delivery = world.card(restarted, "C", CoopAcademyVipDelivery.CHOICE);
            for (String other : List.of("H", "A", "B")) {
                assertTrue(restarted.execute(other, delivery, CoopAcademyVipDelivery.CHOICE).contains("权限"));
            }
            assertSame(mission, world.flags.get(CoopAcademyVipDelivery.REFERENCE));
            if (interrupted) world.interruptedFlag = "$gaVIP_delivered";
            if (interrupted) {
                assertThrows(IllegalStateException.class, () -> restarted.execute("C", delivery, CoopAcademyVipDelivery.CHOICE));
                assertTrue(custody.get("vip").deliveryPending());
                assertTrue(ledger.pending("C").isEmpty());
                assertEquals(GADeliverVIP.Stage.DELIVER_VIP, mission.getCurrentStage());
            } else {
                assertEquals("贵宾已交接", restarted.execute("C", delivery, CoopAcademyVipDelivery.CHOICE));
            }
            var recovered = world.authority(new CareerTransfers(world.saved, "H"));
            recovered.scan();
            recovered.scan();
            assertEquals(GADeliverVIP.Stage.COMPLETED, mission.getCurrentStage());
            assertTrue(mission.getResult().success);
            assertEquals(5000, mission.getResult().reward);
            assertEquals("DELIVERED", custody.get("vip").state());
            assertEquals("A", custody.get("vip").holder());
            assertEquals("C", custody.get("vip").executor());
            assertEquals(5000, world.balances.get("H").get());
            assertTrue(world.standing.isEmpty());
            var effects = ledger.pending("C");
            assertEquals(4, effects.size());
            for (String other : List.of("H", "A", "B")) assertTrue(ledger.pending(other).isEmpty());
            var clientSave = new HashMap<String, Object>();
            world.local = "C";
            for (var effect : effects) {
                assertEquals("APPLIED", new CareerTransfers(clientSave, "C").apply("C", effect, world.fleets.get("C")));
                assertEquals("APPLIED", new CareerTransfers(clientSave, "C").apply("C", effect, world.fleets.get("C")));
                ledger.acknowledge("C", effect.id(), "APPLIED");
            }
            assertEquals(Map.of("C|vip-contact", .05f, "C|hegemony", .01f, "C|seb", .10f, "C|independent", .02f), world.standing);
            world.local = "H";
            recovered.scan();
            assertTrue(ledger.pending("C").isEmpty());
            assertEquals(5000, world.balances.get("H").get());
            rewards.reconnect("C");
            for (int cycle = 0; cycle < 5; cycle++) rewards.tick();
            for (var amount : world.balances.values()) assertEquals(5000, amount.get());
            rewards.close();
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
            Global.setSettings(previousSettings);
            Global.setFactory(previousFactory);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"A", "B", "H", "decivilized"})
    void nativeVipFailureChargesTheCurrentCustodianAndDecivilizationCostsNoStanding(String scenario) throws Exception {
        var previous = Global.getSector();
        var settings = Global.getSettings();
        var factory = Global.getFactory();
        try {
            var world = new DeliveryWorld();
            Global.setSector(world.sector);
            Global.setSettings(DeliveryWorld.settings());
            Global.setFactory(ApiProxies.proxy(FactoryAPI.class, (name, args) ->
                    name.equals("createMemory") ? ApiProxies.memory(new HashMap<>()) : null));
            var mission = world.original();
            mission.setRepPenaltyPerson(.20f);
            mission.setRepPenaltyFaction(.08f);
            mission.setFailureStage(GADeliverVIP.Stage.FAILED);
            mission.addNoPenaltyFailureStages(GADeliverVIP.Stage.FAILED_DECIV);
            mission.setTimeLimit(GADeliverVIP.Stage.FAILED, GADeliverVIP.MISSION_DAYS, null);
            mission.connectWithMarketDecivilized(GADeliverVIP.Stage.DELIVER_VIP, GADeliverVIP.Stage.FAILED_DECIV, world.port);
            var custody = new ResearchCustody(world.saved);
            custody.confirmAcquisition("vip", "DELIVER_VIP", "A");
            var ledger = new CareerTransfers(world.saved, "H");
            var authority = world.authority(ledger);
            authority.scan();
            if ("B".equals(scenario) || "H".equals(scenario)) {
                world.present.remove("A");
                world.now = 5;
                authority.scan();
                world.now = 12;
                assertTrue(authority.execute(scenario, world.card(authority, scenario, "ESCROW"), "ESCROW").contains("托管"));
                assertEquals(scenario, custody.get("vip").executor());
            }
            boolean decivilized = "decivilized".equals(scenario);
            if (decivilized) {
                world.declinePort = true;
                assertFalse(CoopAcademyVipDelivery.carrying(world.sector, mission), "a collapsed port cannot accept a stale delivery");
                mission.checkStageChangesAndTriggers(null, null);
            } else {
                mission.advance(GADeliverVIP.MISSION_DAYS + 1);
            }
            assertEquals(decivilized ? GADeliverVIP.Stage.FAILED_DECIV : GADeliverVIP.Stage.FAILED, mission.getCurrentStage());
            assertTrue(mission.isEnding());
            assertFalse(mission.getResult().success);
            var resumed = world.authority(new CareerTransfers(world.saved, "H"));
            resumed.scan();
            resumed.scan();
            assertEquals("FAILED", custody.get("vip").state());
            if ("H".equals(scenario)) {
                assertEquals(Map.of("H|seb", -.20f, "H|independent", -.08f), world.standing);
                for (var actor : List.of("H", "A", "B", "C")) assertTrue(ledger.pending(actor).isEmpty());
            } else if (decivilized) {
                assertTrue(world.standing.isEmpty());
                for (var actor : List.of("H", "A", "B", "C")) assertTrue(ledger.pending(actor).isEmpty());
            } else {
                assertTrue(world.standing.isEmpty(), "the original deadline must not apply guest penalties to the host");
                var receipts = ledger.pending(scenario);
                assertEquals(2, receipts.size());
                for (var actor : List.of("H", "A", "B", "C"))
                    if (!scenario.equals(actor)) assertTrue(ledger.pending(actor).isEmpty());
                var clientSave = new HashMap<String, Object>();
                world.local = scenario;
                for (var effect : receipts) {
                    assertEquals("APPLIED", new CareerTransfers(clientSave, scenario).apply(scenario, effect, world.fleets.get(scenario)));
                    assertEquals("APPLIED", new CareerTransfers(clientSave, scenario).apply(scenario, effect, world.fleets.get(scenario)));
                    ledger.acknowledge(scenario, effect.id(), "APPLIED");
                }
                assertEquals(Map.of(scenario + "|seb", -.20f, scenario + "|independent", -.08f), world.standing);
                world.local = "H";
                resumed.scan();
                assertTrue(ledger.pending(scenario).isEmpty());
            }
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
            Global.setSettings(settings);
            Global.setFactory(factory);
        }
    }

    static final class DeliveryWorld {
        final FourPlayerFieldReviewTest.World geography = new FourPlayerFieldReviewTest.World();
        final Map<String, Object> saved = geography.save;
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final Map<String, CampaignFleetAPI> fleets = new HashMap<>();
        final Map<String, Vector2f> positions = new HashMap<>();
        final Map<String, MutableValue> balances = new HashMap<>();
        final Map<String, Long> experience = new HashMap<>();
        final Map<String, Map<String, Object>> clientSaves = new HashMap<>();
        final Map<String, Float> standing = new HashMap<>();
        final java.util.Set<String> present = new java.util.HashSet<>(List.of("A", "B", "C"));
        final Map<String, FactionAPI> factions = new HashMap<>();
        final Map<String, PersonAPI> people = new HashMap<>();
        final Map<String, MarketAPI> markets = new HashMap<>();
        final MemoryAPI flags;
        final SectorAPI sector;
        final MarketAPI port;
        final StarSystemAPI system;
        long now = 1;
        String dock = "";
        String dockMarket = "stock-destination";
        String local = "H";
        String interruptedFlag = "";
        boolean declinePort;

        DeliveryWorld() {
            flags = ApiProxies.proxy(MemoryAPI.class, (name, args) -> switch (name) {
                case "get" -> geography.globals.get(args[0]);
                case "contains" -> geography.globals.containsKey(args[0]);
                case "getBoolean" -> Boolean.TRUE.equals(geography.globals.get(args[0]));
                case "unset" -> { geography.globals.remove(args[0]); yield null; }
                case "set" -> {
                    geography.globals.put((String) args[0], args[1]);
                    if (interruptedFlag.equals(args[0])) {
                        interruptedFlag = "";
                        throw new IllegalStateException("interrupted after the original destination flag was saved");
                    }
                    yield null;
                }
                default -> null;
            });
            for (String id : List.of("player", "hegemony", "independent")) {
                factions.put(id, ApiProxies.proxy(FactionAPI.class, (name, args) -> switch (name) {
                    case "getId" -> id;
                    case "getRelationship" -> standing.getOrDefault(local + "|" + args[0], 0f);
                    default -> null;
                }));
            }
            system = ApiProxies.proxy(StarSystemAPI.class, (name, args) -> name.startsWith("getName") ? "Corvus" : null);
            port = market("stock-destination", geography.array, geography.marker);
            for (String actor : List.of("H", "A", "B", "C")) {
                var balance = new MutableValue(0);
                balances.put(actor, balance);
                positions.put(actor, actor.equals("H") ? new Vector2f(9000, 0) : geography.destination);
                var cargo = ApiProxies.proxy(CargoAPI.class, (name, args) -> "getCredits".equals(name) ? balance : null);
                var fleet = ApiProxies.proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                    case "getId" -> actor;
                    case "getContainingLocation" -> geography.loc;
                    case "getLocation" -> positions.get(actor);
                    case "getCargo" -> cargo;
                    case "isAlive" -> true;
                    default -> null;
                });
                fleets.put(actor, fleet);
                if (!actor.equals("H")) CoopGuestMirrorHandle.publish(actor, fleet);
            }
            var fixture = CareerEngineFixture.sector(saved, intel);
            var guestFixture = CareerEngineFixture.sector(new HashMap<>(), new ArrayList<>());
            var clock = ApiProxies.proxy(CampaignClockAPI.class, (name, args) ->
                    name.equals("convertToDays") ? args[0] : null);
            var peopleService = ApiProxies.proxy(ImportantPeopleAPI.class,
                    (name, args) -> "getPerson".equals(name) ? people.get(args[0]) : null);
            var economy = ApiProxies.proxy(EconomyAPI.class, (name, args) -> switch (name) {
                case "getMarketsCopy" -> List.copyOf(markets.values());
                case "getMarket" -> markets.get(args[0]);
                default -> null;
            });
            var stats = ApiProxies.proxy(MutableCharacterStatsAPI.class, (name, args) -> switch (name) {
                case "getXP" -> experience.getOrDefault(local, 0L);
                case "addXP" -> { experience.merge(local, ((Number) args[0]).longValue(), Long::sum); yield null; }
                default -> null;
            });
            sector = ApiProxies.proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> "H".equals(local) ? saved : clientSaves.computeIfAbsent(local, actor -> new HashMap<>());
                case "getIntelManager" -> "H".equals(local) ? fixture.getIntelManager() : guestFixture.getIntelManager();
                case "getListenerManager" -> fixture.getListenerManager();
                case "getCampaignUI" -> fixture.getCampaignUI();
                case "getMemoryWithoutUpdate", "getPlayerMemoryWithoutUpdate" -> flags;
                case "getEconomy" -> economy;
                case "getImportantPeople" -> peopleService;
                case "getPlayerFleet" -> fleets.get(local);
                case "getPlayerStats" -> stats;
                case "getClock" -> clock;
                case "getPlayerFaction" -> factions.get("player");
                case "getFaction" -> factions.get(args[0]);
                case "adjustPlayerReputation" -> {
                    String target = args[1] instanceof PersonAPI person ? person.getId() : args[1].toString();
                    var envelope = (RepActionEnvelope) args[0];
                    float delta = envelope.param instanceof CustomRepImpact impact ? impact.delta
                            : envelope.action == RepActions.MISSION_FAILURE ? ((MissionCompletionRep) envelope.param).failureDelta
                            : ((MissionCompletionRep) envelope.param).successDelta;
                    standing.merge(local + "|" + target, delta, Float::sum);
                    yield new ReputationAdjustmentResult(delta);
                }
                default -> null;
            });
        }

        static SettingsAPI settings() {
            return ApiProxies.proxy(SettingsAPI.class, (name, args) -> switch (name) {
                case "getCurrentState" -> GameState.CAMPAIGN;
                case "getColor" -> java.awt.Color.WHITE;
                default -> null;
            });
        }

        MarketAPI market(String id, SectorEntityToken point, MemoryAPI memory) {
            var value = ApiProxies.proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id;
                case "getPrimaryEntity" -> point;
                case "getMemoryWithoutUpdate" -> memory;
                case "getPeopleCopy" -> people.values().stream().filter(person -> id.equals(person.getMarket().getId())).toList();
                case "getStarSystem" -> system;
                case "isInEconomy" -> true;
                case "isPlanetConditionMarketOnly" -> "stock-destination".equals(id) && declinePort;
                default -> null;
            });
            markets.put(id, value);
            return value;
        }

        PersonAPI person(String id, String faction, MarketAPI market) {
            var rel = ApiProxies.proxy(RelationshipAPI.class,
                    (name, args) -> "getRel".equals(name) ? standing.getOrDefault(local + "|" + id, 0f) : null);
            var memory = ApiProxies.memory(new HashMap<>());
            var person = ApiProxies.proxy(PersonAPI.class, (name, args) -> switch (name) {
                case "getId", "getNameString" -> id;
                case "getPost", "getPostId", "getRankId" -> "administrator";
                case "getPostArticle" -> "an";
                case "getGender" -> FullName.Gender.FEMALE;
                case "getHisOrHer" -> "her";
                case "getName" -> new FullName("Original", id, FullName.Gender.FEMALE);
                case "getFaction" -> factions.get(faction);
                case "getMarket" -> market;
                case "getMemoryWithoutUpdate" -> memory;
                case "getRelToPlayer" -> rel;
                default -> null;
            });
            people.put(id, person);
            return person;
        }

        GADeliverVIP original() throws Exception {
            var mission = new GADeliverVIP();
            var stage = GADeliverVIP.Stage.DELIVER_VIP;
            mission.setMissionId("gaVIP");
            mission.setPersonOverride(person("seb", "independent", port));
            mission.setCreditReward(5000);
            mission.setXPReward(0);
            mission.setRepRewardPerson(.10f);
            mission.setRepRewardFaction(.02f);
            mission.setSuccessStage(GADeliverVIP.Stage.COMPLETED);
            mission.connectWithGlobalFlag(stage, GADeliverVIP.Stage.COMPLETED, "$gaVIP_delivered");
            FourPlayerFieldReviewTest.field(mission, "currentStage", stage);
            NativeContactProductionLifecycleTest.field(GADeliverVIP.class, mission, "target", person("vip-contact", "hegemony", port));
            NativeContactProductionLifecycleTest.field(GADeliverVIP.class, mission, "destination", port);
            NativeContactProductionLifecycleTest.field(GADeliverVIP.class, mission, "system", system);
            NativeContactProductionLifecycleTest.field(GADeliverVIP.class, mission, "variation", GADeliverVIP.Variation.BASIC);
            var mark = new ImportanceData();
            mark.flag = "$gaVIP_target";
            mark.market = port;
            mark.memory = geography.marker;
            mission.getData(stage).important.add(mark);
            geography.marker.set(mark.flag, true);
            flags.set(CoopAcademyVipDelivery.REFERENCE, mission);
            saved.put(NativeCareerMissions.REFERENCES, new java.util.LinkedHashMap<>(Map.of("vip", mission)));
            CareerBoard.table(saved, "owners").put("vip", "A");
            intel.add(mission);
            return mission;
        }

        NativeCareerMissions authority(CareerTransfers transfers) {
            return new NativeCareerMissions(sector, "H", present::contains, () -> now, () -> 5L,
                    transfers, new CareerEntitlements(saved, transfers, null), this::docked);
        }

        AcademyVipMissionActions actions(CareerTransfers transfers) {
            return new AcademyVipMissionActions(sector, "H", present::contains, fleets::get, this::docked, new ResearchCustody(saved), transfers);
        }

        boolean docked(String actor, String market) { return dock.equals(actor) && dockMarket.equals(market); }

        CareerBoard.Card card(NativeCareerMissions authority, String actor, String choice) {
            return card(authority, actor, "vip", choice);
        }

        CareerBoard.Card card(NativeCareerMissions authority, String actor, String id, String choice) {
            return authority.cards(actor).stream().filter(row -> id.equals(row.id())
                    && row.choices().stream().anyMatch(option -> choice.equals(option.id()))).findFirst().orElseThrow();
        }
    }

    @Test
    void theOriginalAmbushFollowsTwoSuccessiveCustodiansAndPreservesItsRemainingPursuit() throws Exception {
        var previous = Global.getSector();
        var previousSettings = Global.getSettings();
        var previousFactory = Global.getFactory();
        try {
            var fixture = new Fixture();
            Global.setSector(fixture.sector);
            Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
            Global.setSettings(ApiProxies.proxy(SettingsAPI.class, (name, args) ->
                    name.equals("getFloat") && "unitsPerLightYear".equals(args[0]) ? 100f : null));
            var mission = new GADeliverVIP();
            var stage = GADeliverVIP.Stage.DELIVER_VIP;
            FourPlayerFieldReviewTest.field(mission, "currentStage", stage);
            var center = ApiProxies.proxy(SectorEntityToken.class, (name, args) -> name.equals("getLocationInHyperspace") ? new Vector2f() : null);
            var system = ApiProxies.proxy(StarSystemAPI.class, (name, args) -> name.equals("getHyperspaceAnchor") ? center : null);
            var destination = ApiProxies.proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getPrimaryEntity" -> center;
                case "getStarSystem" -> system;
                default -> null;
            });
            var port = new ImportanceData();
            port.flag = "$gaVIP_target";
            port.market = destination;
            mission.getData(stage).important.add(port);
            mission.beginWithinHyperspaceRangeTrigger(center, 3f, true, stage);
            mission.triggerPickLocationTowardsPlayer(center, 90, 150);
            mission.triggerSpawnFleetAtPickedLocation("$gaVIP_merc", null);
            mission.triggerOrderFleetInterceptPlayer();
            mission.endTrigger();
            var trigger = mission.getTriggers().get(0);
            var a = passengerFleet(true);
            var b = passengerFleet(false);
            var c = passengerFleet(true);
            CoopGuestMirrorHandle.publish("A", a);
            CoopGuestMirrorHandle.publish("B", b);
            CoopGuestMirrorHandle.publish("C", c);
            var save = new HashMap<String, Object>();
            var custody = new ResearchCustody(save);
            custody.confirmAcquisition("vip", stage.name(), "A");
            var fleets = Map.of("A", a, "B", b, "C", c);
            var actions = new AcademyVipMissionActions(fixture.sector, "H", fleets::containsKey, fleets::get,
                    (player, market) -> false, custody, new CareerTransfers(save, "room"));
            actions.reconcileHolder("vip", mission);
            assertTrue(trigger.getCondition().conditionsMet());

            var targets = new ArrayList<CampaignFleetAPI>();
            var duration = new ArrayList<Float>();
            var assignment = new java.util.concurrent.atomic.AtomicReference<>(intercept(a, 19f, 4f));
            var patrolMemory = ApiProxies.memory(new HashMap<>(Map.of("$gaVIP_merc", true, CoopAcademyVipAmbush.OWNER, "A")));
            var patrol = ApiProxies.proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getMemoryWithoutUpdate" -> patrolMemory;
                case "getCurrentAssignment" -> assignment.get();
                case "removeFirstAssignment" -> { assignment.set(null); yield null; }
                case "addAssignmentAtStart" -> {
                    assertEquals(FleetAssignment.INTERCEPT, args[0]);
                    var target = (CampaignFleetAPI) args[1];
                    targets.add(target);
                    duration.add((Float) args[2]);
                    assignment.set(intercept(target, (Float) args[2], 0f));
                    yield null;
                }
                default -> null;
            });
            var incoming = new ImportanceData();
            incoming.entity = patrol;
            incoming.memory = patrolMemory;
            mission.getData(stage).important.add(incoming);
            var absent = custody.presence("vip", false, 2);
            assertTrue(custody.take("vip", absent.version(), "B", 7, 5));
            actions.reconcileHolder("vip", mission);
            assertFalse(trigger.getCondition().conditionsMet());
            assertEquals("B", patrolMemory.get(CoopAcademyVipAmbush.OWNER));
            assertSame(b, assignment.get().getTarget());

            var reopened = new ResearchCustody(save);
            absent = reopened.presence("vip", false, 9);
            assertTrue(reopened.take("vip", absent.version(), "C", 14, 5));
            actions = new AcademyVipMissionActions(fixture.sector, "H", fleets::containsKey, fleets::get,
                    (player, market) -> false, reopened, new CareerTransfers(save, "room"));
            actions.reconcileHolder("vip", mission);
            actions.reconcileHolder("vip", mission);
            assertTrue(trigger.getCondition().conditionsMet());
            assertEquals(List.of(b, c), targets);
            assertEquals(List.of(15f, 15f), duration);
            assertEquals("A", reopened.get("vip").holder());
            assertEquals("C", patrolMemory.get(CoopAcademyVipAmbush.OWNER));
            for (var other : List.of("H", "A", "B")) assertFalse(reopened.deliverable(reopened.get("vip"), other));
            assertTrue(reopened.deliverable(reopened.get("vip"), "C"));
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
            Global.setSettings(previousSettings);
            Global.setFactory(previousFactory);
        }
    }

    private static FleetAssignmentDataAPI intercept(CampaignFleetAPI target, float duration, float elapsed) {
        return ApiProxies.proxy(FleetAssignmentDataAPI.class, (name, args) -> switch (name) {
            case "getAssignment" -> FleetAssignment.INTERCEPT;
            case "getTarget" -> target;
            case "getMaxDurationInDays" -> duration;
            case "getElapsedDays" -> elapsed;
            default -> null;
        });
    }

    private static CampaignFleetAPI passengerFleet(boolean inHyperspace) {
        var location = ApiProxies.proxy(LocationAPI.class, (name, args) -> null);
        return ApiProxies.proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "isAlive" -> true;
            case "isInHyperspace" -> inHyperspace;
            case "getContainingLocation" -> location;
            case "getLocation", "getLocationInHyperspace" -> new Vector2f();
            default -> null;
        });
    }

    @Test
    void onlyOpenOrSneakingDockIsAProofOfNativeDocking() {
        var fixture = new Fixture();
        assertNull(CoopAcademyVipDelivery.localDock(fixture.sector));
        fixture.targetMemory.set("$tradeMode", "NONE");
        assertNull(CoopAcademyVipDelivery.localDock(fixture.sector));
        fixture.targetMemory.set("$tradeMode", "OPEN");
        assertEquals(new CoopAcademyVipDelivery.Dock("market", "OPEN"),
                CoopAcademyVipDelivery.localDock(fixture.sector));
        fixture.targetMemory.set("$tradeMode", "SNEAK");
        assertEquals(new CoopAcademyVipDelivery.Dock("market", "SNEAK"),
                CoopAcademyVipDelivery.localDock(fixture.sector));
    }

    @Test
    void nativePassengerMustMatchTheDeadlineAndMarketAndReputationOnlyChangesOnce() {
        var previous = Global.getFactory();
        try {
            Global.setFactory(proxy(FactoryAPI.class, method ->
                    method.equals("createMemory") ? ApiProxies.memory(new HashMap<>()) : null));
            var fixture = new Fixture();
            var vip = new Vip(fixture.sectorMemory, fixture.market, fixture.person);
            fixture.sectorMemory.set(CoopAcademyVipDelivery.REFERENCE, vip);
            vip.days = GADeliverVIP.MISSION_DAYS + 1f;
            assertFalse(CoopAcademyVipDelivery.deliver(fixture.sector, vip));
            vip.days = GADeliverVIP.MISSION_DAYS;
            fixture.marketMemory.unset("$gaVIP_target");
            assertFalse(CoopAcademyVipDelivery.deliver(fixture.sector, vip));
            fixture.marketMemory.set("$gaVIP_target", true);
            assertTrue(CoopAcademyVipDelivery.deliver(fixture.sector, vip));
            assertEquals(GADeliverVIP.Stage.COMPLETED, vip.getCurrentStage());
            assertEquals(List.of(fixture.person, "faction"), fixture.reputationRecipients);
            assertFalse(CoopAcademyVipDelivery.deliver(fixture.sector, vip));
            assertEquals(2, fixture.reputationRecipients.size());
        } finally {
            Global.setFactory(previous);
        }
    }

    @Test
    void nativeSurrenderRequiresCurrentMissionFleetAndTheUnescrowedLocalHolder() {
        var previous = Global.getSector();
        var previousFactory = Global.getFactory();
        var previousSettings = Global.getSettings();
        try {
            var fixture = new Fixture();
            Global.setSettings(ApiProxies.whiteSettings());
            Global.setFactory(proxy(FactoryAPI.class, method ->
                    method.equals("createMemory") ? ApiProxies.memory(new HashMap<>()) : null));
            Global.setSector(fixture.sector);
            var vip = new Vip(fixture.sectorMemory, fixture.market, fixture.person);
            fixture.sectorMemory.set(CoopAcademyVipDelivery.REFERENCE, vip);
            var pirate = fleet("$gaVIP_pirate");
            var merc = fleet("$gaVIP_merc");
            vip.makeImportant(pirate, null, GADeliverVIP.Stage.DELIVER_VIP);
            vip.makeImportant(merc, null, GADeliverVIP.Stage.DELIVER_VIP);
            var pirateDialog = fixture.encounter(pirate);
            var mercDialog = fixture.encounter(merc);
            var staleFleetDialog = fixture.encounter(fleet("$gaVIP_pirate"));
            var command = new CoopAcademyVipHeldElsewhere();

            fixture.displayed = pirateDialog;
            assertFalse(guard(command, pirateDialog, "pirate"), "Untracked solo play retains the stock rule");
            assertTrue(guard(command, mercDialog, "merc"), "An old dialog cannot execute");
            fixture.displayed = staleFleetDialog;
            assertTrue(guard(command, staleFleetDialog, "pirate"), "A matching flag on another fleet does not prove ownership");

            fixture.saved.put(NativeCareerMissions.REFERENCES, Map.of("vip", vip));
            fixture.saved.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "host");
            var custody = new ResearchCustody(fixture.saved);
            custody.observe("vip", "DELIVER_VIP", true, true, "guest");
            fixture.displayed = pirateDialog;
            assertTrue(guard(command, pirateDialog, "pirate"), "The host cannot hand over a guest's passenger");
            var absent = custody.presence("vip", false, 1);
            assertTrue(custody.take("vip", absent.version(), "host", 20, 10));
            assertTrue(guard(command, pirateDialog, "pirate"), "Escrow permits destination delivery only");

            fixture.saved.put(ResearchCustody.KEY, new HashMap<String, String>());
            custody = new ResearchCustody(fixture.saved);
            custody.observe("vip", "DELIVER_VIP", true, true, "host");
            assertFalse(guard(command, pirateDialog, "pirate"));
            fixture.displayed = mercDialog;
            assertTrue(guard(command, mercDialog, "pirate"), "The native branches require distinct flags");
            assertFalse(guard(command, mercDialog, "merc"));
            fixture.sectorMemory.set(CoopStoryChainGate.GUEST_MEMORY_FLAG, true);
            assertTrue(guard(command, mercDialog, "merc"), "The guest's independent sector cannot settle the room's mission");
            fixture.sectorMemory.unset(CoopStoryChainGate.GUEST_MEMORY_FLAG);
            fixture.sectorMemory.set("$gaVIP_failed", true);
            assertTrue(guard(command, mercDialog, "merc"), "A committed native failure cannot replay");
            assertFalse(CoopAcademyVipDelivery.carrying(fixture.sector, vip));
        } finally {
            Global.setSector(previous);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }

    @Test
    void guestPirateSurrenderUsesTheOriginalCarrierAndPaysOnlyThatCarrierAfterNativeFailure() {
        for (boolean paid : new boolean[]{false, true}) {
            var previous = Global.getSector();
            var previousFactory = Global.getFactory();
            var previousSettings = Global.getSettings();
            try {
                var f = new Fixture();
                Global.setSettings(ApiProxies.whiteSettings());
                Global.setFactory(proxy(FactoryAPI.class, method ->
                        method.equals("createMemory") ? ApiProxies.memory(new HashMap<>()) : null));
                Global.setSector(f.sector);
                var vip = new Vip(f.sectorMemory, f.market, f.person);
                f.sectorMemory.set(CoopAcademyVipDelivery.REFERENCE, vip);
                f.saved.put(NativeCareerMissions.REFERENCES, Map.of("vip", vip));
                var custody = new ResearchCustody(f.saved);
                custody.observe("vip", "DELIVER_VIP", true, true, "A");
                var actor = f.nearbyFleet("A", ApiProxies.memory(new HashMap<>()), new Vector2f());
                var farActor = f.nearbyFleet("A-far", ApiProxies.memory(new HashMap<>()), new Vector2f(5000f,0));
                var pirateMemory = ApiProxies.memory(new HashMap<>(Map.of(
                        "$gaVIP_pirate", true, CoopAcademyVipAmbush.OWNER, "A")));
                var pirate = f.nearbyFleet("original", pirateMemory, new Vector2f(10f,0));
                f.nearbyFleet("different", pirateMemory, new Vector2f(40f,0));
                vip.makeImportant(pirate, null, GADeliverVIP.Stage.DELIVER_VIP);
                var transfers = new CareerTransfers(f.saved, "vip-test");

                assertNull(CoopAcademyVipSurrender.offer(f.sector, vip, "vip", "B", actor, custody.get("vip")));
                assertNull(CoopAcademyVipSurrender.offer(f.sector, vip, "vip", "A", farActor, custody.get("vip")));
                var first = CoopAcademyVipSurrender.offer(f.sector, vip, "vip", "A", actor, custody.get("vip"));
                assertSame(pirate, first.pirate());
                assertEquals(50_000, first.payment());
                custody.presence("vip", false, 1);
                custody.presence("vip", true, 2);
                assertEquals("海盗交接条件已变化", CoopAcademyVipSurrender.execute(f.sector, vip, "vip", "A",
                        first.choice(paid), actor, custody, transfers));
                assertFalse(f.sectorMemory.getBoolean("$gaVIP_failed"));
                var valid = CoopAcademyVipSurrender.offer(f.sector, vip, "vip", "A", actor, custody.get("vip"));

                var actions = new AcademyVipMissionActions(f.sector, "H", "A"::equals, player -> actor,
                        (player, market) -> false, custody, transfers);
                assertNull(actions.execute("A", "vip", "UNRELATED", vip));
                assertEquals("贵宾持有人或海盗舰队已变化", actions.execute("H", "vip", valid.choice(paid), vip).text());
                assertEquals("贵宾持有人或海盗舰队已变化", actions.execute("B", "vip", valid.choice(paid), vip).text());
                if (paid) {
                    vip.interruptFailure = true;
                    assertThrows(IllegalStateException.class, () -> actions.execute("A", "vip", valid.choice(true), vip));
                    assertTrue(f.sectorMemory.getBoolean("$gaVIP_failed"));
                    assertTrue(custody.get("vip").deliveryPending());
                    assertTrue(transfers.pending("A").isEmpty());
                    CoopAcademyVipSurrender.advance(f.sector, vip, "vip", new ResearchCustody(f.saved),
                            new CareerTransfers(f.saved, "vip-test"));
                } else actions.execute("A", "vip", valid.choice(false), vip);
                assertEquals(GADeliverVIP.Stage.FAILED, vip.getCurrentStage());
                assertEquals("FAILED", custody.get("vip").state());
                assertTrue(pirateMemory.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN));
                assertTrue(pirateMemory.getBoolean(com.fs.starfarer.api.impl.campaign.ids.MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE));
                assertTrue(f.reputationRecipients.isEmpty(), "guest pirate surrender cannot write to the host's relationships");
                assertEquals(1, f.departureCalls);
                assertTrue(transfers.pending("B").isEmpty());
                assertTrue(transfers.pending("H").isEmpty());
                var receipts = transfers.pending("A");
                assertEquals(paid ? 3 : 2, receipts.size());
                assertEquals(paid ? 50_000 : 0, receipts.stream().filter(e -> "CREDITS".equals(e.kind()))
                        .mapToInt(CareerTransfers.Effect::quantity).sum());
                var penalties = receipts.stream().filter(e -> PersonalStoryStanding.KIND.equals(e.kind())).toList();
                assertEquals(2, penalties.size());
                var person = coop.net.CoopJson.parseObject(penalties.get(0).payload());
                var faction = coop.net.CoopJson.parseObject(penalties.get(1).payload());
                assertEquals(-.25f, Float.parseFloat((String) person.get("delta")));
                assertEquals("original-vip-contact", ((List<?>) person.get("who")).get(0));
                assertEquals(-.10f, Float.parseFloat((String) faction.get("delta")));
                assertEquals("faction", faction.get("faction"));
                assertEquals(List.of(), faction.get("who"));
                for (var penalty : penalties) {
                    assertTrue(PersonalStoryStanding.valid(penalty.id(), penalty.item(), penalty.payload(), penalty.quantity()));
                    transfers.acknowledge("B", penalty.id(), "APPLIED");
                    assertEquals("PENDING", transfers.status(penalty.id()));
                }

                var reloaded = new CareerTransfers(f.saved, "vip-test");
                CoopAcademyVipSurrender.advance(f.sector, vip, "vip", new ResearchCustody(f.saved), reloaded);
                CoopAcademyVipSurrender.execute(f.sector, vip, "vip", "A", valid.choice(paid),
                        actor, custody, reloaded);
                assertEquals(receipts, reloaded.pending("A"));
                assertEquals(1, f.departureCalls);
                assertTrue(f.reputationRecipients.isEmpty());
            } finally {
                Global.setSector(previous);
                Global.setFactory(previousFactory);
                Global.setSettings(previousSettings);
            }
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void mercenaryDecoyPaysOnlyTheGuestOrRefundsAnExpiredDeal(boolean expired) {
        var previous = Global.getSector();
        var previousFactory = Global.getFactory();
        var previousSettings = Global.getSettings();
        try {
            var f = new Fixture();
            Global.setSettings(ApiProxies.whiteSettings());
            Global.setFactory(proxy(FactoryAPI.class, method ->
                    method.equals("createMemory") ? ApiProxies.memory(new HashMap<>()) : null));
            Global.setSector(f.sector);
            var vip = new Vip(f.sectorMemory, f.market, f.person);
            f.sectorMemory.set(CoopAcademyVipDelivery.REFERENCE, vip);
            f.saved.put(NativeCareerMissions.REFERENCES, Map.of("vip", vip));
            var custody = new ResearchCustody(f.saved);
            custody.observe("vip", "DELIVER_VIP", true, true, "A");
            var carrier = f.nearbyFleet("A", ApiProxies.memory(new HashMap<>()), new Vector2f());
            var escortMemory = ApiProxies.memory(new HashMap<>(Map.of("$gaVIP_merc", true, CoopAcademyVipAmbush.OWNER, "A")));
            var merc = f.nearbyFleet("merc", escortMemory, new Vector2f(10f, 0));
            vip.makeImportant(merc, null, GADeliverVIP.Stage.DELIVER_VIP);
            var transfers = new CareerTransfers(f.saved, "host");
            var offer = CoopAcademyVipMercDecoy.offer(f.sector, vip, "vip", "A", carrier, custody.get("vip"));
            assertEquals(25_000, offer.payment());
            assertFalse(CoopAcademyVipMercDecoy.begin(f.sector, vip, "vip", "C", offer.choice(),
                    carrier, custody, transfers));
            assertTrue(CoopAcademyVipMercDecoy.begin(f.sector, vip, "vip", "A", offer.choice(),
                    carrier, custody, transfers));
            var fee = transfers.pending("A").get(0);
            assertEquals(-1, fee.quantity());
            assertTrue(transfers.pending("C").isEmpty());
            assertFalse(custody.beginDelivery("vip", "A"));

            var points = new java.util.concurrent.atomic.AtomicInteger(3);
            var calls = new java.util.concurrent.atomic.AtomicInteger();
            var stats = (MutableCharacterStatsAPI) Proxy.newProxyInstance(MutableCharacterStatsAPI.class.getClassLoader(),
                    new Class<?>[]{MutableCharacterStatsAPI.class}, (self, method, args) -> switch(method.getName()) {
                        case "getStoryPoints" -> points.get();
                        case "getBonusXp" -> 5L;
                        case "getDeferredBonusXp" -> 2L;
                        case "setStoryPoints" -> { points.set((Integer) args[0]); yield null; }
                        case "isPlayerStats" -> true;
                        case "spendStoryPoints" -> {
                            assertEquals(0f, args[4]);
                            calls.incrementAndGet();
                            points.addAndGet(-(Integer) args[0]);
                            yield null;
                        }
                        default -> ProxyDefaults.defaultValue(method.getReturnType());
                    });
            var ownerSave = new HashMap<String, Object>();
            var owner = proxy(SectorAPI.class, method -> switch(method) {
                case "getPlayerFleet" -> carrier;
                case "getPlayerStats" -> stats;
                case "getPersistentData" -> ownerSave;
                default -> null;
            });
            var guest = new CareerTransfers(ownerSave, "host");
            assertEquals("WAIT", guest.apply("A", fee, carrier));
            assertEquals(0, calls.get());
            Global.setSector(owner);
            assertEquals("REFUSED", guest.apply("C", fee, carrier));
            assertEquals("APPLIED", guest.apply("A", fee, carrier));
            assertEquals("APPLIED", new CareerTransfers(ownerSave, "host").apply("A", fee, carrier));
            assertEquals(1, calls.get());
            assertEquals(2, points.get());

            Global.setSector(f.sector);
            transfers.acknowledge("C", fee.id(), "APPLIED");
            CoopAcademyVipMercDecoy.advance(f.sector, vip, "vip", custody, transfers);
            assertEquals(0, f.departureCalls);

            if (expired) {
                f.sectorMemory.set("$gaVIP_failed", true);
                vip.checkStageChangesAndTriggers(null, null);
                custody.confirmNativeVipFailure("vip", vip);
            }
            transfers.acknowledge("A", fee.id(), "APPLIED");
            CoopAcademyVipMercDecoy.advance(f.sector, vip, "vip", custody, transfers);
            var reloaded = new CareerTransfers(f.saved, "host");
            CoopAcademyVipMercDecoy.advance(f.sector, vip, "vip", custody, reloaded);
            if (expired) {
                assertEquals(0, f.departureCalls);
                assertFalse(escortMemory.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN));
                assertEquals(GADeliverVIP.Stage.FAILED, vip.getCurrentStage());
                assertEquals("FAILED", custody.get("vip").state());
                assertTrue(reloaded.pending("H").isEmpty());
                assertTrue(reloaded.pending("C").isEmpty());
                var receipts = reloaded.pending("A");
                assertEquals(1, receipts.size(), "the expired decoy must queue the original payer's story point refund");
                var refund = receipts.get(0);
                assertEquals(1, refund.quantity());
                assertEquals(fee.id() + ".refund", refund.id());
                Global.setSector(owner);
                assertEquals("APPLIED", new CareerTransfers(ownerSave, "host").apply("A", refund, carrier));
                assertEquals("APPLIED", new CareerTransfers(ownerSave, "host").apply("A", refund, carrier));
                assertEquals(1, calls.get());
                assertEquals(3, points.get());
                reloaded.acknowledge("A", refund.id(), "APPLIED");
                Global.setSector(f.sector);
                CoopAcademyVipMercDecoy.advance(f.sector, vip, "vip", new ResearchCustody(f.saved), reloaded);
                assertTrue(reloaded.pending("A").isEmpty());
                return;
            }
            assertEquals(1, f.departureCalls);
            assertTrue(escortMemory.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN));
            assertFalse(f.sectorMemory.getBoolean("$gaVIP_failed"));
            assertEquals(GADeliverVIP.Stage.DELIVER_VIP, vip.getCurrentStage());
            assertEquals("HELD", custody.get("vip").state());
            assertEquals("A", custody.get("vip").holder());
            assertTrue(custody.deliverable(custody.get("vip"), "A"));
            assertEquals(1, reloaded.pending("A").size());
            assertEquals(25_000, reloaded.pending("A").get(0).quantity());
            assertTrue(reloaded.pending("H").isEmpty());
            assertTrue(reloaded.pending("C").isEmpty());
        } finally {
            Global.setSector(previous);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"PIRATE_REFUSE", "PIRATE_BLUFF", "MERC_REFUSE", "MERC_FIGHT", "EXPIRED_BLUFF"})
    void nativeNonSurrenderOptionsKeepCustodyWithTheQualifiedGuest(String scenario) {
        var previous = Global.getSector();
        var previousFactory = Global.getFactory();
        var previousSettings = Global.getSettings();
        try {
            var f = new Fixture();
            Global.setSector(f.sector);
            Global.setSettings(ApiProxies.whiteSettings());
            Global.setFactory(proxy(FactoryAPI.class, method ->
                    method.equals("createMemory") ? ApiProxies.memory(new HashMap<>()) : null));
            boolean mercenary = scenario.startsWith("MERC");
            boolean expired = scenario.equals("EXPIRED_BLUFF");
            String option = expired ? "PIRATE_BLUFF" : scenario;
            boolean bluff = option.equals("PIRATE_BLUFF");
            var vip = new Vip(f.sectorMemory, f.market, f.person);
            vip.originalMercenary = mercenary;
            f.sectorMemory.set(CoopAcademyVipDelivery.REFERENCE, vip);
            f.saved.put(NativeCareerMissions.REFERENCES, Map.of("vip", vip));
            var custody = new ResearchCustody(f.saved);
            custody.confirmAcquisition("vip", "DELIVER_VIP", "A");
            var carrier = f.nearbyFleet("carrier", ApiProxies.memory(new HashMap<>()), new Vector2f());
            var targetMemory = ApiProxies.memory(new HashMap<>(Map.of(
                    mercenary ? "$gaVIP_merc" : "$gaVIP_pirate", true,
                    coop.fleet.CoopMirrorTags.NPC_MIRROR_TAG, "native-intercept", CoopAcademyVipAmbush.OWNER, "A")));
            var target = f.nearbyFleet("native-intercept", targetMemory, new Vector2f(15f, 0f));
            var replacement = f.nearbyFleet("replacement", ApiProxies.memory(new HashMap<>()), new Vector2f(25f, 0f));
            vip.makeImportant(target, null, GADeliverVIP.Stage.DELIVER_VIP);
            var transfers = new CareerTransfers(f.saved, "H");
            var actions = new AcademyVipMissionActions(f.sector, "H", ignored -> true, who -> carrier,
                    (who, market) -> false, custody, transfers);
            var choices = new ArrayList<CareerBoard.Choice>();
            actions.addChoices("vip", "B", vip, custody.get("vip"), choices);
            assertTrue(choices.isEmpty());
            actions.addChoices("vip", "A", vip, custody.get("vip"), choices);
            var choice = choices.stream().map(CareerBoard.Choice::id).filter(id -> id.startsWith("VIP_KEEP_PASSENGER:" + option + "."))
                    .findFirst().orElseThrow(() -> new AssertionError("missing original option " + option));
            actions.execute("B", "vip", choice, vip);
            assertTrue(transfers.pending("B").isEmpty());
            assertFalse(custody.get("vip").deliveryPending());
            actions.execute("A", "vip", choice, vip);

            var points = new java.util.concurrent.atomic.AtomicInteger(3);
            var clientSave = new HashMap<String, Object>();
            var localStats = ApiProxies.proxy(MutableCharacterStatsAPI.class, (name, args) -> switch (name) {
                case "getStoryPoints" -> points.get();
                case "getBonusXp" -> 8L;
                case "getDeferredBonusXp" -> 1L;
                case "isPlayerStats" -> true;
                case "setStoryPoints" -> { points.set((Integer) args[0]); yield null; }
                case "spendStoryPoints" -> { points.decrementAndGet(); yield null; }
                default -> null;
            });
            var local = proxy(SectorAPI.class, method -> switch (method) {
                case "getPlayerFleet" -> carrier;
                case "getPlayerStats" -> localStats;
                case "getPersistentData" -> clientSave;
                default -> null;
            });
            if (bluff) {
                var debit = transfers.pending("A").get(0);
                assertEquals("gaVIP_pirateBluff", debit.item());
                assertEquals("native-intercept", debit.payload());
                assertEquals(0, f.departureCalls);
                Global.setSector(local);
                assertEquals("APPLIED", new CareerTransfers(clientSave, "A").apply("A", debit, carrier));
                assertEquals("APPLIED", new CareerTransfers(clientSave, "A").apply("A", debit, carrier));
                assertEquals(2, points.get());
                Global.setSector(f.sector);
                if (expired) {
                    f.sectorMemory.set("$gaVIP_failed", true);
                    vip.checkStageChangesAndTriggers(null, null);
                }
                transfers.acknowledge("A", debit.id(), "APPLIED");
            }

            var reopened = new CareerTransfers(f.saved, "H");
            var resumed = new AcademyResearchFlow(f.sector, null, new ResearchCustody(f.saved), reopened, null);
            resumed.reconcileDelivery("vip", "H", "A", vip);
            resumed.reconcileDelivery("vip", "H", "A", vip);
            assertTrue(reopened.pending("H").isEmpty());
            assertTrue(reopened.pending("B").isEmpty());
            assertTrue(f.reputationRecipients.isEmpty());
            assertFalse(replacement.getMemoryWithoutUpdate().getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN));
            if (expired) {
                assertEquals("FAILED", custody.get("vip").state());
                assertEquals(0, f.departureCalls);
                var refund = reopened.pending("A").get(0);
                assertEquals(1, refund.quantity());
                Global.setSector(local);
                assertEquals("APPLIED", new CareerTransfers(clientSave, "A").apply("A", refund, carrier));
                assertEquals("APPLIED", new CareerTransfers(clientSave, "A").apply("A", refund, carrier));
                assertEquals(3, points.get());
                return;
            }
            assertTrue(custody.deliverable(custody.get("vip"), "A"));
            assertEquals(GADeliverVIP.Stage.DELIVER_VIP, vip.getCurrentStage());
            boolean withdraws = option.equals("MERC_REFUSE") || bluff;
            assertEquals(withdraws ? 1 : 0, f.departureCalls);
            assertEquals(withdraws, targetMemory.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN));
            assertEquals(bluff, targetMemory.getBoolean(com.fs.starfarer.api.impl.campaign.ids.MemFlags.MEMORY_KEY_AVOID_PLAYER_SLOWLY));
            assertEquals(option.equals("MERC_FIGHT"),
                    targetMemory.getBoolean(com.fs.starfarer.api.impl.campaign.ids.MemFlags.MEMORY_KEY_NO_REP_IMPACT));
            var receipts = reopened.pending("A");
            assertEquals(withdraws ? 1 : 0, receipts.size());
            if (bluff) assertEquals(AcademyArtifactNegotiation.BLUFF_COUNT, receipts.get(0).kind());
            if (option.equals("MERC_REFUSE")) {
                var standing = coop.net.CoopJson.parseObject(receipts.get(0).payload());
                assertEquals("hegemony", standing.get("faction"));
                assertEquals("INHOSPITABLE", standing.get("limit"));
                assertEquals(-.01f, Float.parseFloat((String) standing.get("delta")));
            }
            actions.execute("A", "vip", choice, vip);
            resumed.reconcileDelivery("vip", "H", "A", vip);
            assertEquals(receipts, reopened.pending("A"));
        } finally {
            Global.setSector(previous);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }

    private static boolean guard(CoopAcademyVipHeldElsewhere command, InteractionDialogAPI dialog, String type) {
        return command.execute("surrender", dialog, Misc.tokenize(type), Map.of());
    }

    private static CampaignFleetAPI fleet(String flag) {
        var memory = ApiProxies.memory(new HashMap<>(Map.of(flag, true)));
        return proxy(CampaignFleetAPI.class, method -> switch (method) {
            case "getMemoryWithoutUpdate" -> memory;
            case "isAlive" -> true;
            default -> null;
        });
    }

    private static final class Fixture {
        final List<Object> reputationRecipients = new ArrayList<>();
        final List<CampaignFleetAPI> nearbyFleets = new ArrayList<>();
        int departureCalls;
        final LocationAPI encounterSpace = proxy(LocationAPI.class, method -> switch (method) {
            case "getFleets" -> nearbyFleets;
            case "createToken" -> proxy(SectorEntityToken.class, ignored -> null);
            default -> null;
        });
        CampaignFleetAPI nearbyFleet(String id, MemoryAPI memory, Vector2f position) {
            var fleet = proxy(CampaignFleetAPI.class, method -> switch (method) {
                case "getId" -> id;
                case "getContainingLocation" -> encounterSpace;
                case "getLocation" -> position;
                case "getMemoryWithoutUpdate" -> memory;
                case "isAlive", "isVisibleToPlayerFleet" -> true;
                case "clearAssignments" -> { departureCalls++; yield null; }
                default -> null;
            });
            nearbyFleets.add(fleet);
            return fleet;
        }
        final Map<String, Object> saved = new HashMap<>();
        final MemoryAPI sectorMemory = ApiProxies.memory(new HashMap<>());
        final MemoryAPI targetMemory = ApiProxies.memory(new HashMap<>());
        final MemoryAPI marketMemory = ApiProxies.memory(new HashMap<>(Map.of("$gaVIP_target", true)));
        final MarketAPI market = proxy(MarketAPI.class, method -> switch (method) {
            case "getId" -> "market";
            case "isInEconomy" -> true;
            case "getMemoryWithoutUpdate" -> marketMemory;
            default -> null;
        });
        final FactionAPI faction = proxy(FactionAPI.class, method -> method.equals("getId") ? "faction" : null);
        final PersonAPI person = proxy(PersonAPI.class, method -> switch (method) {
            case "getFaction" -> faction;
            case "getId" -> "original-vip-contact";
            case "getName" -> new FullName("Original", "Recipient", FullName.Gender.FEMALE);
            case "getGender" -> FullName.Gender.FEMALE;
            default -> null;
        });
        final SectorEntityToken target = proxy(SectorEntityToken.class, method -> switch (method) {
            case "getMarket" -> market;
            case "getMemoryWithoutUpdate" -> targetMemory;
            default -> null;
        });
        final InteractionDialogPlugin plugin = (InteractionDialogPlugin) Proxy.newProxyInstance(
                InteractionDialogPlugin.class.getClassLoader(),
                new Class<?>[]{InteractionDialogPlugin.class, RuleBasedDialog.class}, (self, method, args) -> null);
        final InteractionDialogAPI dialog = proxy(InteractionDialogAPI.class, method -> switch (method) {
            case "getPlugin" -> plugin;
            case "getInteractionTarget" -> target;
            default -> null;
        });
        InteractionDialogAPI displayed = dialog;
        final CampaignUIAPI ui = proxy(CampaignUIAPI.class,
                method -> method.equals("getCurrentInteractionDialog") ? displayed : null);
        final SectorAPI sector = SectorAPI.class.cast(Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),
                new Class<?>[]{SectorAPI.class}, (self, method, args) -> switch (method.getName()) {
                    case "getCampaignUI" -> ui;
                    case "getHyperspace" -> encounterSpace;
                    case "getMemoryWithoutUpdate" -> sectorMemory;
                    case "getPersistentData" -> saved;
                    case "adjustPlayerReputation" -> {
                        reputationRecipients.add(args[1]);
                        yield null;
                    }
                    default -> ProxyDefaults.defaultValue(method.getReturnType());
                }));
        InteractionDialogAPI encounter(CampaignFleetAPI fleet) {
            return proxy(InteractionDialogAPI.class, method -> method.equals("getInteractionTarget") ? fleet : null);
        }
    }

    private static final class Vip extends GADeliverVIP {
        final MemoryAPI global;
        float days;
        boolean interruptFailure;
        boolean originalMercenary;
        Vip(MemoryAPI global, MarketAPI market, PersonAPI person) {
            this.global = global;
            this.target = person;
            this.currentStage = Stage.DELIVER_VIP;
            var important = new ImportanceData();
            important.flag = "$gaVIP_target";
            important.market = market;
            getData(Stage.DELIVER_VIP).important.add(important);
        }
        @Override public float getElapsedInCurrentStage() { return days; }
        @Override public int getCreditsReward() { return 50_000; }
        @Override public void updateInteractionData(InteractionDialogAPI dialog, Map<String, MemoryAPI> memory) {
            memory.get(MemKeys.LOCAL).set("$gaVIP_VIP", target);
            memory.get(MemKeys.LOCAL).set("$gaVIP_piratePayment", Misc.getWithDGS(50_000));
            memory.get(MemKeys.LOCAL).set("$gaVIP_mercPayment", Misc.getWithDGS(25_000));
            if (originalMercenary) {
                memory.get(MemKeys.LOCAL).set("$gaVIP_variation", "KANTA");
                memory.get(MemKeys.LOCAL).set("$gaVIP_mercFactionId", "hegemony");
            }
        }
        @Override public void checkStageChangesAndTriggers(InteractionDialogAPI dialog, Map<String, MemoryAPI> memory) {
            if (global.getBoolean("$gaVIP_delivered")) currentStage = Stage.COMPLETED;
            if (global.getBoolean("$gaVIP_failed")) {
                if (interruptFailure) {
                    interruptFailure = false;
                    throw new IllegalStateException("Interrupted native failure before its receipt");
                }
                currentStage = Stage.FAILED;
                result = new HubMissionResult();
                result.success = false;
                ending = true;
            }
        }
    }

    private static <T> T proxy(Class<T> type, Function<String, Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            Object value = values.apply(method.getName());
            return value == null ? ProxyDefaults.defaultValue(method.getReturnType()) : value;
        }));
    }
}
