package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.rules.RulesAPI;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import com.fs.starfarer.api.fleet.ShipRolePick;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.misc.BreadcrumbIntelV2;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.DomainSurveyDerelictSpecial;
import com.fs.starfarer.api.impl.combat.threat.DisposableThreatFleetManager;
import com.fs.starfarer.api.impl.combat.threat.ThreatFleetBehaviorScript;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import coop.campaign.CoopStoryChainGate;
import coop.presence.CoopPresenceRegistry;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.*;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativeDeepSpaceTest {
    private final SettingsAPI settings = Global.getSettings();
    private final FactoryAPI factory = Global.getFactory();
    private final SectorAPI sector = Global.getSector();

    @AfterEach void restore() {
        CoopPresenceRegistry.clear();
        Global.setSettings(settings);
        Global.setFactory(factory);
        Global.setSector(sector);
    }

    @Test void aNativeProbeClueAndStationSalvageRetainOneCargoReceiptAcrossCompetingVisits() throws Exception {
        checkSalvage(Entities.DERELICT_SURVEY_PROBE, Factions.DERELICT, new SpecialItemData("coronal_portal", null));
        checkSalvage(Entities.STATION_RESEARCH, Factions.REMNANTS, new SpecialItemData("synchrotron", null));
    }

    private void checkSalvage(String type, String faction, SpecialItemData item) throws Exception {
        var spec = new SalvageEntityGenDataSpec(new JSONObject().put("id", type).put("stationRole", "")
                .put("rating", 1f).put("xpSalvage", 0f));
        spec.getTags().add(Tags.SALVAGE_ENTITY_NO_DEBRIS);
        Global.setSettings(proxy(SettingsAPI.class, (key, args) -> switch (key) {
            case "getColor" -> Color.WHITE;
            case "getSpec" -> spec;
            default -> null;
        }));
        Global.setFactory(proxy(FactoryAPI.class, (key, args) -> "createCargo".equals(key)
                ? new SharedPlanetRuinsTest.Hold(0).cargo : null));
        var host = new Site(type, faction);
        var a = new Site(type, faction);
        var b = new Site(type, faction);

        Global.setSector(a.sector);
        assertTrue(SharedWreckSalvage.matches(a.sector, a.dialog, "salPerform"));
        assertFalse(CoopCareerIntel.wreck(a.sector, a.dialog, a.scopes, "salPerform", false));
        a.global.set(CoopStoryChainGate.GUEST_MEMORY_FLAG, true);
        assertTrue(CoopCareerIntel.wreck(a.sector, a.dialog, a.scopes, "salPerform", false));
        if (Entities.DERELICT_SURVEY_PROBE.equals(type)) {
            var clue = new DomainSurveyDerelictSpecial.DomainSurveyDerelictSpecialData(
                    DomainSurveyDerelictSpecial.SpecialType.LOCATION_SURVEY_SHIP);
            clue.entityId = a.parent.getId();
            a.siteMemory.set(MemFlags.SALVAGE_SPECIAL_DATA, clue);
            var nativeClue = clue.createSpecialPlugin();
            nativeClue.init(a.dialog, clue);
            assertTrue(nativeClue.isDone());
            assertEquals(1, a.intel.size());
            assertInstanceOf(BreadcrumbIntelV2.class, a.intel.get(0));
            assertTrue(a.messages.stream().anyMatch(line -> line.contains("Survey Ship")));
        }

        var caller = host.mirror;
        var attempt = new SharedWreckSalvage.Attempt(host.entity.getId(), UUID.randomUUID().toString(), "salPerform");
        host.siteMemory.set("$hasDefenders", true);
        assertEquals("DENIED", SharedWreckSalvage.arbitrate(host.sector, "A", caller, attempt, "CLAIM", 10));
        host.siteMemory.unset("$hasDefenders");
        host.siteMemory.set("$defenderFleetDefeated", true);
        var originalDrop = new SharedPlanetRuinsTest.Hold(0);
        originalDrop.cargo.addSpecial(item, 1);
        BaseSalvageSpecial.addExtraSalvage(a.entity, originalDrop.cargo);
        BaseSalvageSpecial.addExtraSalvage(b.entity, originalDrop.cargo);
        var concurrent = new SharedWreckSalvage.Attempt(host.entity.getId(), UUID.randomUUID().toString(), "salPerform");
        a.select("A", (request, verb) -> {
            String result = SharedWreckSalvage.arbitrate(host.sector, "A", caller, request, verb, 20);
            if ("BEGIN".equals(verb)) {
                assertEquals("DENIED", SharedWreckSalvage.arbitrate(host.sector, "B", caller, concurrent, "CLAIM", 21));
            }
            return result;
        });
        assertTrue(a.entity.hasTag(Tags.FADING_OUT_AND_EXPIRING));
        assertTrue(host.entity.hasTag(Tags.FADING_OUT_AND_EXPIRING));
        assertEquals(List.of("PostSalvagePerform"), a.nativeTriggers);
        assertEquals(0, a.hold.count(item));

        b.select("B", (request, verb) -> SharedWreckSalvage.arbitrate(host.sector, "B", caller, request, verb, 25));
        assertTrue(b.entity.hasTag(Tags.FADING_OUT_AND_EXPIRING));
        assertTrue(b.nativeTriggers.isEmpty());
        assertTrue(WreckLootReceipts.cards(b.sector, b.transfers(), "B").isEmpty());
        assertEquals(0, b.hold.count(item));

        var cards = WreckLootReceipts.cards(a.sector, a.transfers(), "A");
        assertEquals(1, cards.size());
        var rejoined = new Site(type, faction);
        WreckLootReceipts.restore(rejoined.sector, "A", WreckLootReceipts.portable(a.sector, "A")).run();
        Global.setSector(rejoined.sector);
        assertEquals("打捞物资已入舱", WreckLootReceipts.claim(rejoined.sector, rejoined.transfers(), "A", cards.get(0), "CLAIM"));
        WreckLootReceipts.claim(rejoined.sector, rejoined.transfers(), "A", cards.get(0), "CLAIM");
        assertEquals(1, rejoined.hold.count(item));
        assertTrue(WreckLootReceipts.cards(rejoined.sector, rejoined.transfers(), "A").isEmpty());
    }

    @Test void theNativeThreatManagerSelectsTheRemoteAbyssAndCreatesItsOwnHostileFleet() {
        var spawned = new ArrayList<CampaignFleetAPI>();
        var scripts = new ArrayList<EveryFrameScript>();
        var assignments = new ArrayList<FleetAssignment>();
        var center = proxy(SectorEntityToken.class, (key, args) -> "getLocation".equals(key) ? new Vector2f() : null);
        var abyss = proxy(StarSystemAPI.class, (key, args) -> switch (key) {
            case "getId" -> "abyss-system";
            case "getLocation" -> new Vector2f(250_000, 250_000);
            case "hasTag" -> Tags.SYSTEM_CAN_SPAWN_THREAT.equals(args[0]);
            case "getFleets" -> spawned;
            case "createToken" -> center;
            case "addEntity" -> { spawned.add((CampaignFleetAPI) args[0]); yield null; }
            default -> null;
        });
        var faction = proxy(FactionAPI.class, (key, args) -> switch (key) {
            case "getId" -> Factions.THREAT;
            case "getFleetTypeName" -> "Threat Fleet";
            case "pickShip" -> List.of(new ShipRolePick("threat-test-wing"));
            default -> null;
        });
        var threatMemory = memory(new LinkedHashMap<>());
        var hulls = new ArrayList<String>();
        var data = proxy(FleetDataAPI.class, (key, args) -> switch (key) {
            case "getMembersListCopy" -> List.<FleetMemberAPI>of();
            case "addFleetMember" -> { hulls.add((String) args[0]); yield null; }
            default -> null;
        });
        var threat = proxy(CampaignFleetAPI.class, (key, args) -> switch (key) {
            case "getMemoryWithoutUpdate" -> threatMemory;
            case "getDetectedRangeMod" -> new StatBonus();
            case "getFleetData" -> data;
            case "getFaction" -> faction;
            case "getLocation" -> new Vector2f();
            case "addScript" -> { scripts.add((EveryFrameScript) args[0]); yield null; }
            case "addAssignment" -> { assignments.add((FleetAssignment) args[0]); yield null; }
            default -> null;
        });
        var host = proxy(CampaignFleetAPI.class, (key, args) -> switch (key) {
            case "getLocation", "getLocationInHyperspace" -> new Vector2f();
            default -> null;
        });
        var guest = proxy(CampaignFleetAPI.class, (key, args) -> "getLocationInHyperspace".equals(key) ? abyss.getLocation() : null);
        var listeners = proxy(ListenerManagerAPI.class, (key, args) -> null);
        Global.setSettings(proxy(SettingsAPI.class, (key, args) -> switch (key) {
            case "getVersionString" -> "Starsector 0.98a-RC8";
            case "getFloat" -> "unitsPerLightYear".equals(args[0]) ? 2000f : 0f;
            default -> null;
        }));
        Global.setFactory(proxy(FactoryAPI.class, (key, args) -> {
            if (!"createEmptyFleet".equals(key)) return null;
            assertEquals(Factions.THREAT, args[0]);
            return threat;
        }));
        Global.setSector(proxy(SectorAPI.class, (key, args) -> switch (key) {
            case "getFaction" -> faction;
            case "getPlayerFleet" -> host;
            case "getStarSystems" -> List.of(abyss);
            case "getListenerManager" -> listeners;
            case "getHyperspace" -> proxy(LocationAPI.class, (method, unused) -> "getTerrainCopy".equals(method) ? List.of() : null);
            default -> null;
        }));
        var manager = new ThreatManager();
        assertNull(manager.pick());
        CoopPresenceRegistry.set(guest);
        assertSame(abyss, manager.pick());
        assertSame(threat, manager.spawn(abyss));
        assertEquals(List.of(threat), spawned);
        assertInstanceOf(ThreatFleetBehaviorScript.class, scripts.get(0));
        assertEquals(List.of(FleetAssignment.PATROL_SYSTEM), assignments);
        assertTrue(threatMemory.getBoolean(MemFlags.MEMORY_KEY_MAKE_HOSTILE));
        assertTrue(threatMemory.getBoolean(MemFlags.MAY_GO_INTO_ABYSS));
        assertFalse(hulls.isEmpty());
        assertSame(abyss, manager.pick());
        CoopPresenceRegistry.clear();
        assertNull(manager.pick());
    }

    private static final class ThreatManager extends DisposableThreatFleetManager {
        StarSystemAPI pick() { return pickCurrentSpawnLocation(); }
        CampaignFleetAPI spawn(StarSystemAPI system) { currSpawnLoc = system; return spawnFleetImpl(); }
    }

    private static final class Site {
        final Map<String, Object> save = new LinkedHashMap<>();
        final MemoryAPI global = memory(new LinkedHashMap<>());
        final MemoryAPI siteMemory = memory(new LinkedHashMap<>(Map.of(MemFlags.SALVAGE_SEED, 45L)));
        final Map<String, MemoryAPI> scopes = Map.of(MemKeys.ENTITY, siteMemory);
        final List<Object> intel = new ArrayList<>();
        final List<String> messages = new ArrayList<>();
        final List<String> nativeTriggers = new ArrayList<>();
        final SharedPlanetRuinsTest.Hold hold = new SharedPlanetRuinsTest.Hold(200);
        final Set<String> tags = new HashSet<>(Set.of(Tags.SALVAGEABLE));
        final StarSystemAPI location = proxy(StarSystemAPI.class, (key, args) -> switch (key) {
            case "getId" -> "far-system";
            case "getNameWithLowercaseType" -> "Abyss system";
            default -> null;
        });
        final CustomCampaignEntityAPI parent;
        final CustomCampaignEntityAPI entity;
        final CampaignFleetAPI mirror;
        final SectorAPI sector;
        final InteractionDialogAPI dialog;

        Site(String type, String factionId) {
            var faction = proxy(FactionAPI.class, (key, args) -> "getId".equals(key) ? factionId : null);
            var parentSpec = proxy(CustomEntitySpecAPI.class, (key, args) -> "Survey Ship");
            parent = proxy(CustomCampaignEntityAPI.class, (key, args) -> switch (key) {
                case "getId" -> "survey-ship";
                case "getCustomEntitySpec" -> parentSpec;
                case "getContainingLocation" -> location;
                case "hasSensorProfile" -> true;
                default -> null;
            });
            entity = proxy(CustomCampaignEntityAPI.class, (key, args) -> switch (key) {
                case "getId" -> "stock-" + type;
                case "getCustomEntityType" -> type;
                case "getFaction" -> faction;
                case "getMemoryWithoutUpdate" -> siteMemory;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                case "getDropValue", "getDropRandom" -> List.of();
                case "hasTag" -> tags.contains(args[0]);
                case "addTag" -> { tags.add((String) args[0]); yield null; }
                case "isAlive" -> true;
                default -> null;
            });
            var dynamic = proxy(DynamicStatsAPI.class, (key, args) -> switch (key) {
                case "getValue" -> 1f;
                case "getStat" -> new MutableStat(0f);
                default -> null;
            });
            var stats = proxy(MutableFleetStatsAPI.class, (key, args) -> switch (key) {
                case "getDynamic" -> dynamic;
                case "getDetectedRangeMod" -> new StatBonus();
                default -> null;
            });
            var fleetData = proxy(FleetDataAPI.class, (key, args) -> "getMembersListCopy".equals(key) ? List.of() : null);
            mirror = proxy(CampaignFleetAPI.class, (key, args) -> switch (key) {
                case "getCargo" -> hold.cargo;
                case "getStats" -> stats;
                case "getFleetData" -> fleetData;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f(10, 10);
                case "isAlive" -> true;
                default -> null;
            });
            var text = proxy(TextPanelAPI.class, (key, args) -> {
                if ("addParagraph".equals(key)) messages.add((String) args[0]);
                return null;
            });
            var options = proxy(OptionPanelAPI.class, (key, args) -> null);
            var visual = proxy(VisualPanelAPI.class, (key, args) -> {
                assertNotEquals("showLoot", key);
                return null;
            });
            var dialogPlugin = proxy(InteractionDialogPlugin.class, (key, args) -> "getMemoryMap".equals(key) ? scopes : null);
            dialog = proxy(InteractionDialogAPI.class, (key, args) -> switch (key) {
                case "getInteractionTarget" -> entity;
                case "getTextPanel" -> text;
                case "getOptionPanel" -> options;
                case "getVisualPanel" -> visual;
                case "getPlugin" -> dialogPlugin;
                default -> null;
            });
            var intelManager = proxy(IntelManagerAPI.class, (key, args) -> {
                if ("addIntel".equals(key)) intel.add(args[0]);
                return null;
            });
            var rules = proxy(RulesAPI.class, (key, args) -> {
                if ("getBestMatching".equals(key)) nativeTriggers.add((String) args[1]);
                if ("performTokenReplacement".equals(key)) return args[1];
                return null;
            });
            var listeners = proxy(ListenerManagerAPI.class, (key, args) -> "getListeners".equals(key) ? List.of() : null);
            var commodity = proxy(CommoditySpecAPI.class, (key, args) -> "getLowerCaseName".equals(key) ? "salvage material" : null);
            var economy = proxy(EconomyAPI.class, (key, args) -> "getCommoditySpec".equals(key) ? commodity : null);
            sector = proxy(SectorAPI.class, (key, args) -> switch (key) {
                case "getEntityById" -> entity.getId().equals(args[0]) ? entity : parent.getId().equals(args[0]) ? parent : null;
                case "getPlayerFleet" -> mirror;
                case "getPlayerFaction" -> faction;
                case "getListenerManager" -> listeners;
                case "getIntelManager" -> intelManager;
                case "getRules" -> rules;
                case "getEconomy" -> economy;
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> global;
                default -> null;
            });
        }

        void select(String player, SharedWreckSalvage.Route route) {
            Global.setSector(sector);
            SharedWreckSalvage.execute(sector, player, dialog, scopes, "salPerform", route);
        }

        CareerTransfers transfers() { return new CareerTransfers(save, "deep-space"); }
    }
}
