package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class NexGroundLootTest {
    @Test
    void allocatesWholeItemsWithoutDroppingRemainders() {
        assertEquals(Map.of("alpha", 3, "bravo", 2), NexGroundLoot.split(5, Map.of("bravo", 1d, "alpha", 1d)));
        assertEquals(Map.of("bravo", 1), NexGroundLoot.split(1, Map.of("alpha", 1d, "bravo", 3d)));
        assertThrows(IllegalArgumentException.class, () -> NexGroundLoot.split(3, Map.of("alpha", Double.NaN)));
    }

    @Test
    void journalsEachActorsReceiptBeforeDeliveryAndRecoversItOnce() {
        var save = new HashMap<String, Object>();
        var transfers = new CareerTransfers(save, "campaign");
        var loot = new NexGroundLoot(save, transfers);
        String battle = CareerBoard.hash("ground contact");
        var units = List.of(new NexGroundLoot.Contribution("order1", "alpha", 3),
                new NexGroundLoot.Contribution("order2", "bravo", 2));
        loot.settle(battle, "jangala", units, List.of(new NexGroundLoot.Spoil("supplies", 7),
                new NexGroundLoot.Spoil("", 11), new NexGroundLoot.Spoil("supplies", 3)));
        var alpha = transfers.pending("alpha");
        var bravo = transfers.pending("bravo");
        assertEquals(Map.of("", 7, "supplies", 6), quantities(alpha));
        assertEquals(Map.of("", 4, "supplies", 4), quantities(bravo));
        assertTrue(transfers.pending("charlie").isEmpty());
        assertTrue(loot.cards("charlie").isEmpty());
        transfers.acknowledge("bravo", alpha.get(0).id(), "APPLIED");
        assertEquals(2, transfers.pending("alpha").size());

        // A save taken with only the journal written must recover the exact queued effect.
        CareerBoard.table(save, "effects").remove(alpha.get(0).id());
        var restored = new NexGroundLoot(save, new CareerTransfers(save, "campaign"));
        restored.advance();
        restored.settle(battle, "jangala", units, List.of(new NexGroundLoot.Spoil("", 80000)));
        assertEquals(quantities(alpha), quantities(transfers.pending("alpha")));
        for (var effect : alpha) transfers.acknowledge("alpha", effect.id(), "APPLIED");
        restored.advance();
        assertTrue(transfers.pending("alpha").isEmpty());
        assertEquals("已领取", restored.cards("alpha").get(0).state());
        assertEquals("等待领取", restored.cards("bravo").get(0).state());
    }

    @Test
    void usesActualNexMarketValuationWithoutReadingHostCargo() {
        var prior = Global.getSettings();
        Global.setSettings(ApiProxies.whiteSettings());
        try {
            verifyMarketValuation();
        } finally {
            Global.setSettings(prior);
        }
    }

    private static void verifyMarketValuation() {
        var suppliesSpec = proxy(CommoditySpecAPI.class, Map.of("getBasePrice", 100f, "getEconUnit", 3000f, "hasTag", false));
        var supplies = proxy(CommodityOnMarketAPI.class, Map.of("getId", "supplies", "getCommodity", suppliesSpec,
                "getAvailable", 8, "getMaxDemand", 8, "isPersonnel", false));
        var market = proxy(MarketAPI.class, Map.of("getAllCommodities", List.of(supplies)));
        String manifest = CareerBoard.hash("exact battle");
        var half = NexGroundTurnListener.nativeSpoils(market, 0.5, manifest);
        var full = NexGroundTurnListener.nativeSpoils(market, 1, manifest);
        assertFalse(half.isEmpty());
        assertEquals(half, NexGroundTurnListener.nativeSpoils(market, 0.5, manifest));
        for (int i = 0; i < half.size(); i++) {
            assertEquals(half.get(i).commodity(), full.get(i).commodity());
            assertTrue(full.get(i).quantity() >= 2L * half.get(i).quantity());
        }
        assertEquals(List.of(), NexGroundTurnListener.nativeSpoils(market, 0, manifest));
    }

    private static Map<String, Integer> quantities(List<CareerTransfers.Effect> effects) {
        var result = new HashMap<String, Integer>();
        for (var effect : effects) result.put(effect.item(), effect.quantity());
        return result;
    }

    private static <T> T proxy(Class<T> type, Map<String, Object> methods) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            return switch (method.getName()) {
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                default -> {
                    if (!methods.containsKey(method.getName())) throw new AssertionError(method.getName());
                    yield methods.get(method.getName());
                }
            };
        }));
    }
}
