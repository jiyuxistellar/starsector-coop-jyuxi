package coop.save;

import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.career.CareerAssetCheckpoint;
import coop.career.DebrisReturnLedger;
import coop.career.WreckLootReceipts;
import coop.handshake.CoopChecksum;
import coop.net.CoopJson;
import java.util.*;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.compat.CoopNexCommandLedger.map;
import static coop.save.CoopAssetRevision.*;
import static coop.save.CoopDebrisArchive.*;
import static coop.save.CoopDebrisCargo.*;
import static coop.save.CoopGuestFleetImage.inventory;
import static coop.seed.CoopSeedSync.*;

/** The native transaction was already paid before the market listener ran. Keep the actual
 * inventory intact while checking its B16 portion. Only a host decision can close the order. */
public final class CoopDebrisMarket {
    private static final String TRADE = "checkout";
    private static final String DONE = "coop.marketCommodityCheckouts.recovered.v1";
    private static final String PENDING = "coop.marketCommodityCheckouts.local.v1";
    private final Map<String,Object> trade;
    private final SortedMap<String,Float> items = new TreeMap<>();
    private final float cash;

    private static String hash(Object value) { return CoopChecksum.sha256Text(json(value)); }

    private CoopDebrisMarket(Map<String,Object> trade) {
        this.trade = trade;
        var order = CoopJson.parseObject((String)trade.get("order"));
        var body = CoopJson.parseObject((String)order.get("body"));
        require("SUBMIT".equals(body.get("state")) && !body.containsKey("ships"));
        map(body.get("goods")).forEach((k,v) -> {
            require(k.matches("[\\w.-]{1,160}"));
            items.put(k,Float.valueOf((String)v));
        });
        require(!items.isEmpty() && items.size() <= 64);
        cash = Float.parseFloat((String)body.get("credits"));
        require(Float.isFinite(cash));
    }

    private static float add(float before,float delta) {
        float after = before + delta;
        require(Float.isFinite(after) && after >= 0 && (double)after - before == delta);
        return after;
    }
    private static float get(Map<String,Object> stock,String id) {
        return Float.parseFloat((String)stock.getOrDefault(key(id),"0"));
    }
    Map<String,Object> adjust(Map<String,Object> source,int sign) {
        var copy = new TreeMap<>(source);
        items.forEach((id,qty) -> put(copy,id,add(get(copy,id),sign*qty)));
        return copy;
    }
    private static Map<String,Object> held(Map<String,Object> data) {
        return CoopDebrisFence.checked((String)data.get(HOLD));
    }
    private static void owner(Map<String,Object> data,String actor,Map<String,Object> row) {
        var bind = (List<?>)CoopJson.parse((String)row.get("ticket"));
        require(bind.size()==7 && "B16/1".equals(bind.get(0)) && actor.equals(row.get("owner"))
                && actor.equals(bind.get(3)) && actor.equals(data.get(PERSISTENT_LOCAL_PLAYER_ID))
                && bind.get(1).equals(data.get(PERSISTENT_CAMPAIGN_ID)));
    }

    /** Called only by the native callback. An old pending string or a balance alone cannot
     * manufacture this witness. A second overlapping callback stays isolated. */
    public static void witness(SectorAPI sector,String actor,String seed,String id,String order) {
        var data = sector.getPersistentData();
        var row = held(data);
        owner(data,actor,row);
        require(seed!=null && seed.equals(data.get(PERSISTENT_SEED_STRING))
                && Map.of(id,order).equals(data.get(PENDING)) && !row.containsKey(TRADE)
                && !map(data.getOrDefault(DONE,Map.of())).containsKey(id));
        var cargo = sector.getPlayerFleet().getCargo();
        var trade = Map.<String,Object>of("id",id,"order",order,"seed",seed,"actor",actor,
                "ticket",row.get("ticket"),"revision",row.get("revision"),"before",row.get("before"),
                "nativeStock",hash(inventory(cargo)),"nativeCash",Float.toString(cargo.getCredits().get()),
                "phase",Map.of("start",hash(row),"stage",row.get("phase"),"step",row.getOrDefault("step",0),
                        "claims",row.getOrDefault("receipts",List.of())));
        new CoopDebrisMarket(trade);
        row.put(TRADE,trade);
        write(data,row,(String)row.get("phase"));
    }

    public static boolean pending(Map<String,Object> data) {
        return !map(data.getOrDefault(PENDING,Map.of())).isEmpty();
    }

    private static CoopDebrisMarket checked(SectorAPI sector,Map<String,Object> row,String actor) {
        var data = sector.getPersistentData();
        owner(data,actor,row);
        var t = map(row.get(TRADE));
        require(Map.of(t.get("id"),t.get("order")).equals(data.get(PENDING))
                && actor.equals(t.get("actor")) && t.get("seed").equals(data.get(PERSISTENT_SEED_STRING))
                && t.get("ticket").equals(row.get("ticket")) && t.get("revision").equals(row.get("revision"))
                && t.get("before").equals(row.get("before")));
        return new CoopDebrisMarket(t);
    }

    static CoopDebrisMarket overlay(SectorAPI sector,Map<String,Object> row,String actor,CargoAPI cargo) {
        if (!row.containsKey(TRADE)) {
            require(!pending(sector.getPersistentData()));
            return null;
        }
        var order = checked(sector,row,actor);
        require(order.trade.get("nativeCash").equals(Float.toString(cargo.getCredits().get())));
        if (!row.containsKey("checkoutVerified")) {
            var start = new LinkedHashMap<>(row);
            start.remove(TRADE);
            require(hash(start).equals(map(order.trade.get("phase")).get("start"))
                    && hash(inventory(cargo)).equals(order.trade.get("nativeStock")));
        }
        return order;
    }

    static Map<String,Object> neutral(CargoAPI cargo,CoopDebrisMarket order) {
        var stock = inventory(cargo);
        return order==null ? stock : order.adjust(stock,-1);
    }
    static float balance(CargoAPI cargo,CoopDebrisMarket order) {
        float live = cargo.getCredits().get();
        return order==null ? live : add(live,-order.cash);
    }

    void ready(Map<String,Object> save,Map<String,Object> row,CoopGuestSnapshot archive,
               Map<String,Object> clean,Map<String,Object> basis) {
        var finalStock = adjust(clean,1);
        String actor = archive.getPlayerId();
        row.put("basisCargo",CARGO.current(save,actor).wire());
        if (WALLET.current(save,actor)!=null) row.put("basisWallet",WALLET.current(save,actor).wire());
        row.put("stock",clean);
        row.put("balance",basis.get("credits"));
        row.put("wallet",basis.get("wallet"));
        row.put("archive",fingerprint(archive));
        row.put("binding",hash(List.of(trade,row.get("archive"),row.get("destination"),
                hash(finalStock),row.get("balance"))));
        write(save,row,"MARKET");
    }

    private static Revision successor(Revision prior,String id,Object value) {
        if (prior!=null && prior.describes(value)) return prior;
        var path = new ArrayList<String>();
        if (prior!=null) path.addAll(prior.path());
        require(!path.contains(id) && UUID.fromString(id).toString().equals(id));
        path.add(id);
        return new Revision(hash(value),List.copyOf(path));
    }
    private static String walletHash(Revision wallet) { return hash(wallet==null?Map.of():wallet.wire()); }

    private static Revision bill(Revision prior,String id,float credits,Map<String,Object> book) {
        var contents = CoopGuestWalletImage.contents(credits,CareerAssetCheckpoint.walletOnly(book));
        return prior == null && credits == 0f ? null : successor(prior,id,contents);
    }

    private void checkLive(SectorAPI sector,Map<String,Object> row,String actor) {
        var data = sector.getPersistentData();
        var cargo = sector.getPlayerFleet().getCargo();
        require("MARKET".equals(row.get("phase"))
                && adjust(map(row.get("stock")),1).equals(inventory(cargo))
                && trade.get("nativeCash").equals(Float.toString(cargo.getCredits().get()))
                && CARGO.current(data,actor).describes(row.get("stock"))
                && row.get("wallet").equals(walletHash(WALLET.current(data,actor)))
                && row.get("assets").equals(DebrisReturnLedger.localAssets(sector,actor))
                && row.get("settled").equals(DebrisReturnLedger.localSalvage(sector,actor)));
    }

    /** The dedicated upload is a complete read of the actual fleet including the pending
     * order. It must not advance either local revision until the decision is verified. */
    public static String upload(SectorAPI sector,String actor,String host,String seed,String session,
                                String lease,String name,long now,String id,String order) {
        var data = sector.getPersistentData();
        var row = held(data);
        if (!"MARKET".equals(row.get("phase"))) return null;
        var delta = checked(sector,row,actor);
        require(id.equals(delta.trade.get("id")) && order.equals(delta.trade.get("order"))
                && seed.equals(delta.trade.get("seed")) && host.equals(CoopJson.parseObject(order).get("host")));
        delta.checkLive(sector,row,actor);
        var snapshot = CoopGuestSnapshotFactory.capture(sector,session,actor,name,
                (String)data.get(PERSISTENT_CAMPAIGN_ID),seed,now);
        var fleet = sector.getPlayerFleet();
        require(fleet.getBattle()==null && !fleet.isInHyperspaceTransition()
                && snapshot.getShips().size()==fleet.getFleetData().getMembersListCopy().size()
                && snapshot.getOfficers().size()==fleet.getFleetData().getOfficersCopy().size()
                && snapshot.getCargo().size()==fleet.getCargo().getStacksCopy().size());
        var values = new LinkedHashMap<>(CoopGuestFleetImage.capture(sector,fleet));
        var book = CareerAssetCheckpoint.portable(sector,actor);
        values.put("assetCheckpoint",book);
        values.put("wreckSalvage",WreckLootReceipts.portable(sector,actor));
        values.put("cargoRevision",successor(CARGO.current(data,actor),id,values.get("cargo")).wire());
        var wallet = bill(WALLET.current(data,actor),id,(float)snapshot.getCredits(),book);
        if (wallet!=null) values.put("walletRevision",wallet.wire());
        try { snapshot.setFleetImage(CoopGuestFleetImage.pack(values)); }
        catch (java.io.IOException ex) { throw new IllegalStateException(ex); }
        require(!snapshot.getFleetImage().isEmpty());
        return json(Map.of("state","RECONCILE","lease",lease,"native",delta.trade,"archive",row.get("archive"),
                "destination",row.get("destination"),"binding",row.get("binding"),"image",snapshot.encodeBody()));
    }

    /** H can admit only one exact descendant of the last archived B16 result. No guest
     * snapshot becomes authoritative on the strength of a claimed balance or ticket id. */
    public static final class Return {
        private final CoopGuestSnapshot base, actual;
        private Return(CoopGuestSnapshot base,CoopGuestSnapshot actual) { this.base=base; this.actual=actual; }
        public boolean commit(Map<String,Object> save) {
            return CoopGuestSnapshotStore.commitCheckout(save,base,actual);
        }
        public String fingerprintAfter() { return fingerprint(actual); }
    }

    public static Return verify(Map<String,Object> data,String actor,String session,String seed,
                                String id,String raw,Map<String,Object> body) {
        var t = map(body.get("native"));
        require(actor.equals(t.get("actor")) && id.equals(t.get("id")) && seed.equals(t.get("seed"))
                && raw.equals(t.get("order")));
        var ticket = (List<?>)CoopJson.parse((String)t.get("ticket"));
        String campaign = (String)data.get(PERSISTENT_CAMPAIGN_ID);
        require(ticket.size()==7 && campaign.equals(ticket.get(1)) && actor.equals(ticket.get(3)));
        String op = (String)ticket.get(6);
        var base = CoopGuestSnapshotStore.lastComplete(data,actor);
        require(base!=null && fingerprint(base).equals(body.get("archive"))
                && DebrisReturnLedger.permitsOrder(data,campaign,seed,actor,op,t));
        var delta = new CoopDebrisMarket(t);
        var actual = CoopGuestSnapshot.decodeBody((String)body.get("image"));
        require(session.equals(actual.getSessionId()) && actor.equals(actual.getPlayerId())
                && campaign.equals(actual.getCampaignId()) && seed.equals(actual.getSeedString())
                && actual.getCapturedAtMillis()>0 && actual.getWalletImage().isEmpty()
                && CoopGuestFleetImage.preservesAssetHistory(base,actual));
        var start = image(base);
        var end = image(actual);
        var opRow = CoopDebrisFence.checked((String)map(data.get("coop.career.debrisOperations.v1")).get(op));
        var nativeProof = CoopJson.parseObject((String)map(data.get("coop.career.debrisNativeResults.v1")).get(op));
        CoopDebrisReturn.verifyOrderStart(actor,op,opRow,nativeProof,start,delta,t,body.get("destination"));
        var inventory = delta.adjust(map(start.get("cargo")),1);
        float price = add((float)base.getCredits(),delta.cash);
        require(hash(List.of(t,body.get("archive"),body.get("destination"),hash(inventory),
                start.get("credits"))).equals(body.get("binding")));
        require(inventory.equals(end.get("cargo")) && price==actual.getCredits()
                && Float.toString(price).equals(t.get("nativeCash")));
        var revision = CoopAssetRevision.verified(start.get("cargoRevision"),start.get("cargo"));
        require(successor(revision,id,inventory).wire().equals(end.get("cargoRevision")));
        var paid = bill(CoopGuestFleetImage.completeWallet(base).revision(),id,price,map(start.get("assetCheckpoint")));
        require(Objects.equals(paid,CoopGuestFleetImage.completeWallet(actual).revision()));
        var expected = DebrisReturnLedger.basis(start,actor);
        var received = DebrisReturnLedger.basis(end,actor);
        require(expected.get("assets").equals(received.get("assets"))
                && expected.get("salvage").equals(received.get("salvage")));
        // A market receipt never grants authority to exchange the fleet, crew roster or officers.
        for (String key : List.of("ships","officers","flagship","promotions"))
            require(Objects.equals(start.get(key),end.get(key)));
        var summary = new TreeMap<String,Double>();
        for (var stack : actual.getCargo()) if ("RESOURCES".equals(stack.getType())) {
            require(Double.isFinite(stack.getQuantity()) && stack.getQuantity()>0);
            summary.merge(key(stack.getId()),stack.getQuantity(),Double::sum);
        }
        for (var line : inventory.entrySet()) if (line.getKey().startsWith("[\"RESOURCES\",")) {
            Double value = summary.remove(line.getKey());
            require(value!=null && Float.toString(value.floatValue()).equals(line.getValue()));
        }
        require(summary.isEmpty() && CoopGuestSnapshotStore.canCommitCheckout(data,base,actual));
        return new Return(base,actual);
    }

    public static void review(SectorAPI sector,String actor,String id,String receipt) {
        var data = sector.getPersistentData();
        var row = held(data);
        var delta = checked(sector,row,actor);
        require("MARKET".equals(row.get("phase")) && id.equals(delta.trade.get("id"))
                && receipt.equals(row.get("binding")));
        if (!row.containsKey("review")) {
            row.put("review","stock");
            write(data,row,"MARKET");
        }
    }

    public static String binding(Map<String,Object> data) {
        if (!localHold(data)) return "";
        var row = held(data);
        return Objects.toString(row.get("binding"),"");
    }

    public static Map<String,Object> decision(Map<String,Object> data) {
        var row=held(data);
        return map(row.getOrDefault("decisionProof",Map.of()));
    }

    private void reverse(SectorAPI sector,Map<String,Object> row) {
        var data = sector.getPersistentData();
        var cargo = sector.getPlayerFleet().getCargo();
        var clean = map(row.get("stock"));
        var current = adjust(clean,1);
        int index = 0;
        int step = ((Number)row.get("undo")).intValue();
        require(step>=0 && step<=items.size());
        float restored = Float.parseFloat((String)row.get("balance"));
        float paid = Float.parseFloat((String)trade.get("nativeCash"));
        require(add(restored,cash)==paid);
        for (var line : items.entrySet()) {
            String item = line.getKey();
            var before = new TreeMap<>(current);
            put(current,item,get(clean,item));
            if (index++<step) continue;
            require(cargo.getCredits().get()==paid);
            var live = inventory(cargo);
            if (!live.equals(current)) {
                require(live.equals(before));
                float q = line.getValue();
                if (q>0) cargo.removeCommodity(item,q);
                else cargo.addCommodity(item,-q);
            }
            require(inventory(cargo).equals(current));
            row.put("undo",index);
            write(data,row,"REVERSING");
        }
        require(clean.equals(inventory(cargo)));
        if (cargo.getCredits().get()!=restored) {
            require(cargo.getCredits().get()==paid);
            cargo.getCredits().set(restored);
        }
        require(cargo.getCredits().get()==restored && clean.equals(inventory(cargo)));
    }

    /** Callback runs before the lock is released. A durable, idempotent copy lives outside
     * the bounded UI receipt list. Interrupted compensation resumes at the same item. */
    public static void finish(SectorAPI sector,String actor,String host,String seed,String id,
                              String receipt,Map<String,Object> decision,boolean accepted,Runnable record) {
        var data = sector.getPersistentData();
        var row = held(data);
        var delta = checked(sector,row,actor);
        var order = CoopJson.parseObject((String)delta.trade.get("order"));
        require(id.equals(delta.trade.get("id")) && host.equals(order.get("host"))
                && seed.equals(delta.trade.get("seed")) && receipt.equals(row.get("binding"))
                && !receipt.isEmpty() && sector.getPlayerFleet().getBattle()==null
                && !sector.getPlayerFleet().isInHyperspaceTransition());
        String state = accepted ? "ACCEPT" : "REFUND";
        var cargo = sector.getPlayerFleet().getCargo();
        if ("MARKET".equals(row.get("phase"))) {
            delta.checkLive(sector,row,actor);
            row.put("decision",state);
            row.put("decisionProof",decision);
            row.put("undo",0);
            write(data,row,accepted?"ACCEPTING":"REVERSING");
        }
        require(state.equals(row.get("decision"))
                && (accepted?"ACCEPTING":"REVERSING").equals(row.get("phase"))
                && row.get("assets").equals(DebrisReturnLedger.localAssets(sector,actor))
                && row.get("settled").equals(DebrisReturnLedger.localSalvage(sector,actor)));
        var original = CoopAssetRevision.verified(row.get("basisCargo"),row.get("stock"));
        var paid = delta.adjust(map(row.get("stock")),1);
        var next = successor(original,id,paid);
        var wallet = WALLET.current(data,actor);
        var book = CareerAssetCheckpoint.portable(sector,actor);
        float price = Float.parseFloat((String)delta.trade.get("nativeCash"));
        var prior = CoopAssetRevision.verified(row.get("basisWallet"),
                CoopGuestWalletImage.contents(Float.parseFloat((String)row.get("balance")),
                        CareerAssetCheckpoint.walletOnly(book)));
        var billed = bill(prior,id,price,book);
        require(walletHash(prior).equals(row.get("wallet"))
                && (Objects.equals(wallet,prior) || accepted && Objects.equals(wallet,billed)));
        require(original.equals(CARGO.current(data,actor)) || accepted && next.equals(CARGO.current(data,actor)));
        var done = new LinkedHashMap<>(map(data.getOrDefault(DONE,Map.of())));
        var proof = json(Map.of("receipt",receipt,"hostProof",row.get("decisionProof"),"outcome",state,"transaction",delta.trade,
                "endCash",accepted?delta.trade.get("nativeCash"):row.get("balance"),
                "endStock",hash(accepted?paid:row.get("stock"))));
        require(!done.containsKey(id) || proof.equals(done.get(id)));
        CareerAssetCheckpoint.beginMutation();
        try {
            if (accepted) {
                require(inventory(cargo).equals(paid) && cargo.getCredits().get()==price);
                CARGO.install(data,actor,next);
                WALLET.install(data,actor,billed);
                record.run();
            } else delta.reverse(sector,row);
            done.put(id,proof);
            data.put(DONE,done);
            require(proof.equals(map(data.get(DONE)).get(id)));
            // The local order drives restart polling. Keep it reachable while
            // the original lock is still present, including a rejected clear.
            var pending=map(data.get(PENDING));
            var orderText=delta.trade.get("order");
            require(pending.remove(id,orderText) && !map(data.get(PENDING)).containsKey(id));
            try {
                releaseHold(data,row);
            } finally {
                if(localHold(data)){
                    map(data.get(PENDING)).putIfAbsent(id,orderText);
                    require(orderText.equals(map(data.get(PENDING)).get(id)));
                }
            }
            coop.util.CoopCutTrace.change("B16_TRADE",id,()->"ticket="+coop.util.CoopCutTrace.tag((String)row.get("ticket"))
                    +" actor="+coop.util.CoopCutTrace.tag(actor)+" receipt="+receipt+" decision="+state
                    +" credits="+cargo.getCredits().get()+" stock="+hash(inventory(cargo)));
        } finally { CareerAssetCheckpoint.endMutation(); }
    }
}
