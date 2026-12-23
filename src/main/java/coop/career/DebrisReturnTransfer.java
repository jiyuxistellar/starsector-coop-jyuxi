package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import coop.net.CoopJson;
import coop.save.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BooleanSupplier;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.save.CoopDebrisArchive.fingerprint;

/** Read-only, owner-bound export on the existing authenticated fleet archive channel. */
final class DebrisReturnTransfer {
    private static final String RELEASE = "DETACHED_NO_POST";
    static final String SLOT = DebrisEvidence.PREFIX+"local";
    static final CareerBoard.Choice RECOVER = new CareerBoard.Choice("RECOVER_DEBRIS","核对房主原单并恢复本人货舱");
    private DebrisReturnTransfer() {}
    record Offer(CoopGuestSnapshot snapshot,String registration,String proof,String imageHash) {
        Offer(CoopGuestSnapshot snapshot,String registration,String proof) {
            this(snapshot,registration,proof,fingerprint(snapshot));
        }
        boolean unchanged(Map<String,Object> save,String player,String id) {
            var pending = CoopGuestSnapshotStore.latest(player);
            return snapshot == CoopGuestSnapshotStore.lastComplete(save,player)
                    && (pending == null || pending == snapshot)
                    && save.get("coop.career.debrisOperations.v1") instanceof Map<?,?> ops
                    && registration.equals(ops.get(id))
                    && save.get("coop.career.debrisNativeResults.v1") instanceof Map<?,?> evidence
                    && !RELEASE.equals(proof) && proof.equals(evidence.get(id));
        }
        byte[] wire() {
            return json(Map.of("snapshot",snapshot.encodeBody(),"operation",registration,"proof",proof))
                    .getBytes(StandardCharsets.UTF_8);
        }
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("碎片场的操作、归属或凭据不一致");
    }

    private static Map<String,Object> validate(Offer offer,String campaign,String seed,String player,String id) {
        var op = CoopDebrisFence.checked(offer.registration());
        var ticket = (String)op.get("ticket");
        var binding = (List<?>)CoopJson.parse(ticket);
        var snap = offer.snapshot();
        require(binding.size()==7 && "B16/1".equals(binding.get(0)) && campaign.equals(binding.get(1))
                && player.equals(binding.get(3)) && id.equals(binding.get(6)) && UUID.fromString(id).toString().equals(id)
                && player.equals(op.get("owner")) && ("GUEST".equals(op.get("paired"))
                    || RELEASE.equals(offer.proof()) && "OFFERED".equals(op.get("paired"))
                    && "NOT_STARTED".equals(op.get("native")) && op.containsKey("challenge"))
                && player.equals(snap.getPlayerId()) && campaign.equals(snap.getCampaignId()) && seed.equals(snap.getSeedString()));
        if (RELEASE.equals(offer.proof())) {
            require("ABORTED".equals(op.get("state")) && !op.containsKey("seal") && !op.containsKey("inline")
                    && Set.of("NOT_STARTED","CALCULATING_DETACHED").contains(op.get("native"))
                    && op.get("before").equals(fingerprint(snap)) && op.containsKey("returnBasis"));
            return Map.of();
        }
        require("COMMITTED".equals(op.get("state")) && "SEALED".equals(op.get("native")));
        return DebrisEvidence.verified(ticket,op,offer.proof());
    }

    static Offer offer(Map<String,Object> data,String campaign,String seed,String player,String id) {
        try {
            if (!(data.get("coop.career.debrisOperations.v1") instanceof Map<?,?> ops)
                    || !(data.get("coop.career.debrisNativeResults.v1") instanceof Map<?,?> results)) return null;
            var snap = CoopGuestSnapshotStore.lastComplete(data,player);
            if (snap == null || !campaign.equals(data.get(coop.seed.CoopSeedSync.PERSISTENT_CAMPAIGN_ID))) return null;
            var registration=(String)ops.get(id);
            var op=CoopDebrisFence.checked(registration);
            boolean release="ABORTED".equals(op.get("state"));
            if (release && (results.containsKey(id) || data.get("coop.career.debrisResultCopies.v1") instanceof Map<?,?> copies
                    && copies.containsKey(id))) return null;
            if (op.containsKey("branchPinned")) {
                var key=(List<?>)CoopJson.parse((String)op.get("ticket"));
                if (!key.get(2).equals(op.get("branchPinned")) || !key.get(2).equals(data.get(DebrisHostRecovery.BRANCH))) return null;
            }
            var offer = new Offer(snap,registration,release?RELEASE:(String)results.get(id));
            var proof = validate(offer,campaign,seed,player,id);
            // A freshly posted, not-yet-acknowledged image may resume the original interrupted debit.
            // A descendant with claims requires H's distinct full-upload receipt.
            var live = CoopGuestSnapshotStore.latest(player);
            if (live != null && live != snap && !fingerprint(live).equals(fingerprint(snap))) return null;
            if (!CoopDebrisFence.accepts(data,snap) || !release && !offer.imageHash().equals(proof.get("posted"))
                    && !CoopDebrisFence.confirmedImage(data,snap)) return null;
            return offer;
        } catch (RuntimeException invalid) { return null; }
    }

    @FunctionalInterface
    interface RestorePair {
        void restore(SectorAPI sector,CoopGuestSnapshot posted,Map<String,Object> op,
                     CoopDebrisArchive.Materials debit,BooleanSupplier current);
    }
    static String apply(SectorAPI sector,String campaign,String seed,String owner,String id,byte[] wire,
                        BooleanSupplier active) {
        return apply(sector,campaign,seed,owner,id,wire,active,null);
    }
    static String apply(SectorAPI sector,String campaign,String seed,String owner,String id,byte[] wire,
                        BooleanSupplier active,RestorePair restorePair) {
        try {
            var raw = CoopJson.parseObject(new String(wire,StandardCharsets.UTF_8));
            var offer = new Offer(CoopGuestSnapshot.decodeBody((String)raw.get("snapshot")),
                    (String)raw.get("operation"),(String)raw.get("proof"));
            var proof = validate(offer,campaign,seed,owner,id);
            var op = CoopDebrisFence.checked(offer.registration());
            if (restorePair != null) {
                require(active.getAsBoolean() && !RELEASE.equals(offer.proof())
                        && offer.imageHash().equals(proof.get("posted")) && !CoopDebrisCargo.localHold(sector.getPersistentData()));
                restorePair.restore(sector,offer.snapshot(),op,CoopDebrisArchive.Materials.read(proof.get("debit")),active);
            }
            require(active.getAsBoolean() && CoopDebrisCargo.localHold(sector.getPersistentData()));
            if (RELEASE.equals(offer.proof())) {
                require(!CoopDebrisMarket.pending(sector.getPersistentData()) && active.getAsBoolean());
                CoopDebrisCargo.abort(sector,offer.snapshot(),(String)op.get("ticket"));
                return "原操作未扣料，已核对并解除预约。没有退款或发货。";
            }
            if (CoopDebrisMarket.pending(sector.getPersistentData())) {
                CoopDebrisReturn.resume(sector,offer.snapshot(),op,proof,id,active);
                return "打捞原单已核对。正在向房主核实原市场订单，确认前请保留本地存档。";
            }
            if (fingerprint(offer.snapshot()).equals(proof.get("posted"))) {
                CoopDebrisCargo.install(sector,offer.snapshot(),(String)op.get("ticket"),(String)op.get("before"),
                        id,(String)proof.get("batch"),CoopDebrisArchive.Materials.read(proof.get("debit")));
            } else CoopDebrisReturn.resume(sector,offer.snapshot(),op,proof,id,active);
            return "本人货舱已按房主原单核对，未领取的货物仍可逐项领取。";
        } catch (RuntimeException | LinkageError conflict) {
            coop.util.CoopLog.warn(DebrisReturnTransfer.class,"Coop B16 recovery held op="+id+" fromArchive="+(restorePair!=null),conflict);
            return "货舱、交易或凭据仍需核对。请保留原档，核对本人最近完整归档与房主原单。";
        }
    }
}
