package coop.time;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.DeliveryBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.DeliveryMissionIntel;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.DeliveryMission;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import coop.net.MissionTcpRoom312;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.awt.Color;
import java.nio.file.Path;
import java.util.*;
import static coop.time.CoopD11CCNativeMarketMemoryTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Stock old-style freight: native accept provides cargo, native destination command validates it. */
class CoopLegacyDeliveryNative115Test {
    @TempDir static Path scratch;
    private static final String COMMODITY = "supplies";
    private static final float PAY = 13_000f, ESCROW = 4_000f, INITIAL = 20_000f;
    private static final int QUANTITY = 35;

    @BeforeAll static void nativeRuntime() throws Exception {
        CoopBarReturnMemory297Test.nativeRoot = scratch;
        CoopBarReturnMemory297Test.nativeRuntime();
    }

    @AfterAll static void closeRuntime() throws Exception {
        CoopBarReturnMemory297Test.closeNativeRuntime();
    }

    @TestFactory Collection<DynamicTest> stockFreightReadyAtAcceptanceAndPaidOnlyAtDestination() {
        var cases = new ArrayList<DynamicTest>();
        for (int count = 2; count <= 4; count++) {
            int seats = count;
            cases.add(DynamicTest.dynamicTest(count + " registered seats stock delivery", () -> run(seats)));
        }
        return cases;
    }

    private static void run(int seats) throws Exception {
        var previousSector = Global.getSector();
        var previousSettings = Global.getSettings();
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
        try (var room = new MissionTcpRoom312(seats)) {
            var spec = api(CommoditySpecAPI.class, (method, args) -> switch (method) {
                case "getName", "getLowerCaseName", "getNameInText" -> COMMODITY;
                default -> null;
            });
            Global.setSettings(api(SettingsAPI.class, (method, args) -> switch (method) {
                case "getColor" -> Color.WHITE;
                case "getCommoditySpec" -> COMMODITY.equals(args[0]) ? spec : null;
                case "getAllBarEventSpecs" -> List.of();
                default -> null;
            }));
            var worlds = new ArrayList<World>();
            for (var end : room.ends) worlds.add(new World(end.id()));
            var actor = worlds.get(seats == 2 ? 0 : seats - 1);
            actor.use();
            new PortsideBarData();
            new BarEventManager();
            var offer = new Offer(actor);
            offer.optionSelected("Accept", DeliveryBarEvent.OPTION_CONFIRM);
            assertTrue(offer.isDialogFinished());
            assertEquals(QUANTITY, actor.units.get());
            assertEquals(INITIAL - ESCROW, actor.credits.get());
            assertEquals(1, actor.intel.size());
            var accepted = (DeliveryMissionIntel) actor.intel.get(0);
            assertTrue(accepted.isAccepted());
            assertEquals(QUANTITY, accepted.getEvent().getQuantity());

            assertFalse(actor.check(actor.origin));
            actor.units.set(QUANTITY - 1);
            assertFalse(actor.check(actor.destination));
            actor.units.set(QUANTITY);
            assertTrue(actor.check(actor.destination));
            actor.complete(actor.destination);
            assertEquals(0f, actor.units.get());
            assertEquals(INITIAL + PAY, actor.credits.get());
            assertTrue(accepted.isCompleted());
            actor.complete(actor.destination);
            assertEquals(INITIAL + PAY, actor.credits.get(), "do not pay twice");
            for (var world : worlds) if (world != actor) {
                assertEquals(0f, world.units.get());
                assertEquals(INITIAL, world.credits.get());
                assertTrue(world.intel.isEmpty());
            }
        } finally {
            Global.setSector(previousSector);
            Global.setSettings(previousSettings);
        }
    }

    private static final class Offer extends DeliveryBarEvent {
        Offer(World world) {
            this.dialog = world.interaction(world.origin);
            this.market = world.origin;
            this.destination = world.destination;
            this.faction = world.faction;
            this.person = api(PersonAPI.class, (method, args) -> method.equals("getFaction") ? faction : null);
            this.commodity = COMMODITY;
            this.quantity = QUANTITY;
            this.reward = (int) PAY;
            this.escrow = (int) ESCROW;
            this.duration = 60f;
            this.random = new Random(2115);
        }
    }

    private static final class World {
        final MutableValue units = new MutableValue(0f), credits = new MutableValue(INITIAL);
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final FactionAPI faction = api(FactionAPI.class, (m, a) -> switch (m) {
            case "getId" -> "independent";
            case "getBaseUIColor" -> Color.WHITE;
            case "isPlayerFaction" -> true; // No optional post-contract contact prompt in this smoke test.
            default -> null;
        });
        final SectorAPI sector;
        final MarketAPI origin, destination;

        World(String player) throws Exception {
            origin = market(player + "-origin");
            destination = market(player + "-destination");
            var memory = CoopBarReturnMemory297Test.memory();
            var cargo = api(CargoAPI.class, (m, a) -> switch (m) {
                case "getCredits" -> credits;
                case "getCommodityQuantity" -> COMMODITY.equals(a[0]) ? units.get() : 0f;
                case "addCommodity" -> { assertEquals(COMMODITY, a[0]); units.add(((Number) a[1]).floatValue()); yield null; }
                case "removeItems" -> {
                    assertEquals(CargoAPI.CargoItemType.RESOURCES, a[0]);
                    assertEquals(COMMODITY, a[1]);
                    units.subtract(((Number) a[2]).floatValue());
                    yield null;
                }
                default -> null;
            });
            var fleet = api(CampaignFleetAPI.class, (m, a) -> m.equals("getCargo") ? cargo : null);
            var manager = api(IntelManagerAPI.class, (m, a) -> switch (m) {
                case "addIntel" -> { intel.add((IntelInfoPlugin) a[0]); yield null; }
                case "getIntel" -> intel.stream().filter(((Class<?>) a[0])::isInstance).toList();
                default -> null;
            });
            sector = api(SectorAPI.class, (m, a) -> switch (m) {
                case "getPlayerFleet" -> fleet;
                case "getPlayerFaction" -> faction;
                case "getMemory", "getMemoryWithoutUpdate" -> memory;
                case "getIntelManager" -> manager;
                default -> null;
            });
        }

        private MarketAPI market(String id) throws Exception {
            var owner = new MarketAPI[1];
            var memory = CoopBarReturnMemory297Test.memory();
            var entity = api(SectorEntityToken.class, (m, a) -> switch (m) {
                case "getMemory", "getMemoryWithoutUpdate" -> memory;
                case "getMarket" -> owner[0];
                case "getFaction" -> faction;
                case "getId" -> id;
                default -> null;
            });
            owner[0] = api(MarketAPI.class, (m, a) -> switch (m) {
                case "getId", "getName" -> id;
                case "getFaction" -> faction;
                case "getPrimaryEntity" -> entity;
                case "getMemory", "getMemoryWithoutUpdate" -> memory;
                case "getSubmarketsCopy" -> List.of();
                default -> null;
            });
            return owner[0];
        }

        InteractionDialogAPI interaction(MarketAPI market) {
            var label = api(LabelAPI.class, (m, a) -> null);
            var text = api(TextPanelAPI.class, (m, a) -> m.equals("addPara") ? label : null);
            var panel = api(OptionPanelAPI.class, (m, a) -> null);
            return api(InteractionDialogAPI.class, (m, a) -> switch (m) {
                case "getTextPanel" -> text;
                case "getOptionPanel" -> panel;
                case "getInteractionTarget" -> market.getPrimaryEntity();
                default -> null;
            });
        }

        boolean check(MarketAPI market) {
            return command(market, "checkCompletion");
        }

        void complete(MarketAPI market) {
            assertTrue(command(market, "completeMissions"));
        }

        private boolean command(MarketAPI market, String action) {
            var memory = Map.<String, MemoryAPI>of(MemKeys.LOCAL, market.getMemoryWithoutUpdate());
            return new DeliveryMission().execute("native-delivery", interaction(market), Misc.tokenize(action), memory);
        }

        void use() { Global.setSector(sector); }
    }
}
