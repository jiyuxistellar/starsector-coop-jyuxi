package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.MissionCompletionRep;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActions;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepRewards;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAKallichore;
import com.fs.starfarer.api.util.MutableValue;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import static coop.career.CoopKallichoreAction.NativeNode.CHALET;
import static coop.career.CoopKallichoreAction.NativeNode.DELIVER;
import static coop.career.CoopKallichoreAction.NativeNode.GARGOYLE;
import static coop.career.CoopKallichoreAction.NativeNode.HARDWARE;
import static org.junit.jupiter.api.Assertions.*;

class CoopKallichoreEquipmentTest {
    private FactoryAPI priorFactory;
    private SectorAPI priorSector;
    private SettingsAPI priorSettings;

    @BeforeEach
    void loadNativeDependencies() {
        priorFactory = Global.getFactory();
        priorSector = Global.getSector();
        priorSettings = Global.getSettings();
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(proxy(SettingsAPI.class, Map.of("getColor", Color.WHITE)));
    }

    @AfterEach
    void restoreNativeDependencies() {
        CoopGuestMirrorHandle.clear();
        Global.setSector(priorSector);
        Global.setFactory(priorFactory);
        Global.setSettings(priorSettings);
    }

    @Test
    void sameMissionAdvancesThroughRealNativeContactAndHardwareFlagsForAuthorizedActorOnly() {
        var f = new Fixture();
        assertFalse(f.perform(GARGOYLE, f.portFleet, "new_maxios"));
        assertFalse(f.perform(GARGOYLE, f.storageFleet, "port_tse"));
        f.contactHidden = true;
        assertFalse(f.perform(GARGOYLE, f.portFleet, "port_tse"));
        f.contactHidden = false;
        assertFalse(f.perform(HARDWARE, f.storageFleet, "new_maxios"));
        f.global.unset("$gaKA_ref");
        assertFalse(f.perform(GARGOYLE, f.portFleet, "port_tse"));
        f.global.set("$gaKA_ref", f.mission);
        assertTrue(f.perform(GARGOYLE, f.portFleet, "port_tse"));
        assertEquals(GAKallichore.Stage.GET_HACK_HARDWARE, f.mission.getCurrentStage());
        assertTrue(f.storage.getMemoryWithoutUpdate().getBoolean("$gaKA_getHack"));
        assertFalse(f.perform(GARGOYLE, f.portFleet, "port_tse"));
        assertFalse(f.perform(HARDWARE, f.portFleet, "new_maxios"));
        assertTrue(f.perform(HARDWARE, f.storageFleet, "new_maxios"));
        assertEquals(GAKallichore.Stage.INSTALL_HACK, f.mission.getCurrentStage());
        assertFalse(f.perform(HARDWARE, f.storageFleet, "new_maxios"));
        assertEquals(3, f.transfers.pending("A").size());
        assertTrue(f.transfers.pending("B").isEmpty());
        assertFalse(f.playerMemory.getBoolean(GARGOYLE.actorFlag), "do not set the host memory while relaying a guest");
        assertFalse(f.playerMemory.getBoolean(HARDWARE.actorFlag));
    }

    @Test
    void reloadSettlesInterruptedNativeStageOnceWithOriginalOwnerAndNoPartnerAward() {
        var f = new Fixture();
        assertTrue(f.perform(GARGOYLE, f.portFleet, "port_tse"));
        f.mission.interruptAfterNativeStage = true;
        assertThrows(IllegalStateException.class, () -> f.perform(HARDWARE, f.storageFleet, "new_maxios"));
        assertEquals(GAKallichore.Stage.INSTALL_HACK, f.mission.getCurrentStage());
        assertTrue(CoopKallichoreAction.hasPending(f.sector, "archive"));
        assertEquals(1, f.transfers.pending("A").size());
        var reloaded = new CareerTransfers(f.save, "host-half");
        CoopKallichoreAction.advance(f.sector, f.mission, "archive", reloaded);
        CoopKallichoreAction.advance(f.sector, f.mission, "archive", reloaded);
        assertFalse(CoopKallichoreAction.hasPending(f.sector, "archive"));
        var forActor = reloaded.pending("A");
        assertEquals(3, forActor.size());
        assertTrue(reloaded.pending("B").isEmpty());

        var actorSave = new HashMap<String, Object>();
        var actorReceipts = new CareerTransfers(actorSave, "guest-A");
        for (var effect : forActor) {
            assertEquals("REFUSED", actorReceipts.apply("B", effect, f.storageFleet));
            if (effect.kind().equals(CoopKallichoreAction.MEMORY_EFFECT))
                assertEquals("WAIT", actorReceipts.apply("A", effect, f.portFleet));
            assertEquals("APPLIED", actorReceipts.apply("A", effect, f.storageFleet));
            assertEquals("APPLIED", new CareerTransfers(actorSave, "guest-A").apply("A", effect, f.storageFleet));
        }
        assertTrue(f.playerMemory.getBoolean(GARGOYLE.actorFlag));
        assertTrue(f.playerMemory.getBoolean(HARDWARE.actorFlag));
        assertEquals(1, f.points);
        assertThrows(IllegalArgumentException.class, () -> new CareerTransfers.Effect("bad", "A",
                CoopKallichoreAction.MEMORY_EFFECT, "$unrelatedStoryFlag", "", 1));
    }

    @Test
    void stockRuleDeclinesRemoteOwnedLocalActionsAndAllowsLocalOwner() {
        var f = new Fixture();
        f.save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
        f.save.put(NativeCareerMissions.REFERENCES, Map.of("archive", f.mission));
        var owners = CareerBoard.table(f.save, "owners");
        var rule = new CoopKallichoreAction();
        owners.put("archive", "A");
        assertTrue(rule.execute("coopKallichoreGargoyleGuard", null, List.of(), Map.of()));
        owners.put("archive", "H");
        assertFalse(rule.execute("coopKallichoreHardwareGuard", null, List.of(), Map.of()));
    }

    @Test
    void authorizedChaletVisitUnlocksStockGargoyleContactAndOffersArroyoOnceToTheGuest() {
        var f = new Fixture();
        f.mission.setCurrentStage(GAKallichore.Stage.VISIT_ARROYO, null, null);
        assertFalse(f.perform(CHALET, f.storageFleet, "eochu_bres"));
        assertFalse(f.perform(CHALET, f.chaletFleet, "port_tse"));
        assertTrue(f.perform(CHALET, f.chaletFleet, "eochu_bres"));
        assertEquals(GAKallichore.Stage.TALK_TO_GARGOYLE, f.mission.getCurrentStage());
        assertTrue(f.gargoyleMemory.getBoolean("$gaKA_contact"));
        assertTrue(f.intel.isEmpty(), "acting for the guest must not add the contact to the host Intel");
        assertTrue(f.transfers.pending("B").isEmpty());
        var reward = f.transfers.pending("A").get(0);
        assertEquals(CoopKallichoreAction.CONTACT_EFFECT, reward.kind());
        assertEquals("REFUSED", f.transfers.apply("B", reward, f.storageFleet));
        assertEquals("WAIT", f.transfers.apply("A", reward, f.chaletFleet));
        assertEquals("APPLIED", f.transfers.apply("A", reward, f.storageFleet));
        assertEquals("APPLIED", new CareerTransfers(f.save, "host-half").apply("A", reward, f.storageFleet));
        assertEquals(1, f.intel.size());
        var contact = assertInstanceOf(ContactIntel.class, f.intel.get(0));
        assertSame(f.arroyo, contact.getPerson());
        assertEquals(ContactIntel.ContactState.POTENTIAL, contact.getState());
        assertTrue(f.perform(GARGOYLE, f.portFleet, "port_tse"));
    }

    @Test
    void interruptedNativeContactOfferDoesNotRerollOnDuplicateDelivery() {
        var f = new Fixture();
        f.mission.setCurrentStage(GAKallichore.Stage.VISIT_ARROYO, null, null);
        assertTrue(f.perform(CHALET, f.chaletFleet, "eochu_bres"));
        var reward = f.transfers.pending("A").get(0);
        f.interruptContact = true;
        assertThrows(IllegalStateException.class, () -> f.transfers.apply("A", reward, f.storageFleet));
        assertEquals("REVIEW", new CareerTransfers(f.save, "host-half").apply("A", reward, f.storageFleet));
        assertEquals(1, f.contactAttempts);
        assertTrue(f.intel.isEmpty());
    }

    @Test
    void exactArchiveCarrierHandsGargoyleAndArchiveToBairdWithOnlyOnePersonalPayment() {
        var f = new Fixture();
        f.beginReturn();
        f.global.set("$foundCoureuse", true);
        CoopGuestMirrorHandle.publish("B", f.portFleet);
        assertFalse(f.perform(DELIVER, f.academyFleet, "ga_market"), "unregistered mirror");
        CoopGuestMirrorHandle.publish("A", f.academyFleet);
        assertFalse(f.perform(DELIVER, f.academyFleet, "port_tse"));
        assertFalse(f.perform(DELIVER, f.portFleet, "ga_market"));
        assertFalse(CoopKallichoreAction.executeNode(f.sector, f.mission, DELIVER, "archive", "B", f.portFleet,
                "ga_market"::equals, f.transfers));
        assertTrue(CoopKallichoreAction.hasPending(f.sector, "archive"));
        f.mission.interruptAfterNativeStage = true;
        assertThrows(IllegalStateException.class, () -> f.perform(DELIVER, f.academyFleet, "ga_market"));
        assertEquals(GAKallichore.Stage.COMPLETED, f.mission.getCurrentStage());
        assertNull(f.global.get("$gaKA_ref"));
        assertTrue(f.global.getBoolean("$foundGargoyle"));
        assertTrue(f.global.getBoolean("$gaKA_missionCompleted"));
        assertTrue(f.reputation.isEmpty(), "native completion itself must not award the host");
        assertEquals(0f, f.credits.get());
        var hostRelaunched = new CareerTransfers(f.save, "host-half");
        CoopKallichoreAction.advance(f.sector, f.mission, "archive", hostRelaunched);
        CoopKallichoreAction.advance(f.sector, f.mission, "archive", hostRelaunched);
        assertFalse(CoopKallichoreAction.hasPending(f.sector, "archive"));
        assertTrue(hostRelaunched.pending("B").isEmpty());
        assertEquals(3, hostRelaunched.pending("A").size());
        var guestSave = new HashMap<String, Object>();
        for (var effect : hostRelaunched.pending("A")) {
            var guest = new CareerTransfers(guestSave, "guest-A");
            assertEquals("REFUSED", guest.apply("B", effect, f.storageFleet));
            assertEquals("APPLIED", guest.apply("A", effect, f.storageFleet));
            assertEquals("APPLIED", new CareerTransfers(guestSave, "guest-A").apply("A", effect, f.storageFleet));
        }
        assertEquals(100_000f, f.credits.get());
        assertEquals(List.of(new RepGrant(f.baird, RepRewards.HIGH), new RepGrant(Factions.INDEPENDENT, RepRewards.MEDIUM)),
                f.reputation);
    }

    @Test
    void academyCustomDockIsSpecificAndLegacyVanillaRewardIsNeverInferred() {
        var f = new Fixture();
        f.beginReturn();
        assertEquals(new CoopAcademyVipDelivery.Dock("ga_market", "OPEN"), CoopAcademyVipDelivery.localDock(f.sector));
        f.global.set("$isInTutorial", true);
        assertNull(CoopAcademyVipDelivery.localDock(f.sector));
        f.global.unset("$isInTutorial");
        f.save.put(NativeCareerMissions.REFERENCES, Map.of("archive", f.mission));
        var guard = new CoopKallichoreAction();
        assertTrue(guard.execute("coopKallichoreDeliveryGuard", null, List.of(), Map.of()));
        f.global.set("$foundGargoyle", true);
        CoopGuestMirrorHandle.publish("A", f.academyFleet);
        assertFalse(f.perform(DELIVER, f.academyFleet, "ga_market"));
        CareerBoard.table(f.save, "kallichoreArchiveCustody").clear();
        assertFalse(guard.execute("coopKallichoreDeliveryGuard", null, List.of(), Map.of()));
        assertTrue(f.transfers.pending("A").isEmpty());
    }

    private record RepGrant(Object target, float amount) {}

    private static final class Fixture {
        final Map<String, Object> save = new HashMap<>();
        final MemoryAPI global = ApiProxies.memory(new HashMap<>());
        final MemoryAPI playerMemory = ApiProxies.memory(new HashMap<>());
        final MemoryAPI gargoyleMemory = ApiProxies.memory(new HashMap<>());
        final LocationAPI chaletLocation = proxy(LocationAPI.class, Map.of());
        final LocationAPI portLocation = proxy(LocationAPI.class, Map.of());
        final LocationAPI storageLocation = proxy(LocationAPI.class, Map.of());
        final LocationAPI academyLocation = proxy(LocationAPI.class, Map.of());
        final CampaignFleetAPI chaletFleet = fleet(chaletLocation);
        final CampaignFleetAPI portFleet = fleet(portLocation);
        final MutableValue credits = new MutableValue();
        final CampaignFleetAPI storageFleet = fleet(storageLocation, proxy(CargoAPI.class, Map.of("getCredits", credits)));
        final CampaignFleetAPI academyFleet = fleet(academyLocation);
        final CommDirectoryEntryAPI commEntry = controlled(CommDirectoryEntryAPI.class,
                (method, args) -> method.equals("isHidden") ? this.contactHidden : null);
        final CommDirectoryAPI directory = proxy(CommDirectoryAPI.class, Map.of("getEntryForPerson", commEntry));
        final MarketAPI chalet = market("eochu_bres", chaletLocation, directory);
        final MarketAPI port = market("port_tse", portLocation, directory);
        final MarketAPI storage = market("new_maxios", storageLocation, directory);
        final PersonAPI arroyo = proxy(PersonAPI.class, Map.of("getId", People.ARROYO, "getMarket", chalet,
                "getFaction", proxy(FactionAPI.class, Map.of()), "getRelToPlayer", proxy(RelationshipAPI.class, Map.of())));
        final PersonAPI gargoyle = proxy(PersonAPI.class,
                Map.of("getId", People.GARGOYLE, "getMarket", port, "getMemoryWithoutUpdate", gargoyleMemory));
        final PersonAPI loke = proxy(PersonAPI.class, Map.of("getId", People.CLONE_LOKE, "getMarket", storage));
        final FactionAPI independent = proxy(FactionAPI.class, Map.of("getId", Factions.INDEPENDENT));
        final MemoryAPI academyMemory = ApiProxies.memory(new HashMap<>());
        final MarketAPI academyMarket;
        final SectorEntityToken academy;
        final PersonAPI baird;
        final Mission mission = new Mission();
        final CareerTransfers transfers = new CareerTransfers(save, "host-half");
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final List<RepGrant> reputation = new ArrayList<>();
        final SectorAPI sector;
        boolean contactHidden;
        boolean interruptContact;
        int contactAttempts;
        int points;

        Fixture() {
            var academyMarketFields = new HashMap<String, Object>();
            academyMarketFields.put("getId", "ga_market");
            academyMarketFields.put("getMemoryWithoutUpdate", academyMemory);
            academyMarket = proxy(MarketAPI.class, academyMarketFields);
            academy = proxy(SectorEntityToken.class, Map.of("getContainingLocation", academyLocation,
                    "getLocation", new Vector2f(10, 0), "getMarket", academyMarket,
                    "getMemoryWithoutUpdate", academyMemory));
            academyMarketFields.put("getPrimaryEntity", academy);
            baird = proxy(PersonAPI.class, Map.of("getId", People.BAIRD, "getFaction", independent,
                    "getMarket", academyMarket, "getMemoryWithoutUpdate", ApiProxies.memory(new HashMap<>())));
            var economy = controlled(EconomyAPI.class, (method, args) -> "getMarket".equals(method)
                    ? Map.of("eochu_bres", chalet, "port_tse", port, "new_maxios", storage).get(args[0]) : null);
            var people = controlled(ImportantPeopleAPI.class, (method, args) -> "getPerson".equals(method)
                    ? Map.of(People.ARROYO, arroyo, People.GARGOYLE, gargoyle, People.CLONE_LOKE, loke, People.BAIRD, baird).get(args[0]) : null);
            var manager = controlled(IntelManagerAPI.class, (method, args) -> switch (method) {
                case "getIntel" -> List.copyOf(intel);
                case "addIntel" -> {
                    contactAttempts++;
                    if (interruptContact) throw new IllegalStateException("simulated interruption at native Intel insertion");
                    intel.add((IntelInfoPlugin) args[0]);
                    yield null;
                }
                default -> null;
            });
            var stats = controlled(MutableCharacterStatsAPI.class, (method, args) -> switch (method) {
                case "getStoryPoints" -> points;
                case "addStoryPoints" -> { points += (Integer) args[0]; yield null; }
                default -> null;
            });
            var plugin = Proxy.newProxyInstance(RuleBasedDialog.class.getClassLoader(),
                    new Class<?>[]{InteractionDialogPlugin.class, RuleBasedDialog.class},
                    (self, method, args) -> ProxyDefaults.defaultValue(method.getReturnType()));
            var dialog = proxy(InteractionDialogAPI.class, Map.of("getPlugin", plugin,
                    "getInteractionTarget", academy));
            var ui = proxy(CampaignUIAPI.class, Map.of("getCurrentInteractionDialog", dialog));
            var sectorFields = Map.ofEntries(Map.entry("getPersistentData", save),
                    Map.entry("getMemoryWithoutUpdate", global), Map.entry("getMemory", global), Map.entry("getEconomy", economy),
                    Map.entry("getImportantPeople", people), Map.entry("getPlayerStats", stats),
                    Map.entry("getPlayerMemoryWithoutUpdate", playerMemory), Map.entry("getPlayerFleet", storageFleet),
                    Map.entry("getIntelManager", manager), Map.entry("getScripts", List.of()), Map.entry("getCampaignUI", ui));
            sector = controlled(SectorAPI.class, (method, args) -> switch (method) {
                case "getEntityById" -> CoopKallichoreAction.ACADEMY.equals(args[0]) ? academy : null;
                case "getFaction" -> Factions.INDEPENDENT.equals(args[0]) ? independent : null;
                case "adjustPlayerReputation" -> {
                    var nativeAction = (RepActionEnvelope) args[0];
                    assertEquals(RepActions.MISSION_SUCCESS, nativeAction.action);
                    reputation.add(new RepGrant(args[1], ((MissionCompletionRep) nativeAction.param).successDelta));
                    yield new ReputationAdjustmentResult(((MissionCompletionRep) nativeAction.param).successDelta);
                }
                default -> sectorFields.get(method);
            });
            Global.setSector(sector);
            global.set("$gaKA_ref", mission);
            mission.makeImportant(gargoyle, "$gaKA_contact", GAKallichore.Stage.TALK_TO_GARGOYLE);
            mission.makeImportant(chalet, "$gaKA_visitChalet", GAKallichore.Stage.VISIT_ARROYO);
            mission.makeImportant(storage, "$gaKA_getHack", GAKallichore.Stage.GET_HACK_HARDWARE);
            mission.setStageOnGlobalFlag(GAKallichore.Stage.TALK_TO_GARGOYLE, "$gaKA_talkToGargoyle");
            mission.setStageOnGlobalFlag(GAKallichore.Stage.GET_HACK_HARDWARE, "$gaKA_getHackHardware");
            mission.setStageOnGlobalFlag(GAKallichore.Stage.INSTALL_HACK, "$gaKA_installHack");
            mission.setCurrentStage(GAKallichore.Stage.TALK_TO_GARGOYLE, null, null);
        }

        boolean perform(CoopKallichoreAction.NativeNode node, CampaignFleetAPI fleet, String dock) {
            return CoopKallichoreAction.executeNode(sector, mission, node, "archive", "A", fleet, dock::equals, transfers);
        }

        void beginReturn() {
            global.unset("$gaKA_ref");
            assertTrue(mission.setGlobalReference("$gaKA_ref", "$gaKA_inProgress"));
            save.put(NativeCareerMissions.REFERENCES, Map.of("archive", mission));
            mission.setPersonOverride(baird);
            mission.makeImportant(academyMarket, "$gaKA_returnHere", GAKallichore.Stage.RETURN_TO_ACADEMY);
            mission.addSuccessStages(GAKallichore.Stage.COMPLETED);
            mission.setStageOnGlobalFlag(GAKallichore.Stage.COMPLETED, "$gaKA_completed");
            mission.beginStageTrigger(GAKallichore.Stage.COMPLETED);
            mission.triggerSetGlobalMemoryValue("$gaKA_missionCompleted", true);
            mission.endTrigger();
            mission.setCurrentStage(GAKallichore.Stage.RETURN_TO_ACADEMY, null, null);
            global.set("$gaKA_returnToAcademy", true);
            var pending = CareerBoard.table(save, "kallichoreActions");
            pending.put(CoopKallichoreAction.NativeNode.ARCHIVE.journalId("archive"), "A");
            CoopKallichoreAction.advance(sector, mission, "archive", transfers);
        }
    }

    private static final class Mission extends GAKallichore {
        boolean interruptAfterNativeStage;

        @Override protected boolean shouldSendUpdateForStage(Object id) { return false; }

        @Override
        public void checkStageChangesAndTriggers(InteractionDialogAPI dialog, Map<String, MemoryAPI> memory) {
            super.checkStageChangesAndTriggers(dialog, memory);
            if (interruptAfterNativeStage) throw new IllegalStateException("simulated interruption before asset queue");
        }
    }

    private static MarketAPI market(String id, LocationAPI location, CommDirectoryAPI directory) {
        var target = proxy(SectorEntityToken.class,
                Map.of("getContainingLocation", location, "getLocation", new Vector2f(10, 0)));
        return proxy(MarketAPI.class, Map.of("getId", id, "getPrimaryEntity", target, "getCommDirectory", directory,
                "getMemoryWithoutUpdate", ApiProxies.memory(new HashMap<>())));
    }

    private static CampaignFleetAPI fleet(LocationAPI location) {
        return fleet(location, proxy(CargoAPI.class, Map.of()));
    }

    private static CampaignFleetAPI fleet(LocationAPI location, CargoAPI cargo) {
        return proxy(CampaignFleetAPI.class, Map.of("isAlive", true, "getContainingLocation", location, "getLocation", new Vector2f(10, 0),
                "getCargo", cargo, "getFleetData", proxy(FleetDataAPI.class, Map.of())));
    }

    private static <T> T proxy(Class<T> type, Map<String, Object> values) {
        return controlled(type, (method, args) -> values.get(method));
    }

    private static <T> T controlled(Class<T> type, java.util.function.BiFunction<String, Object[], Object> handlers) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (instance, method, args) -> {
            Object response = handlers.apply(method.getName(), args);
            return response == null ? ProxyDefaults.defaultValue(method.getReturnType()) : response;
        }));
    }
}
