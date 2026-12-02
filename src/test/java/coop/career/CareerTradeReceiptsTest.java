package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.net.CoopJson;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CareerTradeReceiptsTest {
    @Test
    void nativePurchaseAndShipSaleRecordSignedNetCreditsForTheActualOperator() {
        var saved = new HashMap<String, Object>();
        var sector = proxy(SectorAPI.class, method -> method.equals("getPersistentData") ? saved : null);
        var market = proxy(MarketAPI.class, method -> method.equals("getId") ? "station" : null);
        var submarket = proxy(SubmarketAPI.class, method -> method.equals("getSpecId") ? "open_market" : null);
        var prior = Global.getFactory();
        Global.setFactory(proxy(FactoryAPI.class, method -> null));
        try {
            var fuel = proxy(CargoStackAPI.class, method -> switch (method) {
                case "isCommodityStack" -> true;
                case "getCommodityId" -> "fuel";
                case "getType" -> CargoAPI.CargoItemType.RESOURCES;
                case "getSize" -> 10.5f;
                default -> null;
            });
            var tradeA = new PlayerMarketTransaction(market, submarket, CampaignUIAPI.CoreUITradeMode.OPEN);
            tradeA.setBought(proxy(CargoAPI.class, method -> method.equals("getStacksCopy") ? List.of(fuel) : null));
            tradeA.setCreditValue(-420f);
            CareerTradeReceipts.market(sector, "A", tradeA);

            var hull = proxy(FleetMemberAPI.class, method -> method.equals("getId") ? "ship-nine" : null);
            var tradeB = new PlayerMarketTransaction(market, submarket, CampaignUIAPI.CoreUITradeMode.OPEN);
            tradeB.getShipsSold().add(new PlayerMarketTransaction.ShipSaleInfo(hull, 9_000f));
            tradeB.setCreditValue(9_000f);
            CareerTradeReceipts.market(sector, "B", tradeB);

            var a = only(saved, "A");
            var b = only(saved, "B");
            assertEquals("A", a.get("player"));
            assertEquals("-420.0", a.get("creditDelta"));
            assertEquals(List.of(Map.of("action", "BUY", "kind", "RESOURCES", "id", "fuel", "quantity", "10.5")), a.get("items"));
            assertEquals("B", b.get("player"));
            assertEquals("9000.0", b.get("creditDelta"));
            assertEquals(List.of(Map.of("action", "SELL", "kind", "SHIP", "id", "ship-nine", "quantity", "1.0")), b.get("items"));
        } finally {
            Global.setFactory(prior);
        }
    }

    private static Map<String, Object> only(Map<String, Object> saved, String player) {
        var ledger = CareerBoard.table(saved, "commerce." + CareerBoard.hash(player));
        assertEquals(1, ledger.size());
        return CoopJson.parseObject(ledger.values().iterator().next());
    }

    private static <T> T proxy(Class<T> type, Function<String, Object> answers) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            Object answer = answers.apply(method.getName());
            return answer == null ? ProxyDefaults.defaultValue(method.getReturnType()) : answer;
        }));
    }
}
