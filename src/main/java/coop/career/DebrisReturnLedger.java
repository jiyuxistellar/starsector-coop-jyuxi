package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import coop.handshake.CoopChecksum;
import coop.net.CoopJson;
import java.math.BigDecimal;
import java.util.*;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.compat.CoopNexCommandLedger.map;
import static coop.career.CareerAssetCheckpoint.*;
import static coop.career.WreckLootReceipts.strings;

/** Reconcile only receipts for the sealed batch. Never derive an award from a balance difference. */
public final class DebrisReturnLedger {
    private DebrisReturnLedger() {}

    public static boolean permitsOrder(Map<String,Object> data,String campaign,String seed,
                                       String actor,String id,Map<String,Object> trade) {
        var offer = DebrisReturnTransfer.offer(data,campaign,seed,actor,id);
        if (offer==null) return false;
        var row = coop.save.CoopDebrisFence.checked(offer.registration());
        for (String k : List.of("before","revision","ticket"))
            if (!row.get(k).equals(trade.get(k))) return false;
        return "COMMITTED".equals(row.get("state")) && row.containsKey("returnBasis");
    }
    public record Deposit(String item, BigDecimal paid) {}
    public record Plan(Map<String,Deposit> deposits, String assets, String manifest, String settled,
                       Map<String,Object> book,Map<String,String> claims) {
        public Runnable prepareInstall(SectorAPI sector,String owner,String id,String batch) {
            var merge = WreckLootReceipts.restore(sector,owner,Map.of("batches",Map.of(id,batch),"claims",claims));
            return () -> {
                merge.run();
                if (!claims.isEmpty()) acceptDebrisClaims(sector,owner,book);
            };
        }
    }

    private static void check(boolean ok) {
        if (!ok) throw new IllegalStateException("原货单、个人入舱凭据或其他资产有差异");
    }

    private static String hash(Object value) { return CoopChecksum.sha256Text(json(value)); }

    private static String assets(Map<String,Object> book) {
        var copy = new LinkedHashMap<>(book);
        copy.remove("stockUnpaid",Map.of());
        return hash(copy);
    }

    private static String salvage(Object record) {
        var clean = new TreeMap<String,Object>();
        map(record).forEach((key,value) -> { if (!Map.of().equals(value)) clean.put(key,value); });
        return hash(clean);
    }

    /** Compact fingerprints made from H's pre-debit source, covered by the native result's input hash. */
    public static Map<String,Object> basis(Map<String,Object> image,String owner) {
        var book = validate(image.get("assetCheckpoint"),owner);
        return Map.of("assets",assets(book),"rev",book.get("revision"),"checkpoint",book.get("checkpoint"),
                "salvage",salvage(image.getOrDefault("wreckSalvage",Map.of())),
                "credits",image.get("credits"),"wallet",hash(image.getOrDefault("walletRevision",Map.of())),
                "cargo",hash(image.get("cargoRevision")));
    }

    public static String localAssets(SectorAPI sector,String owner) { return assets(portable(sector,owner)); }
    public static String localSalvage(SectorAPI sector,String owner) { return salvage(WreckLootReceipts.portable(sector,owner)); }

    /** Subtract only fully evidenced receipts, then require an exact match to H's original books. */
    public static Plan prepare(String owner,String id,String batch,
                               Map<String,Object> basis,Map<String,Object> image) {
        var book = validate(image.get("assetCheckpoint"),owner);
        var prior = new LinkedHashMap<>(book);
        var other = new LinkedHashMap<>(records(book));
        var priorSalvage = new LinkedHashMap<>(map(image.get("wreckSalvage")));
        var batches = strings(priorSalvage.get("batches"));
        var claims = strings(priorSalvage.get("claims"));
        check(batch.equals(batches.remove(id)));
        var deposits = new LinkedHashMap<String,Deposit>();
        var completed = new TreeMap<String,String>();
        var unpaid = new LinkedHashMap<>(map(book.getOrDefault("stockUnpaid",Map.of())));
        for (var effect : WreckLootReceipts.effects(owner,Map.of(id,batch)).values()) {
            String key = effect.id();
            String receipt = claims.remove(key);
            if (receipt == null) { check(!other.containsKey(key)); continue; }
            check(receipt.equals(other.remove(key)));
            var data = CoopJson.parseObject(receipt);
            check("APPLIED".equals(data.get("state")) && effectHash(effect).equals(data.get("hash"))
                    && effect.equals(CareerTransfers.Effect.parse(map(data.get("effect")))));
            var earned = SalvageCommodityReserve.commodityAmount(effect);
            check(earned != null && earned.compareTo(amount(data.get("stockEarned"))) == 0);
            var paid = amount(data.get("stockApplied"));
            check(paid.signum() >= 0 && paid.compareTo(earned) <= 0);
            check(deposits.put(hash(receipt),new Deposit(effect.item(),paid)) == null);
            if (unpaid.containsKey(effect.item())) {
                var left = strings(unpaid.get(effect.item()));
                left.remove(key);
                if (left.isEmpty()) unpaid.remove(effect.item());
                else unpaid.put(effect.item(),left);
            }
            completed.put(key,receipt);
        }
        long revision = ((Number)basis.get("rev")).longValue();
        check(((Number)book.get("revision")).longValue() == Math.addExact(revision,completed.size()));
        if (completed.isEmpty()) check(book.get("checkpoint").equals(basis.get("checkpoint")));
        else check(!book.get("checkpoint").equals(basis.get("checkpoint")));
        prior.put("receipts",other);
        prior.put("stockUnpaid",unpaid);
        prior.put("revision",revision);
        prior.put("checkpoint",basis.get("checkpoint"));
        priorSalvage.put("batches",batches);
        priorSalvage.put("claims",claims);
        check(assets(prior).equals(basis.get("assets")) && salvage(priorSalvage).equals(basis.get("salvage")));
        batches.put(id,batch);
        String manifest = salvage(priorSalvage);
        return new Plan(Collections.unmodifiableMap(deposits),assets(book),manifest,
                salvage(image.get("wreckSalvage")),book,completed);
    }
}
