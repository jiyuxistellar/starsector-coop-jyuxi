package coop.career;

import com.fs.starfarer.api.campaign.*;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.save.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import static coop.seed.CoopSeedSync.PERSISTENT_CAMPAIGN_ID;

/** Resume a paired reservation from its original dialog. No entry here accepts a new reservation. */
final class DebrisNativeResume {
    private DebrisNativeResume() {}
    static final String KEY="nativeReservation";

    static final String OFFER="DEBRIS_REGISTERED_OFFER";

    // Only an authenticated posted receipt accepted by DebrisReturnTransfer may replace a lost local pair.
    static void restorePosted(SectorAPI sector, CoopGuestSnapshot posted, Map<String,Object> op,
                              CoopDebrisArchive.Materials debit, BooleanSupplier active) {
        var pendingSupply=CoopDebrisCargo.verifyPostedPair(sector,posted,op,debit);
        if (!active.getAsBoolean()) throw new IllegalStateException("B16 recovery lease changed before pairing");
        if (pendingSupply.isPresent()) pendingSupply.get().run();
        else CoopDebrisCargo.holdOffered(sector,posted.getPlayerId(),posted.getCampaignId(),posted.getSeedString(),
                (String)op.get("ticket"),(String)op.get("revision"),(String)op.get("before"),(String)op.get("challenge"));
    }

    static Map<String,Object> offer(Map<String,Object> save,String owner,String campaign,String seed) {
        try {
            if (!(save.get("coop.career.debrisOperations.v1") instanceof Map<?,?> rows)
                    || !campaign.equals(save.get(PERSISTENT_CAMPAIGN_ID))
                    || !(save.get(DebrisHostRecovery.BRANCH) instanceof String branch)) return Map.of();
            Map<String,Object> result=Map.of();
            for (var entry : rows.entrySet()) {
                if (!(entry.getValue() instanceof String raw) || !raw.contains("OFFERED")) continue;
                var op=CoopDebrisFence.checked(raw);
                if (!owner.equals(op.get("owner")) || !"OFFERED".equals(op.get("paired"))
                        || !"PREPARED".equals(op.get("state")) || !"NOT_STARTED".equals(op.get("native"))) continue;
                var fields=(List<?>)CoopJson.parse((String)op.get("ticket"));
                var t=new DebrisHostJournal.Ticket(campaign,branch,owner,(String)fields.get(4),
                        (String)fields.get(5),(String)entry.getKey());
                var image=CoopGuestSnapshotStore.lastComplete(save,owner);
                if (!result.isEmpty() || image==null || !t.binding().equals(op.get("ticket"))
                        || !branch.equals(op.get("branchPinned")) || !seed.equals(image.getSeedString())
                        || !campaign.equals(image.getCampaignId()) || !owner.equals(image.getPlayerId())
                        || !op.containsKey("returnBasis") || !t.site().equals(op.get("site"))) return Map.of();
                if (op.containsKey("visitEffects")) {
                    result=Map.of("ticket",t.binding(),"challenge",op.get("challenge"),
                            "revision",op.get("revision"),"before",op.get("before"),
                            "effects",op.get("visitEffects"),"cursorHash",coop.handshake.CoopChecksum.sha256Text((String)op.get("start")));
                } else result=Map.of("ticket",t.binding(),"challenge",op.get("challenge"),
                        "revision",op.get("revision"),"before",op.get("before"));
            }
            return result;
        } catch (RuntimeException unknown) { return Map.of(); }
    }

    static boolean accept(SectorAPI sector,String owner,String campaign,String seed,InteractionDialogAPI dialog,
                          Map<String,Object> offer,String confirmation) {
        try {
            var fields=(List<?>)CoopJson.parse((String)offer.get("ticket"));
            var t=new DebrisHostJournal.Ticket(campaign,(String)fields.get(2),owner,(String)fields.get(4),
                    (String)fields.get(5),(String)fields.get(6));
            if (!t.binding().equals(offer.get("ticket")) || !t.site().equals(SharedDebrisSalvage.dialogKey(dialog)))
                return false;
            if (offer.containsKey("effects")) {
                if (!t.id().equals(confirmation)) return false;
                var fleet=sector.getPlayerFleet();
                var field=DebrisFirstVisit.resolve(fleet.getContainingLocation(),t.field());
                if (!SharedDebrisSalvage.eligible(fleet,field)
                        || !coop.handshake.CoopChecksum.sha256Text(SharedDebrisSalvage.cursor(field,false).wire()).equals(offer.get("cursorHash"))
                        || !DebrisFleetBinding.guest(fleet).equals(offer.get("effects"))) return false;
            }
            CoopDebrisCargo.holdOffered(sector,owner,campaign,seed,t.binding(),(String)offer.get("revision"),
                    (String)offer.get("before"),(String)offer.get("challenge"));
            return true;
        } catch (RuntimeException | LinkageError changed) { return false; }
    }

    static Map<String,Object> intent(SectorAPI sector,String owner,InteractionDialogAPI dialog) {
        try {
            var save=sector.getPersistentData();
            if (!CoopDebrisCargo.localHold(save) || CoopDebrisMarket.pending(save)) return Map.of();
            var hold=CoopDebrisFence.checked((String)save.get("coop.guestSnapshots.debrisHold.v1"));
            var fields=(List<?>)CoopJson.parse((String)hold.get("ticket"));
            var t=new DebrisHostJournal.Ticket((String)save.get(PERSISTENT_CAMPAIGN_ID),(String)fields.get(2),
                    owner,(String)fields.get(4),(String)fields.get(5),(String)fields.get(6));
            if (!"HELD".equals(hold.get("phase")) || !owner.equals(hold.get("owner"))
                    || !t.binding().equals(hold.get("ticket")) || !t.site().equals(SharedDebrisSalvage.dialogKey(dialog)))
                return Map.of();
            return Map.of("id",t.id(),"revision",hold.get("revision"),"before",hold.get("before"),"site",t.site(),
                    "receipt",coop.handshake.CoopChecksum.sha256Text(coop.compat.CoopNexCommandLedger.json(hold)));
        } catch (RuntimeException | LinkageError unknown) { return Map.of(); }
    }

    static boolean begin(Map<String,Object> save,String campaign,String seed,String owner,String id,
                         Object supplied,BooleanSupplier current) {
        try {
            if (!(supplied instanceof Map<?,?> intent) || !(save.get("coop.career.debrisOperations.v1") instanceof Map<?,?> ops)
                    || !(ops.get(id) instanceof String raw) || !campaign.equals(save.get(PERSISTENT_CAMPAIGN_ID))
                    || !(save.get(DebrisHostRecovery.BRANCH) instanceof String branch) || !current.getAsBoolean()) return false;
            var row=CoopDebrisFence.checked(raw);
            var key=(List<?>)CoopJson.parse((String)row.get("ticket"));
            var t=new DebrisHostJournal.Ticket(campaign,branch,owner,(String)key.get(4),(String)key.get(5),id);
            var image=CoopGuestSnapshotStore.lastComplete(save,owner);
            if (!t.binding().equals(row.get("ticket")) || !owner.equals(row.get("owner"))
                    || !branch.equals(row.get("branchPinned")) || !Set.of("GUEST","OFFERED").contains(row.get("paired"))
                    || !row.containsKey("returnBasis") || image==null || !seed.equals(image.getSeedString())
                    || !campaign.equals(image.getCampaignId()) || !owner.equals(image.getPlayerId())
                    || !(intent.get("receipt") instanceof String receipt) || !receipt.matches("[0-9a-f]{64}")
                    || !intent.equals(Map.of("id",id,"before",row.get("before"),"site",t.site(),
                            "revision",row.get("revision"),"receipt",receipt))) return false;
            if (row.containsKey("challenge") && !coop.handshake.CoopChecksum.sha256Text(
                    coop.compat.CoopNexCommandLedger.json(List.of("B16/pair-1",receipt))).equals(row.get("challenge"))) return false;
            // A retry after a connection loss queries the recorded outcome, never the native RNG.
            if (!"PREPARED".equals(row.get("state")) || !"NOT_STARTED".equals(row.get("native"))) return true;
            var actor=CoopGuestMirrorHandle.current(owner);
            if (actor==null || !current.getAsBoolean()) return false;
            var j=new DebrisHostJournal(save,campaign,branch);
            if ("OFFERED".equals(row.get("paired")) && !j.confirmOffer(t,receipt,current)) return false;
            return j.beginRegistered(t,actor,current);
        } catch (RuntimeException | LinkageError changed) {
            coop.util.CoopLog.warn(DebrisNativeResume.class,"B16 resume protected before issuing operation "+id,changed);
            return false;
        }
    }
}
