package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.GenericPluginManagerAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import exerelin.campaign.intel.groundbattle.GroundBattleIntel;
import exerelin.campaign.intel.missions.GroundBattleTutorial;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.lwjgl.util.vector.Vector2f;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexGroundTutorialRecoveryTest {
    @Test void theNamedOriginalBattleRecoversItsListenerAndCompletesOnlyTheCorrectDefence() {
        var before = Global.getSector();
        var settings = Global.getSettings();
        var factory = Global.getFactory();
        var definitions = new JSONObject(Map.of("industries", new JSONObject(), "conditions", new JSONObject(),
                "abilities", new JSONObject(), "unitTypes", new JSONObject(), "plugins", new JSONObject(),
                "natoAlphabet", new JSONArray(), "builtInFactions", new JSONArray()));
        Global.setSettings(proxy(SettingsAPI.class, (method, args) -> switch (method) {
            case "getMergedJSONForMod" -> definitions;
            case "getMergedSpreadsheetDataForMod" -> new JSONArray();
            case "getColor" -> java.awt.Color.WHITE;
            case "getFloat" -> 3f;
            default -> null;
        }));
        Global.setFactory(CareerEngineFixture.factory());
        try {
            var save = new LinkedHashMap<String,Object>();
            var fixture = CareerEngineFixture.sector(save, new ArrayList<>());
            var registered = new ArrayList<>();
            var campaignScripts = new ArrayList<EveryFrameScript>();
            var patrolScripts = new ArrayList<EveryFrameScript>();
            var originalFleets = new ArrayList<CampaignFleetAPI>();
            var originalSystem = proxy(LocationAPI.class, (name, args) -> "getFleets".equals(name) ? originalFleets : null);
            var farAway = proxy(LocationAPI.class, (name, args) -> null);
            var host = captain(farAway);
            var localHost = new AtomicReference<CampaignFleetAPI>();
            var clock = proxy(CampaignClockAPI.class, (name, args) -> "convertToDays".equals(name) ? args[0] : null);
            var pirates = proxy(FactionAPI.class, (name, args) -> "getId".equals(name) ? GroundBattleTutorial.ENEMY_FACTION : null);
            var listeners = proxy(ListenerManagerAPI.class, (name, args) -> switch (name) {
                case "addListener" -> { registered.add(args[0]); yield null; }
                case "removeListener" -> { registered.remove(args[0]); yield null; }
                case "hasListener" -> registered.contains(args[0]);
                default -> null;
            });
            var engine = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getIntelManager" -> fixture.getIntelManager();
                case "getListenerManager" -> listeners;
                case "getMemoryWithoutUpdate" -> fixture.getMemoryWithoutUpdate();
                case "getGenericPlugins" -> proxy(GenericPluginManagerAPI.class, (method, values) -> null);
                case "getScripts" -> List.copyOf(campaignScripts);
                case "getPlayerFleet" -> localHost.get();
                case "getClock" -> clock;
                case "getFaction" -> GroundBattleTutorial.ENEMY_FACTION.equals(args[0]) ? pirates : null;
                case "addScript" -> { campaignScripts.add((EveryFrameScript) args[0]); yield null; }
                default -> null;
            });
            Global.setSector(engine);
            var entity = proxy(SectorEntityToken.class, (name, args) -> name.equals("getId") ? "ilm-center" : null);
            var market = proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> "ilm";
                case "getPrimaryEntity" -> entity;
                default -> null;
            });
            var planet = proxy(PlanetAPI.class, (name, args) -> switch (name) {
                case "getMarket" -> market;
                case "getContainingLocation" -> originalSystem;
                default -> null;
            });
            var victory = new Defence(market);
            localHost.set(host);
            var quest = new Tutorial(planet, victory);
            engine.getIntelManager().addIntel(victory);
            for (String other : List.of("H", "B", "C")) NexMissionSite.resumeTutorial(engine, quest, other);
            assertFalse(engine.getListenerManager().hasListener(quest));
            assertTrue(campaignScripts.isEmpty());

            var a = captain(originalSystem);
            var b = captain(originalSystem);
            var c = captain(originalSystem);
            CoopGuestMirrorHandle.publish("A", a);
            CoopGuestMirrorHandle.publish("B", b);
            CoopGuestMirrorHandle.publish("C", c);
            var doNotAttack = new ArrayList<>();
            var nextTarget = new AtomicReference<CampaignFleetAPI>(host);
            var aggressive = memory(new HashMap<>());
            aggressive.set(GroundBattleTutorial.MEM_KEY_ENEMY_FLEET, true);
            aggressive.set(MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE, true);
            aggressive.set(MemFlags.FLEET_IGNORES_OTHER_FLEETS, true);
            var ai = proxy(CampaignFleetAIAPI.class, (name, args) -> switch (name) {
                case "doNotAttack" -> { doNotAttack.add(args[0]); yield null; }
                default -> null;
            });
            var assignment = proxy(FleetAssignmentDataAPI.class, (name, args) -> switch (name) {
                case "getAssignment" -> FleetAssignment.INTERCEPT;
                case "getTarget" -> nextTarget.get();
                default -> null;
            });
            var originalPatrol = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getFaction" -> pirates;
                case "getMemoryWithoutUpdate" -> aggressive;
                case "getAI" -> ai;
                case "getCurrentAssignment" -> nextTarget.get() == null ? null : assignment;
                case "getContainingLocation" -> originalSystem;
                case "removeFirstAssignment" -> { nextTarget.set(null); yield null; }
                case "addAssignmentAtStart" -> { nextTarget.set((CampaignFleetAPI) args[1]); yield null; }
                case "addScript" -> { patrolScripts.add((EveryFrameScript) args[0]); yield null; }
                case "hasScriptOfClass" -> patrolScripts.stream().anyMatch(((Class<?>) args[0])::isInstance);
                default -> null;
            });
            originalFleets.add(originalPatrol);
            var unrelated = captain(originalSystem);
            originalFleets.add(unrelated);
            NexMissionSite.resumeTutorial(engine, quest, "A");
            NexMissionSite.resumeTutorial(engine, quest, "A");
            assertTrue(engine.getListenerManager().hasListener(quest));
            assertTrue(engine.getListenerManager().hasListener(victory));
            assertEquals(List.of(victory), campaignScripts);
            assertSame(a, nextTarget.get());
            assertEquals(1, patrolScripts.size());
            assertFalse(aggressive.getBoolean(MemFlags.FLEET_IGNORES_OTHER_FLEETS));
            assertTrue(doNotAttack.containsAll(List.of(host, b, c)));
            assertFalse(doNotAttack.contains(a));
            CoopGuestMirrorHandle.clearIfSame("A", a);
            patrolScripts.get(0).advance(.5f);
            assertNull(nextTarget.get());
            var nextA = captain(originalSystem);
            CoopGuestMirrorHandle.publish("A", nextA);
            patrolScripts.get(0).advance(.5f);
            assertSame(nextA, nextTarget.get());
            aggressive.unset(MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE);
            assertTrue(patrolScripts.get(0).isDone());
            engine.getListenerManager().removeListener(quest);
            victory.result(GroundBattleIntel.BattleOutcome.DEFENDER_VICTORY);
            NexMissionSite.resumeTutorial(engine, quest, "B");
            assertEquals(GroundBattleTutorial.Stage.BATTLE, quest.getCurrentStage());
            NexMissionSite.resumeTutorial(engine, quest, "A");
            assertEquals(GroundBattleTutorial.Stage.TALK_TO_CONTACT_AFTER, quest.getCurrentStage());
            assertTrue(NexMissionSite.tutorialStarted(engine, quest, "A"));
            assertFalse(NexMissionSite.tutorialStarted(engine, quest, "B"));

            var defeat = new Defence(market);
            var failed = new Tutorial(planet, defeat);
            defeat.result(GroundBattleIntel.BattleOutcome.ATTACKER_VICTORY);
            NexMissionSite.resumeTutorial(engine, failed, "A");
            assertEquals(GroundBattleTutorial.Stage.FAILED, failed.getCurrentStage());
            assertEquals(GroundBattleTutorial.Stage.TALK_TO_CONTACT_AFTER, quest.getCurrentStage());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setFactory(factory);
            Global.setSector(before);
            Global.setSettings(settings);
        }
    }

    private static CampaignFleetAPI captain(LocationAPI location) {
        var flags = memory(new HashMap<>());
        return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f();
            case "getMemoryWithoutUpdate" -> flags;
            case "isAlive" -> true;
            default -> null;
        });
    }

    @Test void theStockBarOfferAndIlmReinforcementsBelongToTheOriginalCaptain() {
        var rules = new LinkedHashMap<String,Object>();
        var side = proxy(FactionAPI.class, (name, args) -> name.equals("getId") ? Factions.PERSEAN : null);
        var agent = proxy(PersonAPI.class, (name, args) -> switch (name) {
            case "getRankId" -> Ranks.AGENT;
            case "getFaction" -> side;
            default -> null;
        });
        var entity = proxy(SectorEntityToken.class, (name, args) -> name.equals("getActivePerson") ? agent : null);
        var panel = proxy(OptionPanelAPI.class, (name, args) -> name.equals("hasOption") && "nex_gbTut_barEventAccept".equals(args[0]));
        var bar = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
            case "getInteractionTarget" -> entity;
            case "getOptionPanel" -> panel;
            default -> null;
        });
        NexGroundTutorialOffer.advertise(bar, rules);
        assertEquals(true, rules.get("nexGroundTutorial"));
        var world = proxy(SectorAPI.class, (name, args) -> null);
        var offer = new NexGroundTutorialOffer(world, (actor, dock) -> "A".equals(actor));
        offer.observe("B", rules);
        offer.observe("A", Map.of("dockMarket", "ilm", NexMissionWork.TUTORIAL_MARINES, 149));
        assertEquals(149, offer.marineCount("A"));
        assertNull(offer.marineCount("B"));
        var grant = NexPrivateMissions.tutorialAid("original", "A", offer.marineCount("A"));
        assertEquals(40, grant.quantity());
        assertNull(NexPrivateMissions.tutorialAid("original", "A", 150));
        var save = new LinkedHashMap<String,Object>();
        var transfers = new CareerTransfers(save, "H");
        transfers.queue(grant);
        new CareerTransfers(save, "H").queue(grant);
        transfers.acknowledge("B", grant.id(), "APPLIED");
        assertEquals(List.of(grant), transfers.pending("A"));
        assertTrue(transfers.pending("B").isEmpty());
    }

    private static final class Defence extends GroundBattleIntel {
        Defence(MarketAPI market) { super(market, null, null); getCustomData().put(NexMissionSite.TUTOR_OWNER, "A"); }
        void result(BattleOutcome result) { outcome = result; }
    }

    private static final class Tutorial extends GroundBattleTutorial {
        Tutorial(PlanetAPI original, GroundBattleIntel originalBattle) {
            planet = original;
            battle = originalBattle;
            currentStage = Stage.BATTLE;
            doNotEndMission = true;
        }
    }
}
