package coop.combat;

import coop.handshake.CoopChecksum;
import coop.net.*;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/** The host's world write and the guest's local combat return are different facts.
 * Queries are read-only, even after room rotation. Never feed historical evidence into combat. */
final class CoopDelegatedReceipt {
    static final String KEY="coop.delegatedWorldReceipts.v1";
    static final String WAIT="coop.delegatedWorldQueries.v1";
    static final String GOT="coop.delegatedWorldReplies.v1";
    static final String OUTBOX="coop.delegatedWorldOutbox.v1";
    static void attach(Map<String,Object> data,String actor,String battle,String digest,String session,Map<String,String> body) {
        if (!(data.get(OUTBOX) instanceof Map<?,?> rows) || !(rows.get(battle) instanceof String encoded)) return;
        var parts=(List<?>)CoopJson.parse(encoded);
        if (!session.equals(parts.get(0)) || !fact(actor,battle,digest).equals(parts.get(1))) return;
        body.put("sequence",(String)parts.get(2));body.put("report",(String)parts.get(3));
    }
    private CoopDelegatedReceipt() {}
    @SuppressWarnings("unchecked")
    static Map<String,String> table(Map<String,Object> data,String name) {
        return (Map<String,String>)data.computeIfAbsent(name,k->new LinkedHashMap<String,String>());
    }
    static String signature(CoopMessages.Message m) {
        return CoopChecksum.sha256Text(json(CoopMessages.payload(m).raw()));
    }
    static String fact(String actor,String battle,String hash) {
        return json(List.of(actor,battle,hash));
    }
    static String id(CoopMessages.Message m) { return CoopMessages.payload(m).requiredString("battleId"); }
    static boolean has(Map<String,Object> data,String battle) {
        return data!=null && data.get(KEY) instanceof Map<?,?> receipts && receipts.containsKey(battle);
    }
    static boolean confirmed(Map<String,Object> data,String actor,String battle,String hash) {
        return has(data,battle) && hash.length()==64 && fact(actor,battle,hash).equals(table(data,KEY).get(battle));
    }
    static void seal(Map<String,Object> data,CoopMessages.Message m) {
        String id=id(m),digest=signature(m);
        String row=fact(m.senderId(),id,digest);
        var saved=table(data,KEY);
        saved.putIfAbsent(id,row);
        if (!row.equals(saved.get(id))) throw new IllegalStateException("conflicting world receipt");
    }
    static void await(Map<String,Object> data,CoopMessages.Message m,String actor) {
        String battle=id(m);
        String row=fact(actor,battle,signature(m));
        if (data.get(GOT) instanceof Map<?,?> done && row.equals(done.get(battle))) return;
        var pending=table(data,WAIT);
        pending.putIfAbsent(battle,row);
        if (!row.equals(pending.get(battle))) throw new IllegalStateException("changed return report");
        if (m.payloadJson().length()<=120000)
            table(data,OUTBOX).putIfAbsent(battle,json(List.of(m.sessionId(),row,Long.toString(m.seq()),m.payloadJson())));
    }
    static void received(Map<String,Object> data,String actor,String battle,String digest) {
        String row=fact(actor,battle,digest);
        if (!(data.get(WAIT) instanceof Map<?,?> todo) || !row.equals(todo.get(battle))) return;
        var done=table(data,GOT);
        done.putIfAbsent(battle,row);
        if (row.equals(done.get(battle)) && table(data,WAIT).remove(battle,row)
                && data.get(OUTBOX) instanceof Map<?,?> sent) sent.remove(battle);
    }
}
