package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import coop.net.CoopJson;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.compat.CoopNexCommandLedger.json;

final class NexFragmentsLoot {
    static final String PREFIX=NexFragmentsField.PREFIX+"receipt.";
    private final CareerTransfers transfers;
    private final Map<String,String> grants;
    private final Map<String,Batch> open=new LinkedHashMap<>();
    private final Map<String,String> incomplete=new LinkedHashMap<>();

    private record Batch(String mission,String owner,List<CareerTransfers.Effect> items,
                         Map<String,CareerTransfers.Effect> unfinished,boolean returned) {
        Batch afterReturn() {return new Batch(mission,owner,items,unfinished,true);}
        String wire(String phase) {
            return json(Map.of("actor",owner,"phase",phase,"cargo",items.stream().map(CareerTransfers.Effect::wire).toList()));
        }
    }

    NexFragmentsLoot(SectorAPI sector,CareerTransfers transfers) {
        this.transfers=transfers;
        grants=CareerBoard.table(sector.getPersistentData(),"remnantFragmentsSalvage");
        for (String id:List.copyOf(grants.keySet())) track(id);
    }

    boolean exists(String mission) {return grants.containsKey(mission);}

    void start(String mission,String actor,List<CareerTransfers.Effect> items) {
        var batch=batch(mission,actor,items,false);
        if (grants.putIfAbsent(mission,batch.wire("PAY"))!=null) throw new IllegalStateException("母舰已经登记过打捞");
        track(mission);
    }

    private Batch batch(String mission,String actor,List<CareerTransfers.Effect> items,boolean returned) {
        var pending=new LinkedHashMap<String,CareerTransfers.Effect>();
        var unique=new java.util.HashSet<String>();
        for (var item:items) {
            if (!item.id().startsWith(mission+".fragments.loot.") || !actor.equals(item.player())
                    || !CareerAssetCheckpoint.managed(item) || item.quantity()<=0 || !unique.add(item.id()) || !transfers.canQueue(item))
                throw new IllegalArgumentException("母舰货物编号或原领取人不一致");
            if (!"APPLIED".equals(transfers.status(item.id()))) pending.put(item.id(),item);
        }
        return new Batch(mission,actor,List.copyOf(items),pending,returned);
    }

    void track(String id) {
        if (open.containsKey(id) || incomplete.containsKey(id)) return;
        String owner="";
        try {
            var row=CoopJson.parseObject(grants.get(id));
            if (row.get("actor") instanceof String player) owner=player;
            track(id,owner,row);
        } catch (RuntimeException malformed) {
            // Keep the original row intact for review. Never generate replacement loot from a damaged save.
            incomplete.put(id,owner);
            coop.util.CoopLog.warn(getClass(),"Cannot read saved mothership manifest "+id,malformed);
        }
    }

    private void track(String id,String owner,Map<String,Object> row) {
        String phase=(String)row.get("phase");
        if ("SETTLED".equals(phase)) return;
        if (owner.isBlank() || !(row.get("cargo") instanceof List<?> manifest)
                || !Set.of("PAY","DONE","DELIVERY").contains(phase))
            throw new IllegalArgumentException("缺少原母舰货单、领取人或有效阶段");
        var list=new ArrayList<CareerTransfers.Effect>();
        for (Object item:manifest) list.add(CareerTransfers.Effect.parse(coop.compat.CoopNexCommandLedger.map(item)));
        // Old DONE sealed the scene. Individual orders still use their original delivery acknowledgements.
        boolean returned=Set.of("DONE","DELIVERY").contains(phase);
        var batch=batch(id,owner,list,returned);
        for (var item:batch.unfinished().values()) if (!transfers.isQueued(item.id())) transfers.queue(item);
        if (returned && batch.unfinished().isEmpty()) {
            grants.put(id,batch.wire("SETTLED"));
        } else {
            open.put(id,batch);
            if ("DONE".equals(phase)) grants.put(id,batch.wire("DELIVERY"));
        }
    }

    boolean waitingForReturn(String id) {
        var batch=open.get(id);
        return batch!=null && !batch.returned();
    }

    void returned(String id) {
        var batch=open.get(id);
        if (batch!=null && !batch.returned()) {
            open.put(id,batch.afterReturn());
            grants.put(id,batch.wire("DELIVERY"));
        }
    }

    void advance() {
        var batches=open.values().iterator();
        while (batches.hasNext()) {
            var batch=batches.next();
            batch.unfinished().values().removeIf(item->"APPLIED".equals(transfers.status(item.id())));
            if (batch.returned() && batch.unfinished().isEmpty()) {
                grants.put(batch.mission(),batch.wire("SETTLED"));
                batches.remove();
            }
        }
    }

    List<CareerBoard.Card> cards(String actor) {
        var cards=new ArrayList<>(open.values().stream().filter(batch->actor.equals(batch.owner())).map(this::card).toList());
        incomplete.forEach((id,owner)->{
            if (actor.equals(owner)) cards.add(CareerBoard.Card.of(PREFIX+id,11,"破碎之物 · 母舰货单待核",
                    "存档中的原货单缺失或损坏。已保留原记录，请核对原领取人及实物。",owner,id,
                    "待核",CareerBoard.hash(id+"|invalid"),List.of()));
        });
        return List.copyOf(cards);
    }

    private CareerBoard.Card card(Batch batch) {
        BigDecimal total=BigDecimal.ZERO, wallet=BigDecimal.ZERO, reserve=BigDecimal.ZERO, missing=BigDecimal.ZERO, unknown=BigDecimal.ZERO;
        int disputed=0;
        var names=new ArrayList<String>();
        for (var item:batch.unfinished().values()) {
            if (names.size()<5) names.add(item.item().isEmpty()?"信用点":item.item());
            if (Set.of("REFUSED","REVIEW").contains(transfers.status(item.id()))) disputed++;
        }
        for (var item:batch.items()) {
            String amount=SalvageAssets.creditAmount(item);
            if (amount==null) continue;
            var credit=new BigDecimal(amount);
            total=total.add(credit);
            if (batch.unfinished().containsKey(item.id())) missing=missing.add(credit);
            else {
                var proof=transfers.creditFact(item);
                if (proof.isEmpty()) unknown=unknown.add(credit);
                else {
                    wallet=wallet.add(new BigDecimal((String)proof.get("credited")));
                    reserve=reserve.add(new BigDecimal((String)proof.get("remaining")));
                }
            }
        }
        String detail="已确认 "+(batch.items().size()-batch.unfinished().size())+"/"+batch.items().size()
                +" 项。信用点应得 "+display(total)+"，已入钱包 "+display(wallet)+"，本人结余 "+display(reserve)
                +"，仍缺 "+display(missing)+"。";
        if (unknown.signum()>0) detail+=" 旧版已确认 "+display(unknown)+"，旧账缺少钱包明细。";
        if (!names.isEmpty()) detail+=" 待核子项 "+String.join("、",names)+(batch.unfinished().size()>names.size()?" 等":"")+"。";
        var choices=disputed==0?List.<CareerBoard.Choice>of():List.of(new CareerBoard.Choice("RECHECK","复核本单尚缺的子项"));
        return CareerBoard.Card.of(PREFIX+batch.mission(),11,"破碎之物 · 本人母舰打捞清单",detail,batch.owner(),
                batch.mission(),disputed>0?"有待核子项":"等待发货",CareerBoard.hash(detail+"|"+disputed),choices);
    }

    private static String display(BigDecimal value) {return value.stripTrailingZeros().toPlainString();}

    String recheck(String actor,CareerBoard.Card offered,String option) {
        var batch=open.get(offered.target());
        if (batch==null || !actor.equals(batch.owner()) || !"RECHECK".equals(option) || !card(batch).equals(offered))
            return "母舰原领取人或子项回执已变化";
        int resumed=0;
        for (var item:batch.unfinished().values()) if (transfers.recheck(item)) resumed++;
        return "已提交 "+resumed+" 个原打捞子项复核";
    }
}
