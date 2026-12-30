package coop.career;

import coop.net.CoopJson;
import coop.save.CoopDebrisArchive;
import coop.save.CoopDebrisFence;
import coop.save.CoopGuestSnapshot;
import coop.seed.CoopSeedSync;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.handshake.CoopChecksum.sha256Text;

/** Read-only binding between the original guest reservation and H's current save generation.
 * No missing proof is repaired here. A second unresolved order is ambiguous even for one owner. */
public final class DebrisSaveProof {
    private DebrisSaveProof() {}
    private static Object entry(Map<String,Object> save,String name,String key) {
        return save.get(name) instanceof Map<?,?> map ? map.get(key) : null;
    }
    public static boolean matches(Map<String,Object> save,CoopGuestSnapshot archive,String receipt) {
        if (save==null || archive==null || receipt==null || !receipt.matches("[a-f0-9]{64}")
                || !(save.get("coop.career.debrisOperations.v1") instanceof Map<?,?> rows)) return false;
        try {
            String owner=archive.getPlayerId(), stamp=CoopDebrisArchive.fingerprint(archive);
            boolean matched=false;
            for (var e:rows.entrySet()) {
                var op=CoopDebrisFence.checked((String)e.getValue());
                if (!(op.get("owner") instanceof String who) || who.isBlank()) return false;
                if (!who.equals(owner) || "ABORTED".equals(op.get("state"))) continue;
                String id=(String)e.getKey();
                boolean done="COMMITTED".equals(op.get("state"));
                if (done && op.get("seal") instanceof String seal
                        && seal.equals(entry(save,"coop.guestSnapshots.debrisConfirmed.v1",id))) {
                    Object primary=entry(save,"coop.career.debrisNativeResults.v1",id);
                    if (!consistent(op,primary)) return false;
                    DebrisEvidence.verified((String)op.get("ticket"),op,(String)primary);
                    continue;
                }
                if (matched || !"GUEST".equals(op.get("paired")) || !op.containsKey("returnBasis")
                        || !sha256Text(json(List.of("B16/pair-1",receipt))).equals(op.get("challenge"))) return false;
                var parts=(List<?>)CoopJson.parse((String)op.get("ticket"));
                var ticket=new DebrisHostJournal.Ticket(archive.getCampaignId(),(String)save.get(DebrisHostRecovery.BRANCH),
                        owner,(String)parts.get(4),(String)parts.get(5),id);
                if (!ticket.binding().equals(op.get("ticket")) || !ticket.site().equals(op.get("site"))
                        || !ticket.branch().equals(op.get("branchPinned"))
                        || !ticket.campaign().equals(save.get(CoopSeedSync.PERSISTENT_CAMPAIGN_ID))
                        || !archive.getSeedString().equals(save.get(CoopSeedSync.PERSISTENT_SEED_STRING))) return false;
                Object result=entry(save,"coop.career.debrisNativeResults.v1",id);
                if ("PREPARED".equals(op.get("state"))) {
                    if (!Set.of("NOT_STARTED","CALCULATING_DETACHED").contains(op.get("native"))
                            || result!=null || op.containsKey("seal") || op.containsKey("inline")
                            || !stamp.equals(op.get("before")) || !coop.save.CoopDebrisCargo.challenge(
                              archive,ticket.binding(),(String)op.get("revision")).equals(op.get("challenge"))) return false;
                } else {
                    if ((!done && !"RECONCILING".equals(op.get("state"))) || !"SEALED".equals(op.get("native"))) return false;
                    if (op.containsKey("inline")) {
                        if (!consistent(op,result)) return false;
                        result=op.get("inline");
                    }
                    var proof=DebrisEvidence.verified(ticket.binding(),op,(String)result);
                    if (!stamp.equals(proof.get("posted")) &&
                            (done || !stamp.equals(op.get("before")) && !stamp.equals(proof.get("charged")))) return false;
                }
                matched=true;
            }
            return matched;
        } catch (RuntimeException invalid) { return false; }
    }
    static boolean consistent(Map<?,?> op,Object primary) {
        return primary==null || !op.containsKey("inline") || primary.equals(op.get("inline"));
    }
}
