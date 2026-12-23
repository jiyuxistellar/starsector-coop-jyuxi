package coop.career;

import coop.save.CoopDebrisFence;
import coop.net.CoopJson;
import java.util.*;
import static coop.seed.CoopSeedSync.PERSISTENT_CAMPAIGN_ID;

/** A clock can withdraw a still-unanswered offer. It is never evidence about a debit. */
final class DebrisVisitReservations {
    private record Live(String id,String lease,long at) {}
    private final Map<String,Live> live=new HashMap<>();
    private final Set<String> awaitingIndex=new HashSet<>();
    private boolean cold=true;
    void reset() { live.clear(); awaitingIndex.clear(); cold=true; }
    void created(String owner,String id,String lease,long now) { awaitingIndex.remove(owner); live.put(owner,new Live(id,lease,now)); }

    void tick(Map<String,Object> data,long now) {
        if (cold) {
            cold=false;
            if (data.get("coop.career.debrisVisits.v1") instanceof Map<?,?> visits)
                for (var key:visits.keySet()) if (key instanceof String owner && !live.containsKey(owner))
                    release(data,owner,null,null,false);
        }
        if (live.isEmpty()) return;
        for (var owner:List.copyOf(live.keySet())) check(data,owner,null,now);
    }
    void check(Map<String,Object> data,String owner,String lease,long now) {
        if (awaitingIndex.remove(owner)) release(data,owner,null,null,false);
        var v=live.get(owner);
        if (v!=null && (now<v.at || now-v.at>15000 || lease!=null && !lease.equals(v.lease)))
            release(data,owner,null,null,false);
    }
    void leave(Map<String,Object> data,String owner,String lease,String nonce) {
        release(data,owner,lease,nonce,true);
    }
    private void release(Map<String,Object> data,String owner,String lease,String nonce,boolean explicit) {
        try {
            var v=live.get(owner);
            if (explicit && (v==null || !v.lease.equals(lease))) return;
            var visit=CoopDebrisFence.checked(CareerBoard.table(data,DebrisFirstVisit.TABLE).get(owner));
            String id=(String)visit.get("id");
            if (v!=null && !id.equals(v.id) || explicit && !Objects.equals(nonce,visit.get("nonce"))) return;
            live.remove(owner);
            if (!(data.get("coop.career.debrisOperations.v1") instanceof Map<?,?> ops)
                    || !(ops.get(id) instanceof String raw)) return;
            var op=CoopDebrisFence.checked(raw);
            if (!"PREPARED".equals(op.get("state")) || !"OFFERED".equals(op.get("paired"))
                    || !"NOT_STARTED".equals(op.get("native")) || !owner.equals(op.get("owner"))
                    || !visit.get("request").equals(op.get("visitDigest"))) return;
            String campaign=(String)data.get(PERSISTENT_CAMPAIGN_ID);
            String branch=(String)data.get(DebrisHostRecovery.BRANCH);
            var key=(List<?>)CoopJson.parse((String)visit.get("ticket"));
            var ticket=new DebrisHostJournal.Ticket(campaign,branch,owner,(String)key.get(4),(String)key.get(5),id);
            if (ticket.binding().equals(visit.get("ticket")) && ticket.binding().equals(op.get("ticket")))
                if (new DebrisHostJournal(data,campaign,branch).cancel(ticket)==DebrisHostJournal.Step.RECONCILING)
                    awaitingIndex.add(owner);
        } catch (RuntimeException | LinkageError uncertain) {
            // Never replace missing evidence with an expiry decision.
            live.remove(owner);
        }
    }
}
