package coop.career;

import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.PlayerMarketTransaction;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import coop.compat.CoopNexCommandLedger;

import java.util.*;

/** Records native asset and credit changes by the player who actually performed them. */
public final class CareerTradeReceipts {
    private static final int MAX_PLAYER_RECEIPTS = 1024;

    private CareerTradeReceipts() {}

    public static void observePlanetkillerStorage(SectorAPI sector,String player,com.fs.starfarer.api.campaign.econ.MarketAPI market) {
        NativePlanetkillerOwnership.openStorage(sector,player,market);
    }

    public record PlanetkillerStorageMove(String mark,boolean deposited) {}

    public static PlanetkillerStorageMove planetkillerStorage(SectorAPI sector,String player,PlayerMarketTransaction transaction) {
        return NativePlanetkillerOwnership.storageTransaction(sector,player,transaction);
    }

    public static void market(SectorAPI sector, String player, PlayerMarketTransaction transaction) {
        if (sector == null || player == null || player.isBlank() || transaction == null
                || transaction.getMarket() == null || transaction.getSubmarket() == null) return;
        List<Map<String, Object>> items = new ArrayList<>();
        addStacks(items, transaction.getBought(), "BUY");
        addStacks(items, transaction.getSold(), "SELL");
        addShips(items, transaction.getShipsBought(), "BUY");
        addShips(items, transaction.getShipsSold(), "SELL");
        put(sector, player, UUID.randomUUID().toString(), "MARKET", transaction.getMarket().getId(),
                transaction.getSubmarket().getSpecId(), transaction.getCreditValue(), items);
    }

    public static void checkout(SectorAPI sector, String player, String receipt, String market, String shop,
                                float credits, Map<String, Float> quantities, Map<String, Integer> ships) {
        List<Map<String, Object>> items = new ArrayList<>();
        quantities.forEach((key,quantity) -> {
            int separator = key.indexOf(':');
            String kind = separator < 0 ? "RESOURCES" : key.substring(0,separator);
            items.add(item(quantity > 0f ? "BUY" : "SELL",kind,key.substring(separator + 1),Math.abs(quantity)));
        });
        ships.forEach((id,quantity) -> items.add(item(quantity > 0 ? "BUY" : "SELL", "SHIP", id, Math.abs(quantity))));
        put(sector,player,receipt,"MARKET",market,shop,credits,items);
    }

    private static void addStacks(List<Map<String, Object>> items, CargoAPI cargo, String action) {
        if (cargo == null) return;
        for (var stack : cargo.getStacksCopy()) {
            String id = itemId(stack);
            if (id != null) items.add(item(action, stack.getType().name(), id, stack.getSize()));
        }
    }

    private static String itemId(CargoStackAPI stack) {
        if (stack.isCommodityStack()) return stack.getCommodityId();
        if (stack.isWeaponStack() && stack.getWeaponSpecIfWeapon() != null) return stack.getWeaponSpecIfWeapon().getWeaponId();
        if (stack.isFighterWingStack() && stack.getFighterWingSpecIfWing() != null) return stack.getFighterWingSpecIfWing().getId();
        var data = stack.getSpecialDataIfSpecial();
        return data == null ? null : (data.getId() + "/" + Objects.toString(data.getData(), ""));
    }

    private static void addShips(List<Map<String, Object>> items, List<PlayerMarketTransaction.ShipSaleInfo> ships,
                                 String action) {
        for (var line : ships) {
            if (line != null && line.getMember() != null && line.getMember().getId() != null) {
                items.add(item(action, "SHIP", line.getMember().getId(), 1));
            }
        }
    }

    public static Map<String, Float> selectedCores(CargoAPI selection) {
        Map<String, Float> quantities = new TreeMap<>();
        for (var stack : selection.getStacksCopy()) {
            var spec = stack.getResourceIfResource();
            if (spec != null && Commodities.AI_CORES.equals(spec.getDemandClass()) && stack.getSize() > 0) {
                quantities.merge(spec.getId(), stack.getSize(), Float::sum);
            }
        }
        return quantities;
    }

    public static void coreTurnIn(SectorAPI sector, String player, String receipt, String faction,
                                  Map<String, Float> cores, float credits) {
        List<Map<String, Object>> items = new ArrayList<>();
        cores.forEach((id, quantity) -> items.add(item("REDEEM", "COMMODITY", id, quantity)));
        put(sector, player, receipt, "AI_CORE_TURN_IN", faction, "COMMISSION_OFFICER", credits, items);
    }

    private static Map<String, Object> item(String action, String kind, String id, float quantity) {
        return Map.of("action", action, "kind", kind, "id", id, "quantity", Float.toString(quantity));
    }

    private static void put(SectorAPI sector, String player, String receipt, String source, String target,
                            String channel, float credits, List<Map<String, Object>> items) {
        if (items.isEmpty() || !Float.isFinite(credits) || sector.getPersistentData() == null) return;
        var ledger = CareerBoard.table(sector.getPersistentData(), "commerce." + CareerBoard.hash(player));
        if (ledger.containsKey(receipt)) return;
        long timestamp = sector.getClock() == null ? 0 : sector.getClock().getTimestamp();
        ledger.put(receipt, CoopNexCommandLedger.json(Map.of("player", player, "source", source,
                "target", target, "channel", channel, "creditDelta", Float.toString(credits),
                "time", timestamp, "items", items)));
        if (ledger.size() > MAX_PLAYER_RECEIPTS) ledger.remove(ledger.keySet().iterator().next());
    }
}
