package coop.career;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.FleetTypes;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers.FleetQuality;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers.FleetSize;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers.FleetMakeImportantAction;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers.SetFleetFlagAction;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger.TriggerActionContext;
import com.fs.starfarer.api.impl.campaign.rulecmd.SetStoryOption;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopRuinsDataHeldElsewhere;
import com.fs.starfarer.api.impl.campaign.rulecmd.SetEnabled;
import com.fs.starfarer.api.plugins.LevelupPlugin;
import com.fs.starfarer.api.util.Misc.Token;
import com.fs.starfarer.api.util.Misc.TokenType;
import coop.campaign.CoopStoryChainGate;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.rewards.CoopMissionPolicy;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import static org.junit.jupiter.api.Assertions.*;

class CoopAcademyRuinsMissionTest {
    private final Map<String, Object> save = new HashMap<>();
    private final MemoryAPI global = ApiProxies.memory(new HashMap<>());
    private final List<SectorEntityToken> inHyper = new ArrayList<>();
    private final List<SectorEntityToken> inSystem = new ArrayList<>();
    private final List<CampaignFleetAPI> inSystemFleets = new ArrayList<>();
    private final StarSystemAPI system = proxy(StarSystemAPI.class, (method, args) -> switch (method) {
        case "getEntitiesWithTag" -> List.copyOf(inSystem);
        case "getFleets" -> List.copyOf(inSystemFleets);
        case "getLocation" -> new Vector2f(250, 0);
        default -> null;
    });
    private final LocationAPI hyper = proxy(LocationAPI.class, (method, args) ->
            method.equals("getEntitiesWithTag") ? List.copyOf(inHyper) : null);
    private final SectorAPI sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
        case "getMemoryWithoutUpdate" -> global;
        case "getPersistentData" -> save;
        case "getStarSystems" -> List.of(system);
        case "getHyperspace" -> hyper;
        default -> null;
    });
    private final SettingsAPI settings = proxy(SettingsAPI.class, (method, args) -> switch (method) {
        case "getUnitsPerLightYear" -> 100f;
        case "getFloat" -> switch ((String) args[0]) {
            case "maxRelayRangeInHyperspace" -> 1f;
            case "unitsPerLightYear" -> 100f;
            default -> 2f;
        };
        case "getLevelupPlugin" -> proxy(LevelupPlugin.class, (key, ignored) -> key.equals("getMaxLevel") ? 15 : null);
        case "getBonusXP" -> List.of("gaData_avoidCombat", "gaData_bluff").contains(args[0]) ? 1f : 0f;
        default -> null;
    });
    private FactoryAPI previousFactory;
    private SettingsAPI previousSettings;
    private CoopAcademyRuinsMission current;

    @BeforeEach
    void prepareNativeTypes() {
        previousFactory = Global.getFactory();
        previousSettings = Global.getSettings();
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(settings);
        current = new CoopAcademyRuinsMission();
        global.set(CoopAcademyRuinsMission.REFERENCE, current);
    }

    @AfterEach
    void restoreNativeTypes() {
        Global.setFactory(previousFactory);
        Global.setSettings(previousSettings);
    }

    @Test
    void nativeRelayRulesCheckDisabledRelaysAndExactHyperspaceLimitsForTheActor() {
        inSystem.add(relay(9999, true));
        assertFalse(CoopAcademyRuinsMission.inCommRange(sector, actor(system, 0)));
        inSystem.add(relay(9999, false));
        assertTrue(CoopAcademyRuinsMission.inCommRange(sector, actor(system, 0)));
        assertFalse(CoopAcademyRuinsMission.inCommRange(sector, actor(hyper, 49)));
        assertTrue(CoopAcademyRuinsMission.inCommRange(sector, actor(hyper, 50)));

        inSystem.clear();
        inHyper.add(relay(100, true));
        assertFalse(CoopAcademyRuinsMission.inCommRange(sector, actor(hyper, 0)));
        inHyper.add(relay(100, false));
        assertTrue(CoopAcademyRuinsMission.inCommRange(sector, actor(hyper, 0)));
        assertFalse(CoopAcademyRuinsMission.inCommRange(sector, actor(hyper, -1)));
    }

    @Test
    void nativeAutoTransmissionCannotUseHostOrPreviousHolderAfterCustodyChanges() {
        save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
        save.put(NativeCareerMissions.REFERENCES, Map.of("task", current));
        save.put(NativeCareerMissions.OWNERS, Map.of("task", "A"));
        assertTrue(CoopAcademyResearchAuthority.blocksRuinsLocalOperation(sector));

        var custody = new ResearchCustody(save);
        var record = custody.observe("task", "GET_IN_COMMS_RANGE", true, true, "A");
        var absent = custody.presence("task", false, 100);
        assertTrue(absent.version() > record.version());
        assertFalse(custody.take("task", absent.version(), "B", 149, 50));
        assertTrue(custody.take("task", absent.version(), "B", 150, 50));
        save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "A");
        assertTrue(CoopAcademyResearchAuthority.blocksRuinsLocalOperation(sector));
        save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "B");
        assertFalse(CoopAcademyResearchAuthority.blocksRuinsLocalOperation(sector));
        global.set(CoopStoryChainGate.GUEST_MEMORY_FLAG, true);
        assertTrue(CoopAcademyResearchAuthority.blocksRuinsLocalOperation(sector));
        global.unset(CoopStoryChainGate.GUEST_MEMORY_FLAG);
        custody.delivered("task");
        assertTrue(CoopAcademyResearchAuthority.blocksRuinsLocalOperation(sector));
    }

    @Test
    void nativeDistractionPreviewProtectsTheRemoteOwnerBeforeHostConfirmation() {
        var previous = Global.getSector();
        try {
            Global.setSector(sector);
            save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
            save.put(NativeCareerMissions.REFERENCES, Map.of("task", current));
            var owners = CareerBoard.table(save, "owners");
            var guard = new CoopRuinsDataHeldElsewhere();
            var disabled = new ArrayList<Object>();
            var options = proxy(OptionPanelAPI.class, (name, args) -> {
                if (name.equals("setEnabled")) disabled.addAll(List.of(args));
                return null;
            });
            var dialog = proxy(InteractionDialogAPI.class, (name, args) -> name.equals("getOptionPanel") ? options : null);
            assertFalse(guard.execute("coopRuinsDistractPreviewGuard", dialog, List.of(), Map.of()));
            owners.put("task", "H");
            assertFalse(guard.execute("coopRuinsDistractPreviewGuard", dialog, List.of(), Map.of()));
            assertTrue(disabled.isEmpty());
            owners.put("task", "A");
            assertTrue(guard.execute("coopRuinsDistractPreviewGuard", dialog, List.of(), Map.of()));
            assertTrue(new SetEnabled().execute("coopRuinsDistractPreviewGuard", dialog,
                    List.of(new Token("gaData_getAvoidCombat", TokenType.LITERAL), new Token("false", TokenType.LITERAL)), Map.of()));
            assertEquals(List.of("gaData_getAvoidCombat", false), disabled);
            assertTrue(guard.execute("coopRuinsDistractGuard", dialog, List.of(), Map.of()));
            assertTrue(guard.execute("coopRuinsPirateHailGuard", dialog, List.of(), Map.of()));
            assertTrue(guard.execute("coopRuinsPirateTermsGuard", dialog,
                    List.of(new Token("gaData_acceptOffer", TokenType.LITERAL)), Map.of()));
            assertFalse(guard.execute("coopRuinsPirateTermsGuard", dialog,
                    List.of(new Token("unrelated_trade", TokenType.LITERAL)), Map.of()));
        } finally {
            Global.setSector(previous);
        }
    }

    @Test
    void nativeMissionAliasKeepsTheSameAllowedRewardComponentsAndSpec() {
        String type = current.getClass().getName();
        assertEquals(2, NativeCareerMissions.group(type));
        assertTrue(CoopMissionPolicy.acceptsSpec(type, "gaData"));
        assertFalse(CoopMissionPolicy.acceptsSpec(type, "gaVIP"));
        assertTrue(CoopMissionPolicy.sharesComponent(type, CoopMissionPolicy.Component.CREDITS));
    }

    @Test
    void nativePirateTriggerProvesRecoveryMayProceedAfterTheFleetLeaves() throws ReflectiveOperationException {
        var previous = Global.getSector();
        try {
            Global.setSector(sector);
            var stage = GADataFromRuins.Stage.GO_TO_RUINS;
            var targetMemory = ApiProxies.memory(new HashMap<>());
            var planet = proxy(PlanetAPI.class, (method, args) ->
                    method.equals("getMemoryWithoutUpdate") ? targetMemory : null);
            setMissionField(BaseHubMission.class, "currentStage", stage);
            setMissionField(GADataFromRuins.class, "planet", planet);
            setMissionField(GADataFromRuins.class, "variation", GADataFromRuins.Variation.BASIC);
            current.makeImportant(planet, "$gaData_targetPlanet", stage);
            assertSame(planet, current.recoveryTarget());

            setMissionField(GADataFromRuins.class, "piratePayment", 5000);
            var context = new TriggerActionContext(current);
            var pirateMemory = ApiProxies.memory(new HashMap<>());
            context.fleet = proxy(CampaignFleetAPI.class, (method, args) ->
                    method.equals("getMemoryWithoutUpdate") ? pirateMemory : null);
            assertNull(current.recoveryTarget());
            new SetFleetFlagAction("$gaData_pirate", false, (Object[]) null).doAction(context);
            assertTrue(pirateMemory.getBoolean("$gaData_pirate"));
            assertFalse(global.contains("$gaData_pirate"));
            assertNull(current.recoveryTarget());

            new FleetMakeImportantAction(null, stage).doAction(context);
            assertFalse(context.fleet.isAlive(), "A prior stock encounter still counts after the fleet leaves or is destroyed");
            assertSame(planet, current.recoveryTarget());
            targetMemory.unset("$gaData_targetPlanet");
            assertNull(current.recoveryTarget());
        } finally {
            Global.setSector(previous);
        }
    }

    @Test
    void mixedDecivDistractionWaitsForTheOriginalPiratesAndUsesTheCurrentGuestForTheirArrival() throws ReflectiveOperationException {
        var previous = Global.getSector();
        try {
            var fee = new Fee();
            var planetMemory = ApiProxies.memory(new HashMap<>());
            var planet = proxy(PlanetAPI.class, (method, args) -> switch (method) {
                case "getMemoryWithoutUpdate" -> planetMemory;
                case "getId" -> "mixed-ruins";
                case "getLocation", "getLocationInHyperspace" -> new Vector2f();
                case "getContainingLocation", "getStarSystem" -> system;
                case "isAlive" -> true;
                default -> null;
            });
            var host = actor(system, 0);
            var scenario = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getMemoryWithoutUpdate" -> global;
                case "getPersistentData" -> save;
                case "getEntityById" -> "mixed-ruins".equals(args[0]) ? planet : null;
                case "getPlayerFleet" -> host;
                default -> null;
            });
            Global.setSector(scenario);
            var stage = GADataFromRuins.Stage.GO_TO_RUINS;
            current.setMissionId("gaData");
            setMissionField(GADataFromRuins.class, "planet", planet);
            setMissionField(GADataFromRuins.class, "variation", GADataFromRuins.Variation.DECIV);
            setMissionField(GADataFromRuins.class, "piratePayment", 5000);
            current.beginWithinHyperspaceRangeTrigger(planet, 1f, false, stage);
            current.triggerCreateFleet(FleetSize.MEDIUM, FleetQuality.DEFAULT, Factions.PIRATES, FleetTypes.PATROL_MEDIUM, planet);
            current.triggerPickLocationAtInSystemJumpPoint(system);
            current.triggerSpawnFleetAtPickedLocation("$gaData_pirate", null);
            current.triggerOrderFleetPatrol(planet);
            current.triggerFleetMakeImportant(null, stage);
            current.endTrigger();
            var stock = current.getTriggers().get(0);
            assertTrue(stock.getCondition().conditionsMet());
            current.bindPirateRange("A");
            assertFalse(stock.getCondition().conditionsMet());
            CoopGuestMirrorHandle.publish("B", actor(system, 0));
            CoopGuestMirrorHandle.publish("A", actor(system, 300));
            assertFalse(stock.getCondition().conditionsMet());
            CoopGuestMirrorHandle.publish("A", actor(system, 99));
            assertTrue(stock.getCondition().conditionsMet());

            setMissionField(BaseHubMission.class, "currentStage", stage);
            current.makeImportant(planet, "$gaData_targetPlanet", stage);
            var owners = new HashMap<>(Map.of("mixed", "C"));
            save.put(NativeCareerMissions.OWNERS, owners);
            save.put(NativeCareerMissions.REFERENCES, Map.of("mixed", current));
            save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
            assertFalse(stock.getCondition().conditionsMet());
            CoopGuestMirrorHandle.publish("C", actor(system, 99));
            assertTrue(stock.getCondition().conditionsMet());
            owners.put("mixed", "H");
            assertTrue(stock.getCondition().conditionsMet());
            owners.put("mixed", "A");
            var custody = new ResearchCustody(save);
            var entry = custody.observe("mixed", stage.name(), false, true, "A");
            assertFalse(CoopAcademyRuinsDistraction.available(scenario, current, "mixed", "A", fee.actor, entry));

            var pirateFaction = proxy(FactionAPI.class, (method, args) -> method.equals("getId") ? Factions.PIRATES : null);
            var pirateMemory = ApiProxies.memory(new HashMap<>(Map.of("$gaData_pirate", true)));
            var pirates = new TriggerActionContext(current);
            pirates.fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getMemoryWithoutUpdate" -> pirateMemory;
                case "getFaction" -> pirateFaction;
                case "isAlive" -> true;
                default -> null;
            });
            new FleetMakeImportantAction(null, stage).doAction(pirates);
            assertFalse(CoopAcademyRuinsDistraction.available(scenario, current, "mixed", "A", fee.actor, entry));
            new SetFleetFlagAction("$gaData_pirate", false, (Object[]) null).doAction(pirates);
            assertTrue(CoopAcademyRuinsDistraction.available(scenario, current, "mixed", "A", fee.actor, entry));
            assertFalse(CoopAcademyRuinsDistraction.available(scenario, current, "mixed", "B", fee.actor, entry));
            assertNull(current.recoveryTarget());
            global.set("$gaData_gaveCoordsToPirates", true);
            assertFalse(CoopAcademyRuinsDistraction.available(scenario, current, "mixed", "A", fee.actor, entry));
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
        }
    }

    @Test
    void theStockDecivDistractionRequiresBothPrivateDebitsBeforeGrantingData() throws ReflectiveOperationException {
        var previous = Global.getSector();
        try {
            var option = new SetStoryOption.BaseOptionStoryPointActionDelegate(null,
                    new SetStoryOption.StoryOptionParams("gaData_getAvoidCombat", 1, "gaData_avoidCombat", "general", ""));
            assertEquals(1, option.getRequiredStoryPoints());
            assertEquals(1f, option.getBonusXPFraction());
            var fee = new Fee();
            var markers = ApiProxies.memory(new HashMap<>());
            var planet = proxy(PlanetAPI.class, (method, args) -> switch (method) {
                case "getMemoryWithoutUpdate" -> markers;
                case "getId" -> "original-ruins";
                case "getContainingLocation" -> system;
                case "getLocation" -> new Vector2f(0, 0);
                case "isAlive" -> true;
                default -> null;
            });
            var scenario = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getMemoryWithoutUpdate" -> global;
                case "getPersistentData" -> save;
                case "getEntityById" -> "original-ruins".equals(args[0]) ? planet : null;
                case "getPlayerFleet" -> fee.actor;
                case "getPlayerStats" -> fee.stats;
                case "getIntelManager" -> proxy(IntelManagerAPI.class, (name, notUsed) -> null);
                default -> null;
            });
            Global.setSector(scenario);
            var stage = GADataFromRuins.Stage.GO_TO_RUINS;
            current.setMissionId("gaData");
            setMissionField(BaseHubMission.class, "currentStage", stage);
            setMissionField(GADataFromRuins.class, "planet", planet);
            setMissionField(GADataFromRuins.class, "variation", GADataFromRuins.Variation.DECIV);
            current.makeImportant(planet, "$gaData_targetPlanet", stage);
            current.connectWithGlobalFlag(stage, GADataFromRuins.Stage.GET_IN_COMMS_RANGE, "$gaData_gotData");
            current.beginStageTrigger(GADataFromRuins.Stage.GET_IN_COMMS_RANGE);
            current.triggerCustomAction(context -> {
                if (fee.failWorld) throw new IllegalStateException("interrupted after setting native ruins stage");
            });
            current.endTrigger();
            save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
            save.put(NativeCareerMissions.REFERENCES, Map.of("task", current));
            save.put(NativeCareerMissions.OWNERS, Map.of("task", "A"));
            var custody = new ResearchCustody(save);
            custody.observe("task", stage.name(), false, true, "A");
            var transfers = new CareerTransfers(save, "room");
            assertNull(current.recoveryTarget(), "the normal free data pickup stays unavailable for DECIV");
            assertFalse(CoopAcademyRuinsDistraction.begin(scenario, current, "task", "B", fee.actor, custody, transfers));
            assertTrue(CoopAcademyRuinsDistraction.begin(scenario, current, "task", "A", fee.actor, custody, transfers));
            var authorized = transfers.pending("A").get(0);
            var guestSave = new HashMap<String, Object>();
            fee.failSupplies = true;
            assertThrows(IllegalStateException.class, () -> new CareerTransfers(guestSave, "A").apply("A", authorized, fee.actor));
            assertEquals(6f, fee.supplies);
            assertEquals(2, fee.points);
            assertFalse(global.getBoolean("$gaData_gotData"));
            fee.failSupplies = false;
            fee.failStory = true;
            assertThrows(IllegalStateException.class, () -> new CareerTransfers(guestSave, "A").apply("A", authorized, fee.actor));
            fee.failStory = false;
            assertEquals("APPLIED", new CareerTransfers(guestSave, "A").apply("A", authorized, fee.actor));
            assertEquals("APPLIED", new CareerTransfers(guestSave, "A").apply("A", authorized, fee.actor));
            assertEquals(6f, fee.supplies);
            assertEquals(1, fee.points);
            assertEquals(70L, fee.bonus);
            assertEquals(60L, fee.deferred);
            transfers.acknowledge("B", authorized.id(), "APPLIED");
            CoopAcademyRuinsDistraction.advance(scenario, current, "task", custody, transfers);
            assertFalse(global.getBoolean("$gaData_gotData"));
            transfers.acknowledge("A", authorized.id(), "APPLIED");
            fee.failWorld = true;
            assertThrows(IllegalStateException.class, () -> CoopAcademyRuinsDistraction.advance(scenario, current, "task", custody, transfers));
            assertTrue(CoopAcademyRuinsDistraction.pending(scenario, "task"));
            assertSame(GADataFromRuins.Stage.GET_IN_COMMS_RANGE, current.getCurrentStage());
            fee.failWorld = false;
            CoopAcademyRuinsDistraction.advance(scenario, current, "task", new ResearchCustody(save), new CareerTransfers(save, "room"));
            CoopAcademyRuinsDistraction.advance(scenario, current, "task", custody, transfers);
            assertEquals("A", custody.get("task").holder());
            assertFalse(CoopAcademyRuinsDistraction.pending(scenario, "task"));
            assertTrue(transfers.pending("H").isEmpty());
        } finally {
            Global.setSector(previous);
        }
    }

    @Test void theOriginalPirateBuysCoordinatesFromTheAuthorizedGuestAndClosesTheNativeMission() throws Exception {
        verifyPirateParley(false, true);
    }

    @Test void sendingTheOriginalPirateADataCopyPreservesTheGuestsCustody() throws Exception {
        verifyPirateParley(true, false);
    }

    @Test void theOriginalPiratePaysForADataCopyWithoutClaimingTheOriginal() throws Exception {
        verifyPirateParley(true, true);
    }

    @Test void sendingCoordinatesForFreeRedirectsTheOriginalPirateWithoutMintingCredits() throws Exception {
        verifyPirateParley(false, false);
    }

    @Test void nativeBluffSpendsOneGuestStoryPointAndAwardsOnlyTheTwoStockSupplies() throws Exception {
        verifyPirateParley(false, CoopAcademyRuinsParley.BLUFF);
    }

    private void verifyPirateParley(boolean hasData, boolean paid) throws ReflectiveOperationException {
        verifyPirateParley(hasData, paid ? CoopAcademyRuinsParley.SELL : CoopAcademyRuinsParley.FREE);
    }

    private void verifyPirateParley(boolean hasData, String selection) throws ReflectiveOperationException {
        var oldSector = Global.getSector();
        try {
            boolean bluff = CoopAcademyRuinsParley.BLUFF.equals(selection);
            boolean paid = CoopAcademyRuinsParley.SELL.equals(selection);
            var fee = new Fee();
            var planetMemory = ApiProxies.memory(new HashMap<>());
            var pirateMemory = ApiProxies.memory(new HashMap<>());
            var assignments = new ArrayList<FleetAssignment>();
            var faction = proxy(FactionAPI.class, (name, args) -> name.equals("getId") ? Factions.PIRATES : null);
            var planet = proxy(PlanetAPI.class, (name, args) -> switch (name) {
                case "getMemoryWithoutUpdate" -> planetMemory;
                case "getContainingLocation", "getStarSystem" -> system;
                case "getLocation" -> new Vector2f();
                case "getId" -> "task-ruins";
                case "isAlive" -> true;
                default -> null;
            });
            var pirate = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getFaction" -> faction;
                case "getMemoryWithoutUpdate" -> pirateMemory;
                case "getContainingLocation" -> system;
                case "getLocation" -> new Vector2f(20f, 0f);
                case "getId" -> "stock-ruins-pirate";
                case "isAlive", "isVisibleToPlayerFleet" -> true;
                case "clearAssignments" -> { assignments.clear(); yield null; }
                case "addAssignment" -> { assignments.add((FleetAssignment) args[0]); yield null; }
                default -> null;
            });
            var hyperspace = proxy(LocationAPI.class, (name, args) -> name.equals("createToken") ? planet : null);
            var scenario = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> global;
                case "getHyperspace" -> hyperspace;
                case "getPlayerFleet" -> fee.actor;
                case "getPlayerStats" -> fee.stats;
                case "getIntelManager" -> proxy(IntelManagerAPI.class, (method, unused) -> null);
                case "getEntityById" -> "task-ruins".equals(args[0]) ? planet :
                        "stock-ruins-pirate".equals(args[0]) ? pirate : null;
                default -> null;
            });
            Global.setSector(scenario);
            var stage = GADataFromRuins.Stage.GO_TO_RUINS;
            current.setMissionId("gaData");
            setMissionField(GADataFromRuins.class, "planet", planet);
            setMissionField(GADataFromRuins.class, "variation", GADataFromRuins.Variation.DECIV);
            setMissionField(GADataFromRuins.class, "piratePayment", 8200);
            setMissionField(BaseHubMission.class, "currentStage", stage);
            current.setStageOnGlobalFlag(GADataFromRuins.Stage.FAILED, "$gaData_gaveCoordsToPirates");
            current.makeImportant(planet, "$gaData_targetPlanet", stage);
            var nativeSpawn = new TriggerActionContext(current);
            nativeSpawn.fleet = pirate;
            new SetFleetFlagAction("$gaData_pirate", false, (Object[]) null).doAction(nativeSpawn);
            new FleetMakeImportantAction(null, stage).doAction(nativeSpawn);

            save.put(NativeCareerMissions.REFERENCES, Map.of("task-parley", current));
            save.put(NativeCareerMissions.OWNERS, Map.of("task-parley", "A"));
            save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
            if (hasData) {
                stage = GADataFromRuins.Stage.GET_IN_COMMS_RANGE;
                setMissionField(BaseHubMission.class, "currentStage", stage);
                global.set("$gaData_gotData", true);
            }
            var custody = new ResearchCustody(save);
            var entry = custody.observe("task-parley", stage.name(), hasData, true, "A");
            var actor = fee.actor;
            var transfers = new CareerTransfers(save, "room");
            assertTrue(CoopAcademyRuinsParley.choices(scenario, current, "task-parley", "B", actor, entry).isEmpty());
            assertEquals(3, CoopAcademyRuinsParley.choices(scenario, current, "task-parley", "A", actor, entry).size());
            assertFalse(CoopAcademyRuinsParley.apply(scenario, current, "task-parley", "A", actor,
                    entry, transfers, selection).contains("变化"));
            if (bluff) {
                assertTrue(CoopAcademyRuinsParley.pending(scenario, "task-parley"));
                assertFalse(CoopAcademyRuinsDistraction.available(scenario, current, "task-parley", "A", actor, entry));
                assertFalse(pirateMemory.getBoolean("$ignorePlayerCommRequests"));
                var authorized = transfers.pending("A").get(0);
                assertEquals("gaData_bluff", authorized.item());
                var guestSave = new HashMap<String, Object>();
                pirateMemory.set(CoopMirrorTags.NPC_MIRROR_TAG, "stock-ruins-pirate");
                inSystemFleets.add(pirate);
                fee.failStory = true;
                assertThrows(IllegalStateException.class, () -> new CareerTransfers(guestSave, "A").apply("A", authorized, actor));
                fee.failStory = false;
                assertEquals("APPLIED", new CareerTransfers(guestSave, "A").apply("A", authorized, actor));
                assertEquals("APPLIED", new CareerTransfers(guestSave, "A").apply("A", authorized, actor));
                assertEquals(1, fee.points);
                assertEquals(70L, fee.bonus);
                assertEquals(60L, fee.deferred);
                transfers.acknowledge("B", authorized.id(), "APPLIED");
                CoopAcademyRuinsParley.reconcile(scenario, current, "task-parley", entry, transfers);
                assertFalse(pirateMemory.getBoolean(MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE));
                transfers.acknowledge("A", authorized.id(), "APPLIED");
                CoopAcademyRuinsParley.reconcile(scenario, current, "task-parley", entry, new CareerTransfers(save, "room"));
                CoopAcademyRuinsParley.reconcile(scenario, current, "task-parley", entry, transfers);
                assertSame(stage, current.getCurrentStage());
                assertFalse(global.getBoolean("$gaData_gotData"));
                assertFalse(global.getBoolean("$gaData_gaveCoordsToPirates"));
                assertEquals(List.of(FleetAssignment.GO_TO_LOCATION_AND_DESPAWN), assignments);
                assertEquals(2, transfers.pending("A").size());
                for (var reward : transfers.pending("A")) {
                    assertEquals("APPLIED", new CareerTransfers(guestSave, "A").apply("A", reward, actor));
                    assertEquals("APPLIED", new CareerTransfers(guestSave, "A").apply("A", reward, actor));
                    transfers.acknowledge("A", reward.id(), "APPLIED");
                }
                assertEquals(116f, fee.supplies);
                assertEquals(200f, fee.fuel);
                assertTrue(transfers.pending("A").isEmpty());
                assertTrue(transfers.pending("H").isEmpty());
                assertTrue(pirateMemory.getBoolean(MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE));
                return;
            }
            assertTrue(pirateMemory.getBoolean("$ignorePlayerCommRequests"));
            assertTrue(pirateMemory.getBoolean(MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE));
            assertTrue(pirateMemory.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN));
            if (hasData) {
                assertSame(stage, current.getCurrentStage());
                assertTrue(global.getBoolean("$gaData_gotData"));
                assertEquals("A", custody.get("task-parley").holder());
                assertEquals(List.of(FleetAssignment.GO_TO_LOCATION_AND_DESPAWN), assignments);
            } else {
                assertSame(GADataFromRuins.Stage.FAILED, current.getCurrentStage());
                assertTrue(global.getBoolean("$gaData_gaveCoordsToPirates"));
                assertEquals(List.of(FleetAssignment.GO_TO_LOCATION, FleetAssignment.ORBIT_PASSIVE,
                        FleetAssignment.GO_TO_LOCATION_AND_DESPAWN), assignments);
            }
            CoopAcademyRuinsParley.reconcile(scenario, current, "task-parley", entry, transfers);
            assertTrue(CoopAcademyRuinsParley.choices(scenario, current, "task-parley", "A", actor, entry).isEmpty());
            assertTrue(transfers.pending("H").isEmpty());
            assertEquals(paid ? 1 : 0, transfers.pending("A").size());
            if (paid) assertEquals(8200, transfers.pending("A").get(0).quantity());
        } finally {
            inSystemFleets.clear();
            Global.setSector(oldSector);
        }
    }

    private final class Fee {
        float supplies = 16f;
        float fuel;
        int points = 2;
        long bonus = 10L;
        long deferred = 20L;
        boolean failSupplies, failStory, failWorld;
        final CargoAPI cargo = proxy(CargoAPI.class, (method, args) -> switch (method) {
            case "getCommodityQuantity" -> Commodities.SUPPLIES.equals(args[0]) ? supplies : fuel;
            case "addCommodity" -> {
                if (Commodities.SUPPLIES.equals(args[0])) supplies += ((Number) args[1]).floatValue();
                else if (Commodities.FUEL.equals(args[0])) fuel += ((Number) args[1]).floatValue();
                else fail("unexpected cargo receipt " + args[0]);
                yield null;
            }
            case "removeCommodity" -> {
                assertEquals(Commodities.SUPPLIES, args[0]);
                supplies -= (Float) args[1];
                if (failSupplies) throw new IllegalStateException("interrupted after native supplies removal");
                yield null;
            }
            default -> null;
        });
        final MutableCharacterStatsAPI stats = proxy(MutableCharacterStatsAPI.class, (method, args) -> switch (method) {
            case "isPlayerStats" -> true;
            case "getStoryPoints" -> points;
            case "getLevel" -> 10;
            case "getBonusXp" -> bonus;
            case "getDeferredBonusXp" -> deferred;
            case "getTotalBonusAndDeferredXPForStoryPoint" -> 100L;
            case "getBonusXPForSpendingStoryPointBeforeSpendingIt" -> 60L;
            case "spendStoryPoints" -> {
                assertEquals(1, args[0]);
                assertEquals(1f, args[4]);
                points--;
                bonus += 60;
                deferred += 40;
                if (failStory) throw new IllegalStateException("interrupted after native story and bonus XP");
                yield null;
            }
            default -> null;
        });
        final CampaignFleetAPI actor = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getContainingLocation" -> system;
            case "getLocation" -> new Vector2f();
            case "getCargo" -> cargo;
            case "getFleetData" -> proxy(FleetDataAPI.class, (name, args2) -> null);
            case "isAlive" -> true;
            default -> null;
        });
    }

    private void setMissionField(Class<?> owner, String name, Object value) throws ReflectiveOperationException {
        var field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(current, value);
    }

    private CampaignFleetAPI actor(LocationAPI location, float x) {
        return proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getContainingLocation" -> location;
            case "isInHyperspace" -> location == hyper;
            case "isAlive" -> true;
            case "getLocationInHyperspace" -> new Vector2f(x, 0);
            default -> null;
        });
    }

    private static SectorEntityToken relay(float x, boolean disabled) {
        var memory = ApiProxies.memory(new HashMap<>(Map.of("$objectiveNonFunctional", disabled)));
        return proxy(SectorEntityToken.class, (method, args) -> switch (method) {
            case "getMemoryWithoutUpdate" -> memory;
            case "getLocationInHyperspace" -> new Vector2f(x, 0);
            default -> null;
        });
    }

    @FunctionalInterface private interface Values {
        Object read(String method, Object[] args);
    }
    private static <T> T proxy(Class<T> type, Values values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            var value = values.read(method.getName(), args);
            return value == null ? ProxyDefaults.defaultValue(method.getReturnType()) : value;
        }));
    }
}
