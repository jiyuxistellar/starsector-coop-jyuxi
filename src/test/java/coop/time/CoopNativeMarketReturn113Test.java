package coop.time;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI.CoreUITradeMode;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.CoreUITabId;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.VisualPanelAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.rules.Option;
import com.fs.starfarer.api.campaign.rules.RuleAPI;
import com.fs.starfarer.api.campaign.rules.RulesAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.CoreCampaignPluginImpl;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.intel.bar.BarEventDialogPlugin;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BaseBarEvent;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.impl.campaign.rulecmd.FireAll;
import com.fs.starfarer.api.impl.campaign.rulecmd.MakeOptionOpenCore;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.util.Misc;
import coop.combat.CoopBattleBridge;
import coop.compat.CoopStationMarketDialog;
import coop.session.CoopSessionState;
import coop.testing.ApiProxies;
import coop.testing.RecordingNetService;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import static coop.time.CoopBarReturnMemory297Test.memory;
import static coop.time.CoopD11CCNativeMarketMemoryTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Native RuleBased entity/person memory transitions, BarCMD returns and MakeOptionOpenCore.
 * The rule-selection and UI boundaries are fixtures. The selected return commands, timer
 * advancement and trade-mode conversion execute with the packaged game API and engine Memory.
 */
class CoopNativeMarketReturn113Test {
    private static final String MARKET_OPTION = "marketOpenCoreUI";
    private static final String TRADE_MODE = "$tradeMode";
    private static final String LAST_MODE = "$lastTradeMode";

    @TempDir static Path temporary;
    private SectorAPI oldSector;
    private SettingsAPI oldSettings;
    private FactoryAPI oldFactory;

    @BeforeAll static void startRuntime() throws Exception {
        CoopBarReturnMemory297Test.nativeRoot = temporary;
        CoopBarReturnMemory297Test.nativeRuntime();
    }

    @AfterAll static void stopRuntime() throws Exception {
        CoopBarReturnMemory297Test.closeNativeRuntime();
    }

    @BeforeEach void saveGlobals() throws Exception {
        oldSector = Global.getSector();
        oldSettings = Global.getSettings();
        oldFactory = Global.getFactory();
        Global.setSettings(ApiProxies.whiteSettings());
        Global.setFactory(api(FactoryAPI.class, (m, a) -> m.equals("createCargo")
                ? api(CargoAPI.class, (n, b) -> null) : null));
        CoopBarReturnMemory297Test.pause(false);
    }

    @AfterEach void restoreGlobals() {
        Global.setSector(oldSector);
        Global.setSettings(oldSettings);
        Global.setFactory(oldFactory);
    }

    @Test void leavingNativeBarRebuildsCargoOptionWithTheOriginalTradeRestriction() throws Exception {
        try (var fixture = new Fixture("SNEAK", "OPEN")) {
            fixture.openBar();
            fixture.advanceWorldFrame();
            fixture.currentPlugin.optionSelected(null, "barLeave");

            assertSame(fixture.page, fixture.currentPlugin);
            assertEquals(List.of(CoreUITradeMode.SNEAK), fixture.cargoModes);
            assertEquals("OPEN", fixture.entity.getString(LAST_MODE));
            assertEquals(List.of("ReturnFromBar", "PopulateOptions", "makeCargoOption"), fixture.trace);
        }
    }

    @TestFactory List<DynamicTest> stockBarReturnRefreshesExpiredMarketFactsForEachSeat() {
        var cases = new ArrayList<DynamicTest>();
        for (int seats : List.of(2, 3, 4)) {
            for (int seat = 0; seat < seats; seat++) {
                int player = seat;
                String playerCase = seats + " seats " + "HABC".charAt(seat);
                for (boolean afterEvent : List.of(false, true)) {
                    cases.add(DynamicTest.dynamicTest(playerCase + (afterEvent ? " after event" : " direct"), () -> {
                        var room = new CoopBarReturnMemory297Test.Room(seats);
                        var session = room.players.get(player);
                        try (var fixture = new Fixture("SNEAK", "OPEN")) {
                            fixture.useStockMarketFacts();
                            fixture.page.updateMemory();
                            assertEquals(0f, fixture.entity.getExpire("$hasMarket"));
                            fixture.openMarketPage(session);
                            var clock = new CoopHostMarketUiClock(() -> true, () -> false,
                                    () -> fixture.protection.tick(fixture.sector));
                            clock.sync(fixture.sector, true, player == 0);
                            fixture.visitBar();
                            assertEquals(BarCMD.class, fixture.currentPlugin.getClass());
                            if (afterEvent) fixture.visitLegacyEvent();
                            clock.processCampaignInputPreFleetControl(List.of());
                            fixture.advanceNativeMemory();
                            assertFalse(fixture.entity.contains("$hasMarket"));
                            assertEquals("SNEAK", fixture.entity.getString(TRADE_MODE));

                            clock.processCampaignInputPreCore(List.of());
                            assertFalse(fixture.entity.contains("$hasMarket"), "idle input must not refresh facts");
                            var releaseClick = api(InputEventAPI.class, (method, arguments) ->
                                    method.equals(player == 0 ? "isKeyDownEvent" : "isLMBUpEvent"));
                            clock.processCampaignInputPreCore(List.of(releaseClick));
                            fixture.currentPlugin.optionSelected(null, "barLeave");
                            clock.processCampaignInputPreFleetControl(List.of());
                            assertSame(fixture.stationPage, fixture.currentPlugin);
                            assertTrue(fixture.options.contains("marketLeave"), "first Leave click must rebuild the market");
                            assertFalse(fixture.options.contains(RuleBasedInteractionDialogPluginImpl.FAILSAFE_LEAVE));
                            assertFalse(fixture.options.contains("barLeave"));
                            assertTrue(fixture.options.contains("marketLeave"));
                            assertEquals(List.of(CoreUITradeMode.SNEAK), fixture.cargoModes);
                            assertEquals(List.of("ReturnFromBar", "PopulateOptions", "makeCargoOption"), fixture.trace);
                            assertEquals(0, fixture.pauseWrites);
                        }
                    }));
                }
            }
        }
        return cases;
    }

    @Test void returningViaNativeBarTaskSwitchesPersonScopeAndKeepsMarketRestriction() throws Exception {
        try (var fixture = new Fixture("SNEAK", "OPEN")) {
            fixture.openBar();
            fixture.advanceWorldFrame();
            fixture.showEstablishedOffer();
            fixture.currentPlugin.optionSelected(null, "cpc_startBar");
            assertSame(fixture.giver, fixture.activePerson);
            assertSame(fixture.person, fixture.map().get("local"));
            assertSame(fixture.entity, fixture.map().get("entity"));
            assertSame(fixture.bar, fixture.entity.get("$BarCMD"));
            fixture.person.set("$unrelatedPersonFlag", "temporary", 0f);

            fixture.advanceWorldFrame();
            assertFalse(fixture.person.contains("$unrelatedPersonFlag"));
            assertTrue(new BarCMD().execute("contact_declineBarWithContinue", fixture.dialog,
                    Misc.tokenize("returnFromEvent true"), fixture.map()));
            assertNull(fixture.activePerson);
            assertSame(fixture.entity, fixture.map().get("local"));
            assertFalse(fixture.map().containsKey("entity"));
            assertFalse(fixture.entity.contains("$BarCMD"));

            fixture.advanceWorldFrame();
            fixture.currentPlugin.optionSelected(null, "barLeave");
            assertEquals(List.of(CoreUITradeMode.SNEAK), fixture.cargoModes);
            assertEquals("OPEN", fixture.entity.getString(LAST_MODE));
        }
    }

    @Test void detachedNativeBarLeaveRestoresMarketWithoutForcingDialogExit() throws Exception {
        try (var fixture = new Fixture("SNEAK", "OPEN")) {
            fixture.openDetachedBar();
            assertSame(fixture.stationPage, fixture.currentPlugin);
            assertSame(fixture.person, fixture.map().get("local"));
            assertSame(fixture.bar, fixture.entity.get("$BarCMD"));
            assertTrue(fixture.options.contains("barLeave"));
            fixture.advanceWorldFrame();

            fixture.currentPlugin.optionSelected(null, "barLeave");

            assertSame(fixture.stationPage, fixture.currentPlugin);
            assertNull(fixture.activePerson);
            assertSame(fixture.entity, fixture.map().get("local"));
            assertFalse(fixture.entity.contains("$BarCMD"));
            assertFalse(fixture.options.contains(RuleBasedInteractionDialogPluginImpl.FAILSAFE_LEAVE));
            assertFalse(fixture.options.contains("barLeave"));
            assertEquals(List.of(CoreUITradeMode.SNEAK), fixture.cargoModes);
            assertEquals(List.of("ReturnFromBar", "PopulateOptions", "makeCargoOption"), fixture.trace);
        }
    }

    @Test void aBarReturnCommandFromAnotherMapCannotTakeOverTheCurrentDialog() throws Exception {
        try (var fixture = new Fixture("SNEAK", "OPEN")) {
            fixture.openDetachedBar();
            var staleBar = new CoopBarReturnMemory297Test.NativeBar(fixture.dialog, fixture.stationPage, new HashMap<>());
            fixture.entity.set("$BarCMD", staleBar, -1f);

            fixture.currentPlugin.optionSelected(null, "barLeave");

            assertSame(fixture.giver, fixture.activePerson);
            assertSame(staleBar, fixture.entity.get("$BarCMD"));
            assertTrue(fixture.options.contains(RuleBasedInteractionDialogPluginImpl.FAILSAFE_LEAVE));
            assertTrue(fixture.trace.isEmpty());
        }
    }

    @Test void revisitingTheBarCanRecoverAStaleLeaveWithoutReplayingNativeReturn() throws Exception {
        try (var fixture = new Fixture("SNEAK", "OPEN")) {
            fixture.openMarketPage();
            fixture.visitBar();
            var first = fixture.bar;
            fixture.advanceWorldFrame();
            fixture.currentPlugin.optionSelected(null, "barLeave");
            assertSame(fixture.stationPage, fixture.currentPlugin);
            assertEquals(List.of(CoreUITradeMode.SNEAK), fixture.cargoModes);
            assertFalse(fixture.options.contains("barLeave"));

            fixture.visitBar();
            assertNotSame(first, fixture.bar);
            fixture.advanceWorldFrame();
            fixture.suppressNextMarketPopulate = true;
            fixture.currentPlugin.optionSelected(null, "barLeave");
            assertSame(fixture.stationPage, fixture.currentPlugin);
            assertTrue(fixture.options.contains("barLeave"), "native return can leave the old listing visible");
            assertFalse(fixture.entity.contains("$BarCMD"));
            fixture.advanceWorldFrame();

            fixture.currentPlugin.optionSelected(null, "barLeave");

            assertEquals(List.of(CoreUITradeMode.SNEAK, CoreUITradeMode.SNEAK), fixture.cargoModes);
            assertEquals(2L, fixture.trace.stream().filter("ReturnFromBar"::equals).count());
            assertEquals(3L, fixture.trace.stream().filter("PopulateOptions"::equals).count());
            assertFalse(fixture.options.contains("barLeave"));
            assertFalse(fixture.options.contains(RuleBasedInteractionDialogPluginImpl.FAILSAFE_LEAVE));
            assertTrue(fixture.options.contains("marketLeave"));
        }
    }

    @Test void detachedLeaveCannotBorrowAVisitFromAnotherTargetMarketMapOrUnopenedBar() throws Exception {
        for (String foreign : List.of("target", "market", "map", "unopened")) {
            try (var fixture = new Fixture("SNEAK", "OPEN")) {
                fixture.openMarketPage();
                if (!foreign.equals("unopened")) {
                    fixture.nextBarMap = foreign.equals("map") ? new HashMap<>() : fixture.map();
                    fixture.visitBar();
                }
                if (foreign.equals("target")) {
                    var previousTarget = fixture.interactionTarget;
                    fixture.interactionTarget = api(SectorEntityToken.class, (m, a) -> switch (m) {
                        case "getId" -> previousTarget.getId();
                        case "getMarket" -> previousTarget.getMarket();
                        case "getMemory", "getMemoryWithoutUpdate" -> fixture.entity;
                        default -> null;
                    });
                }
                if (foreign.equals("market")) {
                    var previousMarket = fixture.market;
                    fixture.market = api(MarketAPI.class, (m, a) -> switch (m) {
                        case "getId" -> previousMarket.getId();
                        case "getMemory", "getMemoryWithoutUpdate" -> fixture.marketMemory;
                        default -> null;
                    });
                }
                fixture.currentPlugin = fixture.stationPage;
                fixture.options.clear();
                fixture.options.add("barLeave");
                assertFalse(fixture.entity.contains("$BarCMD"));

                fixture.currentPlugin.optionSelected(null, "barLeave");

                assertEquals(List.of(), fixture.trace, foreign);
                assertFalse(fixture.options.contains("marketLeave"), foreign);
                assertTrue(fixture.options.contains(RuleBasedInteractionDialogPluginImpl.FAILSAFE_LEAVE), foreign);
            }
        }
    }

    @Test void noTradeRemainsNoTradeAfterBarReturnAndPriorModeIsNotUsed() throws Exception {
        try (var fixture = new Fixture("NONE", "OPEN")) {
            fixture.openBar();
            fixture.advanceWorldFrame();
            fixture.currentPlugin.optionSelected(null, "barLeave");

            assertEquals("NONE", fixture.entity.getString(TRADE_MODE));
            assertEquals("OPEN", fixture.entity.getString(LAST_MODE));
            assertTrue(fixture.cargoModes.isEmpty());
            assertEquals(List.of("ReturnFromBar", "PopulateOptions"), fixture.trace);
        }
    }

    @Test void nativeNexSpecialReturnConsumesTheSameMarketTradeMode() throws Exception {
        try (var fixture = new Fixture("SNEAK", "OPEN")) {
            fixture.entity.set("$menuState", "special", 0f);
            fixture.advanceWorldFrame();
            fixture.currentPlugin.optionSelected(null, "exerelinMarketSpecialBack");

            assertEquals(List.of(CoreUITradeMode.SNEAK), fixture.cargoModes);
            assertEquals(List.of("ExerelinMarketSpecialBack", "PopulateOptions", "makeCargoOption"), fixture.trace);
        }
    }

    @Test void hostInputThatOpensTheBarProtectsFreshMenuValuesBeforeWorldAdvance() throws Exception {
        try (var fixture = new Fixture("OPEN", "NONE")) {
            fixture.entity.set(TRADE_MODE, "SNEAK", 0f);
            var clock = new CoopHostMarketUiClock(() -> true, () -> {
                throw new AssertionError("leaving trade UI cannot apply the trading pause policy");
            }, () -> fixture.protection.tick(fixture.sector));

            clock.processCampaignInputPreCore(List.of());
            fixture.openBar();
            clock.processCampaignInputPreFleetControl(List.of());
            fixture.advanceNativeMemory();
            fixture.currentPlugin.optionSelected(null, "barLeave");

            assertEquals(List.of(CoreUITradeMode.SNEAK), fixture.cargoModes);
            assertEquals(0, fixture.pauseWrites);
        }
    }

    @Test void guestInputListenerProtectsFreshMenuValuesWithoutReadingOrChangingPause() throws Exception {
        try (var fixture = new Fixture("OPEN", "NONE")) {
            fixture.entity.set(TRADE_MODE, "SNEAK", 0f);
            var clock = new CoopHostMarketUiClock(() -> true, () -> {
                throw new AssertionError("guest cannot read the host trading pause policy");
            }, () -> fixture.protection.tick(fixture.sector));

            clock.sync(fixture.sector, true, false);
            assertEquals(List.of(clock), fixture.registeredListeners);
            clock.processCampaignInputPreCore(List.of());
            fixture.openBar();
            clock.processCampaignInputPreFleetControl(List.of());
            fixture.advanceNativeMemory();
            fixture.currentPlugin.optionSelected(null, "barLeave");

            assertEquals(List.of(CoreUITradeMode.SNEAK), fixture.cargoModes);
            assertEquals(0, fixture.pauseReads);
            assertEquals(0, fixture.pauseWrites);
            clock.sync(fixture.sector, false, false);
            assertTrue(fixture.registeredListeners.isEmpty());
        }
    }

    @Test void unrelatedPersonDialogDoesNotPinTheMarketEntityMenu() throws Exception {
        try (var fixture = new Fixture("SNEAK", "OPEN")) {
            fixture.activePerson = fixture.giver;
            fixture.page.updateMemory();
            assertSame(fixture.person, fixture.map().get("local"));
            assertSame(fixture.entity, fixture.map().get("entity"));
            assertFalse(fixture.entity.contains("$BarCMD"));

            fixture.advanceWorldFrame();
            assertFalse(fixture.entity.contains(TRADE_MODE));
            assertFalse(fixture.entity.contains(LAST_MODE));
        }
    }

    private static final class EstablishedOffer extends HubMissionBarEventWrapper {
        EstablishedOffer(PersonAPI giver) {
            super("cpc");
            var ready = new CoopGuestActiveOffer312Test.Mission(giver);
            ready.setMissionId("cpc");
            ready.created = 1;
            mission = ready;
        }
    }

    private static final class Fixture implements AutoCloseable {
        final MemoryAPI entity = memory();
        final MemoryAPI person = memory();
        final MemoryAPI world = memory();
        final MemoryAPI marketMemory = memory();
        final MemoryAPI characterMemory = memory();
        final Set<Object> options = new HashSet<>();
        final List<CoreUITradeMode> cargoModes = new ArrayList<>();
        final List<String> trace = new ArrayList<>();
        final List<Object> registeredListeners = new ArrayList<>();
        final Map<String, Object> persistent = new HashMap<>();
        final CoopMarketDialogMemory protection = new CoopMarketDialogMemory();
        final RuleBasedInteractionDialogPluginImpl page = new RuleBasedInteractionDialogPluginImpl();
        final PersonAPI giver;
        final InteractionDialogAPI dialog;
        final SectorAPI sector;
        BarCMD bar;
        CoopStationMarketDialog stationPage;
        CoopBattleBridge bridge;
        InteractionDialogPlugin currentPlugin = page;
        SectorEntityToken interactionTarget;
        MarketAPI market;
        Map<String, MemoryAPI> nextBarMap;
        PersonAPI activePerson;
        boolean suppressNextMarketPopulate;
        boolean useStockMarketFacts;
        int pauseReads;
        int pauseWrites;

        Fixture(String mode, String lastMode) throws Exception {
            market = api(MarketAPI.class, (m, a) -> switch (m) {
                case "getId" -> "jangala";
                case "getMemory", "getMemoryWithoutUpdate" -> marketMemory;
                case "getConnectedEntities" -> Set.of();
                default -> null;
            });
            var faction = api(FactionAPI.class, (m, a) -> m.equals("getMemory") ? world : null);
            giver = api(PersonAPI.class, (m, a) -> switch (m) {
                case "getMemory", "getMemoryWithoutUpdate" -> person;
                case "getFaction" -> faction;
                default -> null;
            });
            interactionTarget = api(SectorEntityToken.class, (m, a) -> switch (m) {
                case "getId" -> "jangala";
                case "getName", "getFullName" -> "Jangala";
                case "getMarket" -> market;
                case "getFaction" -> faction;
                case "getTags" -> Set.of();
                case "getMemoryWithoutUpdate" -> entity;
                case "getMemory" -> {
                    if (useStockMarketFacts) new CoreCampaignPluginImpl().updateEntityFacts(interactionTarget, entity);
                    yield entity;
                }
                case "getActivePerson" -> activePerson;
                case "setActivePerson" -> { activePerson = (PersonAPI) a[0]; yield null; }
                default -> null;
            });
            var panel = api(OptionPanelAPI.class, (m, a) -> switch (m) {
                case "hasOption" -> options.contains(a[0]);
                case "clearOptions" -> { options.clear(); yield null; }
                case "removeOption" -> { options.remove(a[0]); yield null; }
                case "addOption" -> { options.add(a[1]); yield null; }
                default -> null;
            });
            dialog = api(InteractionDialogAPI.class, (m, a) -> switch (m) {
                case "getPlugin" -> currentPlugin;
                case "setPlugin" -> { currentPlugin = (InteractionDialogPlugin) a[0]; yield null; }
                case "getInteractionTarget" -> interactionTarget;
                case "getMemoryMap" -> map();
                case "getOptionPanel" -> panel;
                case "getTextPanel" -> api(TextPanelAPI.class, (n, b) -> null);
                case "getVisualPanel" -> api(VisualPanelAPI.class, (n, b) -> null);
                case "makeOptionOpenCore" -> {
                    assertEquals(MARKET_OPTION, a[0]);
                    assertEquals(CoreUITabId.CARGO, a[1]);
                    assertEquals(false, a[3]);
                    trace.add("makeCargoOption");
                    cargoModes.add((CoreUITradeMode) a[2]);
                    options.add(MARKET_OPTION);
                    yield null;
                }
                default -> null;
            });
            var ui = api(CampaignUIAPI.class, (m, a) -> m.equals("getCurrentInteractionDialog") ? dialog : null);
            var character = api(CharacterDataAPI.class, (m, a) -> m.equals("getMemory") ? characterMemory : null);
            var importantPeople = api(ImportantPeopleAPI.class, (m, a) -> null);
            var intel = api(IntelManagerAPI.class, (m, a) -> m.equals("getIntel") ? List.of() : null);
            var rules = api(RulesAPI.class, (m, a) -> switch (m) {
                case "getBestMatching" -> bestRule((String) a[1]);
                case "getAllMatching" -> allRules((String) a[1]);
                default -> null;
            });
            var listeners = api(ListenerManagerAPI.class, (m, a) -> switch (m) {
                case "addListener" -> { registeredListeners.add(a[0]); yield null; }
                case "removeListener" -> { registeredListeners.remove(a[0]); yield null; }
                default -> null;
            });
            sector = api(SectorAPI.class, (m, a) -> switch (m) {
                case "getCampaignUI" -> ui;
                case "getMemory", "getMemoryWithoutUpdate" -> world;
                case "getCharacterData" -> character;
                case "getRules" -> rules;
                case "getImportantPeople" -> importantPeople;
                case "getIntelManager" -> intel;
                case "getPersistentData" -> persistent;
                case "getTransientScripts" -> List.of();
                case "getListenerManager" -> listeners;
                case "isPaused" -> { pauseReads++; yield false; }
                case "setPaused" -> { pauseWrites++; yield null; }
                default -> null;
            });
            Global.setSector(sector);
            new PortsideBarData();
            page.setEmbeddedMode(true);
            page.init(dialog);
            assertSame(entity, map().get("local"));
            entity.set("$menuState", "main", 0f);
            entity.set(TRADE_MODE, mode, 0f);
            entity.set(LAST_MODE, lastMode, 0f);
            entity.set("$unrelatedOfferFlag", "temporary", 0f);
            options.add(MARKET_OPTION);
            bar = new CoopBarReturnMemory297Test.NativeBar(dialog, page, map());
            protection.tick(sector);
        }

        private RuleAPI bestRule(String trigger) {
            if ("ReturnFromBar".equals(trigger)) {
                return rule("marketReturnFromBar", () -> returnMain(trigger));
            }
            if (!"DialogOptionSelected".equals(trigger)) return null;
            return switch (map().get("local").getString("$option")) {
                case "marketVisitBar" -> rule("bar_optionSel", () -> {
                    if (useStockMarketFacts) {
                        bar = new BarCMD();
                        assertTrue(bar.execute("bar_optionSel", dialog, Misc.tokenize("showOptions"), map()));
                    } else {
                        bar = new CoopBarReturnMemory297Test.NativeBar(dialog, stationPage,
                                nextBarMap == null ? map() : nextBarMap);
                        openBar();
                    }
                });
                case "exerelinMarketSpecialBack" -> rule("ExerelinMarketSpecialBack",
                        () -> returnMain("ExerelinMarketSpecialBack"));
                case "cpc_startBar" -> stationPage == null
                        ? rule("cpc_startBar", () -> person.set("$missionId", "cpc")) : null;
                default -> null;
            };
        }

        private List<RuleAPI> allRules(String trigger) {
            if ("AddBarEvents".equals(trigger)) return List.of();
            assertEquals("PopulateOptions", trigger);
            trace.add(trigger);
            MemoryAPI local = map().get("local");
            assertEquals("main", local.getString("$menuState"));
            if (suppressNextMarketPopulate) {
                suppressNextMarketPopulate = false;
                return List.of();
            }
            if (useStockMarketFacts && !nativeMarketExists()) return List.of();
            // Other fixed market conditions in marketOptTradeMulti match this fixture.
            if ("NONE".equals(local.getString(TRADE_MODE))) return List.of();
            var trade = rule("marketOptTradeMulti", () -> new MakeOptionOpenCore().execute(
                    "marketOptTradeMulti", dialog, Misc.tokenize(MARKET_OPTION + " CARGO $tradeMode"), map()));
            if (!useStockMarketFacts) return List.of(trade);
            var leave = new Option();
            leave.id = "marketLeave";
            leave.text = "Leave";
            leave.order = 100f;
            var leaveRule = api(RuleAPI.class, (m, a) -> switch (m) {
                case "getId" -> "marketAddOptionLeave";
                case "getOptions" -> List.of(leave);
                case "getScriptCopy" -> List.of();
                default -> null;
            });
            return List.of(trade, leaveRule);
        }

        private void returnMain(String trigger) {
            trace.add(trigger);
            if (!suppressNextMarketPopulate && !useStockMarketFacts) options.clear();
            map().get("local").set("$menuState", "main", 0f);
            FireAll.fire(null, dialog, map(), "PopulateOptions");
        }

        private boolean nativeMarketExists() {
            try {
                var expression = Class.forName("com.fs.starfarer.campaign.rules.oOOO",
                        true, CoopBarReturnMemory297Test.nativeLoader);
                return (boolean) expression.getMethod("isTrueFor", String.class, InteractionDialogAPI.class, Map.class)
                        .invoke(expression.getConstructor(String.class).newInstance("$hasMarket"),
                                "marketAddOptionLeave", dialog, map());
            } catch (ReflectiveOperationException ex) {
                throw new AssertionError(ex);
            }
        }

        private static RuleAPI rule(String id, Runnable script) {
            return api(RuleAPI.class, (m, a) -> switch (m) {
                case "getId" -> id;
                case "getOptions", "getScriptCopy" -> List.of();
                case "runScript" -> { script.run(); yield null; }
                default -> null;
            });
        }

        Map<String, MemoryAPI> map() {
            return page.getMemoryMap();
        }

        void useStockMarketFacts() {
            Global.setSettings(api(SettingsAPI.class, (m, a) -> switch (m) {
                case "getAllBarEventSpecs" -> List.of();
                case "getColor" -> java.awt.Color.WHITE;
                case "getInt" -> 1;
                case "getFloat" -> 1f;
                default -> null;
            }));
            new BarEventManager();
            useStockMarketFacts = true;
        }

        void openBar() {
            options.clear();
            options.add("barLeave");
            currentPlugin = bar;
        }

        void openMarketPage() {
            openMarketPage(new CoopBarReturnMemory297Test.Room(2).host);
        }

        void openMarketPage(CoopSessionState session) {
            var net = new RecordingNetService(session.role());
            bridge = new CoopBattleBridge(net, session, () -> 1000L, new CoopSharedPauseCoordinator());
            stationPage = new CoopStationMarketDialog(page, bridge, dialog);
            currentPlugin = stationPage;
        }

        void visitBar() {
            options.add("marketVisitBar");
            currentPlugin.optionSelected(null, "marketVisitBar");
            assertSame(bar, currentPlugin);
        }

        void visitLegacyEvent() {
            var event = new BaseBarEvent() {
                @Override public void init(InteractionDialogAPI opened, Map<String, MemoryAPI> memory) {
                    opened.getOptionPanel().clearOptions();
                    opened.getOptionPanel().addOption("Decline", "decline");
                }
                @Override public void optionSelected(String text, Object option) { done = true; }
                @Override public boolean endWithContinue() { return false; }
            };
            currentPlugin.optionSelected(null, event);
            assertInstanceOf(BarEventDialogPlugin.class, currentPlugin);
            currentPlugin.optionSelected(null, "decline");
            assertSame(bar, currentPlugin);
        }

        void openDetachedBar() {
            openMarketPage();
            bar = new CoopBarReturnMemory297Test.NativeBar(dialog, stationPage, map());
            openBar();
            showEstablishedOffer();
            options.add("cpc_startBar");
            // Stock BarCMD sets the original rule plugin even when no initial rule matches.
            bar.optionSelected(null, "cpc_startBar");
        }

        void showEstablishedOffer() {
            PortsideBarData.getInstance().getEvents().add(new EstablishedOffer(giver));
        }

        void advanceWorldFrame() {
            protection.tick(sector);
            advanceNativeMemory();
        }

        void advanceNativeMemory() {
            entity.advance(.016f);
            person.advance(.016f);
            assertFalse(entity.contains("$unrelatedOfferFlag"));
        }

        @Override public void close() {
            protection.release();
            if (bridge != null) bridge.close();
        }
    }
}
