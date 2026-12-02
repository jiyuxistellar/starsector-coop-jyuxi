package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class NativeCareerYardAllocationTest {
    private final SettingsAPI priorSettings = Global.getSettings();

    @AfterEach
    void restoreSettings() {
        Global.setSettings(priorSettings);
    }

    @Test
    void openShipOrderAfterChoosingAnotherAuthenticatedRecipient() {
        var f = new Fixture();
        f.choose("SHOW");
        f.choose("PICK/SHIP/hull");
        assertTrue(f.card("A", "yard.site").detail().contains("你 ×1"));

        f.choose("REC/" + CareerBoard.hash("B"));
        assertTrue(f.card("A", "yard.site").detail().contains("Beta ×1"));
        assertFalse(f.card("A", "yard.site").detail().contains("你 ×1"));
        assertFalse(f.card("A", "yard.site").choices().stream().anyMatch(choice -> choice.id().startsWith("QTY/")));
        f.choose("CREATE");
        var order = f.orders.orders().get(0);
        assertEquals("A", order.creator());
        assertEquals(Map.of("B", 1), order.allocations());

        var payerCard = f.card("C", "order." + order.id());
        assertTrue(payerCard.detail().contains("Beta ×1"));
        assertTrue(payerCard.detail().contains("全额"));
        assertTrue(payerCard.choices().stream().anyMatch(choice -> choice.id().equals("PAY/600000")));
    }

    @Test
    void allocationCannotBeOpenedForPlayerWhoLeftBeforeConfirmation() {
        var f = new Fixture();
        f.choose("SHOW");
        f.choose("PICK/WEAPON/laser");
        f.choose("QTY/5");
        f.choose("REC/" + CareerBoard.hash("B"));
        f.choose("QTY/10");
        var stale = f.card("A", "yard.site");
        assertTrue(stale.detail().contains("Beta ×10"));
        assertTrue(stale.detail().contains("你 ×6"));
        f.participants.remove("B");

        assertEquals("可用操作已变化，请刷新", f.board.apply("A", "stale-request", stale.id(), stale.revision(), "CREATE"));
        assertTrue(f.orders.orders().isEmpty());
        f.participants.put("B", "Beta");
        f.choose("CREATE");
        var order = f.orders.orders().get(0);
        assertEquals(Map.of("A", 6, "B", 10), order.allocations());
        assertEquals(16, order.units());
        assertEquals(16_000_000, order.price());
    }

    private static final class Fixture {
        final Map<String, Object> save = new HashMap<>();
        final Map<String, String> participants = new LinkedHashMap<>(Map.of("A", "Alpha", "B", "Beta", "C", "Gamma"));
        final CareerOrders orders = new CareerOrders(save, new CareerTransfers(save, "fixture"));
        final CareerBoard board;
        int request;

        Fixture() {
            var ship = proxy(ShipHullSpecAPI.class, (method, args) -> method.equals("getHullName") ? "Test hull" : null);
            var weapon = proxy(WeaponSpecAPI.class, (method, args) -> method.equals("getWeaponName") ? "Test laser" : null);
            Global.setSettings(proxy(SettingsAPI.class, (method, args) -> switch (method) {
                case "getHullSpec" -> ship;
                case "getWeaponSpec" -> weapon;
                default -> null;
            }));
            var location = proxy(LocationAPI.class, (method, args) -> null);
            var site = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f(100, 100);
                default -> null;
            });
            var fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f(100, 100);
                default -> null;
            });
            var industry = proxy(Industry.class,
                    (method, args) -> method.equals("isFunctional") ? true : null);
            var market = proxy(MarketAPI.class, (method, args) -> switch (method) {
                case "getId" -> "site";
                case "getName" -> "Yard";
                case "getPrimaryEntity" -> site;
                case "isPlayerOwned", "isInEconomy" -> true;
                case "getIndustry" -> industry;
                default -> null;
            });
            var economy = proxy(EconomyAPI.class, (method, args) -> switch (method) {
                case "getMarketsCopy" -> List.of(market);
                case "getMarket" -> market;
                default -> null;
            });
            var clock = proxy(CampaignClockAPI.class,
                    (method, args) -> method.equals("getTimestamp") ? 99L : null);
            var faction = proxy(FactionAPI.class, (method, args) -> switch (method) {
                case "getKnownShips" -> Set.of("hull");
                case "getKnownWeapons" -> Set.of("laser");
                case "getKnownFighters" -> Set.of();
                case "knowsShip", "knowsWeapon" -> true;
                case "getProduction" -> plan();
                default -> null;
            });
            var sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getEconomy" -> economy;
                case "getPlayerFleet" -> fleet;
                case "getPlayerFaction" -> faction;
                case "getClock" -> clock;
                default -> null;
            });
            var yard = new NativeCareerYard(sector, "A", orders, () -> participants);
            board = new CareerBoard(save, new CareerBoard.Actions() {
                @Override public List<CareerBoard.Card> view(String player) {
                    return yard.cards(player);
                }
                @Override public String execute(String player, CareerBoard.Card card, String option) {
                    return yard.execute(player, card, option);
                }
            });
        }

        CareerBoard.Card card(String player, String id) {
            return board.view(player).stream().filter(card -> card.id().equals(id)).findFirst().orElseThrow();
        }

        void choose(String action) {
            var card = card("A", "yard.site");
            assertTrue(card.choices().stream().anyMatch(choice -> choice.id().equals(action)),
                    () -> "Expected " + action + " in " + card);
            String response = board.apply("A", "action-" + (++request), card.id(), card.revision(), action);
            assertTrue(response.endsWith("更新") || response.endsWith("认购"), response);
        }

        private static FactionProductionAPI plan() {
            int[] quantity = {0};
            return proxy(FactionProductionAPI.class, (method, args) -> switch (method) {
                case "clone" -> plan();
                case "addItem" -> {
                    quantity[0] = (int) args[2];
                    yield true;
                }
                case "getTotalCurrentCost" -> 1_000_000 * quantity[0];
                default -> null;
            });
        }
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> answers) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            Object answer = answers.apply(method.getName(), args);
            return answer == null ? ProxyDefaults.defaultValue(method.getReturnType()) : answer;
        }));
    }
}
