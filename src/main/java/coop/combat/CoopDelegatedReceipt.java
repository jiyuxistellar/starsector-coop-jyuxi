package coop.combat;

import coop.handshake.CoopChecksum;
import coop.net.*;
import coop.util.CoopLog;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/** The host's world write and the guest's local combat return are different facts.
 * Queries are read-only, even after room rotation. Never feed historical evidence into combat. */
final class CoopDelegatedReceipt {
    static final String KEY="coop.delegatedWorldReceipts.v1";
    static final String WAIT="coop.delegatedWorldQueries.v1";
    static final String GOT="coop.delegatedWorldReplies.v1";
    static final String OUTBOX="coop.delegatedWorldOutbox.v1";
    // WAIT and OUTBOX predate cold review. Neither a copied index nor a
    // mismatched payload is authority to retire or resend a result.
    private static CoopMessages.Message original(Map<String,Object> data,String actor,String battle,String row) {
        if (!(data.get(OUTBOX) instanceof Map<?,?> rows) || !(rows.get(battle) instanceof String encoded)) return null;
        try {
            if (!(CoopJson.parse(encoded) instanceof List<?> p) || p.size()!=4
                    || !(p.get(0) instanceof String session) || session.isBlank() || !row.equals(p.get(1))
                    || !(p.get(2) instanceof String text) || !(p.get(3) instanceof String raw) || raw.length()>120000)return null;
            long seq=Long.parseLong(text);
            if(seq<=0 || !text.equals(Long.toString(seq)))return null;
            var m=new CoopMessages.Message(CoopMessages.Type.BATTLE_RESULT,session,seq,0,raw);
            return (!CoopBattleIdentity.isNamespacedId(battle) || CoopBattleIdentity.belongsTo(battle,session,actor))
                    && battle.equals(id(m)) && actor.equals(CoopMessages.payload(m).requiredString("engagingPlayerId"))
                    && row.equals(fact(actor,battle,signature(m)))?m:null;
        } catch (IllegalArgumentException | IllegalStateException malformed) {
            CoopLog.warn(CoopDelegatedReceipt.class,"Holding unreadable original battle submission",malformed);
            return null;
        }
    }
    static String queryDigest(Object key,Object value,String actor) {
        if(!(value instanceof String raw) || !(key instanceof String battle) || battle.isBlank())return "";
        try {
            if (CoopJson.parse(raw) instanceof List<?> row && row.size()==3 && actor.equals(row.get(0))
                    && battle.equals(row.get(1)) && row.get(2) instanceof String hash && hash.matches("[0-9a-f]{64}")
                    && raw.equals(fact(actor,battle,hash))) return hash;
        } catch(IllegalArgumentException | IllegalStateException bad) {
            CoopLog.warn(CoopDelegatedReceipt.class,"Holding unreadable receipt query, continuing other returns",bad);
        }
        return "";
    }
    static void attach(Map<String,Object> data,String actor,String battle,String digest,String session,Map<String,String> body) {
        String row=fact(actor,battle,digest);
        if(!(data.get(WAIT) instanceof Map<?,?> pending) || !row.equals(pending.get(battle)))return;
        var m=original(data,actor,battle,row);
        if(m==null || !session.equals(m.sessionId()))return;
        body.put("sequence",Long.toString(m.seq()));body.put("report",m.payloadJson());
    }
    // A matching key alone may be a replay from an older session. Compare
    // the sealed payload (including any optional receipts) and the actual
    // proposed tactical report before retiring the parked result.
    static boolean queued(Map<String,Object> data,String session,CoopBattleResult proof) {
        String battle=proof.battleId();
        if (!(data.get(WAIT) instanceof Map<?,?> wait) || !(wait.get(battle) instanceof String expected)) return false;
        try {
            var saved=original(data,proof.engagingPlayerId(),battle,expected);
            return saved!=null && session.equals(saved.sessionId()) && proof.equals(CoopWorldEvidence.result(saved));
        } catch (IllegalArgumentException | IllegalStateException malformed) {
            CoopLog.warn(CoopDelegatedReceipt.class,"Invalid queued battle result; keeping the original return",malformed);
            return false;
        }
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
        if(m.type()!=CoopMessages.Type.BATTLE_RESULT || m.seq()<=0 || m.sessionId()==null || m.sessionId().isBlank()
                || !actor.equals(CoopMessages.payload(m).requiredString("engagingPlayerId"))
                || m.senderId()!=null && !actor.equals(m.senderId()))throw new IllegalStateException("foreign return report");
        if (data.get(GOT) instanceof Map<?,?> done && done.containsKey(battle)) {
            if (!row.equals(done.get(battle)))throw new IllegalStateException("changed acknowledged return");
            return;
        }
        if(data.get(OUTBOX) instanceof Map<?,?> box && box.containsKey(battle)) {
            var saved=original(data,actor,battle,row);
            if(saved==null || !m.sessionId().equals(saved.sessionId()))throw new IllegalStateException("changed outbox report");
        }
        var pending=table(data,WAIT);
        pending.putIfAbsent(battle,row);
        if (!row.equals(pending.get(battle)) || !row.equals(table(data,WAIT).get(battle)))
            throw new IllegalStateException("changed or unrecorded return report");
        if (m.payloadJson().length()<=120000) {
            table(data,OUTBOX).putIfAbsent(battle,json(List.of(m.sessionId(),row,Long.toString(m.seq()),m.payloadJson())));
            var recorded=original(data,actor,battle,row);
            if(recorded==null || !m.sessionId().equals(recorded.sessionId()))
                throw new IllegalStateException("unrecorded original battle submission");
        }
    }
    static void received(Map<String,Object> data,String actor,String battle,String digest) {
        String row=fact(actor,battle,digest);
        if (!digest.matches("[0-9a-f]{64}") || !(data.get(WAIT) instanceof Map<?,?> todo)) return;
        boolean acknowledged=data.get(GOT) instanceof Map<?,?> prior && row.equals(prior.get(battle));
        if (todo.containsKey(battle) ? !row.equals(todo.get(battle)) : !acknowledged) return;
        Object box=data.get(OUTBOX);
        if (box!=null && !(box instanceof Map<?,?>)) return;
        var sent=(Map<?,?>)box;
        Object raw=sent==null?null:sent.get(battle);
        if(sent!=null && sent.containsKey(battle) && original(data,actor,battle,row)==null)return;
        var done=table(data,GOT);
        done.putIfAbsent(battle,row);
        if (data.get(GOT)!=done || !row.equals(done.get(battle))) return;
        if (todo.containsKey(battle) && !todo.remove(battle,row)) return;
        if (data.get(WAIT)!=todo || todo.containsKey(battle) || data.get(GOT)!=done || !row.equals(done.get(battle))) return;
        if (raw!=null && data.get(OUTBOX)==sent && original(data,actor,battle,row)!=null) sent.remove(battle,raw);
    }
    static void recoverAcknowledged(Map<String,Object> data,String actor) {
        if(!(data.get(OUTBOX) instanceof Map<?,?> box) || !(data.get(GOT) instanceof Map<?,?> done)) return;
        for(Object id:new ArrayList<>(box.keySet())) {
            String digest=queryDigest(id,done.get(id),actor);
            if(!digest.isEmpty())received(data,actor,(String)id,digest);
        }
    }
}
