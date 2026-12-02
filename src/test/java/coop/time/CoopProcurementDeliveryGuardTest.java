package coop.time;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.missions.ProcurementMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.impl.campaign.rulecmd.AddCommodity;
import com.fs.starfarer.api.impl.campaign.rulecmd.RemoveCommodity;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopProcurementDeliveryGuard;
import com.fs.starfarer.api.util.MutableValue;
import coop.net.MissionTcpRoom312;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.BiFunction;

import static coop.testing.ProxyDefaults.defaultValue;
import static coop.time.CoopBarReturnMemory297Test.memory;
import static org.junit.jupiter.api.Assertions.*;

class CoopProcurementDeliveryGuardTest {
    @TempDir static Path nativeFiles;

    @BeforeAll static void loadRuntime() throws Exception {
        CoopCpcNative313Test.nativeFiles = nativeFiles;
        CoopCpcNative313Test.loadMemory();
    }

    @AfterAll static void closeRuntime() throws Exception { CoopCpcNative313Test.unloadMemory(); }

    private FactoryAPI beforeFactory;

    @BeforeEach void initializeMissionCargo() {
        beforeFactory = Global.getFactory();
        Global.setFactory(api(FactoryAPI.class, (key, args) -> "createCargo".equals(key)
                ? api(CargoAPI.class, (name, params) -> "getStacksCopy".equals(name) ? List.of() : null) : null));
    }

    @AfterEach void restoreFactory() { Global.setFactory(beforeFactory); }

    @Test
    void genuineStockDeliveryUsesCurrentActorCargoAndFreshNativeTerms() throws Exception {
        var oldSector = Global.getSector();
        var oldSettings = Global.getSettings();
        try (var room = new MissionTcpRoom312(4)) {
            for (var seat : room.ends) {
                var f = new Delivery(seat);
                assertTrue(seat.pump.gameplaySessionActiveForBridge());
                f.local.set("$proCom_totalPrice", "999999");
                f.local.set("$proCom_quantity", "1");
                f.local.set("$proCom_commodityId", "fuel");
                f.mission.getData(ProcurementMission.Stage.TALK_TO_PERSON).elapsed = 60f;
                assertFalse(f.guard(), "the stock time limit allows the exact last instant");
                assertEquals(Misc.getDGSCredits(300), f.local.get("$proCom_totalPrice"));
                assertEquals(Misc.getWithDGS(10), f.local.get("$proCom_quantity"));
                assertEquals("supplies", f.local.get("$proCom_commodityId"));
                assertEquals(10f, f.carried);
                assertEquals(0f, f.credits.get());

                // Native stock commands, with only the presentation text suppressed in the fixture.
                var credit = new Misc.Token("credits", Misc.TokenType.LITERAL);
                var total = new Misc.Token("$proCom_totalPrice", Misc.TokenType.VARIABLE);
                var commodity = new Misc.Token("$proCom_commodityId", Misc.TokenType.VARIABLE);
                var amount = new Misc.Token("$proCom_quantity", Misc.TokenType.VARIABLE);
                var hideText = new Misc.Token("false", Misc.TokenType.LITERAL);
                new AddCommodity().execute("proComDeliverOptionSel", f.dialog, List.of(credit, total, hideText), f.scopes);
                new RemoveCommodity().execute("proComDeliverOptionSel", f.dialog, List.of(commodity, amount, hideText), f.scopes);
                assertEquals(300f, f.credits.get());
                assertEquals(0f, f.carried);
                f.local.set("$proCom_completed", true);
                f.carried = 10f;
                assertTrue(f.guard(), "a replay after the original completion flag must not pay again");
                assertEquals(300f, f.credits.get());
                assertFalse(f.option);
            }
        } finally {
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
        }
    }

    @Test
    void changedMarketContactDeadlineIntelOrCargoCannotFallThroughToPayment() throws Exception {
        var oldSector = Global.getSector();
        var oldSettings = Global.getSettings();
        try (var room = new MissionTcpRoom312(4)) {
            var a = new Delivery(room.ends.get(1));
            var b = new Delivery(room.ends.get(2));
            var c = new Delivery(room.ends.get(3));
            Global.setSector(a.sector);
            a.destination = b.market;
            a.scopes.put(MemKeys.MARKET, b.marketMemory);
            assertTrue(a.guard());
            a.destination = a.market;
            a.scopes.put(MemKeys.MARKET, a.marketMemory);
            a.active = b.person;
            a.option = true;
            assertTrue(a.guard());
            a.active = a.person;
            a.local.set("$proCom_ref", b.mission);
            a.option = true;
            assertTrue(a.guard());
            a.local.set("$proCom_ref", a.mission);
            a.registered = false;
            a.option = true;
            assertTrue(a.guard());
            a.registered = true;
            a.carried = 9;
            a.local.set("$proCom_playerHasEnough", true);
            a.option = true;
            assertTrue(a.guard());
            a.carried = 10;
            a.mission.getData(ProcurementMission.Stage.TALK_TO_PERSON).elapsed = 60.001f;
            a.option = true;
            assertTrue(a.guard());
            a.mission.getData(ProcurementMission.Stage.TALK_TO_PERSON).elapsed = 10;
            field(BaseHubMission.class, a.mission, "currentStage", ProcurementMission.Stage.FAILED);
            a.option = true;
            assertTrue(a.guard());
            assertEquals(0f, a.credits.get());
            assertEquals(0f, b.credits.get());
            assertEquals(0f, c.credits.get());
        } finally {
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
        }
    }

    @Test
    void procurementOfferFieldsFollowTheOriginalBarMissionScope() throws Exception {
        var prior = Global.getSector();
        var settings = Global.getSettings();
        try {
            var offer = new Delivery(null);
            field(BaseHubMission.class, offer.mission, "currentStage", null);
            field(BaseHubMission.class, offer.mission, "isBarEvent", true);
            offer.mission.updateInteractionData(offer.dialog, offer.scopes);
            offer.local.set("$missionId", "proCom", 0f);
            var wrapper = new HubMissionBarEventWrapper("proCom") {
                { this.mission = offer.mission; this.shownAt = offer.market; }
            };
            var bar = new BarCMD() {
                @Override public Map<String, MemoryAPI> getMemoryMap() { return offer.scopes; }
                @Override public HubMissionBarEventWrapper getWrapperFor(String option) {
                    return "proCom_startBar".equals(option) ? wrapper : null;
                }
            };
            var protection = new CoopBarDialogMemory();
            protection.update(offer.dialog, offer.scopes, bar);
            for (String key : List.of("$proCom_barEvent", "$proCom_variation", "$proCom_commodityName",
                    "$proCom_quantity", "$proCom_pricePerUnit", "$proCom_totalPrice")) {
                assertEquals(-1f, offer.local.getExpire(key), key);
            }
            assertEquals(0f, offer.local.getExpire("$proCom_playerHasEnough"));
            offer.active = null;
            protection.update(offer.dialog, offer.scopes, bar);
            for (String key : List.of("$proCom_barEvent", "$proCom_variation", "$proCom_totalPrice")) {
                assertEquals(0f, offer.local.getExpire(key), key);
            }
        } finally {
            Global.setSector(prior);
            Global.setSettings(settings);
        }
    }

    @Test
    void soloNativeSelectionRemainsAvailable() throws Exception {
        var prior = Global.getSector();
        var settings = Global.getSettings();
        try {
            var solo = new Delivery(null);
            solo.carried = 0;
            assertFalse(solo.guard());
            assertTrue(solo.option);
            assertFalse(solo.local.contains("$proCom_commodityId"));
        } finally {
            Global.setSector(prior);
            Global.setSettings(settings);
        }
    }

    private static final class Delivery {
        final MemoryAPI local = memory(), entity = memory(), marketMemory = memory();
        final Map<String, MemoryAPI> scopes = new HashMap<>(Map.of(MemKeys.LOCAL, local, MemKeys.ENTITY, entity, MemKeys.MARKET, marketMemory));
        final MarketAPI market = api(MarketAPI.class, (key, args) -> "getMemoryWithoutUpdate".equals(key) ? marketMemory : null);
        final PersonAPI person = api(PersonAPI.class, (key, args) -> switch (key) {
            case "getMemoryWithoutUpdate" -> local;
            case "getManOrWoman" -> "person";
            case "getName" -> new FullName("Fixture", "Trader", FullName.Gender.ANY);
            default -> null;
        });
        final ProcurementMission mission;
        final MutableValue credits = new MutableValue();
        final SectorAPI sector;
        final InteractionDialogAPI dialog;
        MarketAPI destination = market;
        PersonAPI active = person;
        boolean option = true, registered = true;
        float carried = 10;

        Delivery(MissionTcpRoom312.End seat) throws Exception {
            Global.setSettings(api(SettingsAPI.class, (key, args) -> "getCommoditySpec".equals(key)
                    ? api(CommoditySpecAPI.class, (name, params) -> "getLowerCaseName".equals(name) ? "supplies" : null) : null));
            mission = new ProcurementMission();
            mission.setMissionId("proCom");
            field(BaseHubMission.class, mission, "currentStage", ProcurementMission.Stage.TALK_TO_PERSON);
            field(BaseHubMission.class, mission, "personOverride", person);
            field(ProcurementMission.class, mission, "deliveryMarket", market);
            field(ProcurementMission.class, mission, "deliveryContact", person);
            field(ProcurementMission.class, mission, "variation", ProcurementMission.Variation.LOCAL);
            field(ProcurementMission.class, mission, "commodityId", "supplies");
            field(ProcurementMission.class, mission, "quantity", 10);
            field(ProcurementMission.class, mission, "pricePerUnit", 30);
            mission.setTimeLimit(ProcurementMission.Stage.FAILED, 60, null);
            local.set("$proCom_ref", mission);
            local.set("$proCom_needsCommodity", true);

            var target = api(SectorEntityToken.class, (key, args) -> switch (key) {
                case "getMarket" -> destination;
                case "getActivePerson" -> active;
                case "getMemoryWithoutUpdate" -> entity;
                default -> null;
            });
            var panel = api(OptionPanelAPI.class, (key, args) -> switch (key) {
                case "hasOption" -> option && "proCom_deliver".equals(args[0]);
                case "removeOption" -> { option = false; yield null; }
                default -> null;
            });
            var plugin = new RuleBasedInteractionDialogPluginImpl() {
                @Override public Map<String, MemoryAPI> getMemoryMap() { return scopes; }
            };
            dialog = api(InteractionDialogAPI.class, (key, args) -> switch (key) {
                case "getOptionPanel" -> panel;
                case "getInteractionTarget" -> target;
                case "getPlugin" -> plugin;
                default -> null;
            });
            var cargo = api(CargoAPI.class, (key, args) -> switch (key) {
                case "getCommodityQuantity" -> "supplies".equals(args[0]) ? carried : 0f;
                case "getCredits" -> credits;
                case "removeCommodity" -> {
                    assertEquals("supplies", args[0]);
                    carried -= (Float) args[1];
                    yield null;
                }
                default -> null;
            });
            var fleet = api(CampaignFleetAPI.class, (key, args) -> "getCargo".equals(key) ? cargo : null);
            var ui = api(CampaignUIAPI.class, (key, args) -> "getCurrentInteractionDialog".equals(key) ? dialog : null);
            var manager = api(IntelManagerAPI.class, (key, args) -> "getIntel".equals(key) && registered ? List.of(mission) : List.of());
            var character = api(CharacterDataAPI.class, (key, args) -> "getMemoryWithoutUpdate".equals(key) ? entity : null);
            sector = api(SectorAPI.class, (key, args) -> switch (key) {
                case "getPlayerFleet" -> fleet;
                case "getCampaignUI" -> ui;
                case "getIntelManager" -> manager;
                case "getCharacterData" -> character;
                case "getTransientScripts" -> seat == null ? List.of() : List.of(seat.pump);
                default -> null;
            });
            Global.setSector(sector);
        }

        boolean guard() {
            return new CoopProcurementDeliveryGuard().execute("coopProcurementDeliveryGuard", dialog, List.of(), scopes);
        }
    }

    private static void field(Class<?> type, Object target, String key, Object value) throws Exception {
        var field = type.getDeclaredField(key);
        field.setAccessible(true);
        field.set(target, value);
    }

    @SuppressWarnings("unchecked")
    private static <T> T api(Class<T> type, BiFunction<String, Object[], Object> body) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            if ("equals".equals(method.getName())) return proxy == args[0];
            if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
            var answer = body.apply(method.getName(), args);
            return answer == null ? defaultValue(method.getReturnType()) : answer;
        });
    }
}
