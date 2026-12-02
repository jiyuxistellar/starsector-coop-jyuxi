package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.SoundPlayerAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.GroundRaidTargetPickerDelegate;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.VisualPanelAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.listeners.GroundRaidObjectivesListener.RaidResultData;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.rules.RulesAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import com.fs.starfarer.api.fleet.MutableMarketStatsAPI;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins.Stage;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.AddRaidObjective.CustomRaidObjective;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.AddRaidObjective.CustomRaidObjectiveAdder;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import coop.campaign.CoopStoryChainGate;
import coop.seed.CoopSeedSync;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static coop.career.CoopGuestGateTransitTest.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopAcademyRuinsGroundRaidTest {
    private SectorAPI priorSector;
    private FactoryAPI priorFactory;
    private SettingsAPI priorSettings;
    private SoundPlayerAPI priorSound;
    private World host, guest;
    private CoopAcademyRuinsMission mission;
    private ResearchCustody custody;
    private CareerTransfers transfers;

    @BeforeEach void campaignSave() throws Exception {
        priorSector = Global.getSector();
        priorFactory = Global.getFactory();
        priorSettings = Global.getSettings();
        priorSound = Global.getSoundPlayer();
        Global.setFactory(proxy(FactoryAPI.class, (name, args) -> switch (name) {
            case "createMemory" -> memory(new HashMap<>());
            case "createCargo" -> proxy(CargoAPI.class, (m, a) -> switch (m) {
                case "getCredits" -> new MutableValue();
                case "isEmpty" -> true;
                default -> null;
            });
            default -> null;
        }));
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
            case "getColor" -> Color.WHITE;
            case "getFloat" -> 100f;
            case "getCommoditySpec" -> proxy(CommoditySpecAPI.class, (m, a) -> "marines");
            default -> null;
        }));
        Global.setSoundPlayer(proxy(SoundPlayerAPI.class, (name, args) -> null));
        host = new World("H", false);
        guest = new World("A", true);
        Global.setSector(host.sector);
        mission = new CoopAcademyRuinsMission();
        mission.setMissionId("gaData");
        mission.setGlobalReference("$gaData_ref");
        set(BaseHubMission.class, "currentStage", Stage.GO_TO_RUINS);
        set(GADataFromRuins.class, "planet", host.site);
        set(GADataFromRuins.class, "target", "library");
        set(GADataFromRuins.class, "variation", GADataFromRuins.Variation.DECIV);
        mission.makeImportant(host.site, "$gaData_targetPlanet", Stage.GO_TO_RUINS);
        mission.connectWithGlobalFlag(Stage.GO_TO_RUINS, Stage.GET_IN_COMMS_RANGE, "$gaData_gotData");
        host.save.put(NativeCareerMissions.REFERENCES, Map.of("raid", mission));
        CareerBoard.table(host.save, "owners").put("raid", "A");
        custody = new ResearchCustody(host.save);
        custody.observe("raid", Stage.GO_TO_RUINS.name(), false, true, "A");
        transfers = new CareerTransfers(host.save, "room");
    }

    @AfterEach void unbind() {
        Global.setSector(priorSector);
        Global.setFactory(priorFactory);
        Global.setSettings(priorSettings);
        Global.setSoundPlayer(priorSound);
    }

    @Test void theActualNativeRaidAndItsRestoredObjectiveAwardDataOnceWithoutTouchingHostMarines() {
        assertFalse(approve("B"));
        assertTrue(approve("A"));
        var effect = transfers.pending("A").get(0);
        assertEquals("WAIT", transfers.apply("A", effect, host.actor));
        assertFalse(CoopAcademyRuinsDistraction.available(host.sector, mission, "raid", "A", host.mirror, custody.get("raid")));
        Global.setSector(guest.sector);
        var personal = new CareerTransfers(guest.save, "room");
        assertEquals("REFUSED", personal.apply("C", effect, guest.actor));
        assertEquals("WAIT", personal.apply("A", effect, guest.actor));
        assertTrue(guest.action("open"));
        assertFalse(CoopAcademyRuinsGroundRaid.rule("open", guest.dialog(guest.other), guest.memoryMap));
        assertTrue(guest.action("prepare"));
        var stockObjective = guest.stockObjective();
        var resolved = guest.temp();
        assertEquals(List.of(stockObjective), resolved.objectives);
        var actualAdder = stockObjective.adder;
        actualAdder.reportRaidObjectivesAchieved(guest.report(stockObjective), guest.dialog, guest.memoryMap);
        assertEquals("WAIT", personal.apply("A", effect, guest.actor), "an objective before native confirmation cannot publish data");
        assertTrue(guest.action("confirm"));
        assertEquals(5000L, guest.xp);
        assertEquals(guest.initialMarines - resolved.marinesLost, guest.marines);
        assertTrue(resolved.marinesLost > 0);
        assertEquals("WAIT", personal.apply("A", effect, guest.actor), "native accounting alone has not completed the objective");
        int consumed = guest.removedMarines;
        actualAdder.reportRaidObjectivesAchieved(guest.report(stockObjective), guest.dialog, guest.memoryMap);
        assertEquals("WAIT", personal.apply("A", effect, guest.actor), "a direct callback cannot replace stock continuation");

        var wrong = new CustomRaidObjective(new CustomRaidObjectiveAdder(null, guest.other, "gaData", "Invalid raid",
                "CoopDecivGroundRaidFinished", 5000, MarketCMD.RaidDangerLevel.LOW, true, null));
        actualAdder.reportRaidObjectivesAchieved(guest.report(wrong), guest.dialog, guest.memoryMap);
        assertEquals("WAIT", personal.apply("A", effect, guest.actor));
        actualAdder.advance(1f);
        assertFalse(guest.listeners.contains(actualAdder));
        guest.siteMemory.unset("$MarketCMD_temp");
        guest.dialog = guest.dialog(guest.site);
        assertTrue(guest.action("menu"));
        assertTrue(guest.listeners.contains(actualAdder), "on reopening the dialog the exact stock objective is restored");
        assertTrue(guest.action("continue"));
        assertEquals("APPLIED", new CareerTransfers(guest.save, "room").apply("A", effect, guest.actor));
        guest.action("confirm");
        guest.action("continue");
        assertEquals(5000L, guest.xp);
        assertEquals(consumed, guest.removedMarines);
        assertFalse(guest.global.getBoolean("$gaData_gotData"), "the guest's native private global is not the shared mission");

        Global.setSector(host.sector);
        transfers.acknowledge("B", effect.id(), "APPLIED");
        CoopAcademyRuinsGroundRaid.advance(host.sector, mission, "raid", custody, transfers);
        assertFalse(host.global.getBoolean("$gaData_gotData"));
        transfers.acknowledge("A", effect.id(), "APPLIED");
        var reopened = new ResearchCustody(host.save);
        for (int i = 0; i < 2; i++) CoopAcademyRuinsGroundRaid.advance(host.sector, mission, "raid", reopened, transfers);
        assertEquals(Stage.GET_IN_COMMS_RANGE, mission.getCurrentStage());
        assertEquals("A", reopened.get("raid").holder());
        assertTrue(host.global.getBoolean("$gaData_gotData"));
        assertEquals(host.initialMarines, host.marines);
        assertEquals(0L, host.xp);
    }

    @Test void abandoningAnUnusedNativePermitUnlocksTheOriginalMissionWithoutCosts() {
        assertTrue(approve("A"));
        var effect = transfers.pending("A").get(0);
        Global.setSector(guest.sector);
        var personal = new CareerTransfers(guest.save, "room");
        assertEquals("WAIT", personal.apply("A", effect, guest.actor));
        assertTrue(guest.action("cancel"));
        assertEquals("REFUSED", personal.apply("A", effect, guest.actor));
        assertFalse(guest.action("open"));
        Global.setSector(host.sector);
        transfers.acknowledge("A", effect.id(), "REFUSED");
        CoopAcademyRuinsGroundRaid.advance(host.sector, mission, "raid", custody, transfers);
        assertTrue(CoopAcademyRuinsDistraction.available(host.sector, mission, "raid", "A", host.mirror, custody.get("raid")));
        assertEquals(Stage.GO_TO_RUINS, mission.getCurrentStage());
        assertEquals(0L, guest.xp);
        assertEquals(guest.initialMarines, guest.marines);
    }

    private boolean approve(String actor) {
        return CoopAcademyRuinsGroundRaid.begin(host.sector, mission, "raid", actor, host.mirror, custody, transfers);
    }

    private void set(Class<?> owner, String name, Object value) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(mission, value);
    }

    private static MemoryAPI memory(Map<String, Object> data) {
        return proxy(MemoryAPI.class, (name, args) -> switch (name) {
            case "set" -> { data.put((String) args[0], args[1]); yield null; }
            case "unset" -> { data.remove(args[0]); yield null; }
            case "contains" -> data.containsKey(args[0]);
            case "get", "getString" -> data.get(args[0]);
            case "getBoolean" -> Boolean.TRUE.equals(data.get(args[0]));
            case "getFloat" -> data.get(args[0]) instanceof Number value ? value.floatValue() : 0f;
            default -> null;
        });
    }

    private static final class World {
        final int initialMarines = 180;
        int marines = initialMarines, removedMarines;
        long xp;
        final Map<String, Object> save = new HashMap<>();
        final List<Object> listeners = new ArrayList<>();
        final MemoryAPI global = memory(new HashMap<>());
        final MemoryAPI siteMemory = memory(new HashMap<>());
        final LocationAPI location = proxy(LocationAPI.class, (name, args) -> name.equals("getFleets") ? List.of() : null);
        final StarSystemAPI system = proxy(StarSystemAPI.class, (name, args) -> name.startsWith("getName") ? "System" : null);
        final FactionAPI faction = proxy(FactionAPI.class, (name, args) -> switch (name) {
            case "isNeutralFaction" -> true;
            case "getMemoryWithoutUpdate" -> global;
            case "getId" -> Factions.NEUTRAL;
            case "getDisplayNameHasOrHave" -> "has";
            case "getDisplayNameIsOrAre" -> "is";
            default -> null;
        });
        final PlanetAPI site = planet("deciv-planet", siteMemory);
        final PlanetAPI other = planet("another-deciv", memory(new HashMap<>()));
        final CargoAPI cargo = proxy(CargoAPI.class, (name, args) -> switch (name) {
            case "getMarines" -> marines;
            case "removeMarines" -> { int count = (Integer) args[0]; marines -= count; removedMarines += count; yield null; }
            case "getCredits" -> new MutableValue();
            default -> null;
        });
        final DynamicStatsAPI dynamic = proxy(DynamicStatsAPI.class, (name, args) -> switch (name) {
            case "getMod" -> new StatBonus();
            case "getStat" -> new MutableStat(1f);
            default -> null;
        });
        final MutableFleetStatsAPI stats = proxy(MutableFleetStatsAPI.class, (name, args) -> name.equals("getDynamic") ? dynamic : null);
        final CampaignFleetAPI actor = fleet();
        final CampaignFleetAPI mirror = fleet();
        final MutableCharacterStatsAPI playerStats = proxy(MutableCharacterStatsAPI.class, (name, args) -> {
            if (name.equals("addXP")) xp += ((Number) args[0]).longValue();
            return null;
        });
        final ListenerManagerAPI manager = proxy(ListenerManagerAPI.class, (name, args) -> switch (name) {
            case "addListener" -> { listeners.add(args[0]); yield null; }
            case "removeListener" -> { listeners.remove(args[0]); yield null; }
            case "hasListener" -> listeners.contains(args[0]);
            case "getListeners" -> listeners.stream().filter(((Class<?>) args[0])::isInstance).toList();
            default -> null;
        });
        InteractionDialogAPI dialog = dialog(site);
        List<?> pickerObjectives;
        GroundRaidTargetPickerDelegate picker;
        final CampaignUIAPI ui = proxy(CampaignUIAPI.class, (name, args) -> name.equals("getCurrentInteractionDialog") ? dialog : null);
        final RulesAPI rules = proxy(RulesAPI.class, (name, args) -> name.equals("getAllMatching") ? List.of() : null);
        final Map<String, MemoryAPI> memoryMap = Map.of(MemKeys.ENTITY, siteMemory, MemKeys.LOCAL, siteMemory);
        final SectorAPI sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getMemoryWithoutUpdate", "getMemory" -> global;
            case "getPersistentData" -> save;
            case "getEntityById" -> "deciv-planet".equals(args[0]) ? site : other;
            case "getPlayerFleet" -> actor;
            case "getPlayerFaction" -> faction;
            case "getPlayerStats" -> playerStats;
            case "getCampaignUI" -> ui;
            case "getListenerManager" -> manager;
            case "getRules" -> rules;
            case "getClock" -> proxy(CampaignClockAPI.class, (m, a) -> m.equals("getTimestamp") ? 100L : null);
            case "getIntelManager" -> proxy(IntelManagerAPI.class, (m, a) -> null);
            default -> null;
        });

        World(String player, boolean guest) {
            save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, player);
            global.set(CoopStoryChainGate.GUEST_MEMORY_FLAG, guest);
            siteMemory.set("$raid_random", new Random(8));
        }

        PlanetAPI planet(String id, MemoryAPI memory) {
            var market = proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getMemoryWithoutUpdate", "getMemory" -> memory;
                case "getSize" -> 3;
                case "getHazardValue" -> 1f;
                case "getName", "getId" -> id;
                case "getPrimaryEntity" -> "deciv-planet".equals(id) ? site : other;
                case "getFaction" -> faction;
                case "getStats" -> proxy(MutableMarketStatsAPI.class, (method, values) -> method.equals("getDynamic") ? dynamic : null);
                case "getContainingLocation" -> location;
                default -> null;
            });
            return proxy(PlanetAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id;
                case "isAlive" -> true;
                case "getMemoryWithoutUpdate", "getMemory" -> memory;
                case "hasCondition" -> Conditions.DECIVILIZED.equals(args[0]);
                case "getFaction" -> faction;
                case "getMarket" -> market;
                case "getContainingLocation" -> location;
                case "getLocation", "getLocationInHyperspace" -> new Vector2f();
                case "getStarSystem" -> system;
                default -> null;
            });
        }

        CampaignFleetAPI fleet() {
            return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getId" -> "player";
                case "getLocation", "getLocationInHyperspace" -> new Vector2f();
                case "getContainingLocation" -> location;
                case "getCargo" -> cargo;
                case "getFleetData" -> proxy(FleetDataAPI.class, (method, values) -> method.equals("getMembersListCopy") ? List.of() : null);
                case "getStats" -> stats;
                default -> null;
            });
        }

        InteractionDialogAPI dialog(PlanetAPI site) {
            var label = proxy(LabelAPI.class, (m, a) -> null);
            var tooltip = proxy(TooltipMakerAPI.class, (m, a) -> m.equals("addPara") ? label : null);
            var text = proxy(TextPanelAPI.class, (m, a) -> switch (m) {
                case "beginTooltip" -> tooltip;
                case "addPara" -> label;
                default -> null;
            });
            var options = proxy(OptionPanelAPI.class, (m, a) -> null);
            var visual = proxy(VisualPanelAPI.class, (m, a) -> null);
            return proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
                case "getInteractionTarget" -> site;
                case "getTextPanel" -> text;
                case "getOptionPanel" -> options;
                case "getVisualPanel" -> visual;
                case "showGroundRaidTargetPicker" -> {
                    pickerObjectives = (List<?>) args[3];
                    picker = (GroundRaidTargetPickerDelegate) args[4];
                    yield null;
                }
                default -> null;
            });
        }

        boolean action(String mode) { return CoopAcademyRuinsGroundRaid.rule(mode, dialog, memoryMap); }

        MarketCMD.TempData temp() { return (MarketCMD.TempData) siteMemory.get("$MarketCMD_temp"); }

        CustomRaidObjective stockObjective() {
            assertTrue(new MarketCMD().execute(null, dialog, Misc.tokenize("raidValuable"), memoryMap));
            assertNotNull(picker);
            assertTrue(picker.isCustomOnlyMode());
            assertEquals(1, pickerObjectives.size());
            var selected = (CustomRaidObjective) pickerObjectives.get(0);
            selected.setMarinesAssigned(selected.getMarinesRequired());
            picker.pickedGroundRaidTargets(List.of(selected));
            return selected;
        }

        RaidResultData report(CustomRaidObjective objective) {
            var result = new RaidResultData();
            result.entity = site;
            result.market = site.getMarket();
            result.objectives = List.of(objective);
            result.type = MarketCMD.RaidType.VALUABLE;
            result.xpGained = 5000L;
            result.marinesLost = temp().marinesLost;
            return result;
        }
    }
}
