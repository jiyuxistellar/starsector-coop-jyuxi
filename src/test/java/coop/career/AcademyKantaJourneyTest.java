package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates.Stage;
import com.fs.starfarer.api.impl.campaign.rulecmd.KantaCMD;
import coop.career.fixtures.CareerEngineFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static coop.testing.ApiProxies.whiteSettings;
import static org.junit.jupiter.api.Assertions.*;

class AcademyKantaJourneyTest {
    @ParameterizedTest
    @ValueSource(strings = {AcademyGateRaids.DISARM, AcademyGateRaids.RELEASE_LOKE, AcademyGateRaids.AIRLOCK})
    void raidReceiptsResumeAtTheOriginalPortsAndOnlyThePilotCanLeaveWithZal(String departure) throws Exception {
        var previousSector = Global.getSector();
        var previousFactory = Global.getFactory();
        var previousSettings = Global.getSettings();
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(whiteSettings());
        try {
            String actor = "B";
            var f = new RouteFixture(actor);
            var guest = new RouteSeat(f);
            guest.character.set(KantaCMD.KANTA_PROTECTION, true);
            var protection = CareerBoard.table(f.state, "hamatsuKantaProtection");
            protection.put("A", "other-protection");
            protection.put(actor, "pilots-protection");
            var controller = new AcademyGateRaids(f.sector, f.transfers);
            var kantaFleet = f.fleet(f.kanta.space);
            if (!departure.equals(AcademyGateRaids.DISARM)) {
                assertTrue(f.journey().choose("gates", f.mission, actor, kantaFleet, AcademyKantaJourney.PREFIX + "PACT"));
                acknowledge(f, guest, actor);
                assertTrue(f.memory.getBoolean("$bairdWillTalk"));
                controller = settleExtraction(f, controller, f.epiphany, AcademyGateRaids.AT_EPIPHANY, AcademyContactRaid.EPIPHANY_LOKE);
                assertFalse(controller.pending("gates"));
                assertEquals(Stage.RETURN_TO_KANTA, f.mission.getCurrentStage());
                assertTrue(f.memory.getBoolean("$gaATG_gotLokeViaRaid"));
                assertFalse(f.memory.getBoolean("$bairdWillTalk"));
            }
            assertTrue(controller.choices("gates", f.mission, "A", kantaFleet).isEmpty());
            assertFalse(AcademyGateRaids.fits(AcademyGateRaids.AT_KANTA, f.epiphany.entity));
            assertTrue(controller.choose("gates", f.mission, actor, kantaFleet, AcademyGateRaids.AT_KANTA).contains("已授权"));
            var cancelled = f.transfers.pending(actor).get(0);
            f.transfers.acknowledge(actor, cancelled.id(), "REFUSED");
            controller.resume("gates", f.mission, actor);
            assertFalse(controller.pending("gates"));
            controller = settleExtraction(f, controller, f.kanta, AcademyGateRaids.AT_KANTA, AcademyContactRaid.KANTA_ZAL);
            assertTrue(controller.pending("gates"));
            assertTrue(controller.choices("gates", f.mission, "A", kantaFleet).isEmpty());
            assertFalse(f.memory.getBoolean("$gaATG_foundZal"));
            assertTrue(controller.choices("gates", f.mission, actor, kantaFleet).stream().anyMatch(choice -> departure.equals(choice.id())));
            assertTrue(controller.choose("gates", f.mission, actor, kantaFleet, departure).contains("已带扎尔"));
            assertTrue(f.memory.getBoolean("$gaATG_gotZalViaRaid"));
            assertTrue(f.memory.getBoolean("$gaATG_foundZal"));
            assertFalse(f.memory.getBoolean("$gaATG_workingForKanta"));
            assertEquals(Stage.GO_TO_MAGEC_GATE, f.mission.getCurrentStage());
            controller = new AcademyGateRaids(f.sector, new CareerTransfers(f.state, "H"));
            controller.resume("gates", f.mission, actor);
            assertFalse(controller.pending("gates"));
            assertTrue(controller.choices("gates", f.mission, actor, kantaFleet).isEmpty());
            assertTrue(f.transfers.pending("A").isEmpty());
            acknowledge(f, guest, actor);
            boolean airlock = departure.equals(AcademyGateRaids.AIRLOCK);
            assertEquals(airlock ? -1f : -.20f, guest.standing.get(People.KANTA));
            assertEquals(.20f, guest.standing.get(People.ZAL));
            assertEquals(airlock, f.memory.getBoolean("$murderedCloneLoke"));
            assertEquals(airlock, guest.global.getBoolean("$murderedCloneLoke"));
            assertEquals(!airlock, guest.character.getBoolean(KantaCMD.KANTA_PROTECTION));
            assertEquals(!airlock, HamatsuKantaProtection.granted(f.sector, actor));
            assertTrue(HamatsuKantaProtection.granted(f.sector, "A"));
            f.source.getMemoryWithoutUpdate().set(GateEntityPlugin.GATE_SCANNED, true);
            var passage = new AcademyMagecPassage(f.sector, "H", "room");
            assertNotNull(passage.offer(actor, f.fleet(f.source.getContainingLocation())));
            assertNull(passage.offer("A", f.fleet(f.source.getContainingLocation())));
        } finally {
            Global.setSector(previousSector);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }

    private static AcademyGateRaids settleExtraction(RouteFixture f, AcademyGateRaids controller, Port port, String choice, AcademyContactRaid objective) {
        assertTrue(controller.choose("gates", f.mission, f.actor, f.fleet(port.space), choice).contains("已授权"));
        var effect = f.transfers.pending(f.actor).get(0);
        assertEquals(objective.name(), effect.item());
        assertEquals(port.entity.getId(), effect.payload());
        var before = f.mission.getCurrentStage();
        f.transfers.acknowledge("A", effect.id(), "APPLIED");
        controller.resume("gates", f.mission, f.actor);
        assertEquals(before, f.mission.getCurrentStage());
        assertTrue(f.transfers.pending(f.actor).stream().anyMatch(pending -> pending.id().equals(effect.id())));
        f.transfers.acknowledge(f.actor, effect.id(), "APPLIED");
        var restored = new AcademyGateRaids(f.sector, new CareerTransfers(f.state, "H"));
        restored.resume("gates", f.mission, f.actor);
        return restored;
    }

    @Test void theOriginalPactAndTeaRoomHandOffContinueToTheOriginalZalGateForTheActingGuest() throws Exception {
        var previousSector = Global.getSector();
        var previousFactory = Global.getFactory();
        var previousSettings = Global.getSettings();
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(whiteSettings());
        try {
            for (String actor : List.of("A", "B")) {
                var f = new RouteFixture(actor);
                var controller = f.journey();
                String prefix = AcademyKantaJourney.PREFIX;
                assertFalse(controller.choose("gates", f.mission, actor, f.fleet(f.epiphany.space), prefix + "PACT"));
                for (var player : List.of("H", "A", "B", "C")) {
                    if (!actor.equals(player)) assertFalse(controller.choose("gates", f.mission, player, f.fleet(f.kanta.space), prefix + "PACT"));
                }
                assertEquals(List.of(prefix + "PACT"), f.actionsAt(controller, f.kanta));
                assertTrue(controller.choose("gates", f.mission, actor, f.fleet(f.kanta.space), prefix + "PACT"));
                assertEquals(Stage.FINDING_LOKE, f.mission.getCurrentStage());
                assertEquals(1, f.transfers.pending(actor).size());
                assertFalse(controller.choose("gates", f.mission, actor, f.fleet(f.kanta.space), prefix + "PACT"));
                f.docked = false;
                assertTrue(f.actionsAt(controller, f.epiphany).isEmpty());
                f.docked = true;
                assertFalse(controller.choose("gates", f.mission, actor, f.fleet(f.epiphany.space), prefix + "MEET"));
                assertTrue(controller.choose("gates", f.mission, actor, f.fleet(f.epiphany.space), prefix + "ARRANGE"));
                assertTrue(f.epiphany.entity.getMemoryWithoutUpdate().getBoolean("$setUpCottonMeeting"));
                controller = f.journey();
                assertEquals(List.of(prefix + "MEET", AcademyKantaJourney.TEA), f.actionsAt(controller, f.epiphany));
                assertTrue(AcademyKantaJourney.fits(prefix + "MEET", f.epiphany.entity, true));
                assertFalse(AcademyKantaJourney.fits(prefix + "MEET", f.kanta.entity, true));
                assertTrue(controller.choose("gates", f.mission, actor, f.fleet(f.epiphany.space), prefix + "MEET"));
                assertEquals(Stage.RETURN_TO_KANTA, f.mission.getCurrentStage());
                assertFalse(f.epiphany.entity.getMemoryWithoutUpdate().getBoolean("$setUpCottonMeeting"));
                assertTrue(f.memory.getBoolean("$gaATG_foundLoke"));
                f.entities.remove("galatia-gate");
                assertTrue(f.actionsAt(controller, f.kanta).isEmpty());
                f.entities.put("galatia-gate", f.destination);
                assertFalse(f.destination.getMemoryWithoutUpdate().getBoolean(GateEntityPlugin.GATE_SCANNED));
                var originalCheck = f.mission.getData(Stage.GO_TO_MAGEC_GATE);
                f.mission.beginStageTrigger(Stage.GO_TO_MAGEC_GATE);
                f.mission.triggerCustomAction(context -> { throw new IllegalStateException("stop after the registered stage changes"); });
                f.mission.endTrigger();
                String allowed = actor;
                var decision = controller;
                assertThrows(IllegalStateException.class,
                        () -> decision.choose("gates", f.mission, allowed, f.fleet(f.kanta.space), prefix + "DEPART"));
                assertEquals(Stage.GO_TO_MAGEC_GATE, f.mission.getCurrentStage());
                assertSame(originalCheck, f.mission.getData(Stage.GO_TO_MAGEC_GATE));
                controller = f.journey();
                controller.resume("gates", f.mission, actor);
                controller.resume("gates", f.mission, actor);
                assertEquals(3, f.transfers.pending(actor).size());
                assertFalse(f.memory.getBoolean("$murderedCloneLoke"));
                assertTrue(f.memory.getBoolean("$gaATG_foundZal"));
                assertTrue(f.destination.getMemoryWithoutUpdate().getBoolean(GateEntityPlugin.GATE_SCANNED));
                assertFalse(f.source.getMemoryWithoutUpdate().getBoolean(GateEntityPlugin.GATE_SCANNED));
                assertFalse(controller.choose("gates", f.mission, actor, f.fleet(f.kanta.space), prefix + "DEPART"));
                for (var other : List.of("H", "A", "B", "C")) {
                    if (!actor.equals(other)) assertTrue(f.transfers.pending(other).isEmpty());
                }
                f.source.getMemoryWithoutUpdate().set(GateEntityPlugin.GATE_SCANNED, true);
                var passage = new AcademyMagecPassage(f.sector, "H", "room");
                assertNull(passage.offer("C", f.fleet(f.source.getContainingLocation())));
                var route = passage.offer(actor, f.fleet(f.source.getContainingLocation()));
                assertEquals("magec-gate", route.from());
                assertEquals("galatia-gate", route.to());
            }
        } finally {
            Global.setSector(previousSector);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }

    @Test void aDeclinedMeetingCanBeArrangedAndHandedOverWithPersonalStandingAndProtectionLoss() throws Exception {
        var previousSector = Global.getSector();
        var previousFactory = Global.getFactory();
        var previousSettings = Global.getSettings();
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(whiteSettings());
        try {
            var f = new RouteFixture("A");
            var a = new RouteSeat(f);
            var b = new RouteSeat(f);
            a.character.set(KantaCMD.KANTA_PROTECTION, true);
            b.character.set(KantaCMD.KANTA_PROTECTION, true);
            b.character.set(KantaCMD.EVER_HAD_KANTA_PROTECTION, true);
            var protection = CareerBoard.table(f.state, "hamatsuKantaProtection");
            protection.put("A", "protect-a");
            protection.put("B", "protect-b");
            var route = f.journey();
            assertTrue(route.choose("gates", f.mission, "A", f.fleet(f.kanta.space), AcademyKantaJourney.PREFIX + "PACT"));
            acknowledge(f, a, "A");
            assertEquals(-.05f, a.standing.get("pirates"));
            assertFalse(b.standing.containsKey("pirates"));
            assertTrue(route.choose("gates", f.mission, "A", f.fleet(f.epiphany.space), AcademyKantaJourney.DECLINE));
            assertFalse(f.epiphany.entity.getMemoryWithoutUpdate().getBoolean("$setUpCottonMeeting"));
            assertTrue(route.choose("gates", f.mission, "A", f.fleet(f.epiphany.space), AcademyKantaJourney.PREFIX + "ARRANGE"));
            assertFalse(route.pending("gates"));
            f.actor = "B";
            CareerBoard.table(f.state, "owners").put("gates", "B");
            route = f.journey();
            assertFalse(route.choose("gates", f.mission, "A", f.fleet(f.epiphany.space), AcademyKantaJourney.TEA));
            assertTrue(route.choose("gates", f.mission, "B", f.fleet(f.epiphany.space), AcademyKantaJourney.TEA));
            assertEquals(Stage.RETURN_TO_KANTA, f.mission.getCurrentStage());
            acknowledge(f, b, "B");
            assertEquals(.02f, b.standing.get(People.COTTON));
            assertTrue(b.character.getBoolean("$metBrotherCotton"));
            assertEquals(1, b.character.getInt("$satWithCottonCount"));
            assertEquals(0, a.character.getInt("$satWithCottonCount"));

            assertFalse(route.choose("gates", f.mission, "B", f.fleet(f.epiphany.space), AcademyKantaJourney.AIRLOCK));
            assertTrue(route.choose("gates", f.mission, "B", f.fleet(f.kanta.space), AcademyKantaJourney.AIRLOCK));
            route = f.journey();
            route.resume("gates", f.mission, "B");
            acknowledge(f, b, "B");
            assertEquals(Stage.GO_TO_MAGEC_GATE, f.mission.getCurrentStage());
            assertTrue(f.memory.getBoolean("$murderedCloneLoke"));
            assertTrue(b.global.getBoolean("$murderedCloneLoke"));
            assertFalse(a.global.getBoolean("$murderedCloneLoke"));
            assertEquals(-1f, b.standing.get(People.KANTA));
            assertEquals(.20f, b.standing.get(People.ZAL));
            assertFalse(b.character.getBoolean(KantaCMD.KANTA_PROTECTION));
            assertTrue(b.character.getBoolean(KantaCMD.EVER_HAD_KANTA_PROTECTION));
            assertEquals(1, b.character.getInt(MemFlags.PLAYER_UNTRUSTWORTHY));
            assertTrue(a.character.getBoolean(KantaCMD.KANTA_PROTECTION));
            assertTrue(HamatsuKantaProtection.granted(f.sector, "A"));
            assertFalse(HamatsuKantaProtection.granted(f.sector, "B"));
            assertFalse(route.choose("gates", f.mission, "B", f.fleet(f.kanta.space), AcademyKantaJourney.AIRLOCK));
        } finally {
            Global.setSector(previousSector);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }

    private static void acknowledge(RouteFixture f, RouteSeat seat, String actor) {
        var transfers = new CareerTransfers(f.state, "H");
        for (var effect : transfers.pending(actor)) {
            assertEquals("REFUSED", seat.apply("H", effect));
            assertEquals("APPLIED", seat.apply(actor, effect), effect.id());
            assertEquals("APPLIED", seat.apply(actor, effect), effect.id());
            transfers.acknowledge(actor, effect.id(), "APPLIED");
        }
    }

    private static final class RouteSeat {
        final RouteFixture host;
        final Map<String, Object> save = new HashMap<>();
        final Map<String, Float> standing = new HashMap<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI character = memory(new HashMap<>());
        final com.fs.starfarer.api.campaign.rules.MemoryAPI global = memory(new HashMap<>());
        final CampaignFleetAPI fleet;
        final SectorAPI sector;

        RouteSeat(RouteFixture host) {
            this.host = host;
            fleet = host.fleet(host.kanta.space);
            var characterData = proxy(CharacterDataAPI.class, (method, values) -> method.startsWith("getMemory") ? character : null);
            var player = proxy(FactionAPI.class, (method, args) -> "getRelationship".equals(method)
                    ? standing.getOrDefault((String) args[0], 0f) : null);
            var contacts = new HashMap<String, PersonAPI>();
            for (var entry : host.people.entrySet()) {
                var id = entry.getKey();
                var person = entry.getValue();
                var relationship = proxy(RelationshipAPI.class, (method, args) -> "getRel".equals(method)
                        ? standing.getOrDefault(id, 0f) : null);
                contacts.put(id, proxy(PersonAPI.class, (method, args) -> switch (method) {
                    case "getId" -> id;
                    case "getFaction" -> person.getFaction();
                    case "getRelToPlayer" -> relationship;
                    default -> null;
                }));
            }
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getPersistentData" -> save;
                case "getPlayerFleet" -> fleet;
                case "getCharacterData" -> characterData;
                case "getMemoryWithoutUpdate" -> global;
                case "getPlayerMemoryWithoutUpdate" -> character;
                case "getEconomy" -> host.sector.getEconomy();
                case "getFaction" -> proxy(FactionAPI.class, (name, values) -> "getId".equals(name) ? args[0] : null);
                case "getPlayerFaction" -> player;
                case "getImportantPeople" -> proxy(ImportantPeopleAPI.class, (name, values) -> "getPerson".equals(name) ? contacts.get(values[0]) : null);
                case "adjustPlayerReputation" -> {
                    var impact = (CustomRepImpact) ((RepActionEnvelope) args[0]).param;
                    String id = args[1] instanceof PersonAPI person ? person.getId() : (String) args[1];
                    float old = standing.getOrDefault(id, 0f);
                    float changed = Math.max(-1f, Math.min(1f, old + impact.delta));
                    standing.put(id, changed);
                    yield new ReputationAdjustmentResult(changed - old);
                }
                default -> null;
            });
        }

        String apply(String actor, CareerTransfers.Effect effect) {
            Global.setSector(sector);
            try { return new CareerTransfers(save, "H").apply(actor, effect, fleet); }
            finally { Global.setSector(host.sector); }
        }
    }

    private static final class RouteFixture {
        final Map<String, Object> state = new HashMap<>();
        final Map<String, SectorEntityToken> entities = new HashMap<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI memory = memory(new HashMap<>());
        final Port kanta = new Port(AcademyKantaJourney.KANTA);
        final Port epiphany = new Port(AcademyKantaJourney.EPIPHANY);
        final SectorEntityToken source = gate("magec-gate");
        final SectorEntityToken destination = gate("galatia-gate");
        final Map<String, PersonAPI> people;
        String actor;
        final SectorAPI sector;
        final GAAtTheGates mission;
        final CareerTransfers transfers = new CareerTransfers(state, "H");
        boolean docked = true;

        RouteFixture(String actor) throws Exception {
            this.actor = actor;
            entities.put(kanta.entity.getId(), kanta.entity);
            entities.put(epiphany.entity.getId(), epiphany.entity);
            people = Map.of(People.KANTA, person(People.KANTA, kanta.market, "pirates"),
                    People.COTTON, person(People.COTTON, epiphany.market, "luddic_path"),
                    People.CLONE_LOKE, person(People.CLONE_LOKE, null, "pirates"),
                    People.ZAL, person(People.ZAL, null, "independent"));
            var economy = proxy(EconomyAPI.class, (name, args) -> switch (name) {
                case "getMarket" -> kanta.market.getId().equals(args[0]) ? kanta.market : epiphany.market.getId().equals(args[0]) ? epiphany.market : null;
                case "getMarketsCopy" -> List.of(kanta.market, epiphany.market);
                default -> null;
            });
            var engine = CareerEngineFixture.sector(state, new ArrayList<>());
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> state;
                case "getMemoryWithoutUpdate", "getMemory" -> memory;
                case "getEntityById" -> entities.get(args[0]);
                case "getImportantPeople" -> proxy(ImportantPeopleAPI.class, (method, values) -> method.equals("getPerson") ? people.get(values[0]) : null);
                case "getEconomy" -> economy;
                case "getIntelManager" -> engine.getIntelManager();
                default -> null;
            });
            Global.setSector(sector);
            mission = new GAAtTheGates();
            mission.setMissionId("gaATG");
            FourPlayerFieldReviewTest.field(mission, "currentStage", Stage.COUREUSE_MISSION);
            FourPlayerFieldReviewTest.field(mission, "doNotEndMission", true);
            NativeContactProductionLifecycleTest.field(GAAtTheGates.class, mission, "magecGate", source);
            NativeContactProductionLifecycleTest.field(GAAtTheGates.class, mission, "galatiaGate", destination);
            mission.makeImportant(kanta.market, "$gaATG_talkToKanta", Stage.TALK_TO_KANTA);
            mission.makeImportant(epiphany.market, "$gaATG_findingLoke", Stage.FINDING_LOKE);
            mission.makeImportant(kanta.market, null, Stage.RETURN_TO_KANTA);
            mission.setStageOnGlobalFlag(Stage.TALK_TO_KANTA, "$gaATG_gotKantaToken");
            mission.setStageOnGlobalFlag(Stage.FINDING_LOKE, "$gaATG_findingLoke");
            mission.setStageOnGlobalFlag(Stage.RETURN_TO_KANTA, "$gaATG_foundLoke");
            mission.setStageOnGlobalFlag(Stage.GO_TO_MAGEC_GATE, "$gaATG_foundZal");
            state.put(NativeCareerMissions.REFERENCES, Map.of("gates", mission));
            CareerBoard.table(state, "owners").put("gates", actor);
            memory.set("$gaATG_ref", mission);
            memory.set("$gaATG_gotKantaToken", true);
            mission.checkStageChangesAndTriggers(null, null);
            assertEquals(Stage.TALK_TO_KANTA, mission.getCurrentStage());
        }

        AcademyKantaJourney journey() {
            return new AcademyKantaJourney(sector, new CareerTransfers(state, "H"), (player, market) -> docked && actor.equals(player));
        }

        List<String> actionsAt(AcademyKantaJourney journey, Port port) {
            return journey.choices("gates", mission, actor, fleet(port.space)).stream().map(CareerBoard.Choice::id).toList();
        }

        private SectorEntityToken gate(String id) {
            var space = proxy(LocationAPI.class, (name, args) -> name.equals("getEntityById") ? entities.get(args[0]) : null);
            var plugin = new GateEntityPlugin();
            var flags = memory(new HashMap<>());
            var gate = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getCustomPlugin" -> plugin;
                case "getContainingLocation" -> space;
                case "getLocation" -> new Vector2f();
                case "getMemoryWithoutUpdate" -> flags;
                case "isAlive" -> true;
                default -> null;
            });
            entities.put(id, gate);
            return gate;
        }

        CampaignFleetAPI fleet(LocationAPI at) {
            return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getContainingLocation" -> at;
                case "getLocation" -> new Vector2f();
                case "isAlive" -> true;
                default -> null;
            });
        }

        private static PersonAPI person(String id, MarketAPI market, String side) {
            var faction = proxy(FactionAPI.class, (name, args) -> name.equals("getId") ? side : null);
            var personName = new FullName(id, "", FullName.Gender.FEMALE);
            return proxy(PersonAPI.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getMarket" -> market;
                case "getFaction" -> faction;
                case "getName" -> personName;
                case "getGender" -> personName.getGender();
                default -> null;
            });
        }
    }

    private static final class Port {
        final LocationAPI space = proxy(LocationAPI.class, (name, args) -> "getFleets".equals(name) ? List.of() : null);
        final SectorEntityToken entity;
        final MarketAPI market;

        Port(String id) {
            var flags = memory(new HashMap<>());
            var ref = new java.util.concurrent.atomic.AtomicReference<MarketAPI>();
            entity = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getLocation" -> new Vector2f();
                case "getContainingLocation" -> space;
                case "getMarket" -> ref.get();
                case "getMemoryWithoutUpdate" -> flags;
                case "isAlive" -> true;
                default -> null;
            });
            market = proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "isInEconomy" -> true;
                case "getPrimaryEntity" -> entity;
                case "getMemoryWithoutUpdate" -> flags;
                default -> null;
            });
            ref.set(market);
        }
    }
}
