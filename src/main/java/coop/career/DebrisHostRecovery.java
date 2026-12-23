package coop.career;

import coop.net.CoopJson;
import coop.save.*;
import coop.seed.CoopSeedSync;
import java.util.*;
import java.util.function.BooleanSupplier;
import static coop.career.DebrisHostJournal.Step.*;

/**
 * Entry point for authenticated recovery. Only an H registration can supply the branch, field,
 * source and operation. No network caller can create, roll, repair or supply a missing proof.
 */
final class DebrisHostRecovery {
    static final String BRANCH="coop.career.debrisBranch.v1";
    private static final String OPS="coop.career.debrisOperations.v1";
    private DebrisHostRecovery() {}

    static void resume(Map<String,Object> save,String campaign,String seed,String owner,String id,
                       boolean original,BooleanSupplier current) {
        resume(save,campaign,seed,owner,id,original,current,false);
    }

    /** True only for a newly posted debit. No client data can select a journal phase. */
    static boolean resume(Map<String,Object> save,String campaign,String seed,String owner,String id,
                           boolean original,BooleanSupplier current,boolean yieldAfterDebit) {
        try {
            if (!(save.get(OPS) instanceof Map<?,?> ops) || !(ops.get(id) instanceof String raw)
                    || !campaign.equals(save.get(CoopSeedSync.PERSISTENT_CAMPAIGN_ID))
                    || !(save.get(BRANCH) instanceof String branch) || !current.getAsBoolean()) return false;
            var row=CoopDebrisFence.checked(raw);
            boolean offerOnly=original && "OFFERED".equals(row.get("paired")) && row.containsKey("challenge")
                    && "NOT_STARTED".equals(row.get("native")) && "PREPARED".equals(row.get("state"));
            if (!branch.equals(row.get("branchPinned")) || !owner.equals(row.get("owner"))
                    || !offerOnly && !"GUEST".equals(row.get("paired"))
                    || !row.containsKey("returnBasis") || !Set.of("PREPARED","RECONCILING").contains(row.get("state"))) return false;
            var key=(List<?>)CoopJson.parse((String)row.get("ticket"));
            var t=new DebrisHostJournal.Ticket(campaign,branch,owner,(String)key.get(4),(String)key.get(5),id);
            var image=CoopGuestSnapshotStore.lastComplete(save,owner);
            if (!t.binding().equals(row.get("ticket")) || image==null || !owner.equals(image.getPlayerId())
                    || !campaign.equals(image.getCampaignId()) || !seed.equals(image.getSeedString())) return false;
            var j=new DebrisHostJournal(save,campaign,branch);
            var step=j.inspect(t);
            // Old orders still require their original local hold. A new device can also
            // release a cold, positively matched isolated call with zero evidence of posting.
            if (step==BEFORE && (original || DebrisVisitSave.coldDetached(save,id,raw)) && current.getAsBoolean()) {
                if (j.cancel(t)==ABORTED) DebrisVisitSave.retired(save,id);
                return false;
            }
            if (offerOnly) return false;
            for (int count=0;count<3 && (step==SEALED || step==DEBIT || step==MANIFEST);count++) {
                if (!current.getAsBoolean()) return false;
                step=j.advance(t);
                // The campaign thread also drains TCP. A second check on this same
                // stack cannot observe EOF between the debit and the manifest.
                if (yieldAfterDebit && step==DEBIT) return true;
            }
        } catch (RuntimeException | LinkageError unavailable) {
            // Leave all evidence intact. The caller returns the same review message on any mismatch.
            coop.util.CoopLog.warn(DebrisHostRecovery.class,"B16 original order retained for review",unavailable);
        }
        return false;
    }

    static void resumePosted(Map<String,Object> save,String campaign,String seed,String owner,BooleanSupplier current) {
        if (!(save.get(OPS) instanceof Map<?,?> ops) || !save.containsKey(BRANCH)) return;
        for (var entry:ops.entrySet()) {
            if (!(entry.getKey() instanceof String id) || !(entry.getValue() instanceof String raw)
                    || !raw.contains("RECONCILING") && !DebrisVisitSave.coldDetached(save,id,raw)) continue;
            resume(save,campaign,seed,owner,id,false,current);
        }
    }
}
