package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberStatusAPI;
import com.fs.starfarer.api.fleet.RepairTrackerAPI;
import com.fs.starfarer.api.impl.campaign.fleets.PersonalFleetOxanaHyder;
import com.fs.starfarer.api.impl.campaign.fleets.PersonalFleetHoracioCaden;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class UsurpersOpeningTest {
    @Test void oneGuestTakesTheNativeStagesFromRamsCallToMacariosFinalPayment() throws Exception {
        var oldSector = Global.getSector();
        var oldFactory = Global.getFactory();
        var oldSettings = Global.getSettings();
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(ApiProxies.whiteSettings());
        var room = new Room();
        Global.setSector(room.sector);
        CoopGuestMirrorHandle.publish("A", room.guest);
        try {
            room.memory.set("$didSDBarRaid", true);
            var offer = UsurpersOpening.fromDialog(room.sector, room.dialog, room.scopes);
            assertEquals("ACCEPTED", UsurpersOpening.accept(room.sector, "A", offer, true));
            var quest = assertInstanceOf(TheUsurpers.class, room.memory.get(UsurpersOpening.REF));
            String id = NativeCareerMissions.savedIdentity(room.sector, quest);
            // The real RC8 stage graph runs unchanged. Fleet creation is represented by the corresponding engine receipts.
            quest.getTriggers().removeIf(trigger -> trigger.getStages().contains(TheUsurpers.Stage.INTERCEPT_FLEET)
                    || trigger.getStages().contains(TheUsurpers.Stage.EXTRACT_AGENT) || trigger.getStages().contains(TheUsurpers.Stage.MEET_CADEN));
            var transfers = new CareerTransfers(room.save, "H");
            var path = new NativeStoryWaypoints(room.sector, "H", actor -> room.guest, (actor, market) -> true, transfers);
            choose(path, quest, "VISIT.sdtu.MEET_RAM.INTERCEPT_FLEET", TheUsurpers.Stage.INTERCEPT_FLEET);
            var patrolFlags = ApiProxies.memory(new HashMap<>(Map.of("$sdtu_ref", quest, "$sdtu_interceptFleet", true)));
            var patrol = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getId" -> "story-patrol";
                case "getMemoryWithoutUpdate" -> patrolFlags;
                default -> null;
            });
            room.memory.set("$sdtu_traitorPatrol", patrol);
            path.reconcile(Map.of(id, quest), Map.of(id, "A"));
            recordCasualties(room, "visitor-patrol-win", "A", patrol.getId());
            CoopEncounterRounds.recordReturnOutcome(room.save, "visitor-patrol-win", "A", true);
            path = new NativeStoryWaypoints(room.sector, "H", actor -> room.guest, (actor, market) -> true, transfers);
            path.reconcile(Map.of(id, quest), Map.of(id, "A"));
            assertEquals(TheUsurpers.Stage.MEET_HYDER, quest.getCurrentStage());
            var hyder = new PersonalFleetOxanaHyder();
            hyder.setFleet(room.armada(room.people.get(People.HYDER)));
            room.scripts.add(hyder);
            choose(path, quest, UsurpersHyderMeeting.PREFIX + "TRANSFER", TheUsurpers.Stage.RETURN_TO_MACARIO);
            choose(path, quest, "VISIT.sdtu.RETURN_TO_MACARIO.EXTRACT_AGENT", TheUsurpers.Stage.EXTRACT_AGENT);
            choose(path, quest, UsurpersIntervention.PREFIX + "RAID", TheUsurpers.Stage.EXTRACT_AGENT);
            var landing = transfers.pending("A").stream().filter(effect -> AcademyContactRaid.KIND.equals(effect.kind())).findFirst().orElseThrow();
            assertEquals(AcademyContactRaid.UMBRA_AGENT.name(), landing.item());
            transfers.acknowledge("B", landing.id(), "APPLIED");
            path.reconcile(Map.of(id, quest), Map.of(id, "A"));
            assertEquals(TheUsurpers.Stage.EXTRACT_AGENT, quest.getCurrentStage());
            transfers.acknowledge("A", landing.id(), "APPLIED");
            path.reconcile(Map.of(id, quest), Map.of(id, "A"));
            assertEquals(TheUsurpers.Stage.MEET_CADEN, quest.getCurrentStage());
            var caden = new PersonalFleetHoracioCaden();
            caden.setFleet(room.armada(room.people.get(People.CADEN)));
            room.scripts.add(caden);
            choose(path, quest, UsurpersCadenMeeting.PREFIX + "HAND_OVER", TheUsurpers.Stage.AGAIN_WTH_MACARIO);
            var debrisMemory = ApiProxies.memory(new HashMap<>(Map.of("$sdtuAgentDebris", true)));
            var debris = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
                case "getId" -> "native-agent-debris";
                case "getContainingLocation" -> room.system;
                case "getLocation" -> new Vector2f();
                case "getMemoryWithoutUpdate" -> debrisMemory;
                case "isAlive" -> true;
                default -> null;
            });
            NativeContactProductionLifecycleTest.field(TheUsurpers.class, quest, "debris", debris);
            choose(path, quest, "VISIT.sdtu.AGAIN_WTH_MACARIO.EMERGENCY_INTERCEPT", TheUsurpers.Stage.EMERGENCY_INTERCEPT);
            choose(path, quest, "VISIT.FIELD.USURPER_DEBRIS", TheUsurpers.Stage.DELIVER_NEWS);
            choose(path, quest, "VISIT.sdtu.DELIVER_NEWS.COMPLETED", TheUsurpers.Stage.COMPLETED);
            assertTrue(quest.getResult().success);
            assertTrue(room.memory.getBoolean("$sdtu_missionCompleted"));
            var awards = new ArrayList<CareerTransfers.Effect>();
            for (int delivery = 0; delivery < 3; delivery++) {
                var batch = transfers.pending("A");
                awards.addAll(batch);
                for (var effect : batch) transfers.acknowledge("A", effect.id(), "APPLIED");
            }
            assertTrue(transfers.pending("A").isEmpty());
            assertEquals(190_000, awards.stream().filter(effect -> "CREDITS".equals(effect.kind())).mapToInt(CareerTransfers.Effect::quantity).sum());
            assertTrue(awards.stream().anyMatch(effect -> "gigacannon".equals(effect.item())));
            assertTrue(awards.stream().anyMatch(effect -> "STORY".equals(effect.kind())));
            assertTrue(transfers.pending("B").isEmpty());
            assertTrue(transfers.pending("H").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clearIfSame("A", room.guest);
            Global.setSector(oldSector);
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
        }
    }

    private static void choose(NativeStoryWaypoints path, TheUsurpers mission, String choice, TheUsurpers.Stage next) {
        var choices = path.choices(mission, "A", "A", null);
        assertTrue(choices.stream().anyMatch(option -> choice.equals(option.id())), () -> choice + " was absent from " + choices);
        path.execute(mission, "A", "A", choice, null);
        assertEquals(next, mission.getCurrentStage(), choice);
    }
    @Test void onlyTheOriginalPostRaidDialogueRegistersTheVisitingCaptain() {
        var original = Global.getSector();
        var factory = Global.getFactory();
        var settings = Global.getSettings();
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(ApiProxies.whiteSettings());
        var room = new Room();
        Global.setSector(room.sector);
        CoopGuestMirrorHandle.publish("A", room.guest);
        CoopGuestMirrorHandle.publish("B", room.host);
        try {
            assertNull(UsurpersOpening.fromDialog(room.sector, room.dialog, room.scopes));
            room.memory.set("$didSDBarRaid", true);
            room.memory.set("$SDTU_barRaidDelay", true);
            assertNull(UsurpersOpening.fromDialog(room.sector, room.dialog, room.scopes));
            room.memory.unset("$SDTU_barRaidDelay");
            var proposal = UsurpersOpening.fromDialog(room.sector, room.dialog, room.scopes);
            assertNotNull(proposal);
            assertEquals(proposal, UsurpersOpening.Proposal.read(CoopJson.parseObject(json(proposal.wire()))));
            assertNull(UsurpersOpening.accept(room.sector, "A", proposal, false));
            assertNull(UsurpersOpening.accept(room.sector, "B", proposal, true));
            assertEquals("ACCEPTED", UsurpersOpening.accept(room.sector, "A", proposal, true));
            var mission = assertInstanceOf(TheUsurpers.class, room.memory.get(UsurpersOpening.REF));
            assertEquals(TheUsurpers.Stage.MEET_RAM, mission.getCurrentStage());
            assertTrue(room.memory.getBoolean(UsurpersOpening.PROPOSAL));
            assertEquals("A", CareerBoard.table(room.save, "owners").get(NativeCareerMissions.savedIdentity(room.sector, mission)));
            assertEquals(List.of(mission), room.intel);
            assertEquals(List.of(mission), room.scripts);
            assertEquals("TAKEN", UsurpersOpening.accept(room.sector, "B", proposal, true));
            assertEquals("ACCEPTED", UsurpersOpening.accept(room.sector, "A", proposal, false));
        } finally {
            CoopGuestMirrorHandle.clearIfSame("A", room.guest);
            CoopGuestMirrorHandle.clearIfSame("B", room.host);
            Global.setSector(original);
            Global.setFactory(factory);
            Global.setSettings(settings);
        }
    }

    @Test void aLosingOrUnconfirmedReturnCannotArrestTheOriginalPatrolOfficer() throws Exception {
        var original = Global.getSector();
        var factory = Global.getFactory();
        var settings = Global.getSettings();
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(ApiProxies.whiteSettings());
        var room = new Room();
        Global.setSector(room.sector);
        try {
            var mission = new TheUsurpers();
            mission.setMissionId("sdtu");
            FourPlayerFieldReviewTest.field(mission, "currentStage", TheUsurpers.Stage.INTERCEPT_FLEET);
            NativeContactProductionLifecycleTest.field(TheUsurpers.class, mission, "volturn", room.markets.get("volturn"));
            mission.connectWithGlobalFlag(TheUsurpers.Stage.INTERCEPT_FLEET, TheUsurpers.Stage.MEET_HYDER, "$sdtu_meetHyder");
            var flags = ApiProxies.memory(new HashMap<>(Map.of("$sdtu_interceptFleet", true, "$sdtu_ref", mission)));
            var patrol = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getId" -> "original-sdtu-patrol";
                case "getMemoryWithoutUpdate" -> flags;
                default -> null;
            });
            room.memory.set(UsurpersOpening.REF, mission);
            room.memory.set("$sdtu_traitorPatrol", patrol);
            assertTrue(NativeCareerMissions.registerUsurpers(room.sector, mission, "A"));

            recordCasualties(room, "loss", "A", patrol.getId());
            CoopEncounterRounds.recordReturnOutcome(room.save, "loss", "A", false);
            CoopEncounterRounds.recordReturnOutcome(room.save, "loss", "A", true);
            recordCasualties(room, "awaiting-return", "A", patrol.getId());
            recordCasualties(room, "wrong-owner", "B", patrol.getId());
            CoopEncounterRounds.recordReturnOutcome(room.save, "wrong-owner", "B", true);
            recordCasualties(room, "wrong-fleet", "A", "other-patrol");
            CoopEncounterRounds.recordReturnOutcome(room.save, "wrong-fleet", "A", true);
            assertFalse(UsurpersFieldReport.onPatrolDefeat(room.sector, mission, "A"));
            assertFalse(room.memory.getBoolean("$sdtu_traitorPatrolSavedOfficer"));
            assertTrue(new CareerTransfers(room.save, "H").pending("A").isEmpty());

            recordCasualties(room, "won", "A", patrol.getId());
            CoopEncounterRounds.recordReturnOutcome(room.save, "won", "B", true);
            assertFalse(UsurpersFieldReport.onPatrolDefeat(room.sector, mission, "A"));
            CoopEncounterRounds.recordReturnOutcome(room.save, "won", "A", true);
            assertTrue(UsurpersFieldReport.onPatrolDefeat(room.sector, mission, "A"));
            assertEquals(TheUsurpers.Stage.MEET_HYDER, mission.getCurrentStage());
            assertFalse(UsurpersFieldReport.onPatrolDefeat(room.sector, mission, "A"));
            assertEquals(List.of("gigacannon"), new CareerTransfers(room.save, "H").pending("A").stream()
                    .map(CareerTransfers.Effect::item).toList());
        } finally {
            Global.setSector(original);
            Global.setFactory(factory);
            Global.setSettings(settings);
        }
    }

    @Test void onlyTheOwnerInVolturnCanOpenTheOriginalPatrolRouteAndCollectTheSafehousePayments() {
        var original = Global.getSector();
        var factory = Global.getFactory();
        var settings = Global.getSettings();
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(ApiProxies.whiteSettings());
        var room = new Room();
        Global.setSector(room.sector);
        CoopGuestMirrorHandle.publish("A", room.guest);
        try {
            room.memory.set("$didSDBarRaid", true);
            var proposal = UsurpersOpening.fromDialog(room.sector, room.dialog, room.scopes);
            assertEquals("ACCEPTED", UsurpersOpening.accept(room.sector, "A", proposal, true));
            var mission = assertInstanceOf(TheUsurpers.class, room.memory.get(UsurpersOpening.REF));
            String id = NativeCareerMissions.savedIdentity(room.sector, mission);
            // The engine's fleet factory is represented by the exact native patrol receipt in this test.
            assertTrue(mission.getTriggers().removeIf(trigger -> trigger.getStages().contains(TheUsurpers.Stage.INTERCEPT_FLEET)));
            var transfers = new CareerTransfers(room.save, "H");
            var dispatcher = new NativeStoryWaypoints(room.sector, "H", actor -> room.guest, (actor, site) -> "volturn".equals(site), transfers);
            assertTrue(dispatcher.choices(mission, "A", "B", null).isEmpty());
            var action = dispatcher.choices(mission, "A", "A", room.dialog).get(0);
            assertEquals("VISIT.sdtu.MEET_RAM.INTERCEPT_FLEET", action.id());
            dispatcher.execute(mission, "A", "A", action.id(), room.dialog);
            assertFalse(room.macarioHidden.get());
            assertEquals(TheUsurpers.Stage.INTERCEPT_FLEET, mission.getCurrentStage());
            assertTrue(UsurpersFieldReport.pending(room.sector, id));
            assertTrue(transfers.pending("A").isEmpty());

            var flags = ApiProxies.memory(new HashMap<>());
            var patrol = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getId" -> "original-sdtu-patrol";
                case "getMemoryWithoutUpdate" -> flags;
                default -> null;
            });
            room.memory.set("$sdtu_traitorPatrol", patrol);
            var loaded = new NativeStoryWaypoints(room.sector, "H", actor -> room.guest, (actor, site) -> false, transfers);
            loaded.reconcile(Map.of(id, mission), Map.of(id, "A"));
            assertTrue(transfers.pending("A").isEmpty());
            flags.set("$sdtu_ref", mission);
            loaded.reconcile(Map.of(id, mission), Map.of(id, "A"));
            loaded.reconcile(Map.of(id, mission), Map.of(id, "A"));
            assertFalse(UsurpersFieldReport.pending(room.sector, id));
            var payment = transfers.pending("A");
            assertEquals(List.of("CREDITS", "WEAPON"), payment.stream().map(CareerTransfers.Effect::kind).toList());
            assertEquals(List.of(40000, 3), payment.stream().map(CareerTransfers.Effect::quantity).toList());
            assertEquals("kineticblaster", payment.get(1).item());
            assertTrue(transfers.pending("B").isEmpty());
            assertTrue(transfers.pending("H").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clearIfSame("A", room.guest);
            Global.setSector(original);
            Global.setFactory(factory);
            Global.setSettings(settings);
        }
    }

    @Test void theRealHyderArmadaAcceptsOnlyTheActiveCaptainAndRecordsTheOfficersDisposition() throws Exception {
        var original = Global.getSector();
        var factory = Global.getFactory();
        var settings = Global.getSettings();
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(ApiProxies.whiteSettings());
        try {
            for (String answer : List.of("TRANSFER", "MACARIO", "RELEASED")) {
                var room = new Room();
                Global.setSector(room.sector);
                var mission = new TheUsurpers();
                mission.setMissionId("sdtu");
                var hyder = room.people.get(People.HYDER);
                FourPlayerFieldReviewTest.field(mission, "currentStage", TheUsurpers.Stage.MEET_HYDER);
                NativeContactProductionLifecycleTest.field(TheUsurpers.class, mission, "hyder", hyder);
                NativeContactProductionLifecycleTest.field(TheUsurpers.class, mission, "xpRewardLow", 2000);
                NativeContactProductionLifecycleTest.field(TheUsurpers.class, mission, "xpRewardMedium", 5000);
                mission.connectWithGlobalFlag(TheUsurpers.Stage.MEET_HYDER, TheUsurpers.Stage.RETURN_TO_MACARIO, "$sdtu_reportToMacario1");
                room.memory.set(UsurpersOpening.REF, mission);
                room.memory.set("$sdtu_meetHyder", true);
                room.memory.set("$sdtu_foughtDiktatPatrol", "TRANSFER".equals(answer));
                room.memory.set("$sdtu_gotPatrolCrewToMutiny", "MACARIO".equals(answer));
                room.memory.set("$sdtu_fulfilledPromiseToPatrolTraitor", "RELEASED".equals(answer));
                room.memory.set("$sdtu_didPatrolTraitorTransfer", "RELEASED".equals(answer));
                assertTrue(NativeCareerMissions.registerUsurpers(room.sector, mission, "B"));
                String id = NativeCareerMissions.savedIdentity(room.sector, mission);
                var transfers = new CareerTransfers(room.save, "H");
                var route = new NativeStoryWaypoints(room.sector, "H", actor -> room.guest, (actor, site) -> true, transfers);
                assertTrue(route.choices(mission, "B", "B", null).isEmpty());
                var stock = new PersonalFleetOxanaHyder();
                room.scripts.add(stock);
                stock.setFleet(room.armada(room.people.get(People.CADEN)));
                assertTrue(route.choices(mission, "B", "B", null).isEmpty());
                stock.setFleet(room.armada(hyder));
                assertTrue(route.choices(mission, "B", "A", null).isEmpty());
                String selected = UsurpersHyderMeeting.PREFIX + answer;
                assertTrue(route.choices(mission, "B", "B", null).stream().anyMatch(choice -> selected.equals(choice.id())));
                route.execute(mission, "B", "A", selected, null);
                assertEquals(TheUsurpers.Stage.MEET_HYDER, mission.getCurrentStage());
                route.execute(mission, "B", "B", selected, null);
                assertEquals(TheUsurpers.Stage.RETURN_TO_MACARIO, mission.getCurrentStage());
                new NativeStoryWaypoints(room.sector, "H", actor -> null, (actor, site) -> false, transfers)
                        .reconcile(Map.of(id, mission), Map.of(id, "B"));
                route.execute(mission, "B", "B", selected, null);
                var awards = transfers.pending("B");
                assertEquals("MACARIO".equals(answer) ? 2000 : 5000, awards.stream().filter(effect -> "XP".equals(effect.kind()))
                        .mapToInt(CareerTransfers.Effect::quantity).sum());
                assertEquals(!"MACARIO".equals(answer), room.memory.getBoolean("$sdtu_didPatrolTraitorTransfer"));
                assertEquals("MACARIO".equals(answer), room.memory.getBoolean("$sdtu_toldHyderPrisonerToMacario"));
                assertEquals(1, awards.stream().filter(effect -> UsurpersHyderMeeting.MET.equals(effect.kind())).count());
                assertTrue(transfers.pending("A").isEmpty());
                assertTrue(transfers.pending("H").isEmpty());
            }
        } finally {
            Global.setSector(original);
            Global.setFactory(factory);
            Global.setSettings(settings);
        }
    }

    @Test void macarioPaysOnlyTheReportingGuestAndKeepsOneExactRequestedExecutor() throws Exception {
        var original = Global.getSector();
        var factory = Global.getFactory();
        var settings = Global.getSettings();
        var created = new AtomicInteger();
        var hull = proxy(ShipHullSpecAPI.class, (method, args) -> switch (method) {
            case "getHullId" -> "executor";
            case "getHullName" -> "Executor";
            default -> null;
        });
        var variant = proxy(ShipVariantAPI.class, (method, args) -> switch (method) {
            case "getSMods", "getHullMods" -> new LinkedHashSet<String>();
            case "getHullSpec" -> hull;
            default -> null;
        });
        var stock = proxy(ShipVariantAPI.class, (method, args) -> "clone".equals(method) ? variant : null);
        var originalHull = executor("native-executor", hull, variant);
        var engine = CareerEngineFixture.factory();
        Global.setFactory((FactoryAPI) Proxy.newProxyInstance(FactoryAPI.class.getClassLoader(), new Class<?>[]{FactoryAPI.class},
                (object, method, args) -> {
                    if (!"createFleetMember".equals(method.getName())) return method.invoke(engine, args);
                    assertSame(variant, args[1]);
                    created.incrementAndGet();
                    return originalHull;
                }));
        var basicSettings = ApiProxies.whiteSettings();
        Global.setSettings((SettingsAPI) Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(), new Class<?>[]{SettingsAPI.class},
                (object, method, args) -> "getVariant".equals(method.getName()) && "executor_Hull".equals(args[0])
                        ? stock : method.invoke(basicSettings, args)));
        try {
            for (boolean withHull : new boolean[]{false, true}) {
                var room = new Room();
                Global.setSector(room.sector);
                var quest = new TheUsurpers();
                quest.setMissionId("sdtu");
                FourPlayerFieldReviewTest.field(quest, "currentStage", TheUsurpers.Stage.DELIVER_NEWS);
                NativeContactProductionLifecycleTest.field(TheUsurpers.class, quest, "xpRewardHigh", 12000);
                quest.makeImportant(room.people.get(People.MACARIO), "$sdtu_deliverNews", TheUsurpers.Stage.DELIVER_NEWS);
                room.people.get(People.MACARIO).getMemoryWithoutUpdate().set("$sdtu_deliverNews", true);
                quest.setStageOnGlobalFlag(TheUsurpers.Stage.COMPLETED, "$sdtu_completed");
                quest.addSuccessStages(TheUsurpers.Stage.COMPLETED);
                quest.setRepFactionChangesNone();
                quest.setRepPersonChangesNone();
                room.memory.set(UsurpersOpening.REF, quest);
                assertTrue(NativeCareerMissions.registerUsurpers(room.sector, quest, "A"));
                String id = NativeCareerMissions.savedIdentity(room.sector, quest);
                var transfers = new CareerTransfers(room.save, "H");
                var route = new NativeStoryWaypoints(room.sector, "H", actor -> room.guest, (actor, port) -> true, transfers);
                String action = withHull ? UsurpersFieldReport.FINAL_HULL : "VISIT.sdtu.DELIVER_NEWS.COMPLETED";
                assertTrue(route.choices(quest, "A", "B", null).isEmpty());
                assertTrue(route.choices(quest, "A", "A", null).stream().anyMatch(choice -> action.equals(choice.id())));
                route.execute(quest, "A", "B", action, null);
                assertEquals(TheUsurpers.Stage.DELIVER_NEWS, quest.getCurrentStage());
                route.execute(quest, "A", "A", action, null);
                assertEquals(TheUsurpers.Stage.COMPLETED, quest.getCurrentStage());
                new NativeStoryWaypoints(room.sector, "H", actor -> null, (actor, port) -> false, transfers)
                        .reconcile(Map.of(id, quest), Map.of(id, "A"));
                route.execute(quest, "A", "A", action, null);
                var payments = transfers.pending("A");
                assertEquals(150_000, payments.stream().filter(payment -> "CREDITS".equals(payment.kind())).mapToInt(CareerTransfers.Effect::quantity).sum());
                assertEquals(12_000, payments.stream().filter(payment -> "XP".equals(payment.kind())).mapToInt(CareerTransfers.Effect::quantity).sum());
                assertEquals(1, payments.stream().filter(payment -> "STORY".equals(payment.kind())).mapToInt(CareerTransfers.Effect::quantity).sum());
                assertTrue(transfers.pending("H").isEmpty());
                assertTrue(transfers.pending("B").isEmpty());
                assertEquals(withHull ? 1 : 0, created.get());
                if (!withHull) continue;
                var ship = payments.stream().filter(payment -> "SHIP".equals(payment.kind())).findFirst().orElseThrow();
                assertEquals("native-executor", ship.item());
                assertEquals("executor", new org.json.JSONObject(ship.payload()).getString("hull"));
                var claim = payments.stream().filter(payment -> UsurpersFieldReport.EXECUTOR_CLAIM.equals(payment.kind())).findFirst().orElseThrow();
                var present = new AtomicReference<List<FleetMemberAPI>>(List.of(executor("another-executor", hull, variant)));
                var data = proxy(FleetDataAPI.class, (method, args) -> "getMembersListCopy".equals(method) ? present.get() : null);
                var receiver = proxy(CampaignFleetAPI.class, (method, args) -> "getFleetData".equals(method) ? data : null);
                var pilot = ApiProxies.memory(new HashMap<>());
                Global.setSector(proxy(SectorAPI.class, (method, args) -> switch (method) {
                    case "getPlayerFleet" -> receiver;
                    case "getPlayerMemoryWithoutUpdate" -> pilot;
                    default -> null;
                }));
                assertEquals("WAIT", transfers.apply("A", claim, receiver));
                assertFalse(pilot.getBoolean("$sdtu_gotExecutorFromMacario"));
                present.set(List.of(originalHull));
                assertEquals("APPLIED", transfers.apply("A", claim, receiver));
                assertEquals("APPLIED", transfers.apply("A", claim, receiver));
                assertTrue(pilot.getBoolean("$sdtu_gotExecutorFromMacario"));
            }
        } finally {
            Global.setSector(original);
            Global.setFactory(factory);
            Global.setSettings(settings);
        }
    }

    private static FleetMemberAPI executor(String id, ShipHullSpecAPI hull, ShipVariantAPI variant) {
        var status = proxy(FleetMemberStatusAPI.class, (method, args) -> "getHullFraction".equals(method) ? 1f : null);
        var repairs = proxy(RepairTrackerAPI.class, (method, args) -> "getCR".equals(method) || "getBaseCR".equals(method) ? .7f : null);
        return proxy(FleetMemberAPI.class, (method, args) -> switch (method) {
            case "getId" -> id;
            case "getHullSpec" -> hull;
            case "getShipName" -> "Test Executor";
            case "getVariant" -> variant;
            case "getStatus" -> status;
            case "getRepairTracker" -> repairs;
            default -> null;
        });
    }

    private static void recordCasualties(Room room, String id, String actor, String target) {
        CoopEncounterRounds.seal(room.save, id, "", actor, actor, Set.of(actor), Set.of(target));
        assertNotNull(CoopEncounterRounds.confirmCasualties(room.save, id, actor, target, 1, Set.of("native-member")));
        assertNotNull(CoopEncounterRounds.settleCasualtyReturn(room.save, id, actor, target));
    }

    private static final class Room {
        final Map<String, Object> save = new HashMap<>();
        final Map<String, MarketAPI> markets = new HashMap<>();
        final Map<String, PersonAPI> people = new HashMap<>();
        final List<Object> intel = new ArrayList<>();
        final List<EveryFrameScript> scripts = new ArrayList<>();
        final AtomicBoolean macarioHidden = new AtomicBoolean(true);
        final MemoryAPI memory = ApiProxies.memory(new HashMap<>(Map.of("$daysSinceStart", 95f)));
        final MemoryAPI option = ApiProxies.memory(new HashMap<>(Map.of("$option", "sdtu_ramStartMission")));
        final Map<String, MemoryAPI> scopes = Map.of(MemKeys.GLOBAL, memory, MemKeys.LOCAL, option);
        final StarSystemAPI system = proxy(StarSystemAPI.class, (method, args) -> switch (method) {
            case "getFleets" -> List.of();
            case "getJumpPoints" -> List.of(proxy(SectorEntityToken.class, (entry, values) -> null));
            default -> null;
        });
        final CampaignFleetAPI guest = fleet(system);
        final CampaignFleetAPI host = fleet(proxy(LocationAPI.class, (method, args) -> null));
        final SectorAPI sector;
        final InteractionDialogAPI dialog;

        Room() {
            var faction = proxy(FactionAPI.class, (method, args) -> switch (method) {
                case "getId" -> Factions.DIKTAT;
                case "createRandomPerson" -> person("deputy");
                default -> null;
            });
            var macarioEntry = proxy(CommDirectoryEntryAPI.class, (method, args) -> switch (method) {
                case "isHidden" -> macarioHidden.get();
                case "setHidden" -> { macarioHidden.set((boolean) args[0]); yield null; }
                default -> null;
            });
            var directory = proxy(CommDirectoryAPI.class, (method, args) ->
                    "getEntryForPerson".equals(method) && args[0] == people.get(People.MACARIO) ? macarioEntry : null);
            for (String id : List.of(People.RAM, People.HYDER, People.CADEN, People.MACARIO)) people.put(id, person(id));
            for (String id : List.of("volturn", "sindria", "umbra")) {
                var portFlags = ApiProxies.memory(new HashMap<>());
                var site = proxy(PlanetAPI.class, (method, args) -> switch (method) {
                    case "getId" -> id + "-planet";
                    case "getMarket" -> markets.get(id);
                    case "getActivePerson" -> people.get(People.RAM);
                    case "getContainingLocation", "getStarSystem" -> system;
                    case "getLocation", "getLocationInHyperspace" -> new Vector2f();
                    case "getMemory", "getMemoryWithoutUpdate" -> portFlags;
                    case "isAlive" -> true;
                    default -> null;
                });
                markets.put(id, proxy(MarketAPI.class, (method, args) -> switch (method) {
                    case "getId" -> id;
                    case "isInEconomy" -> true;
                    case "getFactionId" -> "umbra".equals(id) ? Factions.PIRATES : Factions.DIKTAT;
                    case "getMemory", "getMemoryWithoutUpdate" -> portFlags;
                    case "getCommDirectory" -> directory;
                    case "getPeopleCopy" -> "sindria".equals(id) ? List.of(people.get(People.MACARIO)) : List.of();
                    case "getPrimaryEntity", "getPlanetEntity" -> site;
                    case "getStarSystem" -> system;
                    default -> null;
                }));
            }
            var rules = (InteractionDialogPlugin) Proxy.newProxyInstance(RuleBasedDialog.class.getClassLoader(),
                    new Class<?>[]{RuleBasedDialog.class, InteractionDialogPlugin.class},
                    (object, method, args) -> "getMemoryMap".equals(method.getName()) ? scopes : null);
            var choices = proxy(OptionPanelAPI.class, (method, args) -> "hasOption".equals(method) && "sdtu_ramWrap".equals(args[0]));
            dialog = proxy(InteractionDialogAPI.class, (method, args) -> switch (method) {
                case "getInteractionTarget" -> markets.get("volturn").getPrimaryEntity();
                case "getOptionPanel" -> choices;
                case "getPlugin" -> rules;
                default -> null;
            });
            var economy = proxy(EconomyAPI.class, (method, args) -> "getMarket".equals(method) ? markets.get(args[0]) : null);
            var roster = proxy(ImportantPeopleAPI.class, (method, args) -> switch (method) {
                case "getPerson" -> people.get(args[0]);
                case "getData" -> proxy(ImportantPeopleAPI.PersonDataAPI.class, (entry, values) ->
                        "getPerson".equals(entry) ? people.get(args[0]) : null);
                default -> null;
            });
            var manager = proxy(IntelManagerAPI.class, (method, args) -> {
                if ("addIntel".equals(method)) intel.add(args[0]);
                return "getIntel".equals(method) ? intel : null;
            });
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getMemoryWithoutUpdate" -> memory;
                case "getPersistentData" -> save;
                case "getPlayerFleet" -> host;
                case "getEntityById" -> markets.values().stream().map(MarketAPI::getPrimaryEntity)
                        .filter(site -> site.getId().equals(args[0])).findFirst().orElse(null);
                case "getEconomy" -> economy;
                case "getImportantPeople" -> roster;
                case "getFaction" -> faction;
                case "getIntelManager" -> manager;
                case "getScripts" -> scripts;
                case "addScript" -> { scripts.add((EveryFrameScript) args[0]); yield null; }
                case "getCampaignUI" -> proxy(CampaignUIAPI.class, (entry, values) -> "getCurrentInteractionDialog".equals(entry) ? dialog : null);
                default -> null;
            });
        }

        private static CampaignFleetAPI fleet(LocationAPI location) {
            return proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                case "isAlive" -> true;
                default -> null;
            });
        }

        CampaignFleetAPI armada(PersonAPI commander) {
            var flags = ApiProxies.memory(new HashMap<>());
            return proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getId" -> "original-hyder-armada";
                case "getFaction" -> commander.getFaction();
                case "getCommander" -> commander;
                case "getMemoryWithoutUpdate" -> flags;
                case "getContainingLocation" -> system;
                case "getLocation" -> new Vector2f();
                case "isAlive" -> true;
                default -> null;
            });
        }

        private PersonAPI person(String id) {
            var flags = ApiProxies.memory(new HashMap<>());
            var diktat = proxy(FactionAPI.class, (method, args) -> "getId".equals(method) ? Factions.DIKTAT : null);
            return proxy(PersonAPI.class, (method, args) -> switch (method) {
                case "getId" -> id;
                case "getMemoryWithoutUpdate" -> flags;
                case "getMarket" -> People.MACARIO.equals(id) ? markets.get("sindria") : null;
                case "getFaction" -> diktat;
                case "getName" -> new FullName(id, "Officer", FullName.Gender.FEMALE);
                case "getGender" -> FullName.Gender.FEMALE;
                default -> null;
            });
        }
    }
}
