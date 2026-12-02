package coop.time;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.CheapCommodityMission;
import com.fs.starfarer.api.impl.campaign.missions.HandMeDownFreighter;
import com.fs.starfarer.api.impl.campaign.missions.SmugglingMission;
import com.fs.starfarer.api.impl.campaign.missions.SurplusShipHull;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithBarEvent;
import com.fs.starfarer.api.impl.campaign.rulecmd.FireBest;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import coop.combat.CoopBattleBridge;
import coop.compat.CoopStationMarketDialog;
import coop.session.CoopSessionState;
import coop.testing.RecordingNetService;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.util.vector.Vector2f;
import static coop.time.CoopBarReturnMemory297Test.*;
import static coop.time.CoopD11CCNativeMarketMemoryTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Actual native prompt, live Memory, native rule commands and merchant asset/UI outcome.
 * A role-bound game fixture supplies generated content, text rendering and rule-table selection.
 * This is an isolated engine API exercise per room seat, not a graphical or socket test.
 */
class CoopVisibleShipOffer114Test {
    @TempDir static Path temporary;
    @BeforeAll static void startRuntime() throws Exception {
        CoopCpcNative313Test.nativeFiles = temporary;
        CoopCpcNative313Test.loadMemory();
    }
    @AfterAll static void stopRuntime() throws Exception { CoopCpcNative313Test.unloadMemory(); }

    @TestFactory Collection<DynamicTest> delayedVisibleShipOfferAcrossEveryRoomSeat() {
        var tests = new ArrayList<DynamicTest>();
        for (int players : List.of(2, 3, 4)) {
            for (int seat = 0; seat < players; seat++) {
                int actor = seat;
                String id = (seat + players) % 2 == 0 ? "hmdf" : "sShip";
                tests.add(DynamicTest.dynamicTest(players + " players " + "HABC".charAt(seat) + " " + id,
                        () -> purchase(new Room(players).players.get(actor), id, true)));
            }
        }
        return tests;
    }

    @Test void immediateOriginalClickIsAControl() throws Exception {
        purchase(new Room(2).host, "hmdf", false);
    }

    @Test void commodityQuoteSurvivesWaitingOnBothTheListAndDetails() throws Exception {
        purchaseCommodity(true);
    }

    @Test void immediateCommodityQuoteIsAControl() throws Exception {
        purchaseCommodity(false);
    }

    @TestFactory Collection<DynamicTest> smugglingCargoSurvivesWaitingAcrossEveryRoomSeat() {
        var tests = new ArrayList<DynamicTest>();
        for (int players : List.of(2, 3, 4)) {
            var room = new Room(players);
            for (int seat = 0; seat < players; seat++) {
                int actor = seat;
                tests.add(DynamicTest.dynamicTest(players + " players " + "HABC".charAt(seat) + " smuggling",
                        () -> acceptSmuggling(room.players.get(actor), true)));
            }
        }
        return tests;
    }

    @Test void immediateSmugglingCargoIsAControl() throws Exception {
        acceptSmuggling(new Room(2).host, false);
    }

    @Test void waitedSmugglingDeliveryConsumesTheAlreadyLoadedCargo() throws Exception {
        try (var world = new Game(new Room(2).host, "smug")) {
            world.click("smug_startBar");
            world.click("contact_acceptBar");
            assertEquals(12f, world.goods.get("supplies"));
            world.arrive();
            assertTrue(world.options.contains("smug_deliverContinue"));
            world.frame();
            world.click("smug_deliverContinue");
            assertSame(SmugglingMission.Stage.COMPLETED, world.missions.get(0).getCurrentStage());
            assertEquals(0f, world.goods.getOrDefault("supplies", 0f), "delivery must actually remove the cargo");
            world.frame();
            assertFalse(world.destinationLocal.contains("$smug_quantity"), "delivery scope ends after the native action");
        }
    }

    @Test void nativeDeliveryStillRequiresSneakAndSufficientCargo() throws Exception {
        try (var world = new Game(new Room(2).host, "smug")) {
            world.click("smug_startBar");
            world.click("contact_acceptBar");
            world.arrive("OPEN");
            assertFalse(world.options.contains("smug_deliverContinue"));
            world.goods.put("supplies", 7f);
            world.arrive();
            assertFalse(world.options.contains("smug_deliverContinue"));
            assertEquals(7f, world.goods.get("supplies"));
            assertSame(SmugglingMission.Stage.SMUGGLE, world.missions.get(0).getCurrentStage());
        }
    }

    @Test void unrelatedPanelsOrMissionReferencesCannotKeepAnExpiredShipment() throws Exception {
        try (var world = new Game(new Room(2).host, "smug")) {
            world.click("smug_startBar");
            world.click("contact_acceptBar");
            world.arrive();
            assertTrue(world.options.remove("smug_deliverContinue"));
            world.frame();
            assertFalse(world.destinationLocal.contains("$smug_quantity"));
            world.arrive();
            assertTrue(world.options.contains("smug_deliverContinue"));
            world.destination.getMemoryWithoutUpdate().set("$smug_ref", new CheapCommodityMission());
            world.frame();
            assertFalse(world.destinationLocal.contains("$smug_quantity"));
            assertEquals(12f, world.goods.get("supplies"));
            assertSame(SmugglingMission.Stage.SMUGGLE, world.missions.get(0).getCurrentStage());
        }
    }

    private static void acceptSmuggling(CoopSessionState session, boolean wait) throws Exception {
        try (var world = new Game(session, "smug")) {
            assertTrue(world.options.contains("smug_startBar"));
            assertEquals("supplies", world.person.getString("$smug_commodityId"));
            assertEquals(0f, world.person.getExpire("$smug_quantity"));
            if (wait) world.frame();
            world.click("smug_startBar");
            assertTrue(world.options.contains("contact_acceptBar"));
            assertSame(world.person, world.map.get(MemKeys.LOCAL));
            if (wait) world.frame();
            world.click("contact_acceptBar");
            assertEquals(1, world.missions.size(), "native intel appeared once");
            assertSame(SmugglingMission.Stage.SMUGGLE, world.missions.get(0).getCurrentStage());
            assertEquals(Map.of("supplies", 12f), world.goods, "the acceptance must grant the native shipment");
            assertEquals(Set.of("barContinue"), world.options);
        }
    }

    private static void purchaseCommodity(boolean wait) throws Exception {
        try (var world = new Game(new Room(2).host, "cheapCom")) {
            assertTrue(world.options.contains("cheapCom_startBar"));
            assertSame(world.entity, world.map.get(MemKeys.LOCAL));
            assertEquals("supplies", world.person.getString("$cheapCom_commodityId"));
            assertEquals(0f, world.person.getExpire("$cheapCom_totalPrice"));
            if (wait) world.frame();
            world.click("cheapCom_startBar");
            assertTrue(world.options.contains("contact_acceptBar"));
            assertSame(world.person, world.map.get(MemKeys.LOCAL));
            if (wait) world.frame();
            world.click("contact_acceptBar");

            System.out.println("NATIVE_BAR_COMMODITY_WAIT wait=" + wait + " credits=" + world.credits.get()
                    + " goods=" + world.goods + " options=" + world.options);
            assertAll("native commodity asset and return",
                    () -> assertEquals(99400f, world.credits.get(), "600 credit debit once"),
                    () -> assertEquals(Map.of("supplies", 5f), world.goods),
                    () -> assertSame(world.bar, world.current),
                    () -> assertEquals(Set.of("barContinue"), world.options),
                    () -> assertNull(world.activePerson));
        }
    }

    private static void purchase(CoopSessionState session, String id, boolean wait) throws Exception {
        try (var world = new Game(session, id)) {
            assertTrue(world.options.contains(id + "_startBar"));
            assertSame(world.entity, world.map.get(MemKeys.LOCAL));
            assertSame(world.member, world.person.get("$" + id + "_member"));
            assertEquals(0f, world.person.getExpire("$" + id + "_member"));
            if (wait) world.frame();
            world.click(id + "_startBar");
            assertSame(world.person, world.map.get(MemKeys.LOCAL));
            if (wait) world.frame();
            world.click(id + "_lookBar");
            assertTrue(world.options.contains("contact_acceptBar"));
            if (wait) world.frame();
            world.click("contact_acceptBar");
            assertAll("native asset and return",
                    () -> assertEquals(75000f, world.credits.get(), "debit once"),
                    () -> { assertEquals(1, world.ships.size()); assertSame(world.member, world.ships.get(0)); },
                    () -> assertSame(world.bar, world.current),
                    () -> assertEquals(Set.of("barContinue"), world.options),
                    () -> assertNull(world.activePerson));
        }
    }

    static final class Freighter extends HandMeDownFreighter {
        final Game world;
        Freighter(Game world) { this.world = world; }
        @Override protected boolean create(MarketAPI market, boolean bar) {
            personOverride = world.giver;
            member = world.member;
            price = 25000;
            return setPersonMissionRef(world.giver, "$hmdf_ref");
        }
    }

    static final class Surplus extends SurplusShipHull {
        final Game world;
        Surplus(Game world) { this.world = world; }
        @Override protected boolean create(MarketAPI market, boolean bar) {
            personOverride = world.giver;
            member = world.member;
            price = 25000;
            return setPersonMissionRef(world.giver, "$sShip_ref");
        }
    }

    static final class Commodity extends CheapCommodityMission {
        final Game world;
        Commodity(Game world) { this.world = world; }
        @Override protected boolean create(MarketAPI market, boolean bar) {
            personOverride = world.giver;
            commodityId = "supplies";
            quantity = 5;
            pricePerUnit = 120;
            variation = Variation.LOCAL;
            return setPersonMissionRef(world.giver, "$cheapCom_ref");
        }
    }

    static final class Smuggling extends SmugglingMission {
        final Game world;
        Smuggling(Game world) { this.world = world; }
        @Override protected boolean create(MarketAPI source, boolean bar) {
            personOverride = world.giver;
            market = world.destination;
            com = api(CommodityOnMarketAPI.class, (m, a) -> switch (m) {
                case "getId" -> "supplies";
                case "getCommodity" -> world.spec;
                case "getMarket" -> market;
                default -> null;
            });
            quantity = 12;
            setStartingStage(Stage.SMUGGLE);
            setSuccessStage(Stage.COMPLETED);
            setFailureStage(Stage.FAILED);
            makeImportant(market, "$smug_target", Stage.SMUGGLE);
            setStageOnMemoryFlag(Stage.COMPLETED, market, "$smug_completed");
            return setPersonMissionRef(world.giver, "$smug_ref") && setMarketMissionRef(market, "$smug_ref");
        }
    }

    static final class Offer extends HubMissionBarEventWrapper {
        Offer(String id, HubMissionWithBarEvent mission) { super(id); this.mission = mission; }
    }

    static final class Game implements AutoCloseable {
        final SettingsAPI oldSettings = Global.getSettings();
        final SectorAPI oldSector = Global.getSector();
        final FactoryAPI oldFactory = Global.getFactory();
        final MemoryAPI entity = memory();
        final MemoryAPI person = memory();
        final MemoryAPI global = memory();
        final MemoryAPI factionMemory = memory();
        final MemoryAPI destinationLocal = memory();
        final Set<Object> options = new LinkedHashSet<>();
        final List<FleetMemberAPI> ships = new ArrayList<>();
        final List<HubMissionWithBarEvent> missions = new ArrayList<>();
        final Map<String, Float> goods = new LinkedHashMap<>();
        final MutableValue credits = new MutableValue(100000f);
        final Map<String, Object> persistent = new HashMap<>();
        final CoopMarketDialogMemory protection = new CoopMarketDialogMemory();
        final CoopCpcNative313Test.RuleTable rows = new CoopCpcNative313Test.RuleTable();
        final Map<String, MemoryAPI> map;
        final FleetMemberAPI member;
        final CommoditySpecAPI spec;
        final MarketAPI destination;
        final PersonAPI giver;
        final SectorAPI sector;
        final InteractionDialogAPI dialog;
        final CoopBattleBridge bridge;
        final CoopHostMarketUiClock clock;
        final NativeBar bar;
        PersonAPI activePerson;
        InteractionDialogPlugin current;
        boolean atDestination;

        Game(CoopSessionState session, String id) throws Exception {
            // Rules are the relevant native rows; prose, contact effects and fleets in orbit
            // are outside the fixture. No balance or fleet mutations are simulated by the table.
            rows.add(id + "OfferOptionBar", id + "_optionBar", id + "_startBar", List.of());
            if ("cheapCom".equals(id)) {
                rows.add("cheapComOfferTextLocalBar", "DialogOptionSelected", "contact_acceptBar",
                        List.of("$option == cheapCom_startBar", "$cheapCom_variation == LOCAL"),
                        "$missionId = cheapCom", "ShowRemainingCapacity $cheapCom_commodityId",
                        "DoCanAffordCheck $cheapCom_totalPrice contact_acceptBar true");
                rows.add("cheapComPostAccept", "ContactPostAccept", null,
                        List.of("$missionId == cheapCom", "$cheapCom_variation == LOCAL"),
                        "RemoveCommodity credits $cheapCom_totalPrice", "AddCommodity $cheapCom_commodityId $cheapCom_quantity");
            } else if ("smug".equals(id)) {
                rows.add("smugOfferTextBar", "DialogOptionSelected", "contact_acceptBar",
                        List.of("$option == smug_startBar"), "$missionId = smug", "ShowRemainingCapacity $smug_commodityId");
                rows.add("smugPostAccept", "ContactPostAccept", null, List.of("$missionId == smug"),
                        "AddCommodity $smug_commodityId $smug_quantity");
                rows.add("smug_checkCompletion", "MarketPostDock", "smug_deliverContinue",
                        List.of("$market.smug_target", "$tradeMode == SNEAK", "Call $market.smug_ref updateData",
                                "$smug_playerHasEnough"));
                rows.add("smug_checkCompletionCont", "DialogOptionSelected", "marketCmd_checkDebtContinue",
                        List.of("$option == smug_deliverContinue"), "RemoveCommodity $smug_commodityId $smug_quantity",
                        "$market.smug_completed = true 0", "Call $market.smug_ref updateStage");
            } else {
                rows.add(id + "OfferTextBar", "DialogOptionSelected", id + "_lookBar",
                        List.of("$option == " + id + "_startBar"), "$missionId = " + id);
                rows.add(id + "BarLookAtShip", "DialogOptionSelected", "contact_acceptBar",
                        List.of("$option == " + id + "_lookBar"), "Call $" + id + "_ref showShip",
                        "DoCanAffordCheck $" + id + "_price contact_acceptBar false");
                rows.add(id + "PostAccept", "ContactPostAccept", null, List.of("$missionId == " + id),
                        "RemoveCommodity credits $" + id + "_price", "AddShip $" + id + "_member");
            }
            spec = api(CommoditySpecAPI.class, (m, a) -> switch (m) {
                case "getName", "getLowerCaseName" -> "supplies";
                default -> null;
            });
            Global.setSettings(api(SettingsAPI.class, (m, a) -> switch (m) {
                case "getAllBarEventSpecs" -> List.of();
                case "getColor" -> java.awt.Color.WHITE;
                case "getCommoditySpec" -> "supplies".equals(a[0]) ? spec : null;
                default -> null;
            }));
            var hull = api(ShipHullSpecAPI.class, (m, a) -> switch (m) {
                case "getDesignation" -> "Freighter";
                case "getHullNameWithDashClass" -> "Fixture-class";
                default -> null;
            });
            var variant = api(ShipVariantAPI.class, (m, a) -> m.startsWith("getFullDesignation") ? "Fixture freighter" : null);
            member = api(FleetMemberAPI.class, (m, a) -> switch (m) {
                case "getId" -> "offered";
                case "getHullSpec" -> hull;
                case "getVariant" -> variant;
                default -> null;
            });
            var faction = api(FactionAPI.class, (m, a) -> switch (m) {
                case "getId" -> "independent";
                case "getMemory", "getMemoryWithoutUpdate" -> factionMemory;
                default -> null;
            });
            var location = api(LocationAPI.class, (m, a) -> m.equals("getFleets") ? List.of() : null);
            var market = api(MarketAPI.class, (m, a) -> switch (m) {
                case "getId" -> "fixture-market";
                case "getFaction" -> faction;
                case "getMemory", "getMemoryWithoutUpdate" -> entity;
                case "getContainingLocation" -> location;
                case "getLocationInHyperspace" -> new Vector2f();
                default -> null;
            });
            var system = api(StarSystemAPI.class, (m, a) -> m.equals("getNameWithLowercaseTypeShort") ? "route system" : null);
            var destinationMemory = memory();
            var destinationEntity = api(SectorEntityToken.class, (m, a) -> m.equals("getLocationInHyperspace")
                    ? new Vector2f(2500, 0) : null);
            destination = api(MarketAPI.class, (m, a) -> switch (m) {
                case "getId" -> "fixture-destination";
                case "getName" -> "destination";
                case "getFaction" -> faction;
                case "getPrimaryEntity" -> destinationEntity;
                case "getStarSystem" -> system;
                case "getMemory", "getMemoryWithoutUpdate" -> destinationMemory;
                default -> null;
            });
            var dockTarget = api(SectorEntityToken.class, (m, a) -> switch (m) {
                case "getMarket" -> destination;
                case "getMemory", "getMemoryWithoutUpdate" -> destinationLocal;
                case "getFaction" -> faction;
                default -> null;
            });
            giver = api(PersonAPI.class, (m, a) -> switch (m) {
                case "getMarket" -> market;
                case "getFaction" -> faction;
                case "getMemory", "getMemoryWithoutUpdate" -> person;
                case "getName" -> new FullName("Ship", "Seller", FullName.Gender.ANY);
                case "getNameString" -> "Ship Seller";
                case "getRank" -> "Lieutenant";
                case "getRankArticle" -> "a";
                case "getManOrWoman" -> "person";
                case "getHisOrHer" -> "their";
                default -> null;
            });
            var target = api(SectorEntityToken.class, (m, a) -> switch (m) {
                case "getId" -> market.getId();
                case "getMarket" -> market;
                case "getFaction" -> faction;
                case "getMemory", "getMemoryWithoutUpdate" -> entity;
                case "getActivePerson" -> activePerson;
                case "setActivePerson" -> { activePerson = (PersonAPI) a[0]; yield null; }
                default -> null;
            });
            var cargo = api(CargoAPI.class, (m, a) -> switch (m) {
                case "getCredits" -> credits;
                case "getSpaceLeft" -> 100f;
                case "getCommodityQuantity" -> goods.getOrDefault((String) a[0], 0f);
                case "addCommodity" -> {
                    goods.merge((String) a[0], ((Number) a[1]).floatValue(), Float::sum);
                    yield null;
                }
                case "removeCommodity" -> {
                    if (a[0] != null) goods.merge((String) a[0], -((Number) a[1]).floatValue(), Float::sum);
                    yield null;
                }
                default -> null;
            });
            Global.setFactory(api(FactoryAPI.class, (m, a) -> m.equals("createCargo")
                    ? api(CargoAPI.class, (n, b) -> "getStacksCopy".equals(n) ? List.of() : null) : null));
            var fleetData = api(FleetDataAPI.class, (m, a) -> {
                if (m.equals("addFleetMember") && a[0] != null) ships.add((FleetMemberAPI) a[0]);
                return null;
            });
            var fleet = api(CampaignFleetAPI.class, (m, a) -> switch (m) {
                case "getFleetData" -> fleetData;
                case "getCargo" -> cargo;
                default -> null;
            });
            var panel = api(OptionPanelAPI.class, (m, a) -> switch (m) {
                case "hasOption" -> options.contains(a[0]);
                case "addOption" -> { options.add(a[1]); yield null; }
                case "clearOptions" -> { options.clear(); yield null; }
                default -> null;
            });
            var text = api(TextPanelAPI.class, (m, a) -> m.equals("addPara") || m.equals("addParagraph")
                    ? api(LabelAPI.class, (n, b) -> null) : null);
            var visual = api(VisualPanelAPI.class, (m, a) -> null);
            dialog = api(InteractionDialogAPI.class, (m, a) -> switch (m) {
                case "getPlugin" -> current;
                case "setPlugin" -> { current = (InteractionDialogPlugin) a[0]; yield null; }
                case "getInteractionTarget" -> atDestination ? dockTarget : target;
                case "getOptionPanel" -> panel;
                case "getTextPanel" -> text;
                case "getVisualPanel" -> visual;
                default -> null;
            });
            var ui = api(CampaignUIAPI.class, (m, a) -> switch (m) {
                case "getCurrentInteractionDialog" -> dialog;
                case "isShowingDialog" -> true;
                default -> null;
            });
            var character = api(CharacterDataAPI.class,
                    (m, a) -> m.equals("getMemory") || m.equals("getMemoryWithoutUpdate") ? global : null);
            var plugins = api(PluginPickerAPI.class, (m, a) -> null);
            var intel = api(IntelManagerAPI.class, (m, a) -> {
                if (m.equals("addIntel") && a[0] instanceof HubMissionWithBarEvent mission) missions.add(mission);
                return null;
            });
            var rowSelector = rows.apiBoundary();
            var rules = api(RulesAPI.class, (m, a) -> {
                if (m.equals("getBestMatching") && "DialogOptionSelected".equals(a[1])
                        && "contact_acceptBar".equals(current.getMemoryMap().get(MemKeys.LOCAL).getString("$option"))) {
                    return api(RuleAPI.class, (method, args) -> switch (method) {
                        case "getId" -> "contactMissionAcceptGenericBar";
                        case "getOptions", "getScriptCopy" -> List.of();
                        case "runScript" -> { accept(); yield null; }
                        default -> null;
                    });
                }
                if (m.equals("getBestMatching")) {
                    @SuppressWarnings("unchecked") var memory = (Map<String, MemoryAPI>) a[3];
                    return rowSelector.getBestMatching(null, (String) a[1], (InteractionDialogAPI) a[2], memory);
                }
                if (m.equals("performTokenReplacement")) return a[1];
                return null;
            });
            sector = api(SectorAPI.class, (m, a) -> switch (m) {
                case "getRules" -> rules;
                case "getCharacterData" -> character;
                case "getPlayerFleet" -> fleet;
                case "getCampaignUI" -> ui;
                case "getMemory", "getMemoryWithoutUpdate" -> global;
                case "getPersistentData" -> persistent;
                case "getPluginPicker" -> plugins;
                case "getIntelManager" -> intel;
                case "isPaused" -> paused();
                case "setPaused" -> { pause((boolean) a[0]); yield null; }
                default -> null;
            });
            Global.setSector(sector);
            var page = new RuleBasedInteractionDialogPluginImpl();
            page.setEmbeddedMode(true);
            page.init(dialog);
            map = page.getMemoryMap();
            var net = new RecordingNetService(session.role());
            bridge = new CoopBattleBridge(net, session, () -> 1000L, new CoopSharedPauseCoordinator());
            bar = new NativeBar(dialog, new CoopStationMarketDialog(page, bridge, dialog), map);
            current = bar;
            clock = new CoopHostMarketUiClock(() -> true, () -> false, () -> protection.tick(sector));
            clock.sync(sector, true, session.role() == coop.net.CoopConnectionRole.HOST);
            HubMissionWithBarEvent mission = switch (id) {
                case "hmdf" -> new Freighter(this);
                case "sShip" -> new Surplus(this);
                case "cheapCom" -> new Commodity(this);
                case "smug" -> new Smuggling(this);
                default -> throw new IllegalArgumentException(id);
            };
            mission.setMissionId(id);
            mission.setGenRandom(new Random(3L));
            var offer = new Offer(id, mission);
            offer.wasShownAtMarket(market);
            new PortsideBarData().getEvents().add(offer);
            new BarEventManager();
            offer.addPromptAndOption(dialog, map);
        }

        void accept() {
            new BarCMD().execute("contactMissionAcceptGenericBar", dialog, Misc.tokenize("accept $missionId"), map);
            FireBest.fire(null, dialog, map, "ContactPostAccept");
            new BarCMD().execute("contactMissionAcceptGenericBar", dialog, Misc.tokenize("returnFromEvent true"), map);
        }

        void frame() throws Exception {
            clock.processCampaignInputPreFleetControl(List.of());
            pause(false);
            entity.advance(.016f);
            person.advance(.016f);
            destinationLocal.advance(.016f);
        }

        void arrive() { arrive("SNEAK"); }

        void arrive(String mode) {
            atDestination = true;
            options.clear();
            var page = new RuleBasedInteractionDialogPluginImpl();
            page.setEmbeddedMode(true);
            current = page;
            page.init(dialog);
            destinationLocal.set("$tradeMode", mode, 0f);
            FireBest.fire(null, dialog, page.getMemoryMap(), "MarketPostDock");
        }

        void click(String id) { current.optionSelected(id, id); }

        @Override public void close() {
            clock.sync(sector, false, false);
            protection.release();
            bridge.close();
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
            Global.setFactory(oldFactory);
        }
    }
}
