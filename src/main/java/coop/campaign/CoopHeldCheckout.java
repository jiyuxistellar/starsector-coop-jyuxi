package coop.campaign;

import com.fs.starfarer.api.campaign.CargoAPI;
import coop.handshake.CoopChecksum;
import coop.save.*;
import coop.net.CoopJson;
import java.util.*;
import java.util.function.Supplier;

import static coop.campaign.CoopCommodityCheckout.*;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.compat.CoopNexCommandLedger.map;

/** One H market receipt, keyed like the ordinary checkout. Replay never calls the native shelf. */
final class CoopHeldCheckout {
    private final Map<String,String> receipts;
    private final String key, actor, id, binding, signature;
    private final Map<String,Object> trade;
    private final Map<String,Object> row;

    CoopHeldCheckout(Map<String,String> receipts,String actor,String id,String market,String shop,Map<String,Object> body) {
        this.receipts=receipts;
        this.actor=actor;
        this.id=id;
        key=actor+"/"+id;
        binding=(String)body.get("binding");
        trade=map(body.get("native"));
        require(binding.matches("[a-f0-9]{64}") && id.equals(trade.get("id")) && actor.equals(trade.get("actor")));
        signature=json(List.of("B16",market,shop,trade,body.get("archive"),body.get("destination"),binding));
        if (receipts.containsKey(key)) {
            row=CoopDebrisFence.checked(receipts.get(key));
            require(signature.equals(row.get("signature")));
        } else {
            row=new LinkedHashMap<>();
            row.put("signature",signature);
            row.put("ticket",trade.get("ticket"));
            row.put("binding",binding);
        }
    }
    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("原市场订单或库存回执不一致，已保留待核");
    }
    private void persist(String stage) {
        row.put("stage",stage);
        String record=json(Map.of("data",row,"hash",CoopChecksum.sha256Text(json(row))));
        receipts.put(key,record);
        require(record.equals(receipts.get(key)));
    }
    boolean current(Map<String,Object> data,String seed) {
        var ticket=(List<?>)CoopJson.parse((String)trade.get("ticket"));
        if (ticket.size()!=7 || !seed.equals(trade.get("seed")) || !actor.equals(ticket.get(3))
                || !ticket.get(1).equals(data.get(coop.seed.CoopSeedSync.PERSISTENT_CAMPAIGN_ID))) return false;
        var op=CoopDebrisFence.checked((String)map(data.get("coop.career.debrisOperations.v1")).get(ticket.get(6)));
        if (!trade.get("ticket").equals(op.get("ticket")) || !trade.get("revision").equals(op.get("revision"))
                || !trade.get("before").equals(op.get("before")) || !"COMMITTED".equals(op.get("state"))) return false;
        var proof=(String)map(data.get("coop.career.debrisNativeResults.v1")).get(ticket.get(6));
        if (proof==null || !CoopChecksum.sha256Text(proof).equals(op.get("seal"))) return false;
        if (!row.containsKey("stage")) {
            // A single reservation admitted at most one pending native callback. Another
            // checkout number must never purchase the same goods again after a retry.
            for (var entry : receipts.entrySet()) {
                if (!entry.getKey().startsWith(actor+"/")) continue;
                var prior=CoopJson.parseObject(entry.getValue());
                if (prior.containsKey("data") && trade.get("ticket").equals(
                        CoopDebrisFence.checked(entry.getValue()).get("ticket"))) return false;
            }
        }
        return true;
    }

    String answer(String lease,State outcome) {
        var proof=Map.of("binding",binding,"order",trade.get("order"),"id",id,"actor",actor,
                "state",outcome.name(),"lease",lease,"stockBefore",row.get("before"),
                "stockAfter",row.getOrDefault("after",Map.of()),"posted",row.getOrDefault("posted",""));
        return json(Map.of("state",outcome.name(),"binding",binding,"lease",lease,
                "proof",json(Map.of("data",proof,"hash",CoopChecksum.sha256Text(json(proof))))));
    }

    static String receipt(Map<String,Object> body,State state,String id,String actor,String order) {
        var proof=CoopDebrisFence.checked((String)body.get("proof"));
        require(state.name().equals(proof.get("state")) && id.equals(proof.get("id"))
                && order.equals(proof.get("order")) && actor.equals(proof.get("actor"))
                && proof.get("lease").equals(body.get("lease")) && proof.get("binding").equals(body.get("binding")));
        if (state==State.REFUND) require(proof.get("stockBefore").equals(proof.get("stockAfter")));
        if (state==State.ACCEPT) {
            var before=map(proof.get("stockBefore"));
            var after=map(proof.get("stockAfter"));
            var items=map(CoopJson.parseObject((String)CoopJson.parseObject(order).get("body")).get("goods"));
            require(((String)proof.get("posted")).matches("[a-f0-9]{64}")
                    && before.keySet().equals(items.keySet()) && after.keySet().equals(items.keySet()));
            items.forEach((k,v) -> require((double)Float.parseFloat((String)before.get(k))
                    - Float.parseFloat((String)after.get(k))==Float.parseFloat((String)v)));
        }
        return (String)proof.get("binding");
    }

    State replay(Map<String,Object> data) {
        if (!row.containsKey("stage")) return null;
        return switch ((String)row.get("stage")) {
            case "ACCEPT","STOCK" -> {
                var archived=CoopGuestSnapshotStore.lastComplete(data,actor);
                boolean stockOnly="STOCK".equals(row.get("stage"));
                if (stockOnly && (archived==null || !row.get("posted").equals(CoopDebrisArchive.fingerprint(archived))))
                    yield null; // Retry the verified archive commit only, never the stock write.
                require(archived!=null && row.get("posted").equals(CoopDebrisArchive.fingerprint(archived))
                        && CoopDebrisFence.confirmedImage(data,archived));
                if (stockOnly) persist("ACCEPT");
                yield State.ACCEPT;
            }
            case "REFUND" -> State.REFUND;
            default -> State.REVIEW;
        };
    }

    private static Map<String,String> quantities(CargoAPI shelf,Map<String,Float> lines) {
        var values=new TreeMap<String,String>();
        lines.keySet().forEach(k->values.put(k,Float.toHexString(shelf.getCommodityQuantity(k))));
        return values;
    }

    State settle(Map<String,Object> save,CargoAPI shelf,Map<String,Float> items,CoopDebrisMarket.Return upload,
                 Supplier<Change> checkout) {
        if (!row.containsKey("stage")) {
            var before=quantities(shelf,items);
            row.put("before",before);
            for (var line : items.entrySet()) {
                float count=Float.parseFloat(before.get(line.getKey()));
                float left=count-line.getValue();
                // No stock was touched. An unrepresentable change cannot be committed.
                if (!Float.isFinite(count) || count<0f || !Float.isFinite(left) || left<0f
                        || (double)count-left!=line.getValue()) {
                    row.put("after",before);
                    persist("REFUND");
                    return State.REFUND;
                }
            }
            persist("WRITING");
            Change status=checkout.get();
            var after=quantities(shelf,items);
            row.put("after",after);
            if (status!=Change.APPLIED) {
                boolean clean=status==Change.REFUSED && before.equals(after);
                persist(clean?"REFUND":"REVIEW");
                return clean?State.REFUND:State.REVIEW;
            }
            for (var line : items.entrySet()) {
                String k=line.getKey();
                require((double)Float.parseFloat(before.get(k))-Float.parseFloat(after.get(k))==line.getValue());
            }
        } else require("STOCK".equals(row.get("stage")));
        // Seal the exact destination before updating the owner's archive. Recovery can
        // prove a completed write even when the final receipt itself was interrupted.
        row.put("posted",upload.fingerprintAfter());
        persist("STOCK");
        if (!upload.commit(save)) return State.REVIEW;
        persist("ACCEPT");
        return State.ACCEPT;
    }
}
