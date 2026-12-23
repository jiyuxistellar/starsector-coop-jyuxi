package coop.career;

import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;

/** The player who executed native salvage keeps the original contents and claims each stack once. */
public final class WreckLootReceipts {
    static final String PREFIX = "wreck-loot.";
    private static final Map<SectorAPI,Map<String,Map<String,String>>> PENDING = new WeakHashMap<>();

    private WreckLootReceipts() {}

    private static String tableName(String owner) {
        return "wreckLoot." + CareerBoard.hash(owner);
    }

    private static Map<String, String> rows(SectorAPI sector, String owner) {
        return read(sector.getPersistentData(),tableName(owner));
    }

    private static String claimTable(String owner) { return tableName(owner)+".claims"; }

    static void invalidatePending(SectorAPI sector,String owner) {
        var owners=PENDING.get(sector);
        if (owners!=null) owners.remove(owner);
    }

    private static Map<String,String> read(Map<String,Object> save,String name) {
        return save.containsKey("coop.career."+name+".v1") ? CareerBoard.table(save,name) : Map.of();
    }

    private static String hash(CareerTransfers.Effect effect) {
        return CareerBoard.hash(CoopNexCommandLedger.json(effect.wire()));
    }

    private static boolean validProof(String raw,CareerTransfers.Effect effect) {
        if (raw==null) return false;
        var proof=CoopJson.parseObject(raw);
        return hash(effect).equals(proof.get("hash"))
                && ("APPLIED".equals(proof.get("state")) || "APPLYING".equals(proof.get("state")));
    }

    private static boolean applied(String raw) {
        return raw!=null && "APPLIED".equals(CoopJson.parseObject(raw).get("state"));
    }

    /** Included with the matching owner's cargo snapshot before it is archived by the host. */
    public static Map<String,Object> portable(SectorAPI sector,String owner) {
        var batches=rows(sector,owner);
        var wrecks=SharedWreckSalvage.portableProofs(sector,owner);
        var debris=SharedDebrisSalvage.portableProofs(sector,owner);
        if (batches.isEmpty() && wrecks.isEmpty() && debris.isEmpty()) return Map.of();
        var claims=new LinkedHashMap<>(read(sector.getPersistentData(),claimTable(owner)));
        // The first escrow build used the career channel's campaign/host/player receipt scope.
        // The effect hash carries the exact owner and contents, so only matching old receipts migrate.
        var legacy=sector.getPersistentData().entrySet().stream().filter(entry->entry.getKey().startsWith("coop.career.receipts."))
                .map(Map.Entry::getValue).filter(Map.class::isInstance).map(value->(Map<?,?>)value).toList();
        var original=effects(owner,batches);
        for (var effect:original.values()) {
            String current=CareerAssetCheckpoint.receipt(sector.getPersistentData(),effect);
            if (validProof(current,effect)) {claims.put(effect.id(),current);continue;}
            if (claims.containsKey(effect.id())) continue;
            for (var scope:legacy) if (scope.get(effect.id()) instanceof String proof && validProof(proof,effect)) {
                claims.put(effect.id(),proof);
                break;
            }
        }
        return Map.of("batches",new LinkedHashMap<>(batches),"claims",claims,"wrecks",wrecks,"debris",debris);
    }

    private static Map<String,String> archivedClaims(Object image) {
        return image instanceof Map<?,?> row ? strings(row.get("claims")) : Map.of();
    }

    static boolean claimedCommodity(Map<String, Object> archive, SharedWreckSalvage.Attempt attempt,
                                    String owner, String commodity) {
        if (attempt == null) return false;
        try {
            var batch = strings(archive.get("batches")).get(attempt.nonce());
            if (batch == null || !attempt.key().equals(CoopJson.parseObject(batch).get("site"))) return false;
            var claims = archivedClaims(archive);
            return effects(owner, Map.of(attempt.nonce(), batch)).values().stream()
                    .filter(effect -> "COMMODITY".equals(effect.kind()) && commodity.equals(effect.item()))
                    .anyMatch(effect -> applied(claims.get(effect.id())) && validProof(claims.get(effect.id()), effect));
        } catch (RuntimeException malformed) {
            return false;
        }
    }

    static boolean capturedPlanetaryShield(Map<String, Object> archive, SharedWreckSalvage.Attempt attempt, String owner) {
        var raw = strings(archive.get("batches")).get(attempt.nonce());
        if (raw == null || !attempt.key().equals(CoopJson.parseObject(raw).get("site"))) return false;
        return effects(owner, Map.of(attempt.nonce(), raw)).values().stream().anyMatch(effect -> {
            if (!SalvageAssets.KIND.equals(effect.kind()) || !"industry_bp".equals(effect.item())) return false;
            var payload = (List<?>) CoopJson.parse(effect.payload());
            return payload.size() == 3 && "SPECIAL".equals(payload.get(0))
                    && Float.parseFloat((String) payload.get(1)) == 1f && "1planetaryshield".equals(payload.get(2));
        });
    }

    public static boolean hasAppliedClaims(Object image) {
        return archivedClaims(image).values().stream().anyMatch(WreckLootReceipts::applied);
    }

    /** A later cargo revision alone cannot erase an unclaimed manifest or substitute new drops. */
    public static boolean preservesBatches(Object prior, Object replacement) {
        try {
            if (!(prior instanceof Map<?,?> row)) return prior == null;
            var expected = strings(row.get("batches"));
            if (expected.isEmpty()) return true;
            if (!(replacement instanceof Map<?,?> next)) return false;
            var actual = strings(next.get("batches"));
            return actual.entrySet().containsAll(expected.entrySet());
        } catch (RuntimeException malformed) {
            return false;
        }
    }

    public static boolean hasLaterClaims(Object prior,Object archived) {
        var current=archivedClaims(prior);
        var before=archivedClaims(archived);
        for (var entry : current.entrySet()) {
            var old = CoopJson.parseObject(entry.getValue());
            String next = before.get(entry.getKey());
            if (entry.getValue().equals(next)) continue;
            // A pending write cannot silently disappear, change its target or be marked unclaimed.
            // It may advance to APPLIED for this effect only. Never regress a completed claim.
            if (!applied(next) || !(old.get("hash") instanceof String hash)
                    || !hash.equals(CoopJson.parseObject(next).get("hash"))) return true;
        }
        return false;
    }

    /** Prepare without writing. The caller installs this only after the corresponding fleet is verified. */
    public static Runnable restore(SectorAPI sector,String owner,Object raw) {
        if (!(raw instanceof Map<?,?> input) || input.isEmpty()) return ()->{};
        var batches=strings(input.get("batches"));
        var manifest=effects(owner,batches);
        var proof=strings(input.get("claims"));
        for (var entry:proof.entrySet()) {
            var effect=manifest.get(entry.getKey());
            if (effect==null || !validProof(entry.getValue(),effect)) throw new IllegalArgumentException("打捞归档的入舱凭据不一致");
        }
        var restoreWreck=SharedWreckSalvage.restoreProofs(sector,owner,input.get("wrecks"));
        var restoreDebris=SharedDebrisSalvage.restoreProofs(sector,owner,input.get("debris"));
        var save=sector.getPersistentData();
        var merged=new LinkedHashMap<>(rows(sector,owner));
        batches.forEach((id,row)->{
            String other=merged.putIfAbsent(id,row);
            if (other!=null && !other.equals(row)) throw new IllegalArgumentException("同一打捞编号对应不同货物");
        });
        var combined=new LinkedHashMap<>(read(save,claimTable(owner)));
        proof.forEach((id,row)->combined.merge(id,row,(old,current)->applied(old)?old:applied(current)?current:old));
        return ()->{
            save.put("coop.career."+tableName(owner)+".v1",merged);
            save.put("coop.career."+claimTable(owner)+".v1",combined);
            invalidatePending(sector,owner);
            restoreWreck.run();
            restoreDebris.run();
        };
    }

    static Map<String,String> strings(Object raw) {
        var result=new LinkedHashMap<String,String>();
        if (raw==null) return result;
        ((Map<?,?>)raw).forEach((key,value)->result.put((String)key,(String)value));
        return result;
    }

    static Map<String,CareerTransfers.Effect> effects(String owner,Map<String,String> batches) {
        var result=new LinkedHashMap<String,CareerTransfers.Effect>();
        for (var batch:batches.entrySet()) {
            String token=java.util.UUID.fromString(batch.getKey()).toString();
            var row=CoopJson.parseObject(batch.getValue());
            CareerBoard.word((String)row.get("site"),200);
            for (Object raw:(List<?>)row.get("assets")) {
                var effect=CareerTransfers.Effect.parse(CoopNexCommandLedger.map(raw));
                if (!effect.player().equals(owner) || !effect.id().startsWith("wreck-loot:"+token+":") || effect.quantity()<=0
                        || !java.util.Set.of("CREDITS","COMMODITY","WEAPON","FIGHTER",NativeIndustryOutputs.SPECIAL,SalvageAssets.KIND).contains(effect.kind())
                        || result.putIfAbsent(effect.id(),effect)!=null) throw new IllegalArgumentException("打捞归档归属不一致");
            }
        }
        return result;
    }

    static boolean captured(SectorAPI sector, String owner, SharedWreckSalvage.Attempt attempt) {
        return captured(sector, owner, attempt.key(), attempt.nonce());
    }

    public static boolean captured(SectorAPI sector, String owner, String site, String nonce) {
        String raw=rows(sector,owner).get(nonce);
        return raw!=null && site.equals(CoopJson.parseObject(raw).get("site"));
    }

    static boolean capture(SectorAPI sector, String owner, SharedWreckSalvage.Attempt attempt, CargoAPI cargo) {
        return capture(sector, owner, attempt.key(), attempt.nonce(), cargo);
    }

    public static boolean capture(SectorAPI sector, String owner, String site, String nonce, CargoAPI cargo) {
        if (cargo == null) return false;
        String existing=rows(sector,owner).get(nonce);
        if (existing!=null) return site.equals(CoopJson.parseObject(existing).get("site"));
        List<CareerTransfers.Effect> assets;
        try {
            assets=SalvageAssets.manifest(cargo,"wreck-loot:" + nonce + ":",owner);
        } catch (RuntimeException | LinkageError unsupportedCargo) {
            return false;
        }
        if (assets.isEmpty()) return false;
        var save=sector.getPersistentData();
        CareerBoard.table(save,tableName(owner)).put(nonce, CoopNexCommandLedger.json(Map.of(
                "site", site, "assets", assets.stream().map(CareerTransfers.Effect::wire).toList())));
        var owners=PENDING.get(sector);
        var index=owners==null?null:owners.get(owner);
        if (index!=null) {
            for (var effect:assets) index.put(effect.id(),CoopNexCommandLedger.json(List.of(site,effect.wire())));
        }
        return true;
    }

    static List<CareerBoard.Card> cards(SectorAPI sector,CareerTransfers transfers,String owner) {
        var save=sector.getPersistentData();
        var owners=PENDING.computeIfAbsent(sector,ignored->new LinkedHashMap<>());
        var pending=owners.computeIfAbsent(owner,ignored->{
            var entries=new LinkedHashMap<String,String>();
            var proofs=read(save,claimTable(owner));
            for (String raw:rows(sector,owner).values()) {
                var row=CoopJson.parseObject(raw);
                for (Object item:(List<?>)row.get("assets")) {
                    var effect=CareerTransfers.Effect.parse(CoopNexCommandLedger.map(item));
                    String proof=proofs.get(effect.id());
                    if (owner.equals(effect.player()) && !transfers.localApplied(effect) && !(validProof(proof,effect) && applied(proof)))
                        entries.put(effect.id(),CoopNexCommandLedger.json(List.of(row.get("site"),effect.wire())));
                }
            }
            return entries;
        });
        var cards=new ArrayList<CareerBoard.Card>();
        for (String raw:pending.values()) {
            var row=(List<?>)CoopJson.parse(raw);
            cards.add(card((String)row.get(0),CareerTransfers.Effect.parse(CoopNexCommandLedger.map(row.get(1)))));
        }
        return cards;
    }

    private static CareerBoard.Card card(String site, CareerTransfers.Effect effect) {
        String name = "CREDITS".equals(effect.kind()) ? "信用点" : effect.item();
        String count=Integer.toString(effect.quantity());
        if (SalvageAssets.KIND.equals(effect.kind())) {
            var asset=(List<?>)CoopJson.parse(effect.payload());
            if (asset.size()==3) count=Float.toString(Float.parseFloat((String)asset.get(1)));
        }
        return CareerBoard.Card.of(PREFIX + CareerBoard.hash(effect.id()), 5, "打捞待领取 · " + name,
                "原打捞记录 · 数量 " + count, effect.player(), site, "本人可领取", effect.id(),
                List.of(new CareerBoard.Choice("CLAIM", "将这一项收入本人货舱")));
    }

    static String claim(SectorAPI sector, CareerTransfers transfers, String actor, CareerBoard.Card card, String choice) {
        if (!"CLAIM".equals(choice) || !actor.equals(card.owner())) return "打捞领取人或回执已变化";
        for (String raw : rows(sector, actor).values()) {
            var row = CoopJson.parseObject(raw);
            for (Object saved : (List<?>) row.get("assets")) {
                var effect = CareerTransfers.Effect.parse(CoopNexCommandLedger.map(saved));
                if (!actor.equals(effect.player()) || !card.equals(card((String) row.get("site"), effect))) continue;
                var receipts=CareerBoard.table(sector.getPersistentData(),claimTable(actor));
                String legacy=transfers.localReceipt(effect);
                if (validProof(legacy,effect)) receipts.putIfAbsent(effect.id(),legacy);
                if (!"APPLIED".equals(transfers.apply(actor,effect,sector.getPlayerFleet(),receipts)))
                    return "原货舱回执待核对，可重新读取本项";
                var owners=PENDING.get(sector);
                if (owners!=null && owners.containsKey(actor)) owners.get(actor).remove(effect.id());
                if (SalvageAssets.creditAmount(effect)!=null && CareerAssetCheckpoint.carry(sector.getPersistentData(),actor).signum()>0)
                    return "打捞信用点已登记，可在本人结余查看尚未转入钱包的金额";
                return "打捞物资已入舱";
            }
        }
        return "这份打捞回执已变化";
    }
}
