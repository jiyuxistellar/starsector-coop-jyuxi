package coop.time;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.util.MutableValue;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.ui.LabelAPI;
import exerelin.campaign.intel.missions.BuyShip;
import coop.combat.CoopBattleBridge;
import coop.compat.CoopStationMarketDialog;
import coop.net.MissionTcpRoom312;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static coop.time.CoopBarReturnMemory297Test.*;
import static coop.time.CoopD11CCNativeMarketMemoryTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Native Nex BuyShip routing with the stock bar command and memory timers. */
class CoopNexShipBarRoute116Test {
    @TempDir static Path temporary;
    SettingsAPI oldSettings;
    FactoryAPI oldFactory;
    SectorAPI oldSector;

    @BeforeAll static void startNative() throws Exception {
        CoopCpcNative313Test.nativeFiles = temporary;
        CoopCpcNative313Test.loadMemory();
    }
    @AfterAll static void closeNative() throws Exception { CoopCpcNative313Test.unloadMemory(); }
    @BeforeEach void remember() {
        oldSettings = Global.getSettings();
        oldFactory = Global.getFactory();
        oldSector = Global.getSector();
    }
    @AfterEach void restore() {
        Global.setSettings(oldSettings);
        Global.setFactory(oldFactory);
        Global.setSector(oldSector);
    }

    @TestFactory Collection<DynamicTest> nativeNexShipDeclineAndPickerRoutingAfterWorldAdvances() {
        var cases = new ArrayList<DynamicTest>();
        for (int seats : List.of(2, 3, 4)) {
            for (int seat = 0; seat < seats; seat++) {
                int selected = seat;
                cases.add(DynamicTest.dynamicTest(seats + " seats " + "HABC".charAt(seat), () -> run(seats, selected)));
            }
        }
        return cases;
    }

    @TestFactory Collection<DynamicTest> nativeNexShipSaleSettlesAfterWorldAdvances() {
        var cases = new ArrayList<DynamicTest>();
        for (int seats : List.of(2, 3, 4)) {
            for (int seat = 0; seat < seats; seat++) {
                int selected = seat;
                cases.add(DynamicTest.dynamicTest(seats + " seats " + "HABC".charAt(seat),
                        () -> sell(seats, selected, true)));
            }
        }
        cases.add(DynamicTest.dynamicTest("immediate settlement control", () -> sell(2, 0, false)));
        return cases;
    }

    private static void sell(int seats, int seat, boolean wait) throws Exception {
        try (var room = new MissionTcpRoom312(seats); var world = new World(room.ends.get(seat))) {
            world.enter();
            world.select();
            world.tick();
            world.click("nex_bShip_pickShip");
            assertNotNull(world.picker);
            world.options.clear();
            world.picker.pickedFleetMembers(List.of(world.ship));
            assertEquals(0f, world.personMemory.getExpire("$nex_bShip_price"));
            assertEquals(0f, world.personMemory.getExpire("$nex_bShip_member"));
            assertEquals(0f, world.personMemory.getExpire("$nex_bShip_ref2"));
            if (wait) {
                world.tick();
                world.tick();
            }

            world.click("contact_acceptBar");
            assertAll(
                    () -> assertEquals(1000f, world.credits.get(), "paid exactly the quoted sale price"),
                    () -> assertEquals(List.of(world.ship), world.removed, "only the selected hull was removed"),
                    () -> assertEquals(1, world.confirmed, "native confirmation uses the same accepted mission"),
                    () -> assertNull(world.person),
                    () -> assertEquals(Set.of("barContinue"), world.options));
            world.tick();
            assertFalse(world.personMemory.contains("$nex_bShip_member"));
        }
    }

    private static void run(int seats, int seat) throws Exception {
        try (var room = new MissionTcpRoom312(seats); var world = new World(room.ends.get(seat))) {
            world.enter();
            world.select();
            world.click("contact_declineBarNoContinue");
            assertInstanceOf(BarCMD.class, world.current);
            assertNull(world.person);
            assertFalse(world.entity.contains("$BarCMD"));

            world.leaveAndReenter();
            world.select();
            world.tick();
            world.click("nex_bShip_pickShip");
            var picker = world.picker;
            assertNotNull(picker);
            world.tick();
            world.options.clear();
            // The graphical boundary returns a single eligible fixture hull to the actual Nex callback.
            picker.pickedFleetMembers(List.of(world.ship));
            assertEquals(Set.of("nex_bShip_pickShip", "contact_acceptBar", "contact_declineBarNoContinue"), world.options,
                    "Native Nex ship picker must expose the native bar choices");
            world.click("contact_declineBarNoContinue");
            world.leaveAndReenter();
            world.click("barLeave");
            assertSame(world.station, world.current);
        }
    }

    private static final class Offer extends HubMissionBarEventWrapper {
        private final World world;
        Offer(World world) { super("nex_bShip"); this.world = world; }
        @Override public boolean shouldShowAtMarket(MarketAPI market) {
            if (mission != null) abortMission();
            mission = new Purchase(world);
            mission.setMissionId("nex_bShip");
            mission.setGenRandom(new Random(5L));
            return true;
        }
    }

    private static final class Purchase extends BuyShip {
        final World world;
        Purchase(World world) { this.world = world; }
        @Override protected boolean create(MarketAPI market, boolean bar) {
            personOverride = world.giver;
            variation = Variation.COLLECTOR;
            return setPersonMissionRef(personOverride, "$nex_bShip_ref");
        }
        @Override protected List<FleetMemberAPI> getEligibleShips(boolean rulePickerMode) { return List.of(world.ship); }
        @Override protected float getPrice() { return 1000f; }
        @Override protected void afterSale(InteractionDialogAPI dialog, Map<String, MemoryAPI> memory) {
            world.confirmed++;
        }
    }

    private static final class World implements AutoCloseable {
        final MemoryAPI entity = memory(), global = memory(), factionMemory = memory(), marketMemory = memory();
        final MemoryAPI personMemory = memory();
        final PersonAPI giver;
        final ShipVariantAPI variant = api(ShipVariantAPI.class, (m, a) -> "Fixture");
        final ShipHullSpecAPI hull = api(ShipHullSpecAPI.class, (m, a) -> "Fixture");
        final FleetMemberAPI ship = api(FleetMemberAPI.class, (m, a) -> switch (m) {
            case "getHullSpec" -> hull;
            case "getVariant" -> variant;
            default -> null;
        });
        final MutableValue credits = new MutableValue(0f);
        final List<FleetMemberAPI> removed = new ArrayList<>();
        int confirmed;
        final Set<Object> options = new LinkedHashSet<>();
        final Map<String, Object> saved = new LinkedHashMap<>();
        final List<EveryFrameScript> transients = new ArrayList<>();
        final CoopMarketDialogMemory protection = new CoopMarketDialogMemory();
        final CoopCpcNative313Test.RuleTable rows = new CoopCpcNative313Test.RuleTable();
        final SectorAPI sector;
        final InteractionDialogAPI dialog;
        final CoopStationMarketDialog station;
        final CoopBattleBridge bridge;
        FleetMemberPickerListener picker;
        InteractionDialogPlugin current;
        PersonAPI person;

        World(MissionTcpRoom312.End end) throws Exception {
            addShipRules();
            rows.add("bar_optionSel", "DialogOptionSelected", null, List.of("$option == marketVisitBar"), "BarCMD showOptions");
            rows.add("contactMissionDeclineGenericBarNC", "DialogOptionSelected", null,
                    List.of("$option == contact_declineBarNoContinue"), "BarCMD returnFromEvent false");
            rows.add("marketReturnFromBar", "ReturnFromBar", null, List.of(), "$menuState = main 0", "FireAll PopulateOptions");
            rows.add("marketVisitBarOption", "PopulateOptions", "marketVisitBar", List.of());
            Global.setSettings(api(SettingsAPI.class, (m, a) -> switch (m) {
                case "getAllBarEventSpecs" -> List.of();
                case "getInt" -> 3;
                case "getFloat" -> 1f;
                case "getColor" -> java.awt.Color.WHITE;
                case "getString" -> a[a.length - 1];
                default -> null;
            }));
            Global.setFactory(api(FactoryAPI.class, (m, a) -> m.equals("createCargo")
                    ? api(CargoAPI.class, (n, b) -> n.equals("getStacksCopy") ? List.of() : null) : null));
            var faction = api(FactionAPI.class, (m, a) -> switch (m) {
                case "getId" -> "neutral";
                case "isNeutralFaction" -> true;
                case "getMemory", "getMemoryWithoutUpdate" -> factionMemory;
                default -> null;
            });
            var market = api(MarketAPI.class, (m, a) -> switch (m) {
                case "getId", "getName" -> "fixture-market";
                case "getMemory", "getMemoryWithoutUpdate" -> marketMemory;
                case "getFaction" -> faction;
                default -> null;
            });
            giver = api(PersonAPI.class, (m, a) -> switch (m) {
                case "getId", "getNameString" -> "ship-buyer";
                case "getName" -> new FullName("Ship", "Buyer", FullName.Gender.ANY);
                case "getManOrWoman", "getPostId" -> "person";
                case "getMarket" -> market;
                case "getFaction" -> faction;
                case "getMemory", "getMemoryWithoutUpdate" -> personMemory;
                default -> null;
            });
            var target = api(SectorEntityToken.class, (m, a) -> switch (m) {
                case "getId", "getName" -> "fixture-market";
                case "getFaction" -> faction;
                case "getMarket" -> market;
                case "getMemory", "getMemoryWithoutUpdate" -> entity;
                case "getActivePerson" -> person;
                case "setActivePerson" -> { person = (PersonAPI) a[0]; yield null; }
                default -> null;
            });
            var panel = api(OptionPanelAPI.class, (m, a) -> switch (m) {
                case "addOption" -> { options.add(a[1]); yield null; }
                case "clearOptions" -> { options.clear(); yield null; }
                case "hasOption" -> options.contains(a[0]);
                case "hasOptions" -> !options.isEmpty();
                default -> null;
            });
            var text = api(TextPanelAPI.class, (m, a) -> m.startsWith("add")
                    ? api(LabelAPI.class, (n, b) -> null) : null);
            var visual = api(VisualPanelAPI.class, (m, a) -> null);
            dialog = api(InteractionDialogAPI.class, (m, a) -> switch (m) {
                case "getPlugin" -> current;
                case "setPlugin" -> { current = (InteractionDialogPlugin) a[0]; yield null; }
                case "getInteractionTarget" -> target;
                case "getOptionPanel" -> panel;
                case "getTextPanel" -> text;
                case "getVisualPanel" -> visual;
                case "showFleetMemberPickerDialog" -> { picker = (FleetMemberPickerListener) a[a.length - 1]; yield null; }
                default -> null;
            });
            var ui = api(CampaignUIAPI.class, (m, a) -> switch (m) {
                case "getCurrentInteractionDialog" -> dialog;
                case "isShowingDialog" -> true;
                default -> null;
            });
            var character = api(CharacterDataAPI.class, (m, a) -> m.equals("getMemory") ? global : null);
            var important = api(ImportantPeopleAPI.class, (m, a) -> null);
            var playerCargo = api(CargoAPI.class, (m, a) -> switch (m) {
                case "getStacksCopy" -> List.of();
                case "getCredits" -> credits;
                default -> null;
            });
            var fleetData = api(FleetDataAPI.class, (m, a) -> {
                if (m.equals("removeFleetMember")) removed.add((FleetMemberAPI) a[0]);
                return null;
            });
            var player = api(CampaignFleetAPI.class, (m, a) -> switch (m) {
                case "getCargo" -> playerCargo;
                case "getFleetData" -> fleetData;
                default -> null;
            });
            var intel = api(IntelManagerAPI.class, (m, a) -> m.equals("getIntel") ? List.of() : null);
            var rules = api(RulesAPI.class, (m, a) -> switch (m) {
                case "getAllMatching" -> {
                    var trigger = (String) a[1];
                    var currentDialog = (InteractionDialogAPI) a[2];
                    var memory = memoryMap(a[3]);
                    var match = rows.match(trigger, currentDialog, memory);
                    if ("Nex_BShip_ShipPicked".equals(trigger)) {
                        var init = rows.match("FixtureNexShipPickedInit", currentDialog, memory);
                        yield List.of(init, match);
                    }
                    yield match == null ? List.of() : List.of(match);
                }
                case "getBestMatching" -> {
                    var memory = memoryMap(a[3]);
                    var trigger = (String) a[1];
                    if ("DialogOptionSelected".equals(trigger)
                            && "contact_acceptBar".equals(memory.get("local").getString("$option"))) {
                        trigger = "FixtureNexAcceptBar";
                    }
                    yield rows.match(trigger, (InteractionDialogAPI) a[2], memory);
                }
                case "performTokenReplacement" -> a[1];
                default -> null;
            });
            sector = api(SectorAPI.class, (m, a) -> switch (m) {
                case "getCampaignUI" -> ui;
                case "getIntelManager" -> intel;
                case "getMemory", "getMemoryWithoutUpdate" -> global;
                case "getCharacterData" -> character;
                case "getImportantPeople" -> important;
                case "getPlayerFleet" -> player;
                case "getRules" -> rules;
                case "getPersistentData" -> saved;
                case "hasTransientScript" -> transients.stream().anyMatch(((Class<?>) a[0])::isInstance);
                case "getTransientScripts" -> transients;
                case "addTransientScript" -> { transients.add((EveryFrameScript) a[0]); yield null; }
                default -> null;
            });
            use();
            new PortsideBarData();
            new BarEventManager();
            PortsideBarData.getInstance().getEvents().add(new Offer(this));
            var page = new RuleBasedInteractionDialogPluginImpl();
            page.setEmbeddedMode(true);
            page.init(dialog);
            bridge = new CoopBattleBridge(end.net, end.session, () -> 1000L, new CoopSharedPauseCoordinator());
            station = new CoopStationMarketDialog(page, bridge, dialog);
            current = station;
            entity.set("$tradeMode", "OPEN");
            options.add("marketVisitBar");
        }
        @SuppressWarnings("unchecked")
        private static Map<String,MemoryAPI> memoryMap(Object value) { return (Map<String,MemoryAPI>) value; }
        private void addShipRules() throws Exception {
            rows.add("nex_bShipOfferOptionBar_generic", "nex_bShip_optionBar", "nex_bShip_start", List.of());
            rows.add("nex_bShipOfferInit", "DialogOptionSelected", null, List.of("$option == nex_bShip_start"),
                    "$missionId = nex_bShip", "FireAll Nex_BShip_PreShipPick");
            rows.add("nex_bShipOfferOptionsNonBar", "Nex_BShip_PreShipPick", "contact_decline",
                    List.of("!$nex_bShip_barEvent"), "AddOption 0 nex_bShip_pickShip Pick");
            rows.add("nex_bShipOfferOptionsBar", "Nex_BShip_PreShipPick", "contact_declineBarNoContinue",
                    List.of("$nex_bShip_barEvent"), "AddOption 0 nex_bShip_pickShip Pick");
            rows.add("nex_bShipSelected", "DialogOptionSelected", null,
                    List.of("$option == nex_bShip_pickShip", "!$nex_bShip_barEvent"), "Call $nex_bShip_ref showPicker");
            rows.add("nex_bShipSelectedBar", "DialogOptionSelected", null,
                    List.of("$option == nex_bShip_pickShip", "$nex_bShip_barEvent"), "Call $nex_bShip_ref showPicker");
            rows.add("contactMissionAcceptGenericBar", "FixtureNexAcceptBar", null,
                    List.of("$option == contact_acceptBar"), "BarCMD accept $missionId",
                    "FireBest ContactPostAccept", "BarCMD returnFromEvent true");
            rows.add("nex_bShipPostAccept", "ContactPostAccept", null,
                    List.of("$missionId == nex_bShip"), "AddCommodity credits $nex_bShip_price",
                    "RemoveShip $nex_bShip_member", "Call $nex_bShip_ref2 confirm");
            rows.add("nex_bShipSelectedInit", "FixtureNexShipPickedInit", null, List.of(),
                    "Call $nex_bShip_ref updateData", "Call $nex_bShip_ref showShip");
            rows.add("nex_bShipSelectedOptions", "Nex_BShip_ShipPicked", "contact_accept",
                    List.of("!$nex_bShip_barEvent"), "AddOption 0 nex_bShip_pickShip Pick", "AddOption 1 contact_decline Decline");
            rows.add("nex_bShipSelectedOptionsBar", "Nex_BShip_ShipPicked", "contact_acceptBar",
                    List.of("$nex_bShip_barEvent"), "AddOption 0 nex_bShip_pickShip Pick", "AddOption 1 contact_declineBarNoContinue Decline");
        }
        void use() { Global.setSector(sector); }
        void tick() throws Exception {
            use();
            protection.tick(sector);
            pause(false);
            entity.advance(.016f);
            personMemory.advance(.016f);
        }
        void enter() throws Exception {
            use();
            click("marketVisitBar");
            assertInstanceOf(BarCMD.class, current);
            assertTrue(options.contains("barLeave"));
            tick();
        }
        void select() {
            click("nex_bShip_start");
            assertEquals(Set.of("nex_bShip_pickShip", "contact_declineBarNoContinue"), options,
                    "Native Nex bar ship offer must not route to the contact-only decline");
        }
        void leaveAndReenter() throws Exception {
            use();
            click("barLeave");
            assertSame(station, current);
            assertNull(person);
            assertEquals(Set.of("marketVisitBar"), options);
            tick();
            enter();
        }
        void click(String option) {
            use();
            assertTrue(options.contains(option), "visible native option " + option + ": " + options);
            current.optionSelected(null, option);
            assertFalse(options.contains(RuleBasedInteractionDialogPluginImpl.FAILSAFE_LEAVE));
        }
        @Override public void close() {
            use();
            protection.release();
            bridge.close();
        }
    }
}
