package coop.save;

import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.career.CareerAssetCheckpoint;
import coop.career.DebrisReturnLedger;
import coop.handshake.CoopChecksum;
import java.math.BigDecimal;
import java.util.*;
import java.util.function.BooleanSupplier;

import static com.fs.starfarer.api.impl.campaign.ids.Commodities.*;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.compat.CoopNexCommandLedger.map;
import static coop.save.CoopAssetRevision.*;
import static coop.save.CoopDebrisArchive.*;
import static coop.save.CoopDebrisCargo.*;
import static coop.save.CoopDebrisMarket.neutral;

/** Original device catching up to H's confirmed successor. No general-purpose cargo replacement. */
public final class CoopDebrisReturn {
    private CoopDebrisReturn() {}
    private static String hash(Object value) { return CoopChecksum.sha256Text(json(value)); }

    public static Map<String,Object> basis(CoopGuestSnapshot source) {
        return DebrisReturnLedger.basis(image(source),source.getPlayerId());
    }

    private static float exact(BigDecimal amount) {
        float value = amount.floatValue();
        require(Float.isFinite(value) && value >= 0 && new BigDecimal((double)value).compareTo(amount) == 0);
        return value;
    }

    private static BigDecimal count(Map<String,Object> stock,String item) {
        return new BigDecimal((double)Float.parseFloat((String)stock.getOrDefault(key(item),"0")));
    }

    private record Change(String item,float delta) {
        void update(Map<String,Object> stock,int direction) {
            put(stock,item,exact(count(stock,item).add(new BigDecimal((double)delta * direction))));
        }
        void apply(CargoAPI cargo) {
            if (delta > 0) cargo.addCommodity(item,delta);
            if (delta < 0) cargo.removeCommodity(item,-delta);
        }
    }

    private static void verifySession(BooleanSupplier current) {
        require(current.getAsBoolean());
    }

    /** A persistent intent permits just the pre- and post-image of one item, even after another interruption. */
    private static void run(SectorAPI sector,CargoAPI cargo,String owner,Map<String,Object> row,
                            int step,List<Change> changes,Map<String,Object> stocks,Revision next,
                            Runnable install,BooleanSupplier current,CoopDebrisMarket trade) {
        var data = sector.getPersistentData();
        for (int i = 0; i < changes.size(); i++) {
            var change = changes.get(i);
            var before = new TreeMap<>(stocks);
            change.update(stocks,1);
            if (i < step) continue;
            verifySession(current);
            var live = neutral(cargo,trade);
            if (i > step) {
                require(before.equals(live));
                row.put("step",i);
                write(data,row,"RETURN");
            }
            if (!stocks.equals(live)) {
                require(before.equals(live));
                change.apply(cargo);
            }
            require(stocks.equals(neutral(cargo,trade)));
        }
        verifySession(current);
        require(stocks.equals(neutral(cargo,trade)) && next.describes(stocks));
        row.put("step",changes.size());
        write(data,row,"RETURN");
        install.run();
        CARGO.install(data,owner,next);
    }

    /** H verifies the first upload against the seal before accepting it for either saving or trading. */
    static void verifyFirstUpload(String owner,String id,Map<String,Object> operation,
                                  Map<String,Object> proof,Map<String,Object> image) {
        origin(owner,id,operation,proof,image);
    }

    /** Validate an independent downward-only stock change after undoing the original
     * reward deposits. The upstream preimage is still checked against H's sealed basis. */
    private static float supplyDebit(Map<String,Object> image,String owner,String id,Map<String,Object> operation,
                                     Map<String,Object> proof,Map<String,Object> after) {
        var entries=map(image.getOrDefault("supplyDebits",Map.of()));
        if (!entries.containsKey(id)) return 0;
        var receipt=(List<?>)coop.net.CoopJson.parse((String)entries.get(id));
        require(receipt.size()==7 && owner.equals(receipt.get(0)) && operation.get("ticket").equals(receipt.get(1))
                && operation.get("before").equals(receipt.get(2)) && proof.get("posted").equals(receipt.get(3)));
        var start=Float.parseFloat((String)receipt.get(4));
        var left=Float.parseFloat((String)receipt.get(5));
        require(start>left && Float.isFinite(start) && left>=0 && exact(count(after,SUPPLIES))==left);
        var step=CoopAssetRevision.verified(receipt.get(6),after);
        var current=CoopAssetRevision.verified(image.get("cargoRevision"),image.get("cargo"));
        require(step!=null && current!=null && current.follows(step) && step.path().size()>=3
                && operation.get("revision").equals(step.path().get(step.path().size()-2)));
        return exact(new BigDecimal((double)start).subtract(new BigDecimal((double)left)));
    }

    private record Original(Map<String,Object> cargo,DebrisReturnLedger.Plan ledger,Revision next) {}

    private static Original origin(String owner,String id,Map<String,Object> operation,
                                   Map<String,Object> proof,Map<String,Object> image) {
        var basis = map(operation.get("returnBasis"));
        require(basis.get("credits").equals(image.get("credits"))
                && basis.get("wallet").equals(hash(image.getOrDefault("walletRevision",Map.of()))));
        var ledger = DebrisReturnLedger.prepare(owner,id,(String)proof.get("batch"),basis,image);
        var deposits = new TreeMap<String,BigDecimal>();
        ledger.deposits().values().forEach(item -> deposits.merge(item.item(),item.paid(),BigDecimal::add));
        var original = new TreeMap<>(map(image.get("cargo")));
        deposits.forEach((item,amount) -> put(original,item,exact(count(original,item).subtract(amount))));
        float used=supplyDebit(image,owner,id,operation,proof,original);
        if (used>0) new Change(SUPPLIES,used).update(original,1);
        var loss = Materials.read(proof.get("debit"));
        new Change(CREW,-loss.crew()).update(original,-1);
        new Change(HEAVY_MACHINERY,-loss.machinery()).update(original,-1);
        var next = CoopAssetRevision.verified(image.get("cargoRevision"),image.get("cargo"));
        int index = next.path().indexOf(operation.get("revision"));
        require(index > 0 && basis.get("cargo").equals(hash(new Revision(hash(original),
                next.path().subList(0,index)).wire())));
        return new Original(original,ledger,next);
    }

    /** Independently reconstruct the native callback instant on H. Only the two sides
     * of the recorded physical write are admissible, including a partial accident. */
    static void verifyOrderStart(String owner,String id,Map<String,Object> op,Map<String,Object> proof,
                                 Map<String,Object> image,CoopDebrisMarket delta,Map<String,Object> witness,
                                 Object destination) {
        var original = origin(owner,id,op,proof,image);
        var plan = original.ledger();
        require(hash(List.of(op.get("seal"),original.next().wire(),plan.assets(),plan.settled())).equals(destination));
        var stock = new TreeMap<>(original.cargo());
        var loss = Materials.read(proof.get("debit"));
        var events = new ArrayList<Change>();
        events.add(new Change(CREW,-loss.crew()));
        events.add(new Change(HEAVY_MACHINERY,-loss.machinery()));
        var stage=map(witness.get("phase"));
        String phase=(String)stage.get("stage");
        if ("RETURN".equals(phase)) {
            var tokens = (List<?>)stage.get("claims");
            require(tokens.size()<=plan.deposits().size() && new HashSet<>(tokens).size()==tokens.size());
            for (Object token:tokens) {
                var item=plan.deposits().get(token);
                require(item!=null);
                events.add(new Change(item.item(),exact(item.paid())));
            }
        }
        int step = switch (phase) {
            case "HELD","CREW" -> 0;
            case "MACHINERY" -> 1;
            case "MANIFEST" -> 2;
            case "RETURN" -> Math.toIntExact(((Number)stage.get("step")).longValue());
            default -> -1;
        };
        require(step>=0 && step<=events.size());
        for (int i=0;i<step;i++) events.get(i).update(stock,1);
        if (hash(delta.adjust(stock,1)).equals(witness.get("nativeStock"))) return;
        require(step<events.size() && !"HELD".equals(phase));
        events.get(step).update(stock,1);
        require(hash(delta.adjust(stock,1)).equals(witness.get("nativeStock")));
    }

    public static void resume(SectorAPI sector,CoopGuestSnapshot archive,Map<String,Object> operation,
                              Map<String,Object> proof,String id,BooleanSupplier current) {
        var cargo = identified(sector,archive);
        var data = sector.getPersistentData();
        var owner = archive.getPlayerId();
        var row = read(data,(String)operation.get("ticket"),(String)operation.get("before"),owner);
        var trade = CoopDebrisMarket.overlay(sector,row,owner,cargo);
        var basis = map(operation.get("returnBasis"));
        var target = image(archive);
        var wallet = WALLET.current(data,owner);
        require(basis.get("credits").equals(target.get("credits"))
                && basis.get("credits").equals(Float.toString(CoopDebrisMarket.balance(cargo,trade)))
                && basis.get("wallet").equals(hash(target.getOrDefault("walletRevision",Map.of())))
                && basis.get("wallet").equals(hash(wallet == null ? Map.of() : wallet.wire())));
        String batch = (String)proof.get("batch");
        var ledger = DebrisReturnLedger.prepare(owner,id,batch,basis,target);
        var install = ledger.prepareInstall(sector,owner,id,batch);
        var loss = Materials.read(proof.get("debit"));
        var changes = new ArrayList<Change>();
        changes.add(new Change(CREW,-loss.crew()));
        changes.add(new Change(HEAVY_MACHINERY,-loss.machinery()));
        // Append newly confirmed claims after the previous intent, even if their manifest
        // positions precede it. Reconstruct each physical write from H's exact receipt.
        boolean resuming = "RETURN".equals(row.get("phase"));
        var order = new LinkedHashSet<String>();
        if (resuming) for (Object token : (List<?>)row.get("receipts"))
            require(ledger.deposits().containsKey(token) && order.add((String)token));
        int priorSize = order.size();
        order.addAll(ledger.deposits().keySet());
        for (String token : order) {
            var item = ledger.deposits().get(token);
            changes.add(new Change(item.item(),exact(item.paid())));
        }
        // Reverse the approved changes in memory. The resulting whole cargo must be the exact
        // predecessor that H sealed, including every unrelated item and lineage token.
        var end = map(target.get("cargo"));
        var stocks = new TreeMap<>(end);
        for (int i=changes.size()-1;i>=0;i--) changes.get(i).update(stocks,-1);
        var afterSupplies=new TreeMap<>(stocks);
        changes.get(0).update(afterSupplies,1);
        changes.get(1).update(afterSupplies,1);
        float used=supplyDebit(target,owner,id,operation,proof,afterSupplies);
        if (used>0) {
            var expense=new Change(SUPPLIES,-used);
            expense.update(stocks,-1);
            changes.add(2,expense);
        }
        var prior = CoopAssetRevision.verified(row.get("cargo"),stocks);
        var next = CoopAssetRevision.verified(target.get("cargoRevision"),end);
        require(prior != null && next != null && basis.get("cargo").equals(hash(prior.wire()))
                && next.follows(prior) && next.path().size() > prior.path().size()
                && operation.get("revision").equals(next.path().get(prior.path().size()))
                && operation.get("revision").equals(row.get("revision")));
        var charged = new TreeMap<>(stocks);
        changes.get(0).update(charged,1);
        changes.get(1).update(charged,1);
        var path = next.path().subList(0,prior.path().size()+1);
        var debit = new Revision(hash(charged),List.copyOf(path));
        require(next.follows(debit));
        String destination = hash(List.of(operation.get("seal"),next.wire(),ledger.assets(),ledger.settled()));
        String phase = (String)row.get("phase");
        int step = switch (phase) {
            case "HELD", "CREW" -> 0;
            case "MACHINERY" -> 1;
            case "MANIFEST" -> 2;
            case "RETURN" -> ((Number)row.get("step")).intValue();
            default -> -1;
        };
        require(step >= 0 && step <= changes.size());
        var version = CARGO.current(data,owner);
        var local = DebrisReturnLedger.localAssets(sector,owner);
        var salvage = DebrisReturnLedger.localSalvage(sector,owner);
        boolean extending = resuming && order.size() > priorSize;
        boolean installing = resuming && step == changes.size();
        require(prior.equals(version) || (step >= 2 && debit.equals(version)) || installing && next.equals(version));
        require(basis.get("assets").equals(local) || installing && ledger.assets().equals(local));
        require(basis.get("salvage").equals(salvage) || step >= 2 && ledger.manifest().equals(salvage)
                || installing && ledger.settled().equals(salvage));
        if (extending) {
            int length = ((Number)row.get("pathLength")).intValue();
            require(step < priorSize + 2 && length <= next.path().size()
                    && hash(next.path().subList(0,length)).equals(row.get("pathHash")));
        } else if (resuming) require(destination.equals(row.get("destination")));
        else if (!"HELD".equals(phase)) require(proof.get("posted").equals(row.get("posted")));
        var permitted = new TreeMap<>(stocks);
        for (int i=0;i<step;i++) changes.get(i).update(permitted,1);
        var live = neutral(cargo,trade);
        if (!live.equals(permitted)) {
            require(step < changes.size() && (resuming || phase.equals("CREW") || phase.equals("MACHINERY")));
            changes.get(step).update(permitted,1);
            require(live.equals(permitted));
        }
        verifySession(current);
        CareerAssetCheckpoint.beginMutation();
        try {
            if (trade!=null && !row.containsKey("checkoutVerified")) {
                row.put("checkoutVerified","yes");
                write(data,row,phase);
            }
            if (!resuming || extending) {
                row.put("receipts",List.copyOf(order));
                row.put("pathLength",next.path().size());
                row.put("pathHash",hash(next.path()));
                row.put("destination",destination);
                row.put("step",step);
                write(data,row,"RETURN");
            }
            run(sector,cargo,owner,row,step,changes,stocks,next,install,current,trade);
        } finally { CareerAssetCheckpoint.endMutation(); }
        verifySession(current);
        require(next.equals(CARGO.current(data,owner)) && next.describes(neutral(cargo,trade))
                && ledger.assets().equals(DebrisReturnLedger.localAssets(sector,owner))
                && ledger.settled().equals(DebrisReturnLedger.localSalvage(sector,owner)));
        if (trade==null) releaseHold(data,row);
        else {
            row.put("assets",ledger.assets());
            row.put("settled",ledger.settled());
            trade.ready(data,row,archive,end,basis);
        }
    }
}
