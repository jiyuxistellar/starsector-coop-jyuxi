package coop.save;

import coop.handshake.CoopChecksum;
import coop.net.CoopJson;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.compat.CoopNexCommandLedger.map;
import static coop.save.CoopDebrisArchive.fingerprint;

/** Read the actual H operation table on the campaign thread. No parallel, expiring lock index. */
public final class CoopDebrisFence {
    private static final String OPERATIONS = "coop.career.debrisOperations.v1";
    private static final String RESULTS = "coop.career.debrisNativeResults.v1";
    static final String CONFIRMED = "coop.guestSnapshots.debrisConfirmed.v1";
    static final String UPLOADS = "coop.guestSnapshots.debrisUploads.v1";
    private enum State { FREE, BUSY, AWAITING, POSTED }

    private CoopDebrisFence() {}

    public static Map<String,Object> checked(String raw) {
        var entry = CoopJson.parseObject(raw);
        var data = map(entry.get("data"));
        if (!CoopChecksum.sha256Text(json(data)).equals(entry.get("hash")))
            throw new IllegalStateException("B16 damaged operation");
        return data;
    }

    private static State state(Map<String,Object> save,String owner,CoopGuestSnapshot candidate,Map<String,Object> ack) {
        if (save == null || !save.containsKey(OPERATIONS)) return State.FREE;
        if (!(save.get(OPERATIONS) instanceof Map<?,?> rows)) return State.BUSY;
        State state = State.FREE;
        try {
            var confirmed = map(save.getOrDefault(CONFIRMED,Map.of()));
            Map<String,Object> batches = null, image = null;
            List<String> path = null;
            for (var entry : rows.entrySet()) {
                var row = checked((String)entry.getValue());
                if (!(row.get("owner") instanceof String id) || id.isBlank()) return State.BUSY;
                if (!id.equals(owner)) continue;
                switch ((String)row.get("state")) {
                    case "ABORTED" -> { }
                    case "COMMITTED" -> {
                        String key = (String)entry.getKey();
                        var raw = (String)map(save.get(RESULTS)).get(key);
                        if (raw == null || !CoopChecksum.sha256Text(raw).equals(row.get("seal"))) return State.BUSY;
                        if (candidate != null) {
                            if (batches == null) {
                                image = CoopDebrisArchive.image(candidate);
                                batches = map(map(image.get("wreckSalvage")).get("batches"));
                                path = CoopAssetRevision.verified(image.get("cargoRevision"),image.get("cargo")).path();
                            }
                            var proof = CoopJson.parseObject(raw);
                            if (!row.get("ticket").equals(proof.get("ticket"))
                                    || !proof.get("batch").equals(batches.get(key))
                                    || !path.contains(row.get("revision"))) return State.BUSY;
                        }
                        if ("GUEST".equals(row.get("paired")) && !row.get("seal").equals(confirmed.get(key))) {
                            if (candidate != null && row.containsKey("returnBasis"))
                                CoopDebrisReturn.verifyFirstUpload(owner,key,row,CoopJson.parseObject(raw),image);
                            state = State.AWAITING;
                            if (ack != null) ack.put(key,row.get("seal"));
                        } else if (state == State.FREE) state = State.POSTED;
                    }
                    default -> { return State.BUSY; }
                }
            }
            return state;
        } catch (RuntimeException corrupt) {
            // An unreadable row cannot safely be attributed to any one owner.
            return State.BUSY;
        }
    }

    public static boolean busy(Map<String,Object> save,String owner) {
        var state = state(save,owner,null,null);
        return CoopDebrisCargo.held(save,owner) || state == State.BUSY || state == State.AWAITING;
    }

    /** Only the validated full guest upload can release a paired H checkout. Never an H save or replay. */
    static boolean confirmUpload(Map<String,Object> save,CoopGuestSnapshot snapshot) {
        return confirmCheckout(save,snapshot,snapshot);
    }

    // A verified checkout has an independent, exactly reversible market delta. Validate the
    // paired B16 portion against the source and acknowledge the actual complete upload only.
    static boolean confirmCheckout(Map<String,Object> save,CoopGuestSnapshot snapshot,CoopGuestSnapshot debris) {
        if (!save.containsKey(OPERATIONS)) return true;
        var ack = new LinkedHashMap<String,Object>();
        String player = snapshot.getPlayerId();
        var status = state(save,player,debris,ack);
        if (status != State.AWAITING && status != State.POSTED) return status==State.FREE;
        var uploads = new LinkedHashMap<>(map(save.getOrDefault(UPLOADS,Map.of())));
        uploads.put(player,fingerprint(snapshot));
        save.put(UPLOADS,uploads);
        if (save.get(UPLOADS)!=uploads) return false;
        if (!ack.isEmpty()) {
            var confirmed = new LinkedHashMap<>(map(save.getOrDefault(CONFIRMED,Map.of())));
            confirmed.putAll(ack);
            save.put(CONFIRMED,confirmed);
            if (save.get(CONFIRMED)!=confirmed) return false;
        }
        return true;
    }

    /** An ACK for an earlier batch, or a save-only replacement, does not attest to this image. */
    public static boolean confirmedImage(Map<String,Object> save,CoopGuestSnapshot snapshot) {
        String owner = snapshot.getPlayerId();
        var current = CoopGuestSnapshotStore.lastComplete(save,owner);
        var pending = CoopGuestSnapshotStore.latest(owner);
        String expected = fingerprint(snapshot);
        return current != null && state(save,owner,snapshot,null) == State.POSTED
                && expected.equals(map(save.getOrDefault(UPLOADS,Map.of())).get(owner))
                && expected.equals(fingerprint(current))
                && (pending == null || expected.equals(fingerprint(pending)));
    }

    public static boolean tracked(Map<String,Object> save,String owner) {
        return state(save,owner,null,null) != State.FREE;
    }

    /** Host-local journal never publishes a guest slot. Its private image is still subject
     * to all earlier cargo revisions and batch receipts. */
    public static boolean acceptsHost(Map<String,Object> save,CoopGuestSnapshot candidate) {
        String owner=candidate.getPlayerId();
        if (!owner.equals(save.get(coop.seed.CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID))
                || CoopDebrisCargo.localHold(save) || candidate.getFleetImage().isEmpty()) return false;
        var state=state(save,owner,candidate,null);
        if (state==State.FREE) return true;
        return state==State.POSTED && save.get("coop.career.debrisHostImage.v1") instanceof CoopGuestSnapshot prior
                && owner.equals(prior.getPlayerId()) && prior.getCampaignId().equals(candidate.getCampaignId())
                && prior.getSeedString().equals(candidate.getSeedString())
                && CoopGuestFleetImage.preservesAssetHistory(prior,candidate);
    }

    /** Once posted, even compatibility slots must carry the H lineage and all outstanding batches. */
    public static boolean accepts(Map<String,Object> save,CoopGuestSnapshot candidate) {
        var owner = candidate.getPlayerId();
        if (CoopDebrisCargo.held(save,owner)) return false;
        var state = state(save,owner,candidate,null);
        if (state == State.FREE) return true;
        if (state == State.BUSY || candidate.getFleetImage().isEmpty()) return false;
        var known = CoopGuestSnapshotStore.lastComplete(save,owner);
        return known != null && Objects.equals(known.getCampaignId(),candidate.getCampaignId())
                && Objects.equals(known.getSeedString(),candidate.getSeedString())
                && CoopGuestFleetImage.preservesAssetHistory(known,candidate);
    }

    /** Only the sealed, ordered transitions may bypass a pending reservation. */
    static boolean matches(Map<String,Object> save,String id,String ticket,String from,CoopGuestSnapshot next,
                           boolean promote) {
        var row = checked((String)map(save.get(OPERATIONS)).get(id));
        var proof = (String)map(save.get(RESULTS)).get(id);
        if (!"RECONCILING".equals(row.get("state")) || !"SEALED".equals(row.get("native"))
                || !next.getPlayerId().equals(row.get("owner")) || !ticket.equals(row.get("ticket"))
                || proof == null || !CoopChecksum.sha256Text(proof).equals(row.get("seal"))) return false;
        var result = CoopJson.parseObject(proof);
        var current = CoopGuestSnapshotStore.lastComplete(save,next.getPlayerId());
        if (!ticket.equals(result.get("ticket")) || current == null || !from.equals(fingerprint(current))) return false;
        String to = fingerprint(next);
        if (promote) return from.equals(to) && to.equals(result.get("posted")) && "STARTED".equals(row.get("writingField"));
        return (from.equals(row.get("before")) && to.equals(result.get("charged")))
                || (from.equals(result.get("charged")) && to.equals(result.get("posted")));
    }
}
