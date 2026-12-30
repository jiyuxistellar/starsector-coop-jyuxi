package coop.career;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import coop.handshake.CoopChecksum;
import coop.net.CoopJson;
import coop.save.*;
import coop.save.CoopDebrisArchive.Materials;
import coop.seed.CoopWorldIdentityRegistry;
import coop.session.CoopPeerSessionRegistry;
import coop.session.CoopSessionState;
import coop.net.CoopConnectionRole;
import coop.net.CoopNetService;
import java.util.function.BooleanSupplier;
import java.util.*;

import static coop.career.SharedDebrisSalvage.Cursor;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.compat.CoopNexCommandLedger.map;
import static coop.save.CoopDebrisArchive.fingerprint;
import static coop.save.CoopDebrisFence.checked;

/**
 * H-side settlement on a frozen complete guest archive, serialized on the campaign thread.
 * Only an already registered operation may be reconciled by a live ARCHIVE_PULL via
 * DebrisReturnTransfer. No messages are allowed to create or amend a native proof.
 */
final class DebrisHostJournal {
    enum Step { BEFORE, SEALED, DEBIT, MANIFEST, COMMITTED, ABORTED, RECONCILING }
    record Ticket(String campaign, String branch, String owner, String location, String field, String id) {
        Ticket {
            for (String part : List.of(campaign,branch,owner,location,field)) CareerBoard.word(part,200);
            if (!UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException("invalid B16 id");
        }
        String site() { return CareerBoard.hash(json(List.of(location,field))); }
        String binding() { return json(List.of("B16/1",campaign,branch,owner,location,field,id)); }
    }

    private final Map<String,Object> save;
    private final Map<String,String> rows, proofs;
    private final Map<String,DebrisFieldTerrainPlugin> pins;
    private final String campaign, branch;

    @SuppressWarnings("unchecked")
    DebrisHostJournal(Map<String,Object> save, String campaign, String branch) {
        this.save = save;
        this.campaign = CareerBoard.word(campaign,200);
        this.branch = CareerBoard.word(branch,200);
        rows = CareerBoard.table(save,"debrisOperations");
        proofs = CareerBoard.table(save,"debrisNativeResults");
        pins = (Map<String,DebrisFieldTerrainPlugin>)save.computeIfAbsent("coop.career.debrisJournalPins.v1",
                ignored -> new LinkedHashMap<>());
    }

    private static String digest(String text) { return CoopChecksum.sha256Text(text); }
    private static void require(boolean valid, String message) {
        if (!valid) throw new IllegalStateException(message);
    }
    private void checkScope(Ticket ticket) {
        require(campaign.equals(ticket.campaign) && branch.equals(ticket.branch),"B16 campaign/branch mismatch");
    }
    private Map<String,Object> read(Ticket ticket) {
        checkScope(ticket);
        var row = checked(Objects.requireNonNull(rows.get(ticket.id),"missing B16 operation"));
        require(ticket.binding().equals(row.get("ticket")),"B16 request conflict");
        return row;
    }
    private static String encoded(Map<String,Object> row) {
        return json(Map.of("hash",digest(json(row)),"data",row));
    }
    private void store(Ticket ticket,Map<String,Object> row) {
        storeRaw(ticket,encoded(row));
    }
    private void storeRaw(Ticket ticket,String raw) {
        // A terminal row releases the only live terrain pin. A write intent
        // authorizes a subsequent physical change. Neither may be inferred from put().
        rows.put(ticket.id,raw);
        require(raw.equals(rows.get(ticket.id)),"B16 journal readback failed");
    }
    private CoopGuestSnapshot archive(Ticket ticket) {
        var image = DebrisLocalVisit.image(save,ticket);
        require(image != null && ticket.campaign.equals(image.getCampaignId())
                && ticket.owner.equals(image.getPlayerId()),"B16 missing H fleet archive");
        return image;
    }
    private static boolean verifiedField(Ticket ticket, DebrisFieldTerrainPlugin field) {
        var entity = field.getEntity();
        if (entity == null || !entity.isAlive() || !ticket.field.equals(CoopWorldIdentityRegistry.entityKey(entity)))
            return false;
        var location = entity.getContainingLocation();
        if (location == null || !ticket.location.equals(CoopWorldIdentityRegistry.locationKey(location))) return false;
        var matches = location.getTerrainCopy().stream().filter(t -> t.isAlive()
                && ticket.field.equals(CoopWorldIdentityRegistry.entityKey(t))).toList();
        return matches.size() == 1 && matches.get(0).getPlugin() == field;
    }
    private DebrisFieldTerrainPlugin original(Ticket ticket,Map<String,Object> row) {
        var field = pins.get(ticket.id);
        require(field != null && verifiedField(ticket,field)
                && Float.toHexString(field.getParams().baseDensity).equals(row.get("base")),"B16 field identity conflict");
        return field;
    }

    private Ticket parentTicket(Map<String,Object> row,Ticket child,String id) {
        var t = new Ticket(campaign,branch,(String)row.get("owner"),child.location,child.field,id);
        require(t.binding().equals(row.get("ticket")),"B16 parent out of scope");
        return t;
    }

    /** Register all inputs before the isolated native calculation. No debit can run in this phase. */
    void reserve(Ticket ticket, CampaignFleetAPI actor, DebrisFieldTerrainPlugin field) {
        reserve(ticket,actor,field,false,null,null);
    }

    // Local registrar only. No network command may call this or mint an operation.
    void registerRemote(Ticket ticket, CampaignFleetAPI actor, DebrisFieldTerrainPlugin field) {
        require(!DebrisNativeSource.signature(field).isEmpty(),"unsupported B16 terrain");
        reserve(ticket,actor,field,true,null,null);
    }

    void offerVisit(Ticket ticket, CampaignFleetAPI actor, DebrisFieldTerrainPlugin field) {
        var input=checked(CareerBoard.table(save,DebrisFirstVisit.TABLE).get(ticket.owner));
        require(ticket.binding().equals(input.get("ticket")) && "REGISTERED".equals(input.get("state"))
                && ticket.owner.equals(input.get("owner")) && ticket.id.equals(input.get("id"))
                && !rows.containsKey(ticket.id),"B16 first registration conflict");
        reserve(ticket,actor,field,true,input,null);
    }

    // A late fixed extra belongs to neither the parent roll nor its manifest.
    // A posted parent has a different image than the earlier empty-slot
    // witness. Link both fingerprints through the same sealed operation.
    // A read-only backup may prove that link, never retire A's pending order.
    private boolean originalEmptySlot(Ticket parent,Map<String,Object> row) {
        var saved=archive(parent);
        String current=fingerprint(saved);
        if(current.equals(row.get("emptyAfterDebit")))return true;
        String primary=evidence(parent,row);
        String backup=save.get("coop.career.debrisResultCopies.v1") instanceof Map<?,?> copies
                && copies.get(parent.id) instanceof String raw?raw:null;
        if(primary!=null && backup!=null && !primary.equals(backup))return false;
        var receipt=verify(parent,row,primary==null?backup:primary);
        return row.get("emptyAfterDebit").equals(receipt.get("charged"))
                && current.equals(receipt.get("posted"))
                && receipt.get("batch") instanceof String batch
                && CoopGuestFleetImage.portableSalvage(saved).get("batches") instanceof Map<?,?> batches
                && batch.equals(batches.get(parent.id));
    }

    private void reserve(Ticket ticket,CampaignFleetAPI actor,DebrisFieldTerrainPlugin field,boolean remote,
                         Map<String,Object> visit,CoopGuestSnapshot local) {
        checkScope(ticket);
        if (rows.containsKey(ticket.id)) { read(ticket); return; }
        require(!CoopDebrisFence.busy(save,ticket.owner),"B16 inventory awaiting confirmation");
        require(!proofs.containsKey(ticket.id) && !pins.containsKey(ticket.id),"orphaned B16 result");
        require(!CareerBoard.table(save,"sharedDebris").containsKey(ticket.site()),"legacy B16 reservation");
        var savedBranch=save.putIfAbsent(DebrisHostRecovery.BRANCH,branch);
        require((savedBranch==null || savedBranch.equals(branch)) && branch.equals(save.get(DebrisHostRecovery.BRANCH)),
                "B16 branch mismatch");
        long version = 1;
        String parent = null;
        for (var entry : rows.entrySet()) {
            var other = checked(entry.getValue());
            boolean same = ticket.site().equals(other.get("site"));
            if (same) version = Math.addExact(version,1);
            if ("ABORTED".equals(other.get("state"))) continue;
            if (same) {
                // Only a pinned parent with a separately recorded, empty native extra slot after
                // posting its debit qualifies. Loss of the parent's roll cannot release its share.
                require(parent == null && !other.containsKey("parent") && "RECONCILING".equals(other.get("state"))
                        && "SEALED".equals(other.get("native")) && field == pins.get(entry.getKey())
                        && "".equals(other.get("extra")) && "SHARED".equals(other.get("terrainSource"))
                        && !ticket.owner.equals(other.get("owner")) && other.get("emptyAfterDebit") instanceof String
                        && originalEmptySlot(parentTicket(other,ticket,entry.getKey()),other)
                        && other.get("start").equals(SharedDebrisSalvage.cursor(field,false).wire())
                        && Float.toHexString(field.getParams().baseDensity).equals(other.get("base")),"reserved B16 batch");
                parent = entry.getKey();
            }
            require(!ticket.owner.equals(other.get("owner")) || "COMMITTED".equals(other.get("state")),
                    "B16 inventory busy");
        }
        require(verifiedField(ticket,field) && SharedDebrisSalvage.eligible(actor,field),"invalid B16 visit");
        Cursor start = SharedDebrisSalvage.cursor(field,false);
        require(!start.scavenged() && start.density() > 0 && field.getEntity().getMemoryWithoutUpdate()
                .contains(MemFlags.SALVAGE_SEED),"missing B16 starting cursor");
        var source = local==null?archive(ticket):local;
        var stock = CoopDebrisArchive.materials(source);
        var view=visit==null ? actor : DebrisFleetBinding.forRoll(ticket.owner,actor,source,(String)visit.get("effects"));
        require(stock.equals(NativeDebrisRoll.held(view)),"B16 inventory mismatch");
        var row = new LinkedHashMap<String,Object>();
        row.put("ticket",ticket.binding());
        row.put("owner",ticket.owner);
        row.put("site",ticket.site());
        row.put("branchPinned",branch);
        row.put("reservation",version);
        row.put("batch",digest(json(List.of(ticket.site(),start.wire()))));
        String extra = DebrisExtraStock.capture(field,ticket);
        row.put("extra",extra);
        if (parent != null) {
            require(!extra.isEmpty() && DebrisExtraStock.ordinary(field,actor),"B16 no independent remainder");
            row.put("parent",parent);
            row.put("parentSeal",checked(rows.get(parent)).get("seal"));
            row.put("batch",digest(json(List.of(ticket.site(),start.wire(),parent,extra))));
        }
        row.put("start",start.wire());
        row.put("base",Float.toHexString(field.getParams().baseDensity));
        row.put("terrainDrops",DebrisNativeSource.signature(field));
        row.put("inventory",stock.wire());
        row.put("before",fingerprint(source));
        row.put("revision",UUID.randomUUID().toString());
        row.put("source","H:debrisNativeResults/"+ticket.id);
        row.put("native","NOT_STARTED");
        row.put("state","PREPARED");
        if (visit!=null) {
            for (String key:List.of("start","site","base","inventory","terrainDrops","before"))
                require(row.get(key).equals(visit.get(key)),"B16 visit changed");
            require(digest(json(extra)).equals(visit.get("extraHash")),"B16 extra changed");
            row.put("visitEffects",visit.get("effects"));
            row.put("visitDigest",visit.get("request"));
        }
        if (remote) {
            row.put("paired","OFFERED");
            row.put("returnBasis",CoopDebrisReturn.basis(source));
            row.put("challenge",CoopDebrisCargo.challenge(source,ticket.binding(),(String)row.get("revision")));
        }
        if (local!=null) {
            require(!remote && visit==null && !row.get("terrainDrops").equals("")
                    && (extra.isEmpty() || DebrisExtraStock.ordinary(field,actor)),"unsupported host salvage");
            row.put("paired","HOST");
            row.put("visitDigest",digest(json(List.of(ticket.binding(),fingerprint(source)))));
            require(!save.containsKey(DebrisLocalVisit.ACTIVE),"B16 existing host reservation");
        } else require(CoopGuestSnapshotStore.freezeDebris(save,source),"B16 unpublished owner image");
        var previous=save.get(DebrisLocalVisit.IMAGE);
        try {
            pins.put(ticket.id,field);
            require(pins.get(ticket.id)==field,"B16 terrain pin readback failed");
            if (local!=null) {
                DebrisLocalVisit.stage(save,ticket,source);
                require(save.get(DebrisLocalVisit.IMAGE)==source && ticket.binding().equals(save.get(DebrisLocalVisit.ACTIVE)),
                        "B16 host reservation readback failed");
            }
            store(ticket,row);
        } catch (RuntimeException | LinkageError interrupted) {
            // No row, no native call and no debit. Release only this call's
            // provisional references. A write-then-throw retains the original.
            if (!rows.containsKey(ticket.id)) {
                pins.remove(ticket.id,field);
                if (local!=null) {
                    save.remove(DebrisLocalVisit.ACTIVE,ticket.binding());
                    if (save.get(DebrisLocalVisit.IMAGE)==source) {
                        if (previous==null) save.remove(DebrisLocalVisit.IMAGE);
                        else save.put(DebrisLocalVisit.IMAGE,previous);
                    }
                }
            }
            throw interrupted;
        }
    }

    // H uses the same exclusive site and sealed roll, but never takes a guest archive slot.
    void startLocal(Ticket t,SectorAPI sector,DebrisFieldTerrainPlugin field,CoopGuestSnapshot image) {
        var fleet=sector.getPlayerFleet();
        require(save==sector.getPersistentData() && sector==com.fs.starfarer.api.Global.getSector()
                && t.owner.equals(save.get(coop.seed.CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID))
                && t.owner.equals(image.getPlayerId()) && campaign.equals(image.getCampaignId())
                && image.getSeedString().equals(save.get(coop.seed.CoopSeedSync.PERSISTENT_SEED_STRING))
                && !rows.containsKey(t.id) && !CoopDebrisCargo.localHold(save),"invalid host image");
        reserve(t,fleet,field,false,null,image);
        var row=read(t);
        CoopDebrisCargo.hold(sector,image,t.binding(),(String)row.get("revision"));
        calculate(t,fleet,DebrisNativeSource.target(field),true);
    }

    Step finishLocal(Ticket t,SectorAPI sector) {
        var row=read(t);
        require("HOST".equals(row.get("paired")) && save==sector.getPersistentData()
                && t.owner.equals(save.get(coop.seed.CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID))
                && sector==com.fs.starfarer.api.Global.getSector(),"foreign host");
        Step step=inspect(t);
        if (step==Step.BEFORE) step=cancel(t);
        if (step==Step.ABORTED && !CoopDebrisCargo.localHold(save)) return step;
        for (int n=0;n<3 && (step==Step.SEALED || step==Step.DEBIT || step==Step.MANIFEST);n++)
            step=advance(t);
        if (step!=Step.COMMITTED && step!=Step.ABORTED) return Step.RECONCILING;
        return syncGuest(t,sector,t.owner)?step:Step.RECONCILING;
    }

    /** Offline two-endpoint adapter. Never admit an unauthenticated guest or trust a guest result. */
    void holdGuest(Ticket ticket,SectorAPI guest,String actor) {
        var row = read(ticket);
        var source = archive(ticket);
        require(ticket.owner.equals(actor) && "PREPARED".equals(row.get("state"))
                && "NOT_STARTED".equals(row.get("native")) && fingerprint(source).equals(row.get("before")),
                "B16 reservation no longer current");
        var baseline = CoopDebrisReturn.basis(source);
        CoopDebrisCargo.hold(guest,source,ticket.binding(),(String)row.get("revision"));
        row.put("paired","GUEST");
        row.put("returnBasis",baseline);
        row.put("challenge",CoopDebrisCargo.challenge(source,ticket.binding(),(String)row.get("revision")));
        store(ticket,row);
    }

    boolean syncGuest(Ticket ticket,SectorAPI guest,String actor) {
        if (!ticket.owner.equals(actor) || !CoopDebrisCargo.localHold(guest.getPersistentData())) return false;
        var step = inspect(ticket);
        var row = read(ticket);
        var image = archive(ticket);
        if (step == Step.ABORTED && fingerprint(image).equals(row.get("before"))) {
            CoopDebrisCargo.abort(guest,image,ticket.binding());
            return true;
        }
        if (step != Step.COMMITTED) return false;
        var proof = verify(ticket,row,evidence(ticket,row));
        if (!fingerprint(image).equals(proof.get("posted"))) return false;
        CoopDebrisCargo.install(guest,image,row,
                ticket.id,(String)proof.get("batch"),Materials.read(proof.get("debit")));
        return true;
    }

    /** Supplied by the H-side transport adapter, never read from an operation or a guest cache. */
    record Link(CoopPeerSessionRegistry peers,String actor,String session,String lease,BooleanSupplier proven) {
        static Link from(CoopSessionState state,CoopNetService transport,String sender,long generation) {
            var peers = state.peerRegistry();
            String session = state.sessionId();
            return new Link(peers,sender,session,peers.peerSessionId(sender),
                    () -> transport.role() == CoopConnectionRole.HOST && state.lobbyReleased()
                            && state.handshakeValidated() && session.equals(state.sessionId())
                            && transport.isCurrentInboundConnection(generation,sender)
                            && transport.isPeerConnectionProven(generation,sender));
        }

        boolean current(Ticket ticket,String seed) {
            if (!ticket.owner.equals(actor) || session == null || session.isBlank() || lease == null || lease.isBlank())
                return false;
            var peer = peers.find(actor).orElse(null);
            return peer != null && peer.status() == CoopPeerSessionRegistry.Status.CONNECTED
                    && peer.handshakeValidated() && peer.seedLocked() && seed.equals(peer.seedString())
                    && session.equals(peer.sessionId()) && lease.equals(peer.peerSessionId()) && proven.getAsBoolean();
        }
    }

    enum ReturnStatus { UNPROVEN, NO_HOLD, MISSING_RESULT, WAIT_UPLOAD, CONFLICT, RESTORED }

    /** Rejoin after another device confirmed this exact batch. Cannot start a roll or acknowledge H. */
    ReturnStatus returnGuest(Ticket ticket,SectorAPI guest,Link link) {
        if (!ticket.owner.equals(link.actor())) return ReturnStatus.UNPROVEN;
        if (!CoopDebrisCargo.localHold(guest.getPersistentData())) return ReturnStatus.NO_HOLD;
        try {
            var image = archive(ticket);
            if (!link.current(ticket,image.getSeedString())) return ReturnStatus.UNPROVEN;
            var row = read(ticket);
            if (!"GUEST".equals(row.get("paired")) || inspect(ticket) != Step.COMMITTED
                    || !row.containsKey("returnBasis")) return ReturnStatus.MISSING_RESULT;
            var proof = verify(ticket,row,evidence(ticket,row));
            if (!CoopDebrisFence.confirmedImage(save,image)) return ReturnStatus.WAIT_UPLOAD;
            var expected = fingerprint(image);
            CoopDebrisReturn.resume(guest,image,row,proof,ticket.id,() -> link.current(ticket,image.getSeedString())
                    && expected.equals(fingerprint(image)) && CoopDebrisFence.confirmedImage(save,image));
            return ReturnStatus.RESTORED;
        } catch (RuntimeException | LinkageError unavailable) {
            return ReturnStatus.CONFLICT;
        }
    }

    /** Seal the exact random outcome and both future archive identities before exposing any debit. */
    void calculate(Ticket ticket, CampaignFleetAPI actor, SectorEntityToken target) {
        calculate(ticket,actor,target,false);
    }

    boolean confirmOffer(Ticket ticket, String receipt, BooleanSupplier current) {
        var row=read(ticket);
        if (!"OFFERED".equals(row.get("paired")) || !row.containsKey("returnBasis")
                || !"NOT_STARTED".equals(row.get("native")) || inspect(ticket)!=Step.BEFORE
                || !digest(json(List.of("B16/pair-1",receipt))).equals(row.get("challenge"))
                || !CoopDebrisCargo.challenge(archive(ticket),ticket.binding(),(String)row.get("revision"))
                        .equals(row.get("challenge")) || !current.getAsBoolean()) return false;
        row.put("paired","GUEST");
        store(ticket,row);
        return true;
    }

    boolean beginRegistered(Ticket ticket,CampaignFleetAPI actor,BooleanSupplier current) {
        var row=read(ticket);
        if (!"GUEST".equals(row.get("paired")) || inspect(ticket)!=Step.BEFORE
                || !"NOT_STARTED".equals(row.get("native")) || !row.containsKey("returnBasis")) return false;
        var field=original(ticket,row);
        String source=DebrisNativeSource.signature(field);
        if (!current.getAsBoolean()) return false;
        // A changed mirror can invalidate a valid offer *after* the owner has
        // put a hold on the fleet. Return the authenticated zero-debit receipt
        // instead of stranding that hold. Never catch a calculation here.
        if (row.containsKey("visitEffects")) {
            try {
                require(!source.isEmpty() && source.equals(row.get("terrainDrops"))
                        && SharedDebrisSalvage.eligible(actor,field)
                        && row.get("extra").equals(DebrisExtraStock.capture(field,ticket)),"B16 stale offer");
                DebrisFleetBinding.forRoll(ticket.owner,actor,archive(ticket),(String)row.get("visitEffects"));
            } catch (RuntimeException | LinkageError invalid) {
                return current.getAsBoolean() && cancel(ticket)==Step.ABORTED;
            }
        }
        if (source.isEmpty() || !source.equals(row.get("terrainDrops")) || !current.getAsBoolean()) return false;
        calculate(ticket,actor,DebrisNativeSource.target(field),true);
        return inspect(ticket)==Step.SEALED;
    }

    private void calculate(Ticket ticket, CampaignFleetAPI actor, SectorEntityToken target,boolean terrain) {
        var row = read(ticket);
        if (!"NOT_STARTED".equals(row.get("native")) || !"PREPARED".equals(row.get("state"))) return;
        var field = original(ticket,row);
        var start = Cursor.read((String)row.get("start"));
        var before = archive(ticket);
        require(start.equals(SharedDebrisSalvage.cursor(field,false)) && SharedDebrisSalvage.eligible(actor,field)
                && fingerprint(before).equals(row.get("before")),"B16 inputs changed");
        var extra = (String)row.get("extra");
        var view=row.containsKey("visitEffects") ?
                DebrisFleetBinding.forRoll(ticket.owner,actor,before,(String)row.get("visitEffects")) : actor;
        boolean separate = row.containsKey("parent");
        boolean sharedMemory = terrain || target != null && target.getMemoryWithoutUpdate() == field.getEntity().getMemoryWithoutUpdate();
        require(extra != null && extra.equals(DebrisExtraStock.capture(field,ticket))
                && (!separate || DebrisExtraStock.ordinary(field,actor))
                && (extra.isEmpty() || sharedMemory) && Materials.read(row.get("inventory")).equals(NativeDebrisRoll.held(view)),
                "B16 extra or materials changed");
        if (sharedMemory) row.put("terrainSource","SHARED");
        row.put("native","CALCULATING_DETACHED");
        store(ticket,row);
        var output = separate ? DebrisExtraStock.fixed(extra,start) : new NativeDebrisRoll().compute(view,target,field,start,Materials.read(row.get("inventory")),
                ticket.owner,ticket.site(),ticket.id,terrain);
        require(!terrain || DebrisNativeSource.signature(field).equals(row.get("terrainDrops")),"B16 terrain changed");
        require(extra.equals(DebrisExtraStock.capture(field,ticket)),"B16 extra changed during calculation");
        var charged = CoopDebrisArchive.debit(before,output.charged(),(String)row.get("revision"));
        var posted = CoopDebrisArchive.manifest(charged,ticket.id,output.batch());
        var result = json(Map.of("ticket",ticket.binding(),"input",digest(json(row)),
                "requested",output.requested().wire(),"debit",output.charged().wire(),"end",output.after().wire(),
                "batch",output.batch(),"charged",fingerprint(charged),"posted",fingerprint(posted)));
        require(read(ticket).equals(row) && fingerprint(archive(ticket)).equals(row.get("before")),
                "B16 reservation changed during calculation");
        // One atomic row first. A save or exception between moving the proof and dropping this
        // copy cannot leave an orphan result or force the RNG to run again.
        row.put("inline",result);
        row.put("seal",digest(result));
        row.put("native","SEALED");
        row.put("state","RECONCILING");
        store(ticket,row);
        traceReadback(ticket,Step.SEALED,row,coop.net.CoopJson.parseObject(result));
        finishSeal(ticket,row);
    }

    private void finishSeal(Ticket ticket,Map<String,Object> row) {
        if (!(row.get("inline") instanceof String inline)) return;
        verify(ticket,row,inline);
        DebrisEvidence.retain(save,ticket.id,inline);
        String prior = proofs.putIfAbsent(ticket.id,inline);
        require((prior == null || prior.equals(inline)) && inline.equals(proofs.get(ticket.id)),
                "B16 result conflict or missing readback");
        row.remove("inline");
        store(ticket,row);
    }

    private String evidence(Ticket ticket, Map<String,Object> row) {
        String raw = proofs.get(ticket.id);
        if (row.get("inline") instanceof String copy) {
            require(raw == null || raw.equals(copy),"B16 duplicate native result conflict");
            return copy;
        }
        return raw;
    }

    private Map<String,Object> verify(Ticket ticket,Map<String,Object> row,String raw) {
        return DebrisEvidence.verified(ticket.binding(),row,raw);
    }

    /** Accept only byte-identical evidence from an H backup. No amount, owner or cursor overrides. */
    boolean restoreEvidence(Ticket ticket,String hostCopy) {
        var row = read(ticket);
        try { verify(ticket,row,hostCopy); }
        catch (RuntimeException mismatch) { return false; }
        return DebrisEvidence.replace(save,ticket.id,hostCopy);
    }

    /** A read-only diagnosis. Match the whole versioned archive, never a balance or a guest ACK. */
    Step inspect(Ticket ticket) {
        try {
            var row = read(ticket);
            if ("ABORTED".equals(row.get("state"))) return Step.ABORTED;
            if ("COMMITTED".equals(row.get("state"))) {
                var result = verify(ticket,row,evidence(ticket,row));
                var salvage = CoopGuestFleetImage.portableSalvage(archive(ticket));
                require(result.get("batch").equals(map(salvage.get("batches")).get(ticket.id)),
                        "B16 committed manifest missing");
                return Step.COMMITTED;
            }
            var field = original(ticket,row);
            var cursor = SharedDebrisSalvage.cursor(field,false).wire();
            var current = fingerprint(archive(ticket));
            if ("PREPARED".equals(row.get("state")) && !proofs.containsKey(ticket.id)
                    && Set.of("NOT_STARTED","CALCULATING_DETACHED").contains(row.get("native"))
                    && !row.containsKey("seal") && !row.containsKey("inline")
                    && !row.containsKey("taken") && !row.containsKey("writingField") && !row.containsKey("emptyAfterDebit")
                    && !CareerBoard.table(save,"debrisResultCopies").containsKey(ticket.id)
                    && current.equals(row.get("before")) && (row.containsKey("parent") || cursor.equals(row.get("start"))))
                return Step.BEFORE;
            // A stale uncharged offer can still be cancelled above. Once a
            // result is sealed, no unrelated special may be consumed by it.
            if (SharedDebrisSalvage.hasSpecial(field)) return Step.RECONCILING;
            var result = verify(ticket,row,evidence(ticket,row));
            if (row.containsKey("parent")) {
                // The parent's cursor can finish first. This order has no authority over it.
                var parent=checked(rows.get((String)row.get("parent")));
                parentTicket(parent,ticket,(String)row.get("parent"));
                if (!parent.get("seal").equals(row.get("parentSeal"))) return Step.RECONCILING;
                if (current.equals(result.get("posted"))) return Step.MANIFEST;
                if (current.equals(result.get("charged"))) return Step.DEBIT;
                if (current.equals(row.get("before"))) return Step.SEALED;
                return Step.RECONCILING;
            }
            if (current.equals(result.get("posted"))) {
                if (cursor.equals(row.get("start")) || cursor.equals(result.get("end"))) return Step.MANIFEST;
                // The exact pinned field, committed fleet image and field-write intent must all
                // match before continuing a partial density -> scavenged -> seed update.
                if ("STARTED".equals(row.get("writingField"))) {
                    var partial = Cursor.read(cursor);
                    if (partial.density() == Cursor.read((String)result.get("end")).density()
                            && partial.seed() == Cursor.read((String)row.get("start")).seed()) return Step.MANIFEST;
                }
                return Step.RECONCILING;
            }
            if (!cursor.equals(row.get("start"))) return Step.RECONCILING;
            if (current.equals(result.get("charged"))) return Step.DEBIT;
            if (cursor.equals(row.get("start")) && current.equals(row.get("before"))) return Step.SEALED;
        } catch (RuntimeException | LinkageError unavailable) {
            return Step.RECONCILING;
        }
        return Step.RECONCILING;
    }

    Step cancel(Ticket ticket) {
        var step = inspect(ticket);
        if (step != Step.BEFORE) return step;
        var row = read(ticket);
        var field=original(ticket,row);
        var copies=CareerBoard.table(save,"debrisResultCopies");
        require("PREPARED".equals(row.get("state")),"B16 cancellation state changed");
        verifyCancellation(ticket,field,copies);
        row.put("state","ABORTED");
        String expected=encoded(row);
        try {
            storeRaw(ticket,expected);
        } catch(RuntimeException|LinkageError interrupted){
            // A persistent map may have completed the write before throwing.
            // Preserve the first failure even if its independent readback fails.
            try { releaseCancelled(ticket,field,copies,expected); }
            catch(RuntimeException|LinkageError cleanup){
                if(cleanup!=interrupted)interrupted.addSuppressed(cleanup);
            }
            throw interrupted;
        }
        releaseCancelled(ticket,field,copies,expected);
        return Step.ABORTED;
    }

    private void verifyCancellation(Ticket ticket,DebrisFieldTerrainPlugin field,Map<String,String> copies) {
        require(!proofs.containsKey(ticket.id) && !copies.containsKey(ticket.id)
                && pins.get(ticket.id)==field
                && save.get("coop.career.debrisOperations.v1")==rows
                && save.get("coop.career.debrisNativeResults.v1")==proofs
                && save.get("coop.career.debrisResultCopies.v1")==copies
                && save.get("coop.career.debrisJournalPins.v1")==pins,"B16 cancellation identity changed");
    }

    private void releaseCancelled(Ticket ticket,DebrisFieldTerrainPlugin field,Map<String,String> copies,String expected){
        require(expected.equals(rows.get(ticket.id)),"B16 cancellation not confirmed");
        verifyCancellation(ticket,field,copies);
        require(pins.remove(ticket.id,field) && !pins.containsKey(ticket.id)
                && save.get("coop.career.debrisJournalPins.v1")==pins,"B16 cancellation pin removal unconfirmed");
    }

    /** Diagnostic only. A trace can never stand in for a missing seal or a device receipt. */
    private void traceReadback(Ticket ticket,Step stage,Map<String,Object> row,Map<String,Object> result) {
        try {
            var observed=archive(ticket);
            var amounts=CoopDebrisArchive.materials(observed);
            var table=CoopGuestFleetImage.portableSalvage(observed).get("batches");
            var batch=table instanceof Map<?,?> records?records.get(ticket.id):null;
            String manifest=batch==null?"ABSENT":result.get("batch").equals(batch)?"MATCH":"CONFLICT";
            coop.util.CoopLog.info(getClass(),"Coop B16 readback op="+ticket.id+" step="+stage
                    +" site="+ticket.site()+" owner="+digest(ticket.owner)+" seal="+row.get("seal")
                    +" image="+fingerprint(observed)+" crew="+amounts.crew()+" machinery="+amounts.machinery()
                    +" debit="+json(result.get("debit"))+" manifest="+manifest);
        } catch(RuntimeException|LinkageError unavailable) {
            coop.util.CoopLog.warn(getClass(),"B16 readback unavailable op="+ticket.id+" step="+stage,unavailable);
        }
    }

    private void publish(Ticket ticket, String from, CoopGuestSnapshot next, String to) {
        require(to.equals(fingerprint(next)) && from.equals(fingerprint(archive(ticket))),"B16 compare failed");
        if ("HOST".equals(read(ticket).get("paired"))) DebrisLocalVisit.replace(save,ticket,from,next);
        else require(CoopGuestSnapshotStore.postDebris(save,ticket.id,ticket.binding(),from,next,false),
                "B16 archive write failed");
        require(to.equals(fingerprint(archive(ticket))),"B16 missing published image");
    }

    /** One business effect per transition. A fault after a put is resolved by inspect. */
    Step advance(Ticket ticket) {
        var step = inspect(ticket);
        if (step != Step.SEALED && step != Step.DEBIT && step != Step.MANIFEST) return step;
        var row = read(ticket);
        var result = verify(ticket,row,evidence(ticket,row));
        finishSeal(ticket,row);
        var charged = (String)result.get("charged");
        var posted = (String)result.get("posted");
        if (step == Step.SEALED) {
            var next = CoopDebrisArchive.debit(archive(ticket),Materials.read(result.get("debit")),
                    (String)row.get("revision"));
            if (row.get("extra") instanceof String extra && !extra.isEmpty()) {
                var field=original(ticket,row);
                String seal=(String)row.get("seal");
                if (!row.containsKey("taken")) {
                    DebrisExtraStock.bind(save,field,ticket,extra,seal);
                    row.put("taken","BOUND");
                    store(ticket,row);
                }
                if ("BOUND".equals(row.get("taken"))) {
                    DebrisExtraStock.takeBound(save,field,ticket,extra,seal);
                    row.put("taken","DONE");
                    store(ticket,row);
                }
                require("DONE".equals(row.get("taken")),"B16 unverified stock stage");
                DebrisExtraStock.finish(save,field,ticket,seal);
            }
            publish(ticket,(String)row.get("before"),next,charged);
            traceReadback(ticket,Step.DEBIT,row,result);
            if (!row.containsKey("parent") && "SHARED".equals(row.get("terrainSource"))
                    && DebrisExtraStock.capture(original(ticket,row),ticket).isEmpty()) {
                row.put("emptyAfterDebit",charged);
                store(ticket,row);
            }
        } else if (step == Step.DEBIT) {
            var next = CoopDebrisArchive.manifest(archive(ticket),ticket.id,(String)result.get("batch"));
            publish(ticket,charged,next,posted);
            traceReadback(ticket,Step.MANIFEST,row,result);
        } else {
            var field = original(ticket,row);
            var after = Cursor.read((String)result.get("end"));
            row.put("writingField","STARTED");
            store(ticket,row);
            if (!row.containsKey("parent")) SharedDebrisSalvage.applyCursor(field,after,true);
            require((row.containsKey("parent") || after.equals(SharedDebrisSalvage.cursor(field,false)))
                    && posted.equals(fingerprint(archive(ticket))),
                    "B16 field readback failed");
            require("HOST".equals(row.get("paired")) ||
                    CoopGuestSnapshotStore.postDebris(save,ticket.id,ticket.binding(),posted,archive(ticket),true),
                    "B16 failed to publish final recovery slots");
            row.put("state","COMMITTED");
            store(ticket,row);
            pins.remove(ticket.id);
            traceReadback(ticket,Step.COMMITTED,row,result);
        }
        return inspect(ticket);
    }
}
