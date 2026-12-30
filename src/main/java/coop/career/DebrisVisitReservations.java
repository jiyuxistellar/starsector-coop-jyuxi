package coop.career;

import coop.save.CoopDebrisFence;
import coop.net.CoopJson;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.handshake.CoopChecksum.sha256Text;
import static coop.seed.CoopSeedSync.PERSISTENT_CAMPAIGN_ID;

/** A clock can withdraw a still-unanswered offer. It is never evidence about a debit. */
final class DebrisVisitReservations {
    private record Offer(DebrisHostJournal.Ticket ticket,String request) {}
    // A pending check is not evidence that cancellation is safe.
    private record Live(String id,String lease,long at,Offer expected,boolean due) {}
    private final Map<String,Live> live=new HashMap<>();
    // An unread candidate must neither displace a live order nor inherit cold-start expiry.
    private final Map<String,Live> unread=new HashMap<>();
    private boolean cold=true;
    void reset() { live.clear(); unread.clear(); cold=true; }
    void created(String owner,String id,String lease,long now) {
        unread.remove(owner);
        live.put(owner,new Live(id,lease,now,null,false));
    }

    void recover(Map<String,Object> data,DebrisHostJournal.Ticket ticket,String request,String lease,long at) {
        String owner=ticket.owner();
        var prior=live.get(owner);
        if (prior!=null && (prior.id.equals(ticket.id()) || prior.at>at)) return;
        var existing=unread.get(owner);
        if (existing!=null && (existing.id.equals(ticket.id()) || existing.at>at)) return;
        unread.put(owner,new Live(ticket.id(),lease,at,new Offer(ticket,request),false));
        retryRead(data,owner);
    }

    private void retryRead(Map<String,Object> data,String owner) {
        var candidate=unread.get(owner);
        if (candidate==null) return;
        var expected=candidate.expected;
        var ticket=expected.ticket;
        var prior=live.get(owner);
        try {
            var visit=visit(data,owner);
            if (expected.equals(identity(visit)) && unanswered(data,owner,visit,expected)) {
                var step=new DebrisHostJournal(data,ticket.campaign(),ticket.branch()).inspect(ticket);
                if (step==DebrisHostJournal.Step.RECONCILING) return;
                if (step==DebrisHostJournal.Step.BEFORE && live.get(owner)==prior && unread.get(owner)==candidate)
                    live.put(owner,candidate);
            }
            unread.remove(owner,candidate);
        } catch (RuntimeException | LinkageError uncertain) {
            // Keep the original deadline and retry the full read on the next check.
        }
    }

    void tick(Map<String,Object> data,long now) {
        if (cold) {
            try {
                var table=data.get("coop.career.debrisVisits.v1");
                boolean retry=false;
                if (table instanceof Map<?,?> visits) {
                    for (var key:new ArrayList<>(visits.keySet())) {
                        if (!(key instanceof String owner) || live.containsKey(owner) || unread.containsKey(owner)) continue;
                        try {
                            var original=identity(visit(data,owner));
                            live.putIfAbsent(owner,new Live(original.ticket.id(),null,now,original,true));
                        } catch (RuntimeException | LinkageError uncertain) {
                            retry=true;
                        }
                    }
                }
                cold=retry;
            } catch (RuntimeException | LinkageError uncertain) {
                // Retry a partial scan. Existing timers retain their original deadline.
            }
        }
        var owners=new LinkedHashSet<>(live.keySet());
        owners.addAll(unread.keySet());
        for (var owner:owners) check(data,owner,null,now);
    }
    void check(Map<String,Object> data,String owner,String lease,long now) {
        retryRead(data,owner);
        var v=live.get(owner);
        if (v!=null && (v.due || now<v.at || now-v.at>15000 || lease!=null && !lease.equals(v.lease)))
            release(data,owner,v,null);
    }
    void leave(Map<String,Object> data,String owner,String lease,String nonce) {
        var v=live.get(owner);
        if (v!=null && nonce!=null && lease!=null && lease.equals(v.lease))
            release(data,owner,v,nonce);
    }
    private void release(Map<String,Object> data,String owner,Live v,String nonce) {
        try {
            var visit=visit(data,owner);
            if (nonce!=null && !nonce.equals(visit.get("nonce"))) return;
            var offer=identity(visit);
            var ticket=offer.ticket;
            if (!ticket.id().equals(v.id) || v.expected!=null && !v.expected.equals(offer)) return;
            if (v.lease!=null && !offer.request.equals(sha256Text(json(List.of(owner,v.lease,
                    visit.get("nonce"),ticket.location(),ticket.field(),visit.get("effects"),visit.get("before"))))))
                return;
            // Bind retries before any journal read/write. A failed cancel may already have persisted.
            if (!v.due || v.expected==null) {
                var pending=new Live(v.id,v.lease,v.at,offer,true);
                if (!live.replace(owner,v,pending)) return;
                v=pending;
            }
            if (!unanswered(data,owner,visit,offer)) {
                live.remove(owner,v);
                return;
            }
            if (live.get(owner)!=v) return;
            var step=new DebrisHostJournal(data,ticket.campaign(),ticket.branch()).cancel(ticket);
            if (step!=DebrisHostJournal.Step.RECONCILING) live.remove(owner,v);
        } catch (RuntimeException | LinkageError uncertain) {
            // Retain the exact timer. Retry from the visit, never from a cached BEFORE verdict.
        }
    }

    private static Map<String,Object> visit(Map<String,Object> data,String owner) {
        return CoopDebrisFence.checked(CareerBoard.table(data,DebrisFirstVisit.TABLE).get(owner));
    }
    private static Offer identity(Map<String,Object> visit) {
        var key=(List<?>)CoopJson.parse((String)visit.get("ticket"));
        var ticket=new DebrisHostJournal.Ticket((String)key.get(1),(String)key.get(2),(String)key.get(3),
                (String)key.get(4),(String)key.get(5),(String)visit.get("id"));
        return new Offer(ticket,(String)visit.get("request"));
    }
    private static boolean unanswered(Map<String,Object> data,String owner,Map<String,Object> visit,Offer offer) {
        String id=offer.ticket.id();
        if (!(data.get("coop.career.debrisOperations.v1") instanceof Map<?,?> ops)) return false;
        if (!ops.containsKey(id)) return false;
        String raw=Objects.requireNonNull((String)ops.get(id));
        for (String table:List.of("coop.career.debrisNativeResults.v1","coop.career.debrisResultCopies.v1")) {
            if (data.containsKey(table) && (!(data.get(table) instanceof Map<?,?> rows) || rows.containsKey(id)))
                return false;
        }
        var op=CoopDebrisFence.checked(raw);
        String campaign=(String)data.get(PERSISTENT_CAMPAIGN_ID);
        String branch=(String)data.get(DebrisHostRecovery.BRANCH);
        var ticket=offer.ticket;
        if (!owner.equals(ticket.owner()) || !ticket.campaign().equals(campaign) || !ticket.branch().equals(branch)) return false;
        if (!"REGISTERED".equals(visit.get("state")) || !"NOT_STARTED".equals(visit.get("native"))
                || !owner.equals(visit.get("owner")) || !owner.equals(op.get("owner"))
                || !ticket.binding().equals(visit.get("ticket")) || !ticket.binding().equals(op.get("ticket"))
                || !ticket.site().equals(visit.get("site")) || !ticket.site().equals(op.get("site"))
                || !branch.equals(op.get("branchPinned")) || !visit.get("before").equals(op.get("before"))
                || !(visit.get("request") instanceof String request) || !request.matches("[a-f0-9]{64}")
                || !request.equals(op.get("visitDigest")) || !"PREPARED".equals(op.get("state"))
                || !"OFFERED".equals(op.get("paired")) || !"NOT_STARTED".equals(op.get("native"))
                || op.containsKey("debit") || op.containsKey("charged")) return false;
        return true;
    }
}
