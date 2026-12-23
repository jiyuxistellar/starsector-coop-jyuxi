package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.rules.RulesAPI;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageEntity;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import coop.net.CoopJson;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class SharedPlanetRuinsTest {
    private static final String RARE_ID = "coronal_portal";
    private static final SpecialItemData RARE = new SpecialItemData(RARE_ID, null);
    private static final LocationAPI SITE_SYSTEM = proxy(LocationAPI.class, (name, args) ->
            "getId".equals(name) ? "ruins-system" : null);
    private final SettingsAPI previousSettings = Global.getSettings();
    private final SectorAPI previousSector = Global.getSector();
    private final FactoryAPI previousFactory = Global.getFactory();

    @BeforeEach void installSalvageSpecs() throws Exception {
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
        var scattered = spec(Conditions.RUINS_SCATTERED, .25f);
        var vast = spec(Conditions.RUINS_VAST, 1f);
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
            case "getColor" -> java.awt.Color.WHITE;
            case "getSpec" -> Conditions.RUINS_SCATTERED.equals(args[1]) ? scattered : vast;
            default -> null;
        }));
        Global.setFactory(proxy(FactoryAPI.class, (name, args) -> "createCargo".equals(name) ? new Hold(0).cargo : null));
    }

    @AfterEach void restoreGlobals() {
        Global.setSettings(previousSettings);
        Global.setSector(previousSector);
        Global.setFactory(previousFactory);
    }

    @Test void bothGuestsOpenTheOrdinaryRuinsAndOnlyTheFirstReceivesTheNativeRareStack() {
        var host = new Pilot(Conditions.RUINS_SCATTERED, 600);
        var a = new Pilot(Conditions.RUINS_SCATTERED, 400);
        var b = new Pilot(Conditions.RUINS_SCATTERED, 300);
        var drop = new Hold(0);
        drop.cargo.addSpecial(RARE, 1);
        BaseSalvageSpecial.addExtraSalvage(a.planet, drop.cargo);
        Global.setSector(a.sector);
        assertTrue(SharedWreckSalvage.matches(a.sector, a.dialog, "salExplore"));
        assertTrue(SharedWreckSalvage.matches(a.sector, a.dialog, "salPerform"));
        assertFalse(SharedWreckSalvage.matches(a.sector, a.dialog, "salDemolishConfirm"));
        var first = a.route(host, "A");
        var competing = b.route(host, "B");
        a.select("A", "salExplore", first);
        b.select("B", "salExplore", competing);
        assertEquals(List.of("CheckSalvageSpecial"), a.nativeTriggers);
        assertTrue(b.nativeTriggers.isEmpty());
        assertFalse(SharedPlanetRuins.explored(host.planet));

        a.select("A", "salPerform", first);
        assertEquals(List.of("CheckSalvageSpecial", "PostSalvagePerform"), a.nativeTriggers);
        assertTrue(SharedPlanetRuins.explored(host.planet));
        assertTrue(SharedPlanetRuins.explored(a.planet));
        assertTrue(host.planet.isAlive());
        assertEquals(0f, a.hold.count(RARE));
        var cards = WreckLootReceipts.cards(a.sector, a.transfers(), "A");
        assertEquals(1, cards.size());

        b.select("B", "salExplore", competing);
        assertTrue(SharedPlanetRuins.explored(b.planet));
        assertTrue(b.nativeTriggers.isEmpty());
        assertTrue(WreckLootReceipts.cards(b.sector, b.transfers(), "B").isEmpty());
        assertEquals(0f, b.hold.count(RARE));

        var saved = CoopJson.parseObject(coop.compat.CoopNexCommandLedger.json(WreckLootReceipts.portable(a.sector, "A")));
        var rejoined = new Pilot(Conditions.RUINS_SCATTERED, 400);
        WreckLootReceipts.restore(rejoined.sector, "A", saved).run();
        assertEquals(cards, WreckLootReceipts.cards(rejoined.sector, rejoined.transfers(), "A"));
        assertEquals("打捞物资已入舱", WreckLootReceipts.claim(rejoined.sector, rejoined.transfers(), "A", cards.get(0), "CLAIM"));
        WreckLootReceipts.claim(rejoined.sector, rejoined.transfers(), "A", cards.get(0), "CLAIM");
        assertEquals(1f, rejoined.hold.count(RARE));
        assertTrue(WreckLootReceipts.cards(rejoined.sector, rejoined.transfers(), "A").isEmpty());
        assertEquals(400f, rejoined.hold.crew());
        assertEquals(400f, rejoined.hold.machinery());
        assertEquals(300f, b.hold.crew());
        assertEquals(300f, b.hold.machinery());
    }

    @Test void highRiskDefenseKeepsItsOriginalClaimUntilRetreatThenAllowsTheOtherSeatAnEmptyRun() {
        var host = new Pilot(Conditions.RUINS_VAST, 600);
        var a = new Pilot(Conditions.RUINS_VAST, 100);
        var b = new Pilot(Conditions.RUINS_VAST, 20);
        var usual = new Pilot(Conditions.RUINS_SCATTERED, 100);
        Global.setSector(a.sector);
        assertTrue(SalvageEntity.computeRequiredToSalvage(a.planet).get(Commodities.HEAVY_MACHINERY)
                > SalvageEntity.computeRequiredToSalvage(usual.planet).get(Commodities.HEAVY_MACHINERY));
        var first = a.route(host, "A");
        var competing = b.route(host, "B");
        a.siteMemory.set("$hasDefenders", true);
        a.select("A", "salExplore", first);
        assertEquals(List.of("TriggerAutomatedDefenses"), a.nativeTriggers);
        var defenders = proxy(CampaignFleetAPI.class, (name, args) -> null);
        a.siteMemory.set("$defenderFleet", defenders);
        a.target = defenders;
        SharedWreckSalvage.flush(a.sector, "A", first);
        b.select("B", "salExplore", competing);
        assertTrue(b.nativeTriggers.isEmpty(), "the second guest cannot enter the first guest's defense encounter");
        a.target = null;
        a.siteMemory.unset("$defenderFleet");
        SharedWreckSalvage.flush(a.sector, "A", first);
        assertFalse(SharedPlanetRuins.explored(host.planet));
        assertEquals(100f, a.hold.crew());
        assertEquals(100f, a.hold.machinery());

        b.select("B", "salExplore", competing);
        new SalvageEntity().execute("salSalvage", b.dialog, Misc.tokenize("checkAccidents"), Map.of(MemKeys.ENTITY, b.siteMemory));
        assertEquals("salPerform", b.siteMemory.getString("$option"));
        assertTrue(b.nativeTriggers.contains("DialogOptionSelected"));
        b.select("B", "salPerform", competing);
        assertTrue(b.messages.contains("Operations conclude with nothing of value found."));
        assertEquals(20f, b.hold.crew());
        assertEquals(20f, b.hold.machinery());
        assertTrue(WreckLootReceipts.cards(b.sector, b.transfers(), "B").isEmpty());
        assertTrue(SharedPlanetRuins.explored(host.planet));

        var restoredHost = new Pilot(Conditions.RUINS_VAST, 600);
        restoredHost.data.putAll(CoopJson.parseObject(coop.compat.CoopNexCommandLedger.json(host.data)));
        String site = SharedPlanetRuins.key(host.sector, host.planet);
        assertEquals("TAKEN", SharedWreckSalvage.arbitrate(restoredHost.sector, "A", a.fleet,
                new SharedWreckSalvage.Attempt(site, UUID.randomUUID().toString(), "salPerform"), "CLAIM", 1));
    }

    private static SalvageEntityGenDataSpec spec(String condition, float rating) throws Exception {
        var spec = new SalvageEntityGenDataSpec(new JSONObject().put("id", condition).put("stationRole", "")
                .put("rating", rating).put("xpSalvage", 0f));
        spec.getTags().add(Tags.SALVAGE_ENTITY_NO_REMOVE);
        spec.getTags().add(Tags.SALVAGE_ENTITY_NO_DEBRIS);
        return spec;
    }

    private static final class Pilot {
        final Map<String, Object> data = new LinkedHashMap<>();
        final List<String> nativeTriggers = new ArrayList<>();
        final List<String> messages = new ArrayList<>();
        final MemoryAPI siteMemory;
        final Hold hold;
        final PlanetAPI planet;
        final CampaignFleetAPI fleet;
        final SectorAPI sector;
        final InteractionDialogAPI dialog;
        SectorEntityToken target;

        Pilot(String condition, float supplies) {
            hold = new Hold(supplies);
            siteMemory = memory(new LinkedHashMap<>(Map.of(MemFlags.SALVAGE_SPEC_ID_OVERRIDE, condition,
                    MemFlags.SALVAGE_SEED, 45L, "$doNotDismissDialogAfterSalvage", true)));
            var marketMemory = memory(new LinkedHashMap<>());
            var market = proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "hasCondition" -> condition.equals(args[0]);
                case "isPlanetConditionMarketOnly" -> true;
                case "getSurveyLevel" -> MarketAPI.SurveyLevel.FULL;
                case "getMemoryWithoutUpdate" -> marketMemory;
                default -> null;
            });
            planet = proxy(PlanetAPI.class, (name, args) -> switch (name) {
                case "getId" -> "native-ruins";
                case "getMarket" -> market;
                case "getMemoryWithoutUpdate" -> siteMemory;
                case "getContainingLocation" -> SITE_SYSTEM;
                case "getLocation" -> new Vector2f();
                case "getDropValue", "getDropRandom" -> List.of();
                case "isAlive" -> true;
                default -> null;
            });
            target = planet;
            var dynamic = proxy(DynamicStatsAPI.class, (name, args) -> switch (name) {
                case "getValue" -> 1f;
                case "getStat" -> new MutableStat(0f);
                default -> null;
            });
            var stats = proxy(MutableFleetStatsAPI.class, (name, args) -> switch (name) {
                case "getDynamic" -> dynamic;
                case "getDetectedRangeMod" -> new StatBonus();
                default -> null;
            });
            var fleetData = proxy(FleetDataAPI.class, (name, args) -> "getMembersListCopy".equals(name) ? List.of() : null);
            fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getCargo" -> hold.cargo;
                case "getStats" -> stats;
                case "getFleetData" -> fleetData;
                case "getContainingLocation" -> SITE_SYSTEM;
                case "getLocation" -> new Vector2f(10, 10);
                case "isAlive" -> true;
                default -> null;
            });
            var text = proxy(TextPanelAPI.class, (name, args) -> {
                if ("addParagraph".equals(name)) messages.add((String) args[0]);
                return null;
            });
            var options = proxy(OptionPanelAPI.class, (name, args) -> null);
            var visual = proxy(VisualPanelAPI.class, (name, args) -> {
                assertNotEquals("showLoot", name, "the stock salvage manifest goes to the personal receipt");
                return null;
            });
            dialog = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
                case "getInteractionTarget" -> target;
                case "getTextPanel" -> text;
                case "getOptionPanel" -> options;
                case "getVisualPanel" -> visual;
                default -> null;
            });
            var ui = proxy(CampaignUIAPI.class, (name, args) -> "getCurrentInteractionDialog".equals(name) ? dialog : null);
            var commodity = proxy(CommoditySpecAPI.class, (name, args) -> "getLowerCaseName".equals(name) ? "salvage material" : null);
            var economy = proxy(EconomyAPI.class, (name, args) -> "getCommoditySpec".equals(name) ? commodity : null);
            var listeners = proxy(ListenerManagerAPI.class, (name, args) -> "getListeners".equals(name) ? List.of() : null);
            var rules = proxy(RulesAPI.class, (name, args) -> {
                if (!"getBestMatching".equals(name)) return null;
                nativeTriggers.add((String) args[1]);
                return null;
            });
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getEntityById" -> planet.getId().equals(args[0]) ? planet : null;
                case "getPlayerFleet" -> fleet;
                case "getEconomy" -> economy;
                case "getListenerManager" -> listeners;
                case "getCampaignUI" -> ui;
                case "getRules" -> rules;
                case "getPersistentData" -> data;
                default -> null;
            });
        }

        SharedWreckSalvage.Route route(Pilot host, String player) {
            return (attempt, verb) -> SharedWreckSalvage.arbitrate(host.sector, player, fleet, attempt, verb, 1);
        }

        void select(String player, String option, SharedWreckSalvage.Route route) {
            Global.setSector(sector);
            SharedWreckSalvage.execute(sector, player, dialog, Map.of(MemKeys.ENTITY, siteMemory), option, route);
        }

        CareerTransfers transfers() { return new CareerTransfers(data, "ruins-room"); }
    }

    static final class Hold {
        final Map<SpecialItemData, Float> items = new LinkedHashMap<>();
        final MutableValue credits = new MutableValue(0);
        final Map<String, Float> resources = new LinkedHashMap<>();
        final CargoAPI cargo = proxy(CargoAPI.class, (name, args) -> switch (name) {
            case "getCredits" -> credits;
            case "getCommodityQuantity" -> resources.getOrDefault(args[0], 0f);
            case "getFuel" -> 0f;
            case "getQuantity" -> count((SpecialItemData) args[1]);
            case "isEmpty" -> items.isEmpty();
            case "addSpecial" -> { items.merge((SpecialItemData) args[0], (Float) args[1], Float::sum); yield null; }
            case "addItems", "removeItems" -> {
                items.merge((SpecialItemData) args[1], (Float) args[2] * ("addItems".equals(name) ? 1 : -1), Float::sum);
                yield null;
            }
            case "addAll" -> {
                for (var stack : ((CargoAPI) args[0]).getStacksCopy()) items.merge(stack.getSpecialDataIfSpecial(), stack.getSize(), Float::sum);
                yield null;
            }
            case "getStacksCopy" -> items.entrySet().stream().filter(row -> row.getValue() > 0).map(row ->
                    proxy(CargoStackAPI.class, (method, unused) -> switch (method) {
                        case "getType" -> CargoAPI.CargoItemType.SPECIAL;
                        case "getData", "getSpecialDataIfSpecial" -> row.getKey();
                        case "getSize" -> row.getValue();
                        default -> null;
                    })).toList();
            default -> null;
        });

        Hold(float supply) {
            resources.put(Commodities.CREW, supply);
            resources.put(Commodities.HEAVY_MACHINERY, supply);
        }

        float count(SpecialItemData item) { return items.getOrDefault(item, 0f); }
        float crew() { return resources.get(Commodities.CREW); }
        float machinery() { return resources.get(Commodities.HEAVY_MACHINERY); }
    }
}
