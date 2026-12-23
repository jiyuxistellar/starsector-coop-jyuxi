package coop.career;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.PlanetSpecAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketConditionAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.FleetTypes;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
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
import coop.rewards.NativeMissionRewardFixture;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.lwjgl.util.vector.Vector2f;

import static org.junit.jupiter.api.Assertions.*;

class CoopAcademyRuinsMissionTest {
    private final Map<String, Object> save = new HashMap<>();
    private final MemoryAPI global = ApiProxies.memory(new HashMap<>());
    private final List<SectorEntityToken> inHyper = new ArrayList<>();
    private final List<SectorEntityToken> inSystem = new ArrayList<>();
    private final List<CampaignFleetAPI> inSystemFleets = new ArrayList<>();
    private final List<PlanetAPI> nativePlanets = new ArrayList<>();
    private final StarSystemAPI system = proxy(StarSystemAPI.class, (method, args) -> switch (method) {
        case "getEntitiesWithTag" -> List.copyOf(inSystem);
        case "getFleets" -> List.copyOf(inSystemFleets);
        case "getPlanets" -> List.copyOf(nativePlanets);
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
        case "getCurrentState" -> GameState.CAMPAIGN;
        case "getUnitsPerLightYear" -> 100f;
        case "getFloat" -> switch ((String) args[0]) {
            case "maxRelayRangeInHyperspace" -> 1f;
            case "unitsPerLightYear" -> 100f;
            default -> 2f;
        };
        case "getLevelupPlugin" -> proxy(LevelupPlugin.class, (key, ignored) -> key.equals("getMaxLevel") ? 15 : null);
        case "getBonusXP" -> List.of("gaData_avoidCombat", "gaData_bluff", "rdsm_avoidCombat").contains(args[0]) ? 1f : 0f;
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
    void staleRuinsPlanetRebindsTheOriginalPirateTriggerAndKeepsItsBranchAndPrice() throws Exception {
        var oldSector=Global.getSector();
        var ghost=nativePlanet("original-ruins","original-market");
        var decoy=nativePlanet("original-ruins","different-market");
        var replacement=nativePlanet("original-ruins","original-market");
        var canonical=new java.util.concurrent.atomic.AtomicReference<>(decoy);
        nativePlanets.addAll(List.of(decoy,replacement));
        var loaded=proxy(SectorAPI.class,(name,args)->switch(name) {
            case "getMemoryWithoutUpdate" -> global;
            case "getEntityById" -> canonical.get();
            default -> null;
        });
        try {
            Global.setSector(loaded);
            var stage=GADataFromRuins.Stage.GO_TO_RUINS;
            current.setMissionId("gaData");
            setMissionField(GADataFromRuins.class,"planet",ghost);
            setMissionField(GADataFromRuins.class,"variation",GADataFromRuins.Variation.DECIV);
            setMissionField(GADataFromRuins.class,"piratePayment",9000);
            setMissionField(BaseHubMission.class,"currentStage",stage);
            current.makeImportant(ghost,"$gaData_targetPlanet",stage);
            current.beginWithinHyperspaceRangeTrigger(ghost,1f,false,stage);
            current.triggerCreateFleet(FleetSize.MEDIUM,FleetQuality.DEFAULT,Factions.PIRATES,FleetTypes.PATROL_MEDIUM,ghost);
            current.triggerPickLocationAtInSystemJumpPoint(system);
            current.triggerSpawnFleetAtPickedLocation("$gaData_pirate",null);
            current.triggerOrderFleetPatrol(ghost);
            current.triggerFleetMakeImportant(null,stage);
            current.endTrigger();
            var stock=CoopAcademyRuinsMission.pirateTrigger(current);
            assertNotNull(stock);
            LegacyRuinsRelay.rebindPlanet(loaded,current);
            assertSame(ghost,LegacyRuinsRelay.originalPlanet(current));
            canonical.set(replacement);
            LegacyRuinsRelay.rebindPlanet(loaded,current);
            assertSame(replacement,LegacyRuinsRelay.originalPlanet(current));
            assertSame(stock,CoopAcademyRuinsMission.pirateTrigger(current));
            assertEquals(9000,LegacyRuinsRelay.piratePayment(current));
            assertEquals(GADataFromRuins.Variation.DECIV,LegacyRuinsRelay.variation(current));
            assertEquals(List.of(replacement),current.getData(stage).important.stream().map(mark->mark.entity).toList());
        } finally {
            Global.setSector(oldSector);
        }
    }

    private PlanetAPI nativePlanet(String id,String marketId) {
        var flags=ApiProxies.memory(new HashMap<>());
        var market=proxy(MarketAPI.class,(name,args)->"getId".equals(name)?marketId:null);
        var spec=proxy(PlanetSpecAPI.class,(name,args)->null);
        return proxy(PlanetAPI.class,(name,args)->switch(name) {
            case "getId" -> id;
            case "getTypeId" -> "barren";
            case "getRadius" -> 300f;
            case "getMarket" -> market;
            case "getSpec" -> spec;
            case "getContainingLocation", "getStarSystem" -> system;
            case "getLocationInHyperspace", "getLocation" -> new Vector2f();
            case "getMemoryWithoutUpdate" -> flags;
            case "isAlive" -> true;
            default -> null;
        });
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
    void expiredAndRetiringRelaysCannotAcceptTheCurrentHoldersOriginalData() throws Exception {
        current.setMissionId("gaData");
        setMissionField(BaseHubMission.class, "currentStage", GADataFromRuins.Stage.GET_IN_COMMS_RANGE);
        global.set("$gaData_gotData", true);
        var custody = new ResearchCustody(save);
        custody.confirmAcquisition("ruins", GADataFromRuins.Stage.GET_IN_COMMS_RANGE.name(), "A");
        var owners = new HashMap<>(Map.of("ruins", "A"));
        var actions = new AcademyRuinsMissionActions(sector, "H", player -> true, player -> actor(system, 0),
                custody, new CareerTransfers(save, "H"), owners);
        inSystem.add(relay(0, false, true, false));
        inSystem.add(relay(0, false, false, true));
        var entry = custody.get("ruins");
        assertFalse(actions.canTransmitData("ruins", current, entry, "A"));
        var card = CareerBoard.Card.of("ruins", 2, "原遗迹", "", "A", "", "携带资料", "", List.of());
        assertEquals("通讯中继范围或交付权已变化",
                actions.execute("A", card, AcademyRuinsMissionActions.TRANSMIT_DATA, current).text());
        assertEquals(entry, custody.get("ruins"));
        inHyper.add(relay(100, false, false, true));
        assertFalse(CoopAcademyRuinsMission.inCommRange(sector, actor(hyper, 0)));
        inSystem.add(relay(0, false));
        assertFalse(actions.canTransmitData("ruins", current, entry, "B"));
        assertTrue(actions.canTransmitData("ruins", current, entry, "A"));
    }

    @ParameterizedTest
    @EnumSource(GADataFromRuins.Variation.class)
    void everyOriginalRuinsVariantKeepsItsFieldActionAndRejectsAnOldButtonDuringBattle(GADataFromRuins.Variation variant) {
        var oldSector = Global.getSector();
        float oldPirates = GADataFromRuins.PIRATE_PROB;
        try {
            GADataFromRuins.PIRATE_PROB = 0f;
            var actual = new RuinsSite(variant);
            Global.setSector(actual.sector);
            current.setMissionId("gaData");
            current.setGenRandom(new Random(33));
            global.unset(CoopAcademyRuinsMission.REFERENCE);
            current.createAndAbortIfFailed(null, false);
            assertFalse(current.isMissionCreationAborted());
            assertSame(actual.planet, LegacyRuinsRelay.originalPlanet(current));
            assertEquals(variant, LegacyRuinsRelay.variation(current));
            current.accept(null, null);
            assertEquals(GADataFromRuins.Stage.GO_TO_RUINS, current.getCurrentStage());
            var custody = new ResearchCustody(save);
            var entry = custody.observe("ruins", GADataFromRuins.Stage.GO_TO_RUINS.name(), false, true, "A");
            var card = CareerBoard.Card.of("ruins", 2, "原遗迹", "", "A", "", "等待取件", "", List.of());
            var actions = new AcademyRuinsMissionActions(actual.sector, "H", player -> true, player -> actual.captain,
                    custody, new CareerTransfers(save, "H"), new HashMap<>(Map.of("ruins", "A")));
            assertFalse(actions.canRecoverData("ruins", current, "A", entry, "B"));
            if (variant == GADataFromRuins.Variation.DECIV) {
                assertFalse(actions.canRecoverData("ruins", current, "A", entry, "A"));
                assertSame(actual.planet, LegacyRuinsRelay.distractionTarget(current));
                return;
            }
            assertTrue(actions.canRecoverData("ruins", current, "A", entry, "A"));
            actual.fighting.set(true);
            assertFalse(actions.canRecoverData("ruins", current, "A", entry, "A"));
            assertEquals("遗迹或任务归属已变化",
                    actions.execute("A", card, AcademyRuinsMissionActions.RECOVER_DATA, current).text());
            assertEquals(entry, custody.get("ruins"));
            assertFalse(global.getBoolean("$gaData_gotData"));
            actual.fighting.set(false);
            assertEquals("已取得遗迹资料", actions.execute("A", card, AcademyRuinsMissionActions.RECOVER_DATA, current).text());
            assertEquals(GADataFromRuins.Stage.GET_IN_COMMS_RANGE, current.getCurrentStage());
            assertEquals("A", custody.get("ruins").holder());
            assertFalse(actions.canRecoverData("ruins", current, "A", custody.get("ruins"), "A"));
            inSystem.add(relay(0, false));
            actual.fighting.set(true);
            assertFalse(actions.canTransmitData("ruins", current, custody.get("ruins"), "A"));
            actual.fighting.set(false);
            assertTrue(actions.canTransmitData("ruins", current, custody.get("ruins"), "A"));
        } finally {
            GADataFromRuins.PIRATE_PROB = oldPirates;
            Global.setSector(oldSector);
        }
    }

    private final class RuinsSite {
        final AtomicBoolean fighting = new AtomicBoolean();
        final MemoryAPI planetFlags = ApiProxies.memory(new HashMap<>());
        final MemoryAPI systemFlags = ApiProxies.memory(new HashMap<>());
        final MemoryAPI marketFlags = ApiProxies.memory(new HashMap<>());
        final GADataFromRuins.Variation variant;
        final SectorAPI engine = CareerEngineFixture.sector(save, new ArrayList<>());
        final StarSystemAPI location = proxy(StarSystemAPI.class, this::location);
        final MarketAPI market = proxy(MarketAPI.class, this::market);
        final PlanetAPI planet = proxy(PlanetAPI.class, (name, args) -> switch (name) {
            case "getId", "getName" -> "original-ruins-planet";
            case "isAlive" -> true;
            case "getLocation", "getLocationInHyperspace" -> new Vector2f(500, 0);
            case "getStarSystem", "getContainingLocation" -> location;
            case "getMemoryWithoutUpdate" -> planetFlags;
            case "getMarket" -> market;
            case "hasCondition" -> hasCondition((String) args[0]);
            default -> null;
        });
        final CampaignFleetAPI captain = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getContainingLocation", "getStarSystem" -> location;
            case "getLocation", "getLocationInHyperspace" -> new Vector2f(500, 0);
            case "isAlive" -> true;
            case "getBattle" -> fighting.get() ? proxy(BattleAPI.class, (method, values) -> null) : null;
            default -> null;
        });
        final SectorAPI sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getPersistentData" -> save;
            case "getMemoryWithoutUpdate" -> global;
            case "getIntelManager" -> engine.getIntelManager();
            case "getCampaignUI" -> engine.getCampaignUI();
            case "getListenerManager" -> engine.getListenerManager();
            case "getStarSystems" -> List.of(location);
            case "getPlayerFleet" -> captain;
            case "getHyperspace" -> hyper;
            case "getEntityById" -> "original-ruins-planet".equals(args[0]) ? planet : null;
            default -> null;
        });

        RuinsSite(GADataFromRuins.Variation variant) { this.variant = variant; }

        private Object location(String name, Object[] args) {
            return switch (name) {
                case "getId", "getName", "getNameWithLowercaseTypeShort" -> "ruins-system";
                case "getPlanets" -> List.of(planet);
                case "getFleets" -> List.of();
                case "getEntitiesWithTag" -> List.copyOf(inSystem);
                case "getMemoryWithoutUpdate" -> systemFlags;
                case "getLocation" -> new Vector2f(500, 0);
                case "getTags" -> variant == GADataFromRuins.Variation.REMNANTS
                        ? Set.of(Tags.THEME_MISC, Tags.THEME_REMNANT, Tags.THEME_REMNANT_RESURGENT) : Set.of(Tags.THEME_MISC);
                case "hasTag" -> Tags.THEME_MISC.equals(args[0]) || variant == GADataFromRuins.Variation.REMNANTS
                        && (Tags.THEME_REMNANT.equals(args[0]) || Tags.THEME_REMNANT_RESURGENT.equals(args[0]));
                case "hasPulsar" -> variant == GADataFromRuins.Variation.PULSAR;
                default -> null;
            };
        }

        private Object market(String name, Object[] args) {
            return switch (name) {
                case "getId" -> "original-ruins-market";
                case "isPlanetConditionMarketOnly" -> true;
                case "getPrimaryEntity" -> planet;
                case "getMemoryWithoutUpdate" -> marketFlags;
                case "getSurveyLevel" -> MarketAPI.SurveyLevel.NONE;
                case "getConditions" -> List.of(proxy(MarketConditionAPI.class,
                        (method, values) -> "getId".equals(method) ? Conditions.RUINS_EXTENSIVE : null));
                case "hasCondition" -> hasCondition((String) args[0]);
                default -> null;
            };
        }

        private boolean hasCondition(String condition) {
            return Conditions.RUINS_EXTENSIVE.equals(condition)
                    || Conditions.DECIVILIZED.equals(condition) && variant == GADataFromRuins.Variation.DECIV;
        }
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
    void twoSuccessiveCaptainsCanResumeTheSameRuinsTransmissionAndPayTheStockRewardOnce() throws Exception {
        var previous = Global.getSector();
        try {
            var holder = GADataFromRuins.Stage.GET_IN_COMMS_RANGE;
            var success = GADataFromRuins.Stage.COMPLETED;
            current.setMissionId("gaData");
            current.setSuccessStage(success);
            current.setCreditReward(1800);
            setMissionField(BaseHubMission.class, "currentStage", holder);
            var credits = new MutableValue(0);
            var engine = CareerEngineFixture.sector(save, new ArrayList<>(List.of(current)));
            var guestEngine = CareerEngineFixture.sector(new HashMap<>(), new ArrayList<>());
            var local = new java.util.concurrent.atomic.AtomicReference<>("H");
            var seats = new HashMap<String, CampaignFleetAPI>();
            var wallets = new HashMap<String, MutableValue>();
            var guestSaves = new HashMap<String, Map<String, Object>>();
            for (String guest : List.of("A", "B", "C")) {
                var wallet = new MutableValue(0);
                wallets.put(guest, wallet);
                var hold = proxy(CargoAPI.class, (name, args) -> "getCredits".equals(name) ? wallet : null);
                seats.put(guest, proxy(CampaignFleetAPI.class, (name, args) -> "getCargo".equals(name) ? hold : null));
            }
            var cargo = proxy(CargoAPI.class, (name, args) -> name.equals("getCredits") ? credits : null);
            var host = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getContainingLocation" -> system;
                case "getCargo" -> cargo;
                default -> null;
            });
            var world = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getMemory", "getMemoryWithoutUpdate" -> global;
                case "getPersistentData" -> "H".equals(local.get()) ? save : guestSaves.computeIfAbsent(local.get(), id -> new HashMap<>());
                case "getPlayerFleet" -> "H".equals(local.get()) ? host : seats.get(local.get());
                case "getIntelManager" -> "H".equals(local.get()) ? engine.getIntelManager() : guestEngine.getIntelManager();
                case "getListenerManager" -> engine.getListenerManager();
                case "getCampaignUI" -> engine.getCampaignUI();
                case "getHyperspace" -> hyper;
                case "getStarSystems" -> List.of(system);
                default -> null;
            });
            Global.setSector(world);
            save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
            global.set("$gaData_gotData", true);
            save.put(NativeCareerMissions.REFERENCES, new HashMap<>(Map.of("ruins", current)));
            save.put(NativeCareerMissions.OWNERS, new HashMap<>(Map.of("ruins", "A")));
            var custody = new ResearchCustody(save);
            custody.confirmAcquisition("ruins", holder.name(), "A");
            var rewards = new NativeMissionRewardFixture(local::set);
            rewards.tick();
            var online = new HashSet<>(Set.of("A", "B", "C"));
            var now = new AtomicLong(5);
            var board = ruinsBoard(world, online, now);
            inSystem.add(relay(10, false));
            CoopGuestMirrorHandle.publish("A", actor(system, 0));
            CoopGuestMirrorHandle.publish("B", actor(system, 0));
            CoopGuestMirrorHandle.publish("C", actor(hyper, 0));
            assertTrue(ruinsChoice(board, "A", AcademyRuinsMissionActions.TRANSMIT_DATA));
            online.remove("A");
            assertFalse(ruinsChoice(board, "B", "ESCROW"));
            now.set(10);
            assertTrue(ruinsApply(board, "B", "ESCROW", "b-take").contains("托管"));
            assertTrue(ruinsChoice(board, "B", AcademyRuinsMissionActions.TRANSMIT_DATA));
            assertFalse(ruinsChoice(board, "H", AcademyRuinsMissionActions.TRANSMIT_DATA));

            online.remove("B");
            board = ruinsBoard(world, online, now);
            assertFalse(ruinsChoice(board, "C", "ESCROW"));
            now.set(15);
            assertTrue(ruinsApply(board, "C", "ESCROW", "c-take").contains("托管"));
            assertFalse(ruinsChoice(board, "C", AcademyRuinsMissionActions.TRANSMIT_DATA));
            CoopGuestMirrorHandle.publish("C", actor(system, 0));
            assertTrue(ruinsChoice(board, "C", AcademyRuinsMissionActions.TRANSMIT_DATA));
            assertFalse(ruinsChoice(board, "B", AcademyRuinsMissionActions.TRANSMIT_DATA));
            assertEquals("遗迹资料已传回学院", ruinsApply(board, "C", AcademyRuinsMissionActions.TRANSMIT_DATA, "c-send"));
            assertEquals(success, current.getCurrentStage());
            assertEquals(1800, current.getResult().reward);
            assertTrue(current.getResult().success);
            assertEquals("DELIVERED", custody.get("ruins").state());
            assertEquals("A", custody.get("ruins").holder());
            assertEquals("C", custody.get("ruins").executor());
            board = ruinsBoard(world, online, now);
            for (var player : Set.of("H", "A", "B", "C")) {
                assertFalse(ruinsChoice(board, player, AcademyRuinsMissionActions.TRANSMIT_DATA));
            }
            assertEquals(1800, credits.get());
            rewards.reconnect("C");
            for (int cycle = 0; cycle < 5; cycle++) rewards.tick();
            assertEquals(1800, credits.get());
            for (var wallet : wallets.values()) assertEquals(1800, wallet.get());
            rewards.close();
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
        }
    }

    private static CareerBoard ruinsBoard(SectorAPI world, Set<String> online, AtomicLong now) {
        var save = world.getPersistentData();
        var transfers = new CareerTransfers(save, "room");
        var missions = new NativeCareerMissions(world, "H", online::contains, now::get, () -> 5,
                transfers, new CareerEntitlements(save, transfers, null), (player, market) -> false);
        return new CareerBoard(save, new CareerBoard.Actions() {
            public List<CareerBoard.Card> view(String player) { missions.scan(); return missions.cards(player); }
            public String execute(String player, CareerBoard.Card card, String choice) { return missions.execute(player, card, choice); }
        });
    }

    private static boolean ruinsChoice(CareerBoard board, String player, String choice) {
        return board.view(player).stream().filter(card -> card.id().equals("ruins"))
                .flatMap(card -> card.choices().stream()).anyMatch(option -> option.id().equals(choice));
    }

    private static String ruinsApply(CareerBoard board, String player, String choice, String request) {
        var card = board.view(player).stream().filter(row -> row.id().equals("ruins")).findFirst().orElseThrow();
        return board.apply(player, request, card.id(), card.revision(), choice);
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
            var planet = proxy(PlanetAPI.class, (method, args) -> switch (method) {
                case "getMemoryWithoutUpdate" -> targetMemory;
                case "isAlive" -> true;
                default -> null;
            });
            setMissionField(BaseHubMission.class, "currentStage", stage);
            setMissionField(GADataFromRuins.class, "planet", planet);
            setMissionField(GADataFromRuins.class, "variation", GADataFromRuins.Variation.BASIC);
            current.makeImportant(planet, "$gaData_targetPlanet", stage);
            assertSame(planet, LegacyRuinsRelay.target(current));

            setMissionField(GADataFromRuins.class, "piratePayment", 5000);
            var context = new TriggerActionContext(current);
            var pirateMemory = ApiProxies.memory(new HashMap<>());
            var faction = proxy(FactionAPI.class, (method, args) -> method.equals("getId") ? Factions.PIRATES : null);
            context.fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getMemoryWithoutUpdate" -> pirateMemory;
                case "getFaction" -> faction;
                default -> null;
            });
            assertNull(LegacyRuinsRelay.target(current));
            new SetFleetFlagAction("$gaData_pirate", false, (Object[]) null).doAction(context);
            assertTrue(pirateMemory.getBoolean("$gaData_pirate"));
            assertFalse(global.contains("$gaData_pirate"));
            assertNull(LegacyRuinsRelay.target(current));

            new FleetMakeImportantAction(null, stage).doAction(context);
            assertFalse(context.fleet.isAlive(), "A prior stock encounter still counts after the fleet leaves or is destroyed");
            assertSame(planet, LegacyRuinsRelay.target(current));
            targetMemory.unset("$gaData_targetPlanet");
            assertNull(LegacyRuinsRelay.target(current));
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
            assertNull(LegacyRuinsRelay.target(current));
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
            assertNull(LegacyRuinsRelay.target(current), "the normal free data pickup stays unavailable for DECIV");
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

    @Test void aBasicRuinsPickupWaitsForTheOriginalPirateBluffReceipt() throws Exception {
        verifyPirateParley(false, CoopAcademyRuinsParley.BLUFF, GADataFromRuins.Variation.BASIC);
    }

    @Test void theOriginalRelayWaitsForTheBluffReceiptWhenTheGuestAlreadyHasData() throws Exception {
        verifyPirateParley(true, CoopAcademyRuinsParley.BLUFF, GADataFromRuins.Variation.BASIC);
    }

    private void verifyPirateParley(boolean hasData, boolean paid) throws ReflectiveOperationException {
        verifyPirateParley(hasData, paid ? CoopAcademyRuinsParley.SELL : CoopAcademyRuinsParley.FREE);
    }

    private void verifyPirateParley(boolean hasData, String selection) throws ReflectiveOperationException {
        verifyPirateParley(hasData, selection, GADataFromRuins.Variation.DECIV);
    }

    private void verifyPirateParley(boolean hasData, String selection, GADataFromRuins.Variation variation)
            throws ReflectiveOperationException {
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
            setMissionField(GADataFromRuins.class, "variation", variation);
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
                var actions = new AcademyRuinsMissionActions(scenario, "H", who -> true, who -> actor, custody,
                        transfers, new HashMap<>(Map.of("task-parley", "A")));
                inSystem.add(relay(0, false));
                if (hasData) assertFalse(actions.canTransmitData("task-parley", current, entry, "A"));
                else if (variation == GADataFromRuins.Variation.BASIC)
                    assertFalse(actions.canRecoverData("task-parley", current, "A", entry, "A"));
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
                assertEquals(hasData, global.getBoolean("$gaData_gotData"));
                assertFalse(global.getBoolean("$gaData_gaveCoordsToPirates"));
                if (hasData) assertTrue(actions.canTransmitData("task-parley", current, entry, "A"));
                else if (variation == GADataFromRuins.Variation.BASIC)
                    assertTrue(actions.canRecoverData("task-parley", current, "A", entry, "A"));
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

    @Test void theOriginalRuinsDataSwapDistractionUsesTheActorsSuppliesAndStoryPointOnce() {
        var previous = Global.getSector();
        var fee = new Fee();
        var planet = proxy(PlanetAPI.class, (method, args) -> switch (method) {
            case "getContainingLocation" -> system;
            case "getLocation" -> new Vector2f();
            case "isAlive" -> true;
            case "hasCondition" -> com.fs.starfarer.api.impl.campaign.ids.Conditions.DECIVILIZED.equals(args[0]);
            default -> null;
        });
        Global.setSector(proxy(SectorAPI.class, (method, args) -> switch (method) {
            case "getEntityById" -> "rdsm-planet".equals(args[0]) ? planet : null;
            case "getPlayerFleet" -> fee.actor;
            case "getPlayerStats" -> fee.stats;
            case "getPersistentData" -> save;
            default -> null;
        }));
        try {
            var effect = new CareerTransfers.Effect("data-swap." + java.util.UUID.randomUUID() + ".fee", "A",
                    CoopAcademyRuinsDistraction.KIND, CoopAcademyRuinsDistraction.DATA_SWAP_OPTION, "rdsm-planet", -1);
            assertEquals("REFUSED", new CareerTransfers(save, "local").apply("B", effect, fee.actor));
            assertEquals(16f, fee.supplies);
            assertEquals("APPLIED", new CareerTransfers(save, "local").apply("A", effect, fee.actor));
            assertEquals("APPLIED", new CareerTransfers(save, "local").apply("A", effect, fee.actor));
            assertEquals(6f, fee.supplies);
            assertEquals(1, fee.points);
            assertEquals(70L, fee.bonus);
            assertEquals(60L, fee.deferred);
        } finally {
            Global.setSector(previous);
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
        return relay(x, disabled, false, false);
    }

    private static SectorEntityToken relay(float x, boolean disabled, boolean expired, boolean retiring) {
        var memory = ApiProxies.memory(new HashMap<>(Map.of("$objectiveNonFunctional", disabled)));
        return proxy(SectorEntityToken.class, (method, args) -> switch (method) {
            case "getMemoryWithoutUpdate" -> memory;
            case "getLocationInHyperspace" -> new Vector2f(x, 0);
            case "isAlive" -> !expired;
            case "isExpired" -> expired;
            case "hasTag" -> retiring && com.fs.starfarer.api.impl.campaign.ids.Tags.FADING_OUT_AND_EXPIRING.equals(args[0]);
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
