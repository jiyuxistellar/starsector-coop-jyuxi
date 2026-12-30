package coop.save;

import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.career.CareerAssetCheckpoint;
import coop.career.WreckLootReceipts;
import coop.handshake.CoopChecksum;
import coop.net.CoopJson;
import java.util.*;

import static com.fs.starfarer.api.impl.campaign.ids.Commodities.*;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.compat.CoopNexCommandLedger.map;
import static coop.save.CoopAssetRevision.CARGO;
import static coop.save.CoopDebrisArchive.*;
import static coop.save.CoopGuestFleetImage.inventory;
import static coop.seed.CoopSeedSync.*;

/** The guest mirrors a verified H result on the campaign thread. Never a source of proof for H. */
public final class CoopDebrisCargo {
    static final String HOLD = "coop.guestSnapshots.debrisHold.v1";

    private CoopDebrisCargo() {}

    public static boolean localHold(Map<String,Object> data) {
        return data != null && data.containsKey(HOLD);
    }

    static boolean held(Map<String,Object> data,String owner) {
        if (!localHold(data)) return false;
        try {
            var id = CoopDebrisFence.checked((String)data.get(HOLD)).get("owner");
            return !(id instanceof String player) || player.isBlank() || player.equals(owner);
        } catch (RuntimeException invalid) {
            return true;
        }
    }

    private static String hash(Object value) { return CoopChecksum.sha256Text(json(value)); }

    static void write(Map<String,Object> data,Map<String,Object> row,String stage) {
        row.put("phase",stage);
        String expected=json(Map.of("data",row,"hash",hash(row)));
        data.put(HOLD,expected);
        // An unacknowledged stage must never authorize the next physical change.
        require(expected.equals(data.get(HOLD)));
        coop.util.CoopCutTrace.change("B16_STAGE",(String)row.get("ticket"),()->"phase="+stage
                +" actor="+coop.util.CoopCutTrace.tag((String)row.get("owner"))
                +" revision="+row.get("revision")+" original="+row.get("before"));
    }

    static void releaseHold(Map<String,Object> data,Map<String,Object> row) {
        // A failed clear must remain resumable from the recorded final step.
        var stored=CoopDebrisFence.checked((String)data.get(HOLD));
        require(Objects.equals(stored.get("ticket"),row.get("ticket"))
                && Objects.equals(stored.get("owner"),row.get("owner"))
                && Objects.equals(stored.get("revision"),row.get("revision"))
                && Objects.equals(stored.get("before"),row.get("before"))
                && Objects.equals(stored.get("phase"),row.get("phase")));
        data.remove(HOLD);
        require(!data.containsKey(HOLD));
        coop.util.CoopCutTrace.change("B16_STAGE",(String)row.get("ticket"),()->"phase=RELEASED");
    }

    static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("B16 货舱或凭据已变化，保留原记录待核");
    }

    static CargoAPI check(SectorAPI sector,CoopGuestSnapshot image) {
        require(!CoopDebrisMarket.pending(sector.getPersistentData()));
        return identified(sector,image);
    }

    static CargoAPI identified(SectorAPI sector,CoopGuestSnapshot image) {
        CareerAssetCheckpoint.requireStable();
        var data = sector.getPersistentData();
        var fleet = sector.getPlayerFleet();
        require(image.getPlayerId().equals(data.get(PERSISTENT_LOCAL_PLAYER_ID))
                && image.getCampaignId().equals(data.get(PERSISTENT_CAMPAIGN_ID))
                && image.getSeedString().equals(data.get(PERSISTENT_SEED_STRING))
                && fleet.getBattle() == null && !fleet.isInHyperspaceTransition());
        return fleet.getCargo();
    }

    /** No trust in a flag or in the cached account balance. Only the original
     * unmoved hold has a witness known to both peers. Mid-write rows must finish recovery. */
    public static String saveReceipt(SectorAPI sector,CoopGuestSnapshot image) {
        var save=sector.getPersistentData();
        if (!localHold(save)) return "";
        require(image!=null);
        var row=CoopDebrisFence.checked((String)save.get(HOLD));
        var owner=image.getPlayerId();
        var prior=CARGO.current(save,owner);
        require(prior!=null && prior.describes(inventory(check(sector,image))));
        var expected=holdRow(owner,(String)row.get("ticket"),(String)row.get("revision"),
                (String)row.get("before"),prior,WreckLootReceipts.portable(sector,owner));
        require(expected.equals(row));
        return hash(row);
    }

    /** Freeze exact lineage and all stacks, including goods untouched by the accident. */
    public static void hold(SectorAPI sector,CoopGuestSnapshot source,String ticket,String revision) {
        var cargo = check(sector,source);
        var data = sector.getPersistentData();
        String owner = source.getPlayerId();
        var image = image(source);
        var prior = CARGO.current(data,owner);
        var salvage = WreckLootReceipts.portable(sector,owner);
        require(prior != null && prior.equals(CoopAssetRevision.verified(image.get("cargoRevision"),image.get("cargo")))
                && prior.describes(inventory(cargo)) && salvage.equals(image.getOrDefault("wreckSalvage",Map.of()))
                && map(salvage.getOrDefault("claims",Map.of())).values().stream().noneMatch(raw ->
                    "APPLYING".equals(CoopJson.parseObject((String)raw).get("state"))));
        var row = holdRow(owner,ticket,revision,fingerprint(source),prior,salvage);
        if (localHold(data)) require(row.equals(CoopDebrisFence.checked((String)data.get(HOLD))));
        else write(data,row,"HELD");
    }

    private static Map<String,Object> holdRow(String owner,String ticket,String revision,String before,
                                               CoopAssetRevision.Revision prior,Map<String,Object> salvage) {
        var row = new LinkedHashMap<String,Object>();
        row.put("ticket",ticket);
        row.put("owner",owner);
        row.put("before",before);
        row.put("revision",revision);
        row.put("cargo",prior.wire());
        row.put("salvage",hash(salvage));
        row.put("phase","HELD");
        return row;
    }

    /** H advertises only the digest of the expected receipt, never a cargo, seed or reward. */
    public static String challenge(CoopGuestSnapshot source,String ticket,String revision) {
        var image=image(source);
        var prior=CoopAssetRevision.verified(image.get("cargoRevision"),image.get("cargo"));
        var row=holdRow(source.getPlayerId(),ticket,revision,fingerprint(source),prior,
                map(image.getOrDefault("wreckSalvage",Map.of())));
        return hash(List.of("B16/pair-1",hash(row)));
    }

    /** Rebuild a lost pairing from the authenticated, still unclaimed posted
     * version only. Never infer an operation number or debit from an amount. */
    public static Optional<Runnable> verifyPostedPair(SectorAPI sector,CoopGuestSnapshot posted,Map<String,Object> op,Materials debit) {
        var cargo=check(sector,posted);
        String owner=posted.getPlayerId();
        var data=sector.getPersistentData();
        var target=image(posted);
        var basis=map(op.get("returnBasis"));
        var prior=CARGO.current(data,owner);
        var next=CoopAssetRevision.verified(target.get("cargoRevision"),target.get("cargo"));
        require(prior!=null && next!=null && next.path().size()>1 && next.head().equals(op.get("revision"))
                && !localHold(data) && prior.describes(inventory(cargo))
                && basis.get("assets").equals(coop.career.DebrisReturnLedger.localAssets(sector,owner))
                && basis.get("salvage").equals(coop.career.DebrisReturnLedger.localSalvage(sector,owner))
                && basis.get("credits").equals(Float.toString(cargo.getCredits().get())));
        var wallet=CoopAssetRevision.WALLET.current(data,owner);
        require(basis.get("wallet").equals(hash(wallet==null?Map.of():wallet.wire())));
        var stock=materials(posted);
        coop.util.CoopCutTrace.change("B16_POSTED",(String)op.get("ticket"),()->"actor="+coop.util.CoopCutTrace.tag(owner)
                +" revision="+next.head()+" depth="+next.path().size()+" local="+prior.head()
                +" posted="+fingerprint(posted)+" machine="+stock.machinery()+" crew="+stock.crew()
                +" loss="+debit.machinery()+" crewLoss="+debit.crew()+" wallet="+basis.get("wallet")
                +" inventory="+next.inventory()+" credits="+basis.get("credits"));
        var start=new TreeMap<>(map(target.get("cargo")));
        put(start,CREW,stock.crew()+debit.crew());
        put(start,HEAVY_MACHINERY,stock.machinery()+debit.machinery());
        // Recover the reservation from the sealed input, never from the observed
        // amount. All prior tokens and every unrelated stack must agree.
        int boundary=next.path().size()-1;
        var reservation=new CoopAssetRevision.Revision(hash(start),List.copyOf(next.path().subList(0,boundary)));
        require(basis.get("cargo").equals(hash(reservation.wire())) && next.follows(reservation));
        String ticket=(String)op.get("ticket"), revision=(String)op.get("revision");
        String before=(String)op.get("before"), challenge=(String)op.get("challenge");
        if (prior.equals(reservation)) {
            require(start.equals(inventory(cargo)));
            return Optional.empty();
        }

        // V2-j2: last guest save, one campaign supply step, then the B16
        // debit. A fork, extra generation, purchase or different stack is not
        // evidence for this transition. Preserve a resumable stage before I/O.
        // A guest can naturally spend the same supply on the way back after
        // loading the same parent. Never merge a saved fork based on matching
        // quantities. Require a witnessed native capture in this exact sector.
        boolean consumed=prior.path().size()>=boundary;
        var chain=consumed?CARGO.observedSince(data,owner,prior,boundary-1):List.of(new CoopAssetRevision.Capture(prior,""));
        require(!chain.isEmpty());
        var parent=chain.get(0).revision();
        require(boundary==parent.path().size()+1 && reservation.follows(parent)
                && prior.follows(parent) && before.matches("[0-9a-f]{64}")
                && UUID.fromString(revision).toString().equals(revision));
        var source=inventory(cargo);
        float sealed=Float.parseFloat((String)start.getOrDefault(key(SUPPLIES),"0"));
        float old=sealed+1f;
        var measured=beforeSupplyStep(start,old);
        require(parent.describes(measured));
        if(!consumed) require(measured.equals(source));
        float remaining=old;
        for(int i=1;i<chain.size();i++) {
            var step=chain.get(i).revision();
            var prev=chain.get(i-1).revision();
            require(step.follows(prev) && step.path().size()==prev.path().size()+1);
            // A capture may combine several whole units. Every live transition
            // must be explainable exclusively by a monotone supply loss.
            float last=Float.parseFloat(chain.get(i).supplies());
            double debitStep=(double)remaining-last;
            require(Double.isFinite(debitStep) && debitStep>=1 && debitStep==Math.floor(debitStep));
            remaining=last;
            var candidate=new TreeMap<>(start);
            put(candidate,SUPPLIES,remaining);
            require(remaining>=0 && step.describes(candidate));
            if(i==chain.size()-1) require(candidate.equals(source));
        }
        var salvage=WreckLootReceipts.portable(sector,owner);
        require(map(salvage.getOrDefault("claims",Map.of())).values().stream().noneMatch(raw ->
                "APPLYING".equals(CoopJson.parseObject((String)raw).get("state"))));
        var row=holdRow(owner,ticket,revision,before,reservation,salvage);
        require(hash(List.of("B16/pair-1",hash(row))).equals(challenge));
        row.put("previous",parent.wire());
        if (consumed) row.put("observedSupply",prior.wire());
        if (consumed && remaining<sealed) {
            var adjusted=new TreeMap<>(map(target.get("cargo")));
            put(adjusted,SUPPLIES,remaining);
            var path=new ArrayList<>(next.path());
            path.add(UUID.randomUUID().toString());
            row.put("usedFrom",Float.toString(sealed));
            row.put("remaining",Float.toString(remaining));
            row.put("localDebit",new CoopAssetRevision.Revision(hash(adjusted),path).wire());
        }
        row.put("previousSupplies",Float.toString(old));
        row.put("posted",fingerprint(posted));
        row.put("basis",basis);
        return Optional.of(() -> {
            require(sector.getPersistentData()==data && !localHold(data) && check(sector,posted)==cargo
                    && prior.equals(CARGO.current(data,owner)) && prior.describes(inventory(cargo))
                    && Objects.equals(wallet,CoopAssetRevision.WALLET.current(data,owner))
                    && basis.get("credits").equals(Float.toString(cargo.getCredits().get()))
                    && basis.get("assets").equals(coop.career.DebrisReturnLedger.localAssets(sector,owner))
                    && basis.get("salvage").equals(coop.career.DebrisReturnLedger.localSalvage(sector,owner))
                    && salvage.equals(WreckLootReceipts.portable(sector,owner)));
            write(data,row,"PRE_SUPPLY");
        });
    }

    private static Map<String,Object> beforeSupplyStep(Map<String,Object> reservation,float old) {
        var previous=new TreeMap<>(reservation);
        float atReservation=Float.parseFloat((String)reservation.getOrDefault(key(SUPPLIES),"0"));
        require(Float.isFinite(old) && atReservation>=0 && old-atReservation==1f && old-1f==atReservation);
        put(previous,SUPPLIES,old);
        return previous;
    }

    /** Match the whole local cargo lineage, with no shared object between H and the guest. */
    public static void holdOffered(SectorAPI sector,String owner,String campaign,String seed,String ticket,
                                   String revision,String before,String challenge) {
        CareerAssetCheckpoint.requireStable();
        var save=sector.getPersistentData();
        var fleet=sector.getPlayerFleet();
        require(!localHold(save) && !CoopDebrisMarket.pending(save)
                && owner.equals(save.get(PERSISTENT_LOCAL_PLAYER_ID)) && campaign.equals(save.get(PERSISTENT_CAMPAIGN_ID))
                && seed.equals(save.get(PERSISTENT_SEED_STRING)) && fleet.getBattle()==null
                && !fleet.isInHyperspaceTransition() && before.matches("[0-9a-f]{64}")
                && UUID.fromString(revision).toString().equals(revision));
        var prior=CARGO.current(save,owner);
        var salvage=WreckLootReceipts.portable(sector,owner);
        require(prior!=null && prior.describes(inventory(fleet.getCargo()))
                && map(salvage.getOrDefault("claims",Map.of())).values().stream().noneMatch(raw ->
                    "APPLYING".equals(CoopJson.parseObject((String)raw).get("state"))));
        var row=holdRow(owner,ticket,revision,before,prior,salvage);
        require(hash(List.of("B16/pair-1",hash(row))).equals(challenge));
        write(save,row,"HELD");
    }

    static Map<String,Object> read(Map<String,Object> data,String ticket,String before,String owner) {
        var row = CoopDebrisFence.checked((String)data.get(HOLD));
        require(ticket.equals(row.get("ticket")) && before.equals(row.get("before")) && owner.equals(row.get("owner")));
        return row;
    }

    public static void abort(SectorAPI sector,CoopGuestSnapshot original,String ticket) {
        var data = sector.getPersistentData();
        var row = read(data,ticket,fingerprint(original),original.getPlayerId());
        require("HELD".equals(row.get("phase")));
        hold(sector,original,ticket,(String)row.get("revision"));
        releaseHold(data,row);
    }

    static void put(Map<String,Object> stacks,String commodity,float amount) {
        if (amount == 0f) stacks.remove(key(commodity));
        else stacks.put(key(commodity),Float.toString(amount));
    }

    /** Persist the exact authorized step before touching the cargo. A retry accepts only its two images. */
    private static void project(CargoAPI cargo,String commodity,float delta,Map<String,Object> start,
                                Map<String,Object> end) {
        var live = inventory(cargo);
        if (!live.equals(end)) {
            require(live.equals(start) && delta > 0);
            cargo.removeCommodity(commodity,delta);
        }
        require(inventory(cargo).equals(end));
    }

    @SuppressWarnings("unchecked")
    static Map<String,String> castDebits(Map<String,Object> data) {
        return (Map<String,String>)data.computeIfAbsent("coop.guestSnapshots.supplyDebits.v1",k->new LinkedHashMap<String,String>());
    }

    // H rejects a first upload with a different wallet, even if every cargo stack matches.
    // A verified market checkout uses CoopDebrisReturn.resume instead of this direct path.
    private static void verifyPostedAccount(SectorAPI sector,Map<String,Object> data,String owner,
                                            CargoAPI cargo,Map<String,Object> basis) {
        var wallet=CoopAssetRevision.WALLET.current(data,owner);
        require(data==sector.getPersistentData() && !CoopDebrisMarket.pending(data)
                && basis.get("credits").equals(Float.toString(cargo.getCredits().get()))
                && basis.get("wallet").equals(hash(wallet==null?Map.of():wallet.wire()))
                && CareerAssetCheckpoint.matchesDebrisAssets(sector,owner,(String)basis.get("assets")));
    }

    /** Called only with H's sealed, committed image. No rollback of wallet, hulls or other inventory. */
    public static void install(SectorAPI sector,CoopGuestSnapshot posted,Map<String,Object> operation,
                               String id,String batch,Materials loss) {
        var cargo = check(sector,posted);
        var data = sector.getPersistentData();
        var owner = posted.getPlayerId();
        var ticket=(String)operation.get("ticket");
        var before=(String)operation.get("before");
        var row = read(data,ticket,before,owner);
        require(owner.equals(operation.get("owner")) && "COMMITTED".equals(operation.get("state"))
                && row.get("revision").equals(operation.get("revision")));
        // A local H visit owns its own journal and has no remote first upload.
        boolean guest="GUEST".equals(operation.get("paired"));
        require(guest || "HOST".equals(operation.get("paired")));
        var account=guest?map(operation.get("returnBasis")):null;
        if (guest) verifyPostedAccount(sector,data,owner,cargo,account);
        var target = image(posted);
        var end = map(target.get("cargo"));
        var next = CoopAssetRevision.verified(target.get("cargoRevision"),end);
        var stock = materials(posted);
        var original = new Materials(stock.crew()+loss.crew(),stock.machinery()+loss.machinery());
        require(original.minus(loss).equals(stock));
        var partial = new TreeMap<>(end);
        put(partial,HEAVY_MACHINERY,original.machinery());
        var start = new TreeMap<>(partial);
        put(start,CREW,original.crew());
        var prior = CoopAssetRevision.verified(row.get("cargo"),start);
        var current = CARGO.current(data,owner);
        require(next != null && prior != null && next.follows(prior)
                && next.path().size() == prior.path().size()+1 && next.head().equals(row.get("revision")));
        var salvage = WreckLootReceipts.portable(sector,owner);
        var expected = map(target.get("wreckSalvage"));
        var merged = Map.of("batches",expected.get("batches"),"claims",expected.getOrDefault("claims",Map.of()),
                "wrecks",expected.getOrDefault("wrecks",Map.of()),"debris",expected.getOrDefault("debris",Map.of()));
        var projected = WreckLootReceipts.restore(sector,owner,Map.of("batches",Map.of(id,batch)));
        var phase = (String)row.get("phase");
        String result = fingerprint(posted);
        require(batch.equals(map(expected.get("batches")).get(id)));
        if (!"HELD".equals(phase)) require(result.equals(row.get("posted")));
        // Only a disjoint, monotone supplies debit may be composed with a verified
        // original. The authorized debit, full pre-image, wallet/market fences and
        // rewards are unchanged. Never restore supplies from the host snapshot.
        var committed=next;
        if ("HELD".equals(phase) && !inventory(cargo).equals(start)) {
            var live=inventory(cargo);
            float postedSupplies=Float.parseFloat((String)start.getOrDefault(key(SUPPLIES),"0"));
            float remaining=Float.parseFloat((String)live.getOrDefault(key(SUPPLIES),"0"));
            require(remaining>=0 && Float.isFinite(remaining) && remaining<postedSupplies);
            var unchanged=new TreeMap<>(live);
            put(unchanged,SUPPLIES,postedSupplies);
            require(unchanged.equals(start));
            row.put("usedFrom",Float.toString(postedSupplies));
            row.put("remaining",Float.toString(remaining));
            var path=new ArrayList<>(next.path());
            path.add(UUID.randomUUID().toString());
            var adjusted=new TreeMap<>(end);
            put(adjusted,SUPPLIES,remaining);
            row.put("localDebit",new CoopAssetRevision.Revision(hash(adjusted),path).wire());
        }
        if (row.containsKey("localDebit")) {
            float left=Float.parseFloat((String)row.get("remaining"));
            require(row.get("usedFrom").equals(start.get(key(SUPPLIES)))
                    && left>=0 && left<Float.parseFloat((String)row.get("usedFrom")));
            end=new TreeMap<>(end);
            for(var image:List.of(start,partial,end)) put(image,SUPPLIES,left);
            committed=CoopAssetRevision.verified(row.get("localDebit"),end);
            require(committed!=null && committed.follows(next) && committed.path().size()==next.path().size()+1);
        }
        if ("PRE_SUPPLY".equals(phase)) {
            var basis=map(row.get("basis"));
            var wallet=CoopAssetRevision.WALLET.current(data,owner);
            var sealedStart=new TreeMap<>(start);
            if (row.containsKey("localDebit")) put(sealedStart,SUPPLIES,Float.parseFloat((String)row.get("usedFrom")));
            var originalCargo=beforeSupplyStep(sealedStart,Float.parseFloat((String)row.get("previousSupplies")));
            var previous=CoopAssetRevision.verified(row.get("previous"),originalCargo);
            var observed=CoopAssetRevision.verified(row.get("observedSupply"),start);
            require((!row.containsKey("localDebit") || observed!=null) && previous!=null && prior.follows(previous) && prior.path().size()==previous.path().size()+1
                    && (observed==null || observed.follows(previous) && (observed.path().size()==prior.path().size() || row.containsKey("localDebit") && observed.path().size()>prior.path().size())
                        && start.equals(inventory(cargo)))
                    && ((observed==null?previous:observed).equals(current) || prior.equals(current) && start.equals(inventory(cargo)))
                    && row.get("salvage").equals(hash(salvage)) && basis.get("cargo").equals(hash(prior.wire()))
                    && basis.get("assets").equals(coop.career.DebrisReturnLedger.localAssets(sector,owner))
                    && basis.get("salvage").equals(coop.career.DebrisReturnLedger.localSalvage(sector,owner))
                    && basis.get("wallet").equals(hash(wallet==null?Map.of():wallet.wire()))
                    && basis.get("credits").equals(Float.toString(cargo.getCredits().get())));
            CareerAssetCheckpoint.beginMutation();
            try {
                project(cargo,SUPPLIES,1f,originalCargo,start);
                CARGO.install(data,owner,prior);
                current=CARGO.current(data,owner);
                phase="CREW";
                write(data,row,phase);
                if (guest) verifyPostedAccount(sector,data,owner,cargo,account);
            } finally {
                CareerAssetCheckpoint.endMutation();
            }
        }
        if ("MANIFEST".equals(phase)) {
            require((prior.equals(current) || committed.equals(current)) && inventory(cargo).equals(end)
                    && (row.get("salvage").equals(hash(salvage)) || merged.equals(salvage)));
        } else {
            require(prior.equals(current) && row.get("salvage").equals(hash(salvage)));
        }
        CareerAssetCheckpoint.beginMutation();
        try {
            if ("HELD".equals(phase)) {
                require(inventory(cargo).equals(start));
                row.put("posted",result);
                phase = "CREW";
                write(data,row,phase);
            }
            if ("CREW".equals(phase)) {
                project(cargo,CREW,loss.crew(),start,partial);
                phase = "MACHINERY";
                write(data,row,phase);
                if (guest && loss.crew()>0) verifyPostedAccount(sector,data,owner,cargo,account);
            }
            if ("MACHINERY".equals(phase)) {
                project(cargo,HEAVY_MACHINERY,loss.machinery(),partial,end);
                phase = "MANIFEST";
                write(data,row,phase);
            }
            require("MANIFEST".equals(phase) && inventory(cargo).equals(end));
            // Native removal may have returned after applying a second, unrelated
            // mutation. Retain MANIFEST and the already charged cargo on conflict.
            if (guest) verifyPostedAccount(sector,data,owner,cargo,account);
            projected.run();
            CARGO.install(data,owner,committed);
            require(committed.equals(CARGO.current(data,owner)) && committed.describes(inventory(cargo))
                    && merged.equals(WreckLootReceipts.portable(sector,owner)));
            if (row.containsKey("localDebit")) {
                var debits=castDebits(data);
                var proof=json(List.of(owner,ticket,before,result,row.get("usedFrom"),row.get("remaining"),committed.wire()));
                debits.putIfAbsent(id,proof);
                require(proof.equals(debits.get(id)));
            }
            if (guest) verifyPostedAccount(sector,data,owner,cargo,account);
            releaseHold(data,row);
        } finally {
            CareerAssetCheckpoint.endMutation();
        }
    }
}
