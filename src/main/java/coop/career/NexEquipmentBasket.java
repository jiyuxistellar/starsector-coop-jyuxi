package coop.career;

import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import java.util.*;

/** A confirmed order carries its own quantities. Catalog navigation and later orders cannot change it. */
final class NexEquipmentBasket {
    private static final int MAX_QUANTITY = 100_000_000; // CareerTransfers.Effect quantity range.
    private final SortedMap<String,Integer> lines = new TreeMap<>();
    int quantity(String key) { return lines.getOrDefault(key, 0); }
    Map<String,Integer> lines() { return Collections.unmodifiableMap(lines); }
    boolean change(String key,int delta) {
        if (!itemKey(key) || (delta != 1 && delta != -1)) return false;
        int next = quantity(key) + delta;
        if (next < 0 || next > MAX_QUANTITY) return false;
        if (next == 0) lines.remove(key); else lines.put(key,next);
        return true;
    }
    private static boolean itemKey(String key) {
        return key != null && key.length() > 2 && key.length() <= 242 && (key.startsWith("W:") || key.startsWith("F:"));
    }
    String encode() { return CoopNexCommandLedger.json(lines); }
    static NexEquipmentBasket read(String encoded) {
        var basket = new NexEquipmentBasket();
        if (itemKey(encoded)) { basket.change(encoded,1); return basket; } // Orders saved before basket support.
        if (encoded == null) return null;
        try {
            var saved = CoopJson.parseObject(encoded);
            if (saved.isEmpty()) return null;
            for (var line : saved.entrySet()) {
                Object value = line.getValue();
                if (!itemKey(line.getKey()) || !(value instanceof Long || value instanceof Integer)) return null;
                long quantity = ((Number)value).longValue();
                if (quantity < 1 || quantity > MAX_QUANTITY) return null;
                basket.lines.put(line.getKey(),(int)quantity);
            }
            return basket;
        } catch (RuntimeException invalid) { return null; }
    }
    List<CareerTransfers.Effect> delivery(String order,String actor) {
        var result = new ArrayList<CareerTransfers.Effect>();
        for (var entry : lines.entrySet()) {
            String key = entry.getKey();
            result.add(new CareerTransfers.Effect("agent.delivery."+order+"."+CareerBoard.hash(key),actor,
                    key.startsWith("F:")?"FIGHTER":"WEAPON",key.substring(2),"",entry.getValue()));
        }
        return result;
    }
    static String dispatch(CareerTransfers transfers,List<CareerTransfers.Effect> lines) {
        if(lines.isEmpty()) return "REVIEW";
        boolean pending=false, refused=false;
        for (var item : lines) {
            transfers.queue(item);
            String status=transfers.status(item.id());
            pending |= "PENDING".equals(status);
            refused |= !"PENDING".equals(status) && !"APPLIED".equals(status);
        }
        return pending ? "PENDING" : refused ? "REVIEW" : "APPLIED";
    }
}
