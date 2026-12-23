package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FactionDoctrineAPI;
import com.fs.starfarer.api.campaign.FactionProductionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.PluginPickerAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberStatusAPI;
import com.fs.starfarer.api.fleet.MutableMarketStatsAPI;
import com.fs.starfarer.api.fleet.RepairTrackerAPI;
import com.fs.starfarer.api.loading.VariantSource;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import com.fs.starfarer.api.util.MutableValue;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class CareerOrderNativeSettlementTest {
    private final SettingsAPI originalSettings = Global.getSettings();
    private final FactoryAPI originalFactory = Global.getFactory();
    private final SectorAPI originalSector = Global.getSector();

    @AfterEach void restoreEngine() {
        Global.setSettings(originalSettings);
        Global.setFactory(originalFactory);
        Global.setSector(originalSector);
    }

    @Test void jointlyFundedNativeShipWaitsForOfflineBAndThenEntersOnlyBsFleetOnce() {
        var fixture = new Fixture();
        var lostReceipt = fixture.payBothAndLoseBsReceipt();
        fixture.confirmRejoinedB(lostReceipt);
        fixture.advance();
        assertEquals("生产中", fixture.order().state());
        assertEquals(1, fixture.nativeBuilds);
        assertEquals("native-hull-1", fixture.order().member());
        assertEquals(1, fixture.manifestHulls.size());
        assertEquals(100_000f, fixture.a.credits.get());
        assertEquals(100_000f, fixture.b.credits.get());

        fixture.day = 59;
        fixture.reload();
        fixture.advance();
        assertEquals("生产中", fixture.order().state());
        fixture.day = 61;
        fixture.advance();
        fixture.reload();
        assertEquals("待领取", fixture.order().state());
        assertTrue(fixture.order().canClaim("B"));
        assertFalse(fixture.order().canClaim("A"));
        assertTrue(fixture.a.members.isEmpty());
        assertTrue(fixture.b.members.isEmpty());
        assertTrue(fixture.host.pending("B").isEmpty());
        fixture.orders.collect(fixture.order(), "A");
        fixture.advance();
        assertTrue(fixture.host.pending("A").isEmpty());

        fixture.orders.collect(fixture.order(), "B");
        fixture.advance();
        var delivery = fixture.effect(fixture.b, "SHIP", 1);
        fixture.reload();
        assertEquals(delivery, fixture.effect(fixture.b, "SHIP", 1));
        assertEquals("REFUSED", fixture.a.local().apply("A", delivery, fixture.a.fleet));
        fixture.b.apply(delivery);
        fixture.b.apply(delivery);
        fixture.host.acknowledge("B", delivery.id(), "APPLIED");
        fixture.advance();
        fixture.reload();
        assertEquals("已交付", fixture.order().state());
        assertEquals(List.of("native-hull-1"), fixture.b.members.stream().map(FleetMemberAPI::getId).toList());
        assertTrue(fixture.a.members.isEmpty());
        assertTrue(fixture.host.pending("A").isEmpty());
        assertTrue(fixture.host.pending("B").isEmpty());
        assertEquals(1, fixture.nativeBuilds);
    }

    @Test void sameShipOrderRefundsExactlySixAndFourHundredThousandToItsTwoPayers() {
        var fixture = new Fixture();
        var lostReceipt = fixture.payBothAndLoseBsReceipt();
        fixture.orders.cancel(fixture.order(), "A");
        fixture.reload();
        fixture.advance();
        assertEquals("退款中", fixture.order().state());
        assertEquals(lostReceipt, fixture.effect(fixture.b, "CREDITS", -400_000));
        assertEquals(new CareerOrders.Payment(600_000, 600_000, 600_000, 0), fixture.orders.payment(fixture.order(), "A"));
        fixture.settle(fixture.a, fixture.effect(fixture.a, "CREDITS", 600_000));
        fixture.advance();
        assertEquals("退款中", fixture.order().state());
        assertEquals(700_000f, fixture.a.credits.get());
        assertEquals(100_000f, fixture.b.credits.get());
        fixture.confirmRejoinedB(lostReceipt);
        fixture.advance();
        assertEquals(new CareerOrders.Payment(400_000, 400_000, 400_000, 0), fixture.orders.payment(fixture.order(), "B"));
        fixture.settle(fixture.b, fixture.effect(fixture.b, "CREDITS", 400_000));
        fixture.reload();
        fixture.advance();
        assertEquals("已退款", fixture.order().state());
        assertEquals(700_000f, fixture.a.credits.get());
        assertEquals(500_000f, fixture.b.credits.get());
        assertEquals(new CareerOrders.Payment(600_000, 600_000, 0, 600_000), fixture.orders.payment(fixture.order(), "A"));
        assertEquals(new CareerOrders.Payment(400_000, 400_000, 0, 400_000), fixture.orders.payment(fixture.order(), "B"));
        assertTrue(fixture.host.pending("A").isEmpty());
        assertTrue(fixture.host.pending("B").isEmpty());
        assertEquals(0, fixture.nativeBuilds);
        assertTrue(fixture.a.members.isEmpty());
        assertTrue(fixture.b.members.isEmpty());
    }

    @Test void exactWholeCreditDeltasNeverSilentlyRoundToAChangedPledgeOrRefund() {
        var wallet = new Wallet("B", 31_000_000);
        var roundedDebit = new CareerTransfers.Effect("rounded-debit", "B", "CREDITS", "", "", -3);
        var roundedRefund = new CareerTransfers.Effect("rounded-refund", "B", "CREDITS", "", "", 3);
        assertEquals("REFUSED", wallet.local().apply("B", roundedDebit, wallet.fleet));
        assertEquals(31_000_000f, wallet.credits.get());
        var fractionalRefund=new Wallet("B",31_000_000);
        assertEquals("APPLIED",fractionalRefund.local().apply("B",roundedRefund,fractionalRefund.fleet));
        assertEquals(31_000_002f,fractionalRefund.credits.get());
        assertEquals(0,CareerAssetCheckpoint.carry(fractionalRefund.saved,"B").compareTo(java.math.BigDecimal.ONE));

        var exactDebit = new CareerTransfers.Effect("exact-debit", "B", "CREDITS", "", "", -4);
        var exactRefund = new CareerTransfers.Effect("exact-refund", "B", "CREDITS", "", "", 4);
        wallet.apply(exactDebit);
        wallet.apply(exactDebit);
        assertEquals(30_999_996f, wallet.credits.get());
        wallet.apply(exactRefund);
        wallet.apply(exactRefund);
        assertEquals(31_000_000f, wallet.credits.get());

        var floatingWallet = new Wallet("B", 700_000);
        floatingWallet.credits.add(0.25f);
        floatingWallet.apply(new CareerTransfers.Effect("whole-unit", "B", "CREDITS", "", "", 5));
        assertEquals(700_005.25f, floatingWallet.credits.get());
    }

    private static final class Fixture {
        final Map<String, Object> saved = new LinkedHashMap<>();
        final Wallet a = new Wallet("A", 700_000);
        final Wallet b = new Wallet("B", 500_000);
        final List<FleetMemberAPI> manifestHulls = new ArrayList<>();
        final SectorAPI sector;
        final String orderId;
        int day = 1;
        int nativeBuilds;
        CareerTransfers host;
        CareerOrders orders;
        NativeCareerYard yard;

        Fixture() {
            Global.setSettings(ApiProxies.whiteSettings());
            var hull = proxy(ShipHullSpecAPI.class, (method, args) -> switch (method) {
                case "getHullId" -> "wolf";
                case "getHullName" -> "Wolf";
                default -> null;
            });
            var variant = proxy(ShipVariantAPI.class, (method, args) -> switch (method) {
                case "getSource" -> VariantSource.STOCK;
                case "getSMods" -> new java.util.LinkedHashSet<String>();
                case "getHullSpec" -> hull;
                default -> null;
            });
            Global.setSettings(proxy(SettingsAPI.class, (method, args) -> switch (method) {
                case "getHullSpec" -> hull;
                case "createEmptyVariant" -> variant;
                case "getColor" -> java.awt.Color.WHITE;
                default -> null;
            }));
            var generated = new ArrayList<FleetMemberAPI>();
            var construction = proxy(FleetDataAPI.class, (method, args) -> switch (method) {
                case "getMembersListCopy" -> List.copyOf(generated);
                case "addFleetMember" -> {
                    assertEquals("wolf_Hull", args[0]);
                    generated.add(ship("native-hull-" + (++nativeBuilds), hull, variant));
                    yield null;
                }
                default -> null;
            });
            var temporary = proxy(CampaignFleetAPI.class, (method, args) -> method.equals("getFleetData") ? construction : null);
            var mothballs = roster(manifestHulls);
            var manifest = proxy(CargoAPI.class, (method, args) -> method.equals("getMothballedShips") ? mothballs : null);
            Global.setFactory(proxy(FactoryAPI.class, (method, args) -> switch (method) {
                case "createCargo" -> manifest;
                case "createEmptyFleet" -> temporary;
                case "createFleetMember" -> ship("pending-reconstruction", hull, variant);
                default -> null;
            }));
            var doctrine = proxy(FactionDoctrineAPI.class, (method, args) -> null);
            var faction = proxy(FactionAPI.class, (method, args) -> switch (method) {
                case "getProduction" -> plan();
                case "knowsShip" -> "wolf".equals(args[0]);
                case "getDoctrine" -> doctrine;
                default -> null;
            });
            var industry = proxy(Industry.class, (method, args) -> method.equals("isFunctional") ? true : null);
            var dynamic = proxy(DynamicStatsAPI.class, (method, args) -> method.equals("getMod") ? new StatBonus() : null);
            var stats = proxy(MutableMarketStatsAPI.class, (method, args) -> method.equals("getDynamic") ? dynamic : null);
            var market = proxy(MarketAPI.class, (method, args) -> switch (method) {
                case "getId" -> "yard";
                case "getFactionId" -> "player";
                case "getFaction" -> faction;
                case "getIndustry" -> industry;
                case "isPlayerOwned", "isInEconomy" -> true;
                case "getStats" -> stats;
                default -> null;
            });
            var economy = proxy(EconomyAPI.class, (method, args) -> method.equals("getMarket") ? market : null);
            var clock = proxy(CampaignClockAPI.class, (method, args) -> switch (method) {
                case "getTimestamp" -> (long) day;
                case "getElapsedDaysSince" -> (float) (day - (long) args[0]);
                default -> null;
            });
            var plugins = proxy(PluginPickerAPI.class, (method, args) -> null);
            var memory = ApiProxies.memory(new LinkedHashMap<>());
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getPersistentData" -> saved;
                case "getEconomy" -> economy;
                case "getFaction", "getPlayerFaction" -> faction;
                case "getClock" -> clock;
                case "getMemoryWithoutUpdate" -> memory;
                case "getPluginPicker" -> plugins;
                default -> null;
            });
            Global.setSector(sector);
            reload();
            orderId = orders.open("yard", "SHIP", "wolf", "Wolf", 1, 1_000_000, "A", Map.of("B", 1), day).id();
        }

        void reload() {
            host = new CareerTransfers(saved, "host");
            orders = new CareerOrders(saved, host);
            yard = new NativeCareerYard(sector, "A", orders, () -> Map.of("A", "Alpha", "B", "Beta"));
        }

        CareerOrders.Order order() { return orders.get(orderId); }
        void advance() { orders.advance(day, yard); }

        CareerTransfers.Effect payBothAndLoseBsReceipt() {
            assertTrue(orders.pledge(order(), "A", 600_000));
            assertTrue(orders.pledge(order(), "B", 400_000));
            advance();
            settle(a, effect(a, "CREDITS", -600_000));
            var lostReceipt = effect(b, "CREDITS", -400_000);
            b.apply(lostReceipt);
            reload();
            advance();
            assertEquals("认购中", order().state());
            assertEquals(0, nativeBuilds);
            assertEquals(new CareerOrders.Payment(600_000, 600_000, 600_000, 0), orders.payment(order(), "A"));
            assertEquals(new CareerOrders.Payment(400_000, 0, 0, 0), orders.payment(order(), "B"));
            return lostReceipt;
        }

        void confirmRejoinedB(CareerTransfers.Effect lostReceipt) {
            assertEquals(lostReceipt, effect(b, "CREDITS", -400_000));
            assertEquals(100_000f, b.credits.get());
            settle(b, lostReceipt);
            assertEquals(100_000f, b.credits.get());
        }

        CareerTransfers.Effect effect(Wallet wallet, String kind, int amount) {
            var effects = host.pending(wallet.player);
            assertEquals(1, effects.size());
            var effect = effects.get(0);
            assertEquals(wallet.player, effect.player());
            assertEquals(kind, effect.kind());
            assertEquals(amount, effect.quantity());
            return effect;
        }

        void settle(Wallet wallet, CareerTransfers.Effect effect) {
            wallet.apply(effect);
            wallet.apply(effect);
            host.acknowledge(wallet.player, effect.id(), "APPLIED");
        }
    }

    private static FactionProductionAPI plan() {
        List<FactionProductionAPI.ItemInProductionAPI> output = new ArrayList<>();
        return proxy(FactionProductionAPI.class, (method, args) -> switch (method) {
            case "clone" -> plan();
            case "clear" -> { output.clear(); yield null; }
            case "addItem" -> {
                output.add(proxy(FactionProductionAPI.ItemInProductionAPI.class, (name, ignored) -> switch (name) {
                    case "getType" -> args[0];
                    case "getSpecId" -> args[1];
                    case "getQuantity" -> args[2];
                    default -> null;
                }));
                yield true;
            }
            case "getTotalCurrentCost" -> 1_000_000 * output.stream().mapToInt(FactionProductionAPI.ItemInProductionAPI::getQuantity).sum();
            case "getCurrent" -> List.copyOf(output);
            default -> null;
        });
    }

    private static FleetMemberAPI ship(String identity, ShipHullSpecAPI hull, ShipVariantAPI variant) {
        String[] id = {identity};
        var status = proxy(FleetMemberStatusAPI.class, (method, args) -> method.equals("getHullFraction") ? 1f : null);
        var repair = proxy(RepairTrackerAPI.class, (method, args) -> method.startsWith("get") ? .5f : null);
        return proxy(FleetMemberAPI.class, (method, args) -> switch (method) {
            case "getId" -> id[0];
            case "setId" -> { id[0] = (String) args[0]; yield null; }
            case "getShipName" -> "Wolf";
            case "getHullSpec" -> hull;
            case "getVariant" -> variant;
            case "getStatus" -> status;
            case "getRepairTracker" -> repair;
            default -> null;
        });
    }

    private static final class Wallet {
        final String player;
        final Map<String, Object> saved = new LinkedHashMap<>();
        final MutableValue credits;
        final List<FleetMemberAPI> members = new ArrayList<>();
        final CampaignFleetAPI fleet;

        Wallet(String player, int startingCredits) {
            this.player = player;
            credits = new MutableValue(startingCredits);
            var cargo = proxy(CargoAPI.class, (method, args) -> method.equals("getCredits") ? credits : null);
            var data = roster(members);
            fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getCargo" -> cargo;
                case "getFleetData" -> data;
                default -> null;
            });
        }

        CareerTransfers local() { return new CareerTransfers(saved, player); }
        void apply(CareerTransfers.Effect effect) { assertEquals("APPLIED", local().apply(player, effect, fleet)); }
    }

    private static FleetDataAPI roster(List<FleetMemberAPI> members) {
        return proxy(FleetDataAPI.class, (method, args) -> switch (method) {
            case "getMembersListCopy" -> List.copyOf(members);
            case "addFleetMember" -> { members.add((FleetMemberAPI) args[0]); yield null; }
            default -> null;
        });
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> answers) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            Object answer = answers.apply(method.getName(), args);
            return answer == null ? ProxyDefaults.defaultValue(method.getReturnType()) : answer;
        }));
    }
}
