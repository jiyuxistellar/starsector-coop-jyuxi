package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static coop.career.CareerAssetCheckpoint.amount;
import static coop.career.CareerAssetCheckpoint.exact;
import static coop.compat.CoopNexCommandLedger.json;

/** Keeps the sub-ulp fraction of an original commodity grant under its original order. */
final class SalvageCommodityReserve {
    static final String CARD="salvage-commodity-reserve.";
    private static final BigDecimal ZERO=BigDecimal.ZERO;

    private SalvageCommodityReserve() {}

    private record Deposit(float before,float after,float delta) {
        BigDecimal applied() {return exact(after).subtract(exact(before));}
    }

    private static Deposit plan(float before,BigDecimal owed) {
        float ceiling=CareerAssetCheckpoint.walletTarget(before,owed);
        float delta=exact(ceiling).subtract(exact(before)).floatValue();
        if (before+delta>ceiling) delta=Math.nextDown(delta);
        return new Deposit(before,before+delta,delta);
    }

    static String apply(Map<String,Object> book,CareerTransfers.Effect order,CargoAPI cargo,BigDecimal earned) {
        String item=order.item();
        float before=cargo.getCommodityQuantity(item);
        if (!Float.isFinite(before) || before<0f) return "REFUSED";
        adoptOldDisputes(book);
        var pending=forCommodity(book,item);
        var held=holds(book,item);
        var deposit=plan(before,earned.add(total(pending)).subtract(total(held)));
        var terms=Map.<String,Object>of("stockEarned",earned.toPlainString(),"stockApplied","0","stockRemaining",earned.toPlainString());
        String state=deposit.before()==deposit.after()?CareerAssetCheckpoint.record(book,order,"APPLIED",terms)
                : CareerAssetCheckpoint.write(book,order,deposit.before(),deposit.after(),()->cargo.getCommodityQuantity(item),
                ()->add(cargo,order,item,deposit.delta()),
                ignored->cargo.removeItems(CargoAPI.CargoItemType.RESOURCES,item,deposit.delta()),terms);
        if ("APPLIED".equals(state)) {
            pending.put(order.id(),earned.toPlainString());
            settle(book,item,pending,portion(pending,held,deposit.applied()));
        }
        return state;
    }

    private static void add(CargoAPI cargo,CareerTransfers.Effect order,String item,float count) {
        if ("COMMODITY".equals(order.kind())) cargo.addCommodity(item,count);
        else cargo.addItems(CargoAPI.CargoItemType.RESOURCES,item,count);
    }

    static BigDecimal commodityAmount(CareerTransfers.Effect order) {
        if ("COMMODITY".equals(order.kind())) return BigDecimal.valueOf(order.quantity());
        if (!SalvageAssets.KIND.equals(order.kind())) return null;
        var row=(List<?>)CoopJson.parse(order.payload());
        return "COMMODITY".equals(row.get(0))?exact(Float.parseFloat((String)row.get(1))):null;
    }

    private static Map<String,String> oldDisputes(Map<String,Object> book) {
        return WreckLootReceipts.strings(book.get("stockDisputes"));
    }

    private static Map<String,String> holds(Map<String,Object> book,String item) {
        if (oldDisputes(book).containsKey(item)) return forCommodity(book,item);
        if (book.get("stockHolds") instanceof Map<?,?> held) return WreckLootReceipts.strings(held.get(item));
        return Map.of();
    }

    private static void hold(Map<String,Object> book,String item,Map<String,BigDecimal> portions) {
        adoptOldDisputes(book);
        var held=book.get("stockHolds") instanceof Map<?,?> saved?new LinkedHashMap<>(CoopNexCommandLedger.map(saved))
                :new LinkedHashMap<String,Object>();
        var affected=new LinkedHashMap<>(holds(book,item));
        portions.forEach((id,value)->affected.merge(id,value.toPlainString(),(a,b)->amount(a).add(amount(b)).toPlainString()));
        held.put(item,affected);
        book.put("stockHolds",held);
    }

    private static void adoptOldDisputes(Map<String,Object> book) {
        var old=oldDisputes(book);
        if (old.isEmpty()) return;
        var held=new LinkedHashMap<String,Object>();
        for (String item:index(book).keySet()) if (!holds(book,item).isEmpty()) held.put(item,holds(book,item));
        book.put("stockHolds",held);
        book.remove("stockDisputes");
        CareerAssetCheckpoint.revised(book);
    }

    @SuppressWarnings("unchecked")
    private static Map<String,Object> index(Map<String,Object> book) {
        return book.get("stockUnpaid") instanceof Map<?,?> rows ? (Map<String,Object>) rows : Map.of();
    }

    private static Map<String,String> forCommodity(Map<String,Object> book,String item) {
        return WreckLootReceipts.strings(index(book).get(item));
    }

    private static BigDecimal total(Map<String,String> rows) {
        return rows.values().stream().map(CareerAssetCheckpoint::amount).reduce(ZERO,BigDecimal::add);
    }

    private static Map<String,BigDecimal> portion(Map<String,String> rows,Map<String,String> held,BigDecimal paid) {
        var parts=new LinkedHashMap<String,BigDecimal>();
        var rest=paid;
        for (var entry:rows.entrySet()) {
            if (rest.signum()==0) break;
            var available=amount(entry.getValue()).subtract(amount(held.getOrDefault(entry.getKey(),"0")));
            if (available.signum()==0) continue;
            var part=rest.min(available);
            parts.put(entry.getKey(),part);
            rest=rest.subtract(part);
        }
        if (rest.signum()!=0) throw new IllegalStateException("原打捞余量不足");
        return parts;
    }

    private static void settle(Map<String,Object> book,String item,Map<String,String> rows,Map<String,BigDecimal> portions) {
        var records=CareerAssetCheckpoint.records(book);
        portions.forEach((id,paid)->{
            var left=amount(rows.get(id)).subtract(paid);
            var row=CoopJson.parseObject(records.get(id));
            row.put("stockApplied",amount(row.get("stockApplied")).add(paid).toPlainString());
            row.put("stockRemaining",left.toPlainString());
            records.put(id,json(row));
            if (left.signum()==0) rows.remove(id);
            else rows.put(id,left.toPlainString());
        });
        var pending=new LinkedHashMap<>(index(book));
        if (rows.isEmpty()) pending.remove(item);
        else pending.put(item,rows);
        book.put("stockUnpaid",pending);
    }

    static void check(Map<String,Object> book,Map<String,String> receipts) {
        var expected=new LinkedHashMap<String,Map<String,String>>();
        receipts.forEach((id,raw)->{
            var row=CoopJson.parseObject(raw);
            if (!row.containsKey("stockEarned")) return;
            var effect=CareerTransfers.Effect.parse(CoopNexCommandLedger.map(row.get("effect")));
            var nativeAmount=commodityAmount(effect);
            var left=amount(row.get("stockRemaining"));
            if (!"APPLIED".equals(row.get("state")) || nativeAmount==null
                    || nativeAmount.compareTo(amount(row.get("stockEarned")))!=0
                    || nativeAmount.compareTo(amount(row.get("stockApplied")).add(left))!=0)
                throw new IllegalArgumentException("原打捞货物余量不一致");
            if (left.signum()>0) expected.computeIfAbsent(effect.item(),ignored->new LinkedHashMap<>()).put(id,left.toPlainString());
        });
        if (!index(book).equals(expected) || !expected.keySet().containsAll(oldDisputes(book).keySet()))
            throw new IllegalArgumentException("原打捞结余索引不一致");
        if (book.get("stockHolds") instanceof Map<?,?> held) held.forEach((item,raw)->{
            var due=expected.get(item);
            if (due==null) throw new IllegalArgumentException("待核打捞货物缺少原单");
            WreckLootReceipts.strings(raw).forEach((id,value)->{
                if (!due.containsKey(id) || amount(value).signum()==0 || amount(value).compareTo(amount(due.get(id)))>0)
                    throw new IllegalArgumentException("待核打捞货物超出原单余量");
            });
        });
    }

    static List<CareerBoard.Card> cards(Map<String,Object> book,String actor) {
        return index(book).keySet().stream().map(item->card(book,actor,item)).toList();
    }

    private static CareerBoard.Card card(Map<String,Object> book,String actor,String item) {
        var held=holds(book,item);
        var available=total(forCommodity(book,item)).subtract(total(held));
        String detail="可领取 "+available.stripTrailingZeros().toPlainString()+"。";
        boolean review=!held.isEmpty();
        if (review) detail+=" 另有 "+total(held).stripTrailingZeros().toPlainString()+" 留在 "+held.size()+" 笔原单待核。";
        return CareerBoard.Card.of(CARD+CareerBoard.hash(item),5,"本人打捞余量 · "+item,detail,actor,item,
                review?"有原单待核":"本人结余",CareerBoard.hash(detail+"|"+book.get("checkpoint")),
                available.signum()==0?List.of():List.of(new CareerBoard.Choice("TAKE_REMAINDER","领取当前货舱能容纳的余量")));
    }

    static String claim(Map<String,Object> book,String actor,CareerBoard.Card offered,CampaignFleetAPI fleet) {
        String item=offered.target();
        var due=forCommodity(book,item);
        var held=holds(book,item);
        var available=total(due).subtract(total(held));
        if (available.signum()==0 || !card(book,actor,item).equals(offered)
                || fleet==null || fleet.getCargo()==null || fleet.getBattle()!=null) return "本人原打捞库存已变化";
        var cargo=fleet.getCargo();
        float before=cargo.getCommodityQuantity(item);
        if (!Float.isFinite(before) || before<0) return "货舱数量无法核对";
        var deposit=plan(before,available);
        if (deposit.before()==deposit.after()) return "余量仍保留在原单，可在库存降低后领取";
        var portions=portion(due,held,deposit.applied());
        CareerAssetCheckpoint.beginMutation();
        try {
            try {cargo.addItems(CargoAPI.CargoItemType.RESOURCES,item,deposit.delta());}
            catch (RuntimeException | LinkageError interrupted) { /* Verify the same invocation's cargo. */ }
            float observed=CareerAssetCheckpoint.readBack(()->cargo.getCommodityQuantity(item));
            if (observed==deposit.after()) {
                settle(book,item,due,portions);
                CareerAssetCheckpoint.revised(book);
                return "原打捞余量已按本次实收更新";
            }
            if (observed==before) return "本次未入舱，可再次领取";
            hold(book,item,portions);
            CareerAssetCheckpoint.revised(book);
            return "本次入舱结果待核，原单已留存";
        } finally {
            CareerAssetCheckpoint.endMutation();
        }
    }
}
