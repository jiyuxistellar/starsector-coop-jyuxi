package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathBaseIntel;
import com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols;
import com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols.Stage;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class FalseIdolsOpeningTest {
    private final SectorAPI savedSector = Global.getSector();
    private final SettingsAPI savedSettings = Global.getSettings();
    private final FactoryAPI savedFactory = Global.getFactory();

    @BeforeEach void configure() {
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(proxy(SettingsAPI.class, (method, args) -> switch (method) {
            case "getAllBarEventSpecs" -> List.of();
            case "getColor" -> Color.WHITE;
            case "getFloat" -> "sectorHeight".equals(args[0]) ? 100_000f : 2_000f;
            default -> null;
        }));
    }

    @AfterEach void restore() {
        CoopGuestMirrorHandle.clearIfSame("A", CoopGuestMirrorHandle.current("A"));
        CoopGuestMirrorHandle.clearIfSame("B", CoopGuestMirrorHandle.current("B"));
        Global.setSector(savedSector);
        Global.setSettings(savedSettings);
        Global.setFactory(savedFactory);
    }

    @Test void aNativeCallCreatesTheOriginalMissionAndPaysOnlyWhenTheGuestBoardsBornanew() {
        var host = new Room();
        var guest = new Room();
        guest.dock = "hesperus";
        CoopGuestMirrorHandle.publish("A", host.fleet);
        CoopGuestMirrorHandle.publish("B", host.fleet);
        assertEquals(Map.of("invite", 1), FalseIdolsOpening.view(host.sector, "A"));
        FalseIdolsOpening.project(guest.sector, CoopJson.parseObject(json(FalseIdolsOpening.view(host.sector, "A"))));
        assertTrue(FalseIdolsOpening.rememberCall(guest.sector, guest.dialog, guest.scopes));
        guest.global.set("$bfin_didStart", true); // The stock bfin_start2 rule opens the conversation.
        guest.option.set("$option", "BFFI_accept");
        guest.personal.set("$atrocities", 1);
        assertNull(FalseIdolsOpening.fromDialog(guest.sector, guest.dialog, guest.scopes));
        guest.personal.unset("$atrocities");
        var decision = FalseIdolsOpening.fromDialog(guest.sector, guest.dialog, guest.scopes);
        assertNotNull(decision);
        decision = FalseIdolsOpening.Decision.read(CoopJson.parseObject(json(decision.wire())));
        Global.setSector(host.sector);
        assertNull(FalseIdolsOpening.decide(host.sector, "A", decision, false));
        host.transponder = false;
        assertEquals("UNAVAILABLE", FalseIdolsOpening.decide(host.sector, "A", decision, true));
        host.transponder = true;
        assertEquals("ACCEPTED", FalseIdolsOpening.decide(host.sector, "A", decision, true));
        assertEquals("UNAVAILABLE", FalseIdolsOpening.decide(host.sector, "B", decision, true));
        var quest = assertInstanceOf(BornanewFilesFalseIdols.class, host.global.get(FalseIdolsChoices.REF));
        assertEquals(Stage.PICK_UP_BORNANEW, quest.getCurrentStage());
        assertSame(host.markets.get("hesperus"), FalseIdolsOpening.boardingPort(host.sector, quest));
        var identity = NativeCareerMissions.savedIdentity(host.sector, quest);
        assertEquals("A", CareerBoard.table(host.save, "owners").get(identity));
        assertTrue(host.intel.contains(quest));
        assertTrue(host.scripts.contains(quest));
        assertTrue(FalseIdolsOpening.blocksHost(host.sector, "BFFI_shuttleBornanew2"));

        var transfers = new CareerTransfers(host.save, "H");
        assertEquals(List.of(PersonalStoryStanding.KIND), transfers.pending("A").stream().map(CareerTransfers.Effect::kind).toList());
        var field = new FalseIdolsLead(host.sector, transfers, (actor, port) -> "A".equals(actor) && guest.dock.equals(port), actor -> host.fleet);
        assertFalse(field.choose(quest, "B", FalseIdolsLead.PICKUP));
        guest.dock = "tartessus";
        assertFalse(field.choose(quest, "A", FalseIdolsLead.PICKUP));
        guest.dock = "hesperus";
        assertTrue(field.choose(quest, "A", FalseIdolsLead.PICKUP));
        assertEquals(Stage.MEET_MENES_YARIBAY, quest.getCurrentStage());
        assertNull(FalseIdolsOpening.boardingPort(host.sector, quest));
        assertTrue(FalseIdolsOpening.resume(host.sector));
        assertEquals("ACCEPTED", FalseIdolsOpening.decide(host.sector, "A", decision, false));
        assertFalse(field.choose(quest, "A", FalseIdolsLead.PICKUP));
        assertEquals(List.of(50_000), transfers.pending("A").stream()
                .filter(effect -> "CREDITS".equals(effect.kind())).map(CareerTransfers.Effect::quantity).toList());
        assertTrue(transfers.pending("H").isEmpty());
        assertTrue(transfers.pending("B").isEmpty());
    }

    @Test void deferringKeepsTheResponseAtTheOriginalGileadContactForTheSameVisitor() {
        var host = new Room();
        var guest = new Room();
        CoopGuestMirrorHandle.publish("A", host.fleet);
        CoopGuestMirrorHandle.publish("B", host.fleet);
        guest.dock = "hesperus";
        FalseIdolsOpening.project(guest.sector, FalseIdolsOpening.view(host.sector, "A"));
        assertTrue(FalseIdolsOpening.rememberCall(guest.sector, guest.dialog, guest.scopes));
        guest.global.set("$bfin_didStart", true);
        guest.option.set("$option", "BFIN_notNow2");
        var deferred = FalseIdolsOpening.fromDialog(guest.sector, guest.dialog, guest.scopes);
        assertNotNull(deferred);
        Global.setSector(host.sector);
        assertEquals("DEFERRED", FalseIdolsOpening.decide(host.sector, "A", deferred, true));
        assertEquals("DEFERRED", FalseIdolsOpening.decide(host.sector, "A", deferred, false));
        assertEquals("UNAVAILABLE", FalseIdolsOpening.decide(host.sector, "B", deferred, true));
        assertFalse(FalseIdolsOpening.resume(host.sector));
        assertNull(host.global.get(FalseIdolsChoices.REF));
        assertEquals(Map.of(), FalseIdolsOpening.view(host.sector, "B"));
        assertTrue(FalseIdolsOpening.blocksHost(host.sector, "BFFI_accept"));
        FalseIdolsOpening.project(guest.sector, FalseIdolsOpening.view(host.sector, "A"));
        assertFalse(guest.contactHidden);
        guest.option.set("$option", "BFFI_accept");
        assertNull(FalseIdolsOpening.fromDialog(guest.sector, guest.dialog, guest.scopes));
        guest.dock = "gilead";
        var decision = FalseIdolsOpening.fromDialog(guest.sector, guest.dialog, guest.scopes);
        assertNotNull(decision);
        assertEquals("UNAVAILABLE", FalseIdolsOpening.decide(host.sector, "B", decision, true));
        assertEquals("ACCEPTED", FalseIdolsOpening.decide(host.sector, "A", decision, true));
        assertTrue(FalseIdolsOpening.view(host.sector, "A").isEmpty());
    }

    @Test void theHostDoesNotOfferItBeforeTheOriginalPrerequisitesOrAfterTheOriginalCallerHasStarted() {
        var room = new Room();
        for (String flag : List.of("$bfin_delay", "$lke_helpedFakeBornanewDeath", "$lke_fakeBornanewDeathButTold",
                "$lke_fakeBornanewDeathButToldWasJerk", "$bffi_inProgress", "$bffi_missionCompleted", "$bfin_didStart")) {
            room.global.set(flag, true);
            assertTrue(FalseIdolsOpening.view(room.sector, "A").isEmpty(), flag);
            room.global.unset(flag);
        }
        room.global.set("$daysSinceStart", 90f);
        assertTrue(FalseIdolsOpening.view(room.sector, "A").isEmpty());
        room.global.set("$daysSinceStart", 91f);
        room.global.unset("$lke_missionCompleted");
        assertTrue(FalseIdolsOpening.view(room.sector, "A").isEmpty());
    }

    @Test void originalMissionContinuesThroughTheLabAndBothEndingsAfterTheActingGuestChanges() throws Exception {
        for (boolean pay : List.of(true, false)) {
            var room = new Room();
            room.dialogOpen = false;
            CoopGuestMirrorHandle.publish("A", room.visitorFleet());
            CoopGuestMirrorHandle.publish("B", room.visitorFleet());
            var start = new FalseIdolsOpening.Decision(UUID.randomUUID().toString(), "gilead", FalseIdolsOpening.Step.ACCEPT);
            assertEquals("ACCEPTED", FalseIdolsOpening.decide(room.sector, "A", start, true));
            var mission = assertInstanceOf(BornanewFilesFalseIdols.class, room.global.get(FalseIdolsChoices.REF));
            String id = NativeCareerMissions.savedIdentity(room.sector, mission);
            // Keep the original stage conditions. The game spawns the patrols and station at these points.
            mission.getTriggers().removeIf(trigger -> trigger.getStages().stream().anyMatch(stage ->
                    List.of(Stage.ATTEND_A_PARTY, Stage.TALK_TO_ENGINEER, Stage.GO_TO_CHALCEDON, Stage.INVESTIGATE_PATHER_STATION).contains(stage)));
            var controller = room.controller();
            room.dock = "gilead";
            perform(controller, id, "A", FalseIdolsLead.PICKUP);
            assertEquals(Stage.MEET_MENES_YARIBAY, mission.getCurrentStage());
            room.dock = "olinadu";
            perform(controller, id, "A", FalseIdolsLead.PREFIX + "STEAL");
            perform(controller, id, "A", FalseIdolsChoices.PREFIX + "STEAL_RELIC");
            assertEquals(Stage.TALK_TO_ENGINEER, mission.getCurrentStage());
            room.dock = "asher";
            if (pay) {
                perform(controller, id, "A", FalseIdolsEngineer.PAY);
                controller.scan();
                assertTrue(controller.cards("A").stream().filter(card -> id.equals(card.id()))
                        .flatMap(card -> card.choices().stream()).noneMatch(choice -> "RELEASE".equals(choice.id())));
                var fee = room.transfers.pending("A").stream().filter(effect -> effect.id().endsWith(".asher.fee")).findFirst().orElseThrow();
                assertEquals(-10_000, fee.quantity());
                room.transfers.acknowledge("B", fee.id(), "APPLIED");
                controller.scan();
                assertEquals(Stage.TALK_TO_ENGINEER, mission.getCurrentStage());
                room.transfers.acknowledge("A", fee.id(), "APPLIED");
                controller.scan();
                assertEquals(Stage.TALK_TO_ULMUS_POND, mission.getCurrentStage());
            }
            perform(controller, id, "A", "RELEASE");
            controller = room.controller();
            perform(controller, id, "B", "TAKE");
            assertEquals("B", CareerBoard.table(room.save, "owners").get(id));
            assertSame(mission, controller.activeIntel().get(id));
            if (!pay) {
                var personal = new HashMap<String, Object>();
                FalseIdolsEngineer.write(room.sector, personal);
                controller.observeStoryQualifications("B", personal);
                perform(controller, id, "B", FalseIdolsEngineer.OBJECT);
                assertEquals(Stage.TALK_TO_ULMUS_POND, mission.getCurrentStage());
            }
            assertFalse(room.transfers.pending("B").stream().anyMatch(effect -> effect.id().endsWith(".asher.fee")));
            room.dock = "chalcedon";
            perform(controller, id, "B", "VISIT.bffi.TALK_TO_ULMUS_POND.GO_TO_CHALCEDON");
            room.installPatherStation(mission);
            if (!pay) room.global.set("$bornanewWasShotBySedge", true); // The original Sedge wound determines the later result.
            perform(controller, id, "B", FalseIdolsLead.PREFIX + "RESUME");
            assertEquals(Stage.INVESTIGATE_PATHER_STATION, mission.getCurrentStage());
            room.dock = "test-path-base";
            if (pay) {
                perform(controller, id, "B", FalseIdolsStation.PREFIX + "BRIBE");
                controller.scan();
                var fee = room.transfers.pending("B").stream().filter(effect -> FalseIdolsStation.FEE.equals(effect.kind())).findFirst().orElseThrow();
                assertEquals(-50_000, fee.quantity());
                room.transfers.acknowledge("A", fee.id(), "APPLIED");
                controller.scan();
                assertEquals(Stage.INVESTIGATE_PATHER_STATION, mission.getCurrentStage());
                room.transfers.acknowledge("B", fee.id(), "APPLIED");
                controller.scan();
                var agreement = room.transfers.pending("B").stream().filter(effect -> FalseIdolsStation.STORY.equals(effect.item())).findFirst().orElseThrow();
                assertEquals(-1, agreement.quantity());
                room.transfers.acknowledge("B", agreement.id(), "APPLIED");
            } else {
                perform(controller, id, "B", FalseIdolsStation.PREFIX + "RAID");
                controller.scan();
                var raid = room.transfers.pending("B").stream().filter(effect -> AcademyContactRaid.KIND.equals(effect.kind())).findFirst().orElseThrow();
                assertEquals(AcademyContactRaid.FALSE_IDOLS_STATION.name(), raid.item());
                room.transfers.acknowledge("B", raid.id(), "APPLIED");
                assertFalse(room.transfers.pending("B").stream().anyMatch(effect -> FalseIdolsStation.FEE.equals(effect.kind())));
            }
            controller.scan();
            assertEquals(Stage.ARREST_THE_CURATE, mission.getCurrentStage());
            room.dock = "tartessus";
            perform(controller, id, "B", FalseIdolsChoices.PREFIX + (pay ? "NO_MOVE" : "HELP"));
            assertEquals(pay ? Stage.DELIVER_KEEPFAITH : Stage.GO_TO_HESPERUS, mission.getCurrentStage());
            assertEquals(!pay, room.global.getBoolean("$bffi_returnBornanewBody"));
            room.dock = "hesperus";
            perform(controller, id, "B", pay ? "VISIT.FIELD.IDOLS_PRISONER" : "VISIT.FIELD.IDOLS_BODY");
            assertEquals(Stage.COMPLETED, mission.getCurrentStage());
            var award = room.transfers.pending("B").stream().filter(effect -> NativeIndependentStory.IDOLS_AWARD.equals(effect.kind())).toList();
            assertEquals(1, award.size());
            assertEquals(pay ? 1 : 2, award.get(0).quantity());
            assertTrue(room.transfers.pending("A").stream().anyMatch(effect -> "CREDITS".equals(effect.kind()) && effect.quantity() == 50_000));
            assertTrue(room.transfers.pending("A").stream().noneMatch(effect -> NativeIndependentStory.IDOLS_AWARD.equals(effect.kind())));
            assertTrue(room.transfers.pending("H").isEmpty());
        }
    }

    private static void perform(NativeCareerMissions controller, String id, String player, String action) {
        controller.scan();
        var card = controller.cards(player).stream().filter(entry -> id.equals(entry.id())).findFirst().orElseThrow();
        assertTrue(card.choices().stream().anyMatch(choice -> action.equals(choice.id())), () -> action + " on " + card);
        controller.execute(player, card, action);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void theOriginalPatrolStopsTrackingTheReleasedOwnerAndFollowsTheCurrentGuestAfterReconnect(boolean guestPursuit) throws Exception {
        var room = new Room();
        room.dialogOpen = false;
        CoopGuestMirrorHandle.publish("A", room.fleet);
        var second = room.visitorFleet();
        CoopGuestMirrorHandle.publish("B", second);
        var start = new FalseIdolsOpening.Decision(UUID.randomUUID().toString(), "gilead", FalseIdolsOpening.Step.ACCEPT);
        assertEquals("ACCEPTED", FalseIdolsOpening.decide(room.sector, "A", start, true));
        var mission = assertInstanceOf(BornanewFilesFalseIdols.class, room.global.get(FalseIdolsChoices.REF));
        FourPlayerFieldReviewTest.field(mission, "currentStage", Stage.INVESTIGATE_PATHER_STATION);
        String id = NativeCareerMissions.savedIdentity(room.sector, mission);
        var patrolScripts = new ArrayList<EveryFrameScript>();
        var orders = new ArrayList<FleetAssignmentDataAPI>();
        var battle = new AtomicBoolean();
        var flags = ApiProxies.memory(new HashMap<>(Map.of("$bffi_patherIntercept", true, "$bffi_ref", mission)));
        var patrol = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getAI" -> proxy(CampaignFleetAIAPI.class, (name, values) -> null);
            case "getMemoryWithoutUpdate" -> flags;
            case "isAlive" -> true;
            case "getContainingLocation" -> room.system;
            case "getScripts" -> patrolScripts;
            case "hasScriptOfClass" -> patrolScripts.stream().anyMatch(((Class<?>) args[0])::isInstance);
            case "getBattle" -> battle.get() ? proxy(BattleAPI.class, (name, values) -> null) : null;
            case "addScript" -> { patrolScripts.add((EveryFrameScript) args[0]); yield null; }
            case "getCurrentAssignment" -> orders.isEmpty() ? null : orders.get(0);
            case "addAssignmentAtStart" -> {
                orders.add(0, proxy(FleetAssignmentDataAPI.class, (name, values) -> switch (name) {
                    case "getAssignment" -> args[0];
                    case "getTarget" -> args[1];
                    case "getMaxDurationInDays" -> args[2];
                    default -> null;
                }));
                yield null;
            }
            case "removeFirstAssignment" -> { orders.remove(0); yield null; }
            default -> null;
        });
        room.nearbyFleets.add(patrol);
        if (guestPursuit) assertTrue(CoopMissionPursuit.bind(patrol, "A", 16f));
        else patrol.addAssignmentAtStart(FleetAssignment.INTERCEPT, room.fleet, 16f, null);
        assertSame(room.fleet, patrol.getCurrentAssignment().getTarget());
        var controller = room.controller();
        controller.scan();
        var card = controller.cards("A").stream().filter(entry -> id.equals(entry.id())).findFirst().orElseThrow();
        battle.set(true);
        assertTrue(controller.execute("A", card, "RELEASE").contains("战斗结果"));
        assertEquals("A", CareerBoard.table(room.save, "owners").get(id));
        battle.set(false);
        assertEquals("已处理", controller.execute("A", card, "RELEASE"));
        patrolScripts.get(0).advance(.25f);
        assertNull(patrol.getCurrentAssignment());
        assertFalse(flags.contains(CoopMissionPursuit.OWNER));
        controller = room.controller();
        perform(controller, id, "B", "TAKE");
        patrolScripts.get(0).advance(.25f);
        assertSame(second, patrol.getCurrentAssignment().getTarget());
        assertEquals("B", flags.getString(CoopMissionPursuit.OWNER));
        assertTrue(controller.execute("A", card, "TAKE").contains("执行人已变化"));
        CoopGuestMirrorHandle.clearIfSame("B", second);
        patrolScripts.get(0).advance(.25f);
        assertNull(patrol.getCurrentAssignment());
        var replacement = room.visitorFleet();
        CoopGuestMirrorHandle.publish("B", replacement);
        patrolScripts.get(0).advance(.25f);
        assertSame(replacement, patrol.getCurrentAssignment().getTarget());
        assertEquals(1, patrolScripts.size());
    }

    private static final class Room {
        final Map<String, Object> save = new HashMap<>();
        final Map<String, MarketAPI> markets = new HashMap<>();
        final Map<String, PersonAPI> people = new HashMap<>();
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final List<EveryFrameScript> scripts = new ArrayList<>();
        final CareerTransfers transfers = new CareerTransfers(save, "H");
        final List<CampaignFleetAPI> nearbyFleets = new ArrayList<>();
        final MemoryAPI global = ApiProxies.memory(new HashMap<>(Map.of("$daysSinceStart", 100f, "$lke_missionCompleted", true)));
        final MemoryAPI personal = ApiProxies.memory(new HashMap<>());
        final MemoryAPI option = ApiProxies.memory(new HashMap<>());
        final Map<String, MemoryAPI> scopes = Map.of(MemKeys.GLOBAL, global, MemKeys.LOCAL, option, MemKeys.PLAYER, personal);
        final StarSystemAPI system;
        final CampaignFleetAPI fleet;
        final SectorAPI sector;
        final InteractionDialogAPI dialog;
        String dock = "gilead";
        boolean contactHidden = true;
        boolean transponder = true;
        boolean dialogOpen = true;

        Room() {
            var jump = proxy(SectorEntityToken.class, (method, args) -> null);
            system = proxy(StarSystemAPI.class, (method, args) -> switch (method) {
                case "getId", "getName", "getNameWithNoType" -> "original-search-system";
                case "getJumpPoints" -> List.of(jump, jump);
                case "hasTag" -> Tags.THEME_RUINS.equals(args[0]);
                case "getTags" -> Set.of(Tags.THEME_RUINS);
                case "getLocation", "getLocationInHyperspace" -> new Vector2f(10_000f, 0f);
                case "getHyperspaceAnchor" -> jump;
                case "getFleets" -> nearbyFleets;
                case "getStars", "getPlanets", "getAllEntities" -> List.of();
                default -> null;
            });
            fleet = visitorFleet();
            var contact = proxy(CommDirectoryEntryAPI.class, (method, args) -> switch (method) {
                case "isHidden" -> contactHidden;
                case "setHidden" -> { contactHidden = (boolean) args[0]; yield null; }
                default -> null;
            });
            var directory = proxy(CommDirectoryAPI.class, (method, args) -> "getEntryForPerson".equals(method) ? contact : null);
            Map.of("chalcedon", Factions.LUDDIC_PATH, "gilead", Factions.LUDDIC_CHURCH, "kazeron", Factions.PERSEAN,
                    "olinadu", Factions.PERSEAN, "hesperus", Factions.LUDDIC_CHURCH, "tartessus", Factions.LUDDIC_CHURCH,
                    "asher", Factions.LUDDIC_CHURCH, "test-path-base", Factions.LUDDIC_PATH).forEach((port, faction) -> putMarket(directory, port, faction));
            Map.of(People.BORNANEW, "gilead", People.JASPIS, "gilead", People.ULMUS_POND, "chalcedon",
                    People.MENES_YARIBAY, "olinadu", People.HORUS_YARIBAY, "kazeron", People.CEDRA_KEEPFAITH, "tartessus",
                    People.NANOFORGE_ENGINEER, "asher", "oak", "hesperus")
                    .forEach((person, port) -> people.put(person, person(person, markets.get(port))));
            var rules = (InteractionDialogPlugin) Proxy.newProxyInstance(RuleBasedDialog.class.getClassLoader(),
                    new Class<?>[]{RuleBasedDialog.class, InteractionDialogPlugin.class},
                    (object, method, args) -> "getMemoryMap".equals(method.getName()) ? scopes : null);
            var choices = proxy(OptionPanelAPI.class, (method, args) -> "hasOption".equals(method) && args[0].equals(option.getString("$option")));
            dialog = proxy(InteractionDialogAPI.class, (method, args) -> switch (method) {
                case "getInteractionTarget" -> markets.get(dock).getPrimaryEntity();
                case "getOptionPanel" -> choices;
                case "getPlugin" -> rules;
                default -> null;
            });
            var economy = proxy(EconomyAPI.class, (method, args) -> switch (method) {
                case "getMarket" -> markets.get(args[0]);
                case "getMarketsCopy" -> new ArrayList<>(markets.values());
                default -> null;
            });
            var roster = proxy(ImportantPeopleAPI.class, (method, args) -> switch (method) {
                case "getPerson" -> people.get(args[0]);
                case "getData" -> proxy(ImportantPeopleAPI.PersonDataAPI.class, (entry, values) ->
                        "getPerson".equals(entry) ? people.get(args[0]) : null);
                default -> null;
            });
            var manager = proxy(IntelManagerAPI.class, (method, args) -> switch (method) {
                case "getIntel" -> args == null || args.length == 0 ? List.copyOf(intel) : intel.stream().filter(((Class<?>) args[0])::isInstance).toList();
                case "addIntel" -> { intel.add((IntelInfoPlugin) args[0]); yield null; }
                default -> null;
            });
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getMemory", "getMemoryWithoutUpdate" -> global;
                case "getPersistentData" -> save;
                case "getPlayerFleet" -> fleet;
                case "getPlayerMemoryWithoutUpdate" -> personal;
                case "getEconomy" -> economy;
                case "getImportantPeople" -> roster;
                case "getFaction" -> faction((String) args[0]);
                case "getPlayerFaction" -> faction(Factions.PLAYER);
                case "getStarSystems", "getAllLocations" -> List.of(system);
                case "getEntityById" -> markets.values().stream().map(MarketAPI::getPrimaryEntity)
                        .filter(entity -> entity.getId().equals(args[0])).findFirst().orElse(null);
                case "getIntelManager" -> manager;
                case "getScripts" -> scripts;
                case "addScript" -> { scripts.add((EveryFrameScript) args[0]); yield null; }
                case "getCampaignUI" -> proxy(CampaignUIAPI.class, (entry, values) -> "getCurrentInteractionDialog".equals(entry) && dialogOpen ? dialog : null);
                case "getClock" -> proxy(CampaignClockAPI.class, (entry, values) -> "convertToDays".equals(entry) ? values[0] : null);
                default -> null;
            });
            Global.setSector(sector);
            new BarEventManager();
        }

        CampaignFleetAPI visitorFleet() {
            return proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getContainingLocation" -> system;
                case "getLocation", "getLocationInHyperspace" -> new Vector2f();
                case "isAlive" -> true;
                case "isTransponderOn" -> transponder;
                default -> null;
            });
        }

        NativeCareerMissions controller() {
            return new NativeCareerMissions(sector, "H", actor -> true, () -> 100, () -> 5,
                    transfers, new CareerEntitlements(save, transfers, null), (actor, port) -> port.equals(dock));
        }

        void installPatherStation(BornanewFilesFalseIdols mission) throws Exception {
            var market = markets.get("test-path-base");
            var entity = market.getPrimaryEntity();
            entity.getMemoryWithoutUpdate().set("$bffi_patherStationTarget", true);
            var unsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            unsafe.setAccessible(true);
            var station = (LuddicPathBaseIntel) ((sun.misc.Unsafe) unsafe.get(null)).allocateInstance(LuddicPathBaseIntel.class);
            NativeContactProductionLifecycleTest.field(LuddicPathBaseIntel.class, station, "market", market);
            NativeContactProductionLifecycleTest.field(LuddicPathBaseIntel.class, station, "entity", entity);
            NativeContactProductionLifecycleTest.field(BornanewFilesFalseIdols.class, mission, "patherStation", station);
            intel.add(station);
        }

        private void putMarket(CommDirectoryAPI directory, String port, String faction) {
            var flags = ApiProxies.memory(new HashMap<>());
            var site = proxy(PlanetAPI.class, (method, args) -> switch (method) {
                case "getId", "getName" -> port + "-planet";
                case "getMarket" -> markets.get(port);
                case "getActivePerson" -> people.get(People.BORNANEW);
                case "getContainingLocation", "getStarSystem" -> system;
                case "getLocation", "getLocationInHyperspace" -> new Vector2f();
                case "getMemory", "getMemoryWithoutUpdate" -> flags;
                case "isAlive" -> true;
                default -> null;
            });
            markets.put(port, proxy(MarketAPI.class, (method, args) -> switch (method) {
                case "getId", "getName" -> port;
                case "isInEconomy" -> true;
                case "isHidden" -> "test-path-base".equals(port);
                case "getFactionId" -> faction;
                case "getFaction" -> faction(faction);
                case "getPeopleCopy" -> people.values().stream().filter(person -> person.getMarket() == markets.get(port)).toList();
                case "getMemory", "getMemoryWithoutUpdate" -> flags;
                case "getCommDirectory" -> directory;
                case "getConnectedEntities" -> Set.of(site);
                case "getPrimaryEntity", "getPlanetEntity" -> site;
                case "getStarSystem" -> system;
                case "getLocationInHyperspace" -> new Vector2f();
                default -> null;
            }));
        }

        private static PersonAPI person(String id, MarketAPI market) {
            var flags = ApiProxies.memory(new HashMap<>());
            return proxy(PersonAPI.class, (method, args) -> switch (method) {
                case "getId" -> id;
                case "getName" -> new FullName(id, "Native", FullName.Gender.MALE);
                case "getGender" -> FullName.Gender.MALE;
                case "getMarket" -> market;
                case "getFaction" -> faction(market.getFactionId());
                case "getMemory", "getMemoryWithoutUpdate" -> flags;
                default -> null;
            });
        }

        private static FactionAPI faction(String id) {
            return proxy(FactionAPI.class, (method, args) -> switch (method) {
                case "getId" -> id;
                case "isAtWorst" -> true;
                case "getRelToPlayer" -> proxy(RelationshipAPI.class, (name, values) -> "getLevel".equals(name) ? RepLevel.NEUTRAL : null);
                default -> null;
            });
        }
    }
}
