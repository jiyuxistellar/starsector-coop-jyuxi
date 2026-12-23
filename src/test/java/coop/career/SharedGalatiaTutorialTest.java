package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.MutableMarketStatsAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.impl.campaign.JumpPointInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.submarkets.StoragePlugin;
import com.fs.starfarer.api.impl.campaign.tutorial.CampaignTutorialScript;
import com.fs.starfarer.api.impl.campaign.tutorial.TutorialMissionIntel;
import com.fs.starfarer.api.impl.campaign.tutorial.TutorialMissionIntel.TutorialMissionStage;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import coop.fleet.CoopGuestMirrorHandle;
import coop.newgame.CoopOpeningTutorial;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class SharedGalatiaTutorialTest {
    private static final String ALPHA = "galatia_jump_point_alpha";
    private static final String FRINGE = "galatia_jump_point_fringe";
    private static final String UNSTABLE = JumpPointInteractionDialogPluginImpl.UNSTABLE_KEY;
    private static final String READY = JumpPointInteractionDialogPluginImpl.CAN_STABILIZE;

    @Test void allGuestSeatsCanOrderAndStabilizeEitherOriginalGateBeforeHyperspaceOpens() throws Exception {
        var previous = Global.getSector();
        var previousSettings = Global.getSettings();
        try {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            for (String actor : List.of("A", "B", "C")) for (String id : List.of(ALPHA, FRINGE)) {
                CoopGuestMirrorHandle.clear();
                var world = new World();
                var orders = new CareerTransfers(world.save, "H");
                var tutorial = new SharedGalatiaTutorial(world.sector, "H", orders);
                world.flags.set(CampaignTutorialScript.USE_TUTORIAL_RESPAWN, true);
                world.phase(TutorialMissionStage.RECOVERED_SHIPS);
                for (String seat : List.of("A", "B", "C"))
                    CoopGuestMirrorHandle.publish(seat, world.fleet(actor.equals(seat) ? 0 : 5000));

                assertTrue(CoopOpeningTutorial.openingInProgress(world.sector, world.flags));
                assertTrue(CoopOpeningTutorial.canShareMission(world.sector));
                var update = tutorial.card(actor);
                assertEquals(List.of("STABILIZE_ORDER"), update.choices().stream().map(CareerBoard.Choice::id).toList());
                for (String seat : List.of("A", "B", "C"))
                    if (!actor.equals(seat)) assertTrue(tutorial.card(seat).choices().isEmpty());
                assertNull(tutorial.card("H"));
                assertEquals("已提交本人完成的教程步骤", tutorial.execute(actor, update, "STABILIZE_ORDER"));
                assertEquals("GO_STABILIZE", world.flags.get(TutorialMissionIntel.TUT_STAGE));
                assertEquals(1, orders.pending(actor).size());
                var fitting = orders.pending(actor).get(0);
                assertEquals(SharedGalatiaTutorial.FITTING, fitting.kind());
                for (String seat : List.of("H", "A", "B", "C")) if (!actor.equals(seat)) {
                    assertTrue(orders.pending(seat).isEmpty());
                    assertEquals("REFUSED", orders.apply(seat, fitting, world.fleet(0)));
                }

                String selected = ALPHA.equals(id) ? "ALPHA" : "FRINGE";
                String other = ALPHA.equals(id) ? FRINGE : ALPHA;
                CoopGuestMirrorHandle.publish(actor, world.fleet(world.sites.get(id).getLocation().x));
                var gate = tutorial.card(actor);
                assertEquals(List.of(selected), gate.choices().stream().map(CareerBoard.Choice::id).toList());
                assertEquals("已提交本人完成的教程步骤", tutorial.execute(actor, gate, selected));
                assertEquals(1f, world.gates.get(id).getExpire(UNSTABLE));
                assertEquals(0f, world.gates.get(other).getExpire(UNSTABLE));
                assertFalse(world.gates.get(id).getBoolean(READY));
                assertTrue(world.gates.get(other).getBoolean(READY));
                assertNotEquals("已提交本人完成的教程步骤", tutorial.execute(actor, gate, selected));

                var replica = new World();
                var client = new SharedGalatiaTutorial(replica.sector, "H", new CareerTransfers(replica.save, actor));
                client.apply(actor, tutorial.snapshot());
                assertEquals("GO_STABILIZE", replica.flags.get(TutorialMissionIntel.TUT_STAGE));
                assertTrue(replica.gates.get(id).getBoolean(UNSTABLE));
                assertFalse(replica.gates.get(id).getBoolean(READY));
                assertFalse(replica.scripts.contains(replica.mission));
                client.restoreScript();
                assertTrue(replica.scripts.contains(replica.mission));
            }
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
            Global.setSettings(previousSettings);
        }
    }

    static final class World {
        final Map<String, Object> save = new HashMap<>();
        final Map<String, SectorEntityToken> sites = new HashMap<>();
        final Map<String, MemoryAPI> gates = new HashMap<>();
        final List<Object> scripts = new ArrayList<>();
        final List<Object> intel = new ArrayList<>();
        final List<Object> listeners = new ArrayList<>();
        final List<MarketAPI> admittedMarkets = new ArrayList<>();
        final MemoryAPI flags = memory(new HashMap<>());
        final MemoryAPI playerMemory = memory(new HashMap<>());
        final StarSystemAPI system = proxy(StarSystemAPI.class, (name, args) -> switch (name) {
            case "getEntityById" -> sites.get(args[0]);
            case "getEntitiesWithTag" -> sites.values().stream().filter(site -> site.hasTag((String) args[0])).toList();
            case "hasTag" -> Tags.SYSTEM_CUT_OFF_FROM_HYPER.equals(args[0]) && isCutOff();
            case "removeTag" -> { cutOff = false; yield null; }
            case "getFleets" -> List.of();
            default -> null;
        });
        final SectorAPI sector;
        final TutorialMissionIntel mission;
        final PersonAPI jangalaCommander;
        final MarketAPI jangalaMarket;
        final PlanetAPI jangala;
        final StarSystemAPI corvus;
        final Map<String, Float> standings = new HashMap<>();
        CampaignFleetAPI localFleet;
        StoragePlugin storage;
        boolean cutOff = true;
        boolean paused;

        World() {
            var directory = proxy(CommDirectoryAPI.class, (name, args) -> null);
            var submarket = proxy(SubmarketAPI.class, (name, args) -> "getPlugin".equals(name) ? storage : null);
            var marketMemory = memory(new HashMap<>());
            var dynamic = proxy(DynamicStatsAPI.class, (name, args) -> "getMod".equals(name) ? new StatBonus() : null);
            var stats = proxy(MutableMarketStatsAPI.class, (name, args) -> "getDynamic".equals(name) ? dynamic : null);
            var market = proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getCommDirectory" -> directory;
                case "getSubmarket" -> storage == null ? null : submarket;
                case "getMemoryWithoutUpdate" -> marketMemory;
                case "getStats" -> stats;
                default -> null;
            });
            FactionAPI[] nativeFaction = new FactionAPI[1];
            nativeFaction[0] = proxy(FactionAPI.class, (name, args) -> switch (name) {
                case "getId" -> Factions.HEGEMONY;
                case "getRelToPlayer" -> proxy(RelationshipAPI.class, (method, unused) -> 0f);
                case "createRandomPerson" -> person(nativeFaction[0], standings, "contact." + UUID.randomUUID());
                case "pickRandomShipName" -> "Stock tutorial wreck";
                default -> null;
            });
            var faction = nativeFaction[0];
            for (String id : List.of("ancyra", "pontus", "tetra", "derinkuyu_station", "galatia_probe",
                    ALPHA, FRINGE, "tutorial_security_detachment", "ancyra_relay")) {
                var position = new Vector2f(ALPHA.equals(id) ? 1000 : FRINGE.equals(id) ? 2000 : 0, 0);
                var mem = gateMemory();
                if (ALPHA.equals(id) || FRINGE.equals(id)) { mem.set(UNSTABLE, true); gates.put(id, mem); }
                var type = List.of("ancyra", "pontus", "tetra").contains(id) ? PlanetAPI.class : SectorEntityToken.class;
                sites.put(id, proxy(type, (name, args) -> switch (name) {
                    case "getId" -> id;
                    case "getLocation" -> position;
                    case "getLocationInHyperspace" -> new Vector2f(500_000f, 0);
                    case "getContainingLocation" -> system;
                    case "getMarket" -> market;
                    case "getFaction" -> faction;
                    case "getMemoryWithoutUpdate" -> mem;
                    case "isAlive" -> true;
                    default -> null;
                }));
            }
            var manager = proxy(IntelManagerAPI.class, (name, args) -> switch (name) {
                case "addIntel" -> { intel.add(args[0]); yield null; }
                case "getIntel" -> intel;
                case "hasIntel" -> intel.contains(args[0]);
                default -> null;
            });
            jangalaCommander = person(faction, standings, "jangala." + UUID.randomUUID());
            var entry = proxy(CommDirectoryEntryAPI.class, (name, args) -> switch (name) {
                case "getEntryData" -> jangalaCommander;
                case "getType" -> CommDirectoryEntryAPI.EntryType.PERSON;
                default -> null;
            });
            var reports = proxy(CommDirectoryAPI.class, (name, args) -> switch (name) {
                case "getEntriesCopy" -> List.of(entry);
                case "getEntryForPerson" -> args[0] == jangalaCommander ? entry : null;
                default -> null;
            });
            jangalaMarket = proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getId" -> "jangala";
                case "getFactionId" -> Factions.HEGEMONY;
                case "getFaction" -> faction;
                case "getCommDirectory" -> reports;
                case "isInEconomy" -> true;
                default -> null;
            });
            jangala = proxy(PlanetAPI.class, (name, args) -> switch (name) {
                case "getId" -> "jangala";
                case "getMarket" -> jangalaMarket;
                case "getActivePerson" -> jangalaCommander;
                case "getLocationInHyperspace" -> new Vector2f(8_000f, 0);
                default -> null;
            });
            corvus = proxy(StarSystemAPI.class,
                    (name, args) -> "getEntityById".equals(name) && "jangala".equals(args[0]) ? jangala : null);
            var economy = proxy(EconomyAPI.class, (name, args) -> switch (name) {
                case "getMarket" -> "jangala".equals(args[0]) ? jangalaMarket : null;
                case "addMarket" -> { admittedMarkets.add((MarketAPI) args[0]); yield null; }
                default -> null;
            });
            var listenerManager = proxy(ListenerManagerAPI.class, (name, args) -> switch (name) {
                case "getListeners" -> listeners.stream().filter(((Class<?>) args[0])::isInstance).toList();
                case "addListener" -> { listeners.add(args[0]); yield null; }
                case "removeListener" -> { listeners.remove(args[0]); yield null; }
                default -> null;
            });
            var clock = proxy(CampaignClockAPI.class, (name, args) -> "getTimestamp".equals(name) ? 1_000L : null);
            var character = proxy(CharacterDataAPI.class, (name, args) -> null);
            var hints = proxy(com.fs.starfarer.api.ui.HintPanelAPI.class, (name, args) -> null);
            var ui = proxy(CampaignUIAPI.class, (name, args) -> "getHintPanel".equals(name) ? hints : null);
            var playerFaction = proxy(FactionAPI.class, (name, args) ->
                    "getRelationship".equals(name) ? standings.getOrDefault((String) args[0], 0f) : null);
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getStarSystem" -> "Corvus".equals(args[0]) ? corvus : system;
                case "getEntityById" -> sites.get(args[0]);
                case "getFaction" -> faction;
                case "getPlayerFaction" -> playerFaction;
                case "getPlayerFleet" -> localFleet;
                case "getPlayerMemoryWithoutUpdate" -> playerMemory;
                case "isPaused" -> paused;
                case "getListenerManager" -> listenerManager;
                case "getEconomy" -> economy;
                case "getClock" -> clock;
                case "getMemoryWithoutUpdate" -> flags;
                case "getCampaignUI" -> ui;
                case "getIntelManager" -> manager;
                case "getPersistentData" -> save;
                case "getCharacterData" -> character;
                case "getScripts" -> scripts;
                case "hasScript" -> scripts.stream().anyMatch(((Class<?>) args[0])::isInstance);
                case "addScript" -> { scripts.add(args[0]); yield null; }
                case "removeScript" -> { scripts.remove(args[0]); yield null; }
                case "adjustPlayerReputation" -> {
                    var impact = (CustomRepImpact) ((RepActionEnvelope) args[0]).param;
                    String subject = args[1] instanceof PersonAPI person ? person.getId() : (String) args[1];
                    standings.merge(subject, impact.delta, Float::sum);
                    yield new ReputationAdjustmentResult(impact.delta);
                }
                default -> null;
            });
            Global.setSector(sector);
            mission = new TutorialMissionIntel();
        }

        boolean isCutOff() { return cutOff; }

        void phase(TutorialMissionStage phase) throws ReflectiveOperationException {
            var field = TutorialMissionIntel.class.getDeclaredField("stage");
            field.setAccessible(true);
            field.set(mission, phase);
        }

        CampaignFleetAPI fleet(float x) {
            var position = new Vector2f(x, 0);
            return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getContainingLocation" -> system;
                case "getLocation" -> position;
                default -> null;
            });
        }
    }

    private static PersonAPI person(FactionAPI faction, Map<String, Float> standings, String id) {
        var flags = memory(new HashMap<>());
        var relation = proxy(RelationshipAPI.class, (name, args) -> "getRel".equals(name) ? standings.getOrDefault(id, 0f) : null);
        return proxy(PersonAPI.class, (name, args) -> switch (name) {
            case "getId" -> id;
            case "getNameString" -> "Galatia contact";
            case "getName" -> new FullName("Original", "Commander", FullName.Gender.FEMALE);
            case "getPost" -> "Station Commander";
            case "getPostId" -> Ranks.POST_STATION_COMMANDER;
            case "getFaction" -> faction;
            case "getRelToPlayer" -> relation;
            case "getMemoryWithoutUpdate" -> flags;
            default -> null;
        });
    }

    private static MemoryAPI gateMemory() {
        var values = new HashMap<String, Object>();
        var timers = new HashMap<String, Float>();
        return proxy(MemoryAPI.class, (name, args) -> switch (name) {
            case "set" -> { values.put((String) args[0], args[1]); yield null; }
            case "unset" -> { values.remove(args[0]); timers.remove(args[0]); yield null; }
            case "getBoolean" -> Boolean.TRUE.equals(values.get(args[0]));
            case "contains" -> values.containsKey(args[0]);
            case "getExpire" -> timers.getOrDefault(args[0], 0f);
            case "expire" -> { timers.put((String) args[0], (Float) args[1]); yield null; }
            default -> null;
        });
    }
}
