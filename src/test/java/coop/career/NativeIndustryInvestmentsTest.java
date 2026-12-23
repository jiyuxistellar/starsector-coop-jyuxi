package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.impl.campaign.econ.impl.Mining;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.loading.IndustrySpecAPI;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class NativeIndustryInvestmentsTest {
    private final SettingsAPI originalSettings = Global.getSettings();
    private final SectorAPI originalSector = Global.getSector();

    @AfterEach void restoreNativeGlobals() {
        Global.setSettings(originalSettings);
        Global.setSector(originalSector);
    }

    @Test void guestPaysOnceAndFindsPrivateNativeSupplyReceiptAfterReload() {
        var f = new Fixture();
        var quote = f.investments.cards("B").get(0);
        assertTrue(quote.choices().get(0).label().contains("2 故事点"));
        assertEquals("这份产业行动属于其他玩家", f.investments.execute("A", quote, "IMPROVE"));
        assertEquals("个人投资已登记，等待故事点支付", f.investments.execute("B", quote, "IMPROVE"));
        assertTrue(f.investments.cards("A").isEmpty());
        assertFalse(f.mining.isImproved());
        f.investments.advance();
        var payment = f.pending("B");
        assertEquals(-2, payment.quantity());
        assertTrue(f.transfers.pending("A").isEmpty());
        f.transfers.acknowledge("A", payment.id(), "APPLIED");
        f.investments.advance();
        assertFalse(f.mining.isImproved());
        f.apply("B", payment);
        assertEquals(8, f.points.get("B"));
        assertEquals(10, f.points.get("A"));
        f.reload();
        f.investments.advance();
        assertTrue(f.mining.isImproved());
        assertEquals(4, f.mining.getSupply(Commodities.ORE).getQuantity().getModifiedInt());
        assertEquals(1, f.reapplications);
        f.reload();
        f.investments.advance();
        assertEquals(1, f.reapplications);
        assertEquals(8, f.points.get("B"));
        var receipt = f.investments.cards("B").get(0);
        var supply=f.investments.cards("B").stream().filter(card->card.id().contains(".supply.")).findFirst().orElseThrow();
        assertTrue(supply.detail().contains("ore 3 → 4"));
        assertEquals("产能回执待确认", receipt.state());
        assertTrue(f.investments.cards("A").isEmpty());
        assertEquals("已保存个人产能回执", f.investments.execute("B", receipt, "RECEIVE"));
        f.reload();
        assertEquals("产能回执已确认", f.investments.cards("B").get(0).state());
        assertEquals("产业回执已变化", f.investments.execute("B", receipt, "RECEIVE"));
    }

    @Test void paidInvalidatedQuoteReturnsOnlyThePayerStoryPoints() {
        var f = new Fixture();
        var quote = f.investments.cards("B").get(0);
        f.investments.execute("B", quote, "IMPROVE");
        f.investments.advance();
        f.apply("B", f.pending("B"));
        f.live = false;
        f.investments.advance();
        f.reload();
        f.investments.advance();
        var refund = f.pending("B");
        assertEquals(2, refund.quantity());
        assertTrue(f.transfers.pending("A").isEmpty());
        f.apply("B", refund);
        f.reload();
        f.investments.advance();
        assertFalse(f.mining.isImproved());
        assertEquals(10, f.points.get("B"));
        assertEquals(10, f.points.get("A"));
        assertEquals("故事点已退回", f.investments.cards("B").get(0).state());
    }

    private static final class Extractor extends Mining {
        @Override public boolean isDisrupted() { return false; }
        @Override public void apply() {
            updateImprovementSupplyAndDemandModifiers();
            supply(Commodities.ORE, 3);
        }
    }

    private static final class Fixture {
        private final Map<String, Object> save = new HashMap<>();
        private final Map<String, Object> memory = new HashMap<>();
        private final Map<String, Integer> points = new HashMap<>(Map.of("A", 10, "B", 10));
        private final Extractor mining = new Extractor();
        private final SectorAPI sector;
        private final CampaignFleetAPI fleet;
        private boolean live = true;
        private CareerTransfers transfers;
        private NativeIndustryInvestments investments;
        private String actor = "A";
        private int reapplications;

        Fixture() {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            var spec = proxy(IndustrySpecAPI.class, call -> switch (call.name) {
                case "getId" -> "mining";
                case "getName" -> "Mining";
                default -> null;
            });
            Global.setSettings(proxy(SettingsAPI.class, call -> switch (call.name) {
                case "getInt" -> 2;
                case "getIndustrySpec" -> spec;
                default -> null;
            }));
            var marketMemory = proxy(MemoryAPI.class, call -> switch (call.name) {
                case "get" -> memory.get(call.args[0]);
                case "set" -> memory.put((String) call.args[0], call.args[1]);
                default -> null;
            });
            var market = proxy(MarketAPI.class, call -> switch (call.name) {
                case "getId" -> "colony";
                case "getName" -> "Colony";
                case "isPlayerOwned", "isInEconomy" -> live;
                case "getMemoryWithoutUpdate" -> marketMemory;
                case "getIndustry" -> mining;
                case "getIndustries" -> List.of(mining);
                case "reapplyIndustries" -> { reapplications++; mining.apply(); yield null; }
                default -> null;
            });
            mining.init("mining", market);
            mining.apply();
            var economy = proxy(EconomyAPI.class, call -> switch (call.name) {
                case "getMarketsCopy" -> List.of(market);
                case "getMarket" -> market;
                default -> null;
            });
            var stats = proxy(MutableCharacterStatsAPI.class, call -> switch (call.name) {
                case "getStoryPoints" -> points.get(actor);
                case "spendStoryPoints" -> {
                    assertEquals("联机殖民地产业改良", call.args[5]);
                    points.merge(actor, -((int) call.args[0]), Integer::sum); yield null;
                }
                case "addStoryPoints" -> { points.merge(actor, (int) call.args[0], Integer::sum); yield null; }
                default -> null;
            });
            var cargo = proxy(CargoAPI.class, call -> null);
            var fleetData = proxy(FleetDataAPI.class, call -> null);
            fleet = proxy(CampaignFleetAPI.class, call -> switch (call.name) {
                case "getCargo" -> cargo;
                case "getFleetData" -> fleetData;
                default -> null;
            });
            sector = proxy(SectorAPI.class, call -> switch (call.name) {
                case "getPersistentData" -> save;
                case "getEconomy" -> economy;
                case "getPlayerStats" -> stats;
                default -> null;
            });
            Global.setSector(sector);
            reload();
        }

        private void reload() {
            transfers = new CareerTransfers(save, "same-room");
            investments = new NativeIndustryInvestments(sector, transfers, (player, market) -> true);
        }

        private CareerTransfers.Effect pending(String player) {
            var pending = transfers.pending(player);
            assertEquals(1, pending.size());
            return pending.get(0);
        }

        private void apply(String player, CareerTransfers.Effect effect) {
            actor = player;
            assertEquals("APPLIED", transfers.apply(player, effect, fleet));
            transfers.acknowledge(player, effect.id(), "APPLIED");
        }
    }

    private record Call(String name, Object[] args) { }

    private static <T> T proxy(Class<T> type, Function<Call, Object> answers) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            Object answer = answers.apply(new Call(method.getName(), args));
            return answer == null ? ProxyDefaults.defaultValue(method.getReturnType()) : answer;
        }));
    }
}
