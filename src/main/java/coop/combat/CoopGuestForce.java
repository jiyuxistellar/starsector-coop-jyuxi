package coop.combat;

import coop.compat.CoopStoryConfirmation;
import coop.net.CoopMessages;
import coop.save.CoopGuestFleetImage.ForceImage;
import coop.handshake.CoopChecksum;
import java.util.*;
import java.util.function.*;
import static coop.compat.CoopNexCommandLedger.json;

/** Scope one native RC8 confirmation to an already committed, single-target delegated encounter. */
final class CoopGuestForce implements CoopStoryConfirmation.Observer {
    record Scope(String session,String round,String owner,String lease,String target,String permit) {
        String binding(){return CoopChecksum.sha256Text(json(List.of(session,round,owner,lease,target,permit)));}
        Map<String,String> tag(String operation,boolean paid) {
            return Map.of("forceRound",round,"forceBind",binding(),"forceId",operation,"forceStage",paid?"AFTER":"BEFORE");
        }
    }
    static Scope scope(String session,CoopDelegatedBattleCoordinator.Binding b) {
        return new Scope(session,b.battleId(),b.authority(),b.leases().get(b.authority()),b.target(),b.permit());
    }
    private static final String KEY="coop.career.guestForceReceipts.v1";
    @SuppressWarnings("unchecked")
    private static Map<String,String> rows(Map<String,Object> data) {
        return (Map<String,String>)data.computeIfAbsent(KEY,k->new LinkedHashMap<String,String>());
    }
    static boolean exists(Map<String,Object> data,String round) {
        return data.get(KEY) instanceof Map<?,?> map && map.containsKey(round);
    }
    static Map<String,Object> read(Map<String,Object> data,String round) {
        if (!exists(data,round)) return Map.of();
        Object value=((Map<?,?>)data.get(KEY)).get(round);
        if (!(value instanceof String raw) || raw.length()<=64) throw new IllegalStateException("故事点凭据损坏");
        String body=raw.substring(64);
        if (!raw.startsWith(CoopChecksum.sha256Text(body))) throw new IllegalStateException("故事点凭据损坏");
        return new LinkedHashMap<>(coop.net.CoopJson.parseObject(body));
    }
    // The host writes child on a PAID row only for a reserved native solo
    // continuation. A delegated payment has its own pursuit-order guard.
    static boolean unresolvedSolo(Map<String,Object> data,String target) {
        if(data==null || target==null || target.isBlank() || !data.containsKey(KEY))return false;
        if(!(data.get(KEY) instanceof Map<?,?> table))throw new IllegalStateException("故事点凭据表损坏");
        String targetField="\"target\":"+json(target);
        for(var entry:table.entrySet()){
            if(!(entry.getKey() instanceof String round) || !(entry.getValue() instanceof String raw))
                throw new IllegalStateException("故事点凭据行损坏");
            // These strings are written via save() below. Do not decode another
            // target's sealed history on every native near-fleet query.
            if(!raw.contains(targetField))continue;
            var row=read(data,round);
            if(!target.equals(row.get("target")) || !row.containsKey("child"))continue;
            if("PAID".equals(row.get("state")) || "ENTERED".equals(row.get("state")))return true;
        }
        return false;
    }
    private static boolean save(Map<String,Object> data,String round,Map<String,Object> row) {
        String body=json(row);
        String raw=CoopChecksum.sha256Text(body)+body;
        rows(data).put(round,raw);
        return data.get(KEY) instanceof Map<?,?> stored && raw.equals(stored.get(round));
    }
    static boolean record(Map<String,Object> data,Scope scope,String operation,boolean after,ForceImage frame,long sequence) {
        return record(data,scope,operation,after,frame,sequence,scope.lease());
    }
    static boolean record(Map<String,Object> data,Scope scope,String operation,boolean after,ForceImage frame,long sequence,String authenticatedLease) {
        if(authenticatedLease==null || authenticatedLease.isBlank() || !after&&!scope.lease().equals(authenticatedLease))return false;
        if (frame==null || operation==null || !operation.matches("[0-9a-f-]{36}") || sequence<0) return false;
        var old=read(data,scope.round());
        if (!old.isEmpty() && (!scope.binding().equals(old.get("bind")) || !operation.equals(old.get("id")))) return false;
        if (old.containsKey(after?"after":"before"))
            return frame.digest().equals(old.get(after?"after":"before")) && (after?"PAID":"CONFIRMING").equals(old.get("state"));
        if (!after) {
            if (!old.isEmpty() || frame.points()<1) return false;
            var first=new LinkedHashMap<String,Object>();
            first.put("bind",scope.binding());first.put("id",operation);first.put("owner",scope.owner());
            first.put("target",scope.target());first.put("round",scope.round());
            first.put("state","CONFIRMING");first.put("before",frame.digest());
            first.put("points",Integer.toString(frame.points()));first.put("revision",frame.revision());
            first.put("other",frame.other());first.put("seq",Long.toString(sequence));
            return save(data,scope.round(),first);
        }
        if (!"CONFIRMING".equals(old.get("state")) || scope.lease().equals(authenticatedLease) && sequence<=Long.parseLong((String)old.get("seq"))) return false;
        boolean ok=frame.parent().equals(old.get("revision")) && !frame.revision().equals(frame.parent())
                && frame.points()==Integer.parseInt((String)old.get("points"))-1 && frame.other().equals(old.get("other"));
        old.put("state",ok?"PAID":"RECONCILING");old.put("after",frame.digest());
        old.put("paidRevision",frame.revision());old.put("remaining",Integer.toString(frame.points()));
        old.put("postLease",authenticatedLease);
        old.put("postSeq",Long.toString(sequence));
        return save(data,scope.round(),old) && ok;
    }
    static boolean paid(Map<String,Object> data,Scope scope,String operation) {
        var row=read(data,scope.round());
        return "PAID".equals(row.get("state")) && scope.binding().equals(row.get("bind"))
                && operation.equals(row.get("id")) && scope.target().equals(row.get("target"))
                && scope.owner().equals(row.get("owner"));
    }

    static boolean reserveSolo(Map<String,Object> data,Scope scope,String operation,String child) {
        if(!paid(data,scope,operation)) return false;
        var row=read(data,scope.round());
        if(row.containsKey("child"))return child.equals(row.get("child"));
        row.put("child",child);return save(data,scope.round(),row);
    }
    static boolean enterSolo(Map<String,Object> data,Scope scope,String operation,String child) {
        var row=read(data,scope.round());
        if(!paid(data,scope,operation)||!child.equals(row.get("child")))return false;
        row.put("state","ENTERED");return save(data,scope.round(),row);
    }
    static void closeSolo(Map<String,Object> data,String parent,String child) {
        var row=read(data,parent);
        if("ENTERED".equals(row.get("state"))&&child.equals(row.get("child"))) {
            row.put("state","SETTLED");
            if(!save(data,parent,row))throw new IllegalStateException("故事点结算凭据未写入");
        }
    }

    final Scope scope;
    private final Map<String,Object> data;
    private final BooleanSupplier current;
    private final Supplier<Map<String,Object>> store;
    private final Function<Map<String,String>,ForceImage> send;
    private String operation="";
    CoopGuestForce(Map<String,Object> data,Scope scope,BooleanSupplier current,Function<Map<String,String>,ForceImage> send) {
        this(()->data,scope,current,send);
    }
    private CoopGuestForce(Supplier<Map<String,Object>> store,Scope scope,BooleanSupplier current,
                           Function<Map<String,String>,ForceImage> send) {
        this.scope=scope;this.store=store;this.data=Objects.requireNonNull(store.get());this.current=current;this.send=send;
    }
    // A live observer belongs to this seat's original campaign, not to a cold
    // copy of the same receipt. Rebuilding the sector facade alone is harmless.
    static CoopGuestForce inCampaign(Scope scope,BooleanSupplier current,Function<Map<String,String>,ForceImage> send) {
        return new CoopGuestForce(()->{
            var sector=com.fs.starfarer.api.Global.getSector();
            return sector==null?null:sector.getPersistentData();
        },scope,current,send);
    }
    private boolean originalStore(){
        return store.get()==data;
    }
    private String probe="";
    private boolean mustPrepare;
    void requirePreparation(){mustPrepare=true;}
    private ForceImage witness;
    private boolean cleared;
    // Asking does not create a charge. RC8's synchronous preConfirm cannot wait for a TCP reply.
    void prepare() {
        if(!allowed() || cleared)return;
        if(probe.isEmpty())probe=UUID.randomUUID().toString();
        var fields=new TreeMap<>(scope.tag(probe,false));fields.put("forceStage","PREPARE");
        witness=send.apply(fields);
    }
    String probe(){return probe;}
    void acknowledge(String digest){
        if(originalStore() && witness!=null && witness.digest().equals(digest)) cleared=true;
    }
    boolean prepared(){return cleared;}
    public boolean allowed(){return operation.isEmpty() && originalStore() && !exists(data,scope.round()) && current.getAsBoolean();}
    public String before(){
        if(mustPrepare && !cleared)return "";
        if (!allowed()) return "";
        String id=probe.isEmpty()?UUID.randomUUID().toString():probe;
        ForceImage frame;
        if(!probe.isEmpty()){
            if(!cleared)return "";
            var check=new TreeMap<>(scope.tag(id,false));check.put("forceStage","CHECK");
            var actual=send.apply(check);
            if(!sameBalance(witness,actual)){cleared=false;return "";}
            frame=witness;
        }else frame=send.apply(scope.tag(id,false));
        if(!allowed() || !record(data,scope,id,false,frame,1))return "";
        operation=id;
        return operation;
    }
    static boolean sameBalance(ForceImage a,ForceImage b){
        return a!=null && b!=null && a.points()==b.points() && a.revision().equals(b.revision()) && a.other().equals(b.other());
    }
    public void after(String id) {
        if (id.isEmpty() || !id.equals(operation) || !originalStore()) return; // the debit already happened, even on a lost socket
        var row=read(data,scope.round());
        if (!"CONFIRMING".equals(row.get("state"))) return;
        var frame=send.apply(scope.tag(id,true));
        if(originalStore())record(data,scope,id,true,frame,2);
    }
    String confirmed(){return originalStore() && paid(data,scope,operation)?operation:"";}
    // Piggyback evidence on the original child COMMIT. Never invoke the native option again.
    CoopMessages.Message attach(CoopMessages.Message message,String parent,String target,String owner,String lease) {
        if (!originalStore() || !scope.session().equals(message.sessionId()) || !scope.lease().equals(lease)
                || !scope.owner().equals(owner) || !scope.round().equals(parent) || !scope.target().equals(target)) return message;
        var control=CoopMessages.parseBattleTransition(message);
        if (control.action()!=CoopMessages.BattleTransitionAction.COMMIT) return message;
        var row=read(data,parent);
        if (!"DISPATCHED".equals(row.get("state")) || !scope.binding().equals(row.get("bind"))
                || !control.battleId().equals(row.get("child")) || !operation.equals(row.get("id"))) return message;
        var payload=new LinkedHashMap<>(coop.net.CoopJson.parseObject(message.payloadJson()));
        payload.put("forceId",operation);
        payload.put("forceParent",parent);
        payload.put("forceBinding",scope.binding());
        return new CoopMessages.Message(message.type(),message.sessionId(),message.seq(),message.sentAtMillis(),
                json(payload),message.senderId());
    }
    boolean dispatch(String child,Map<String,String> wallet,Supplier<Map<String,String>> check,Runnable action) {
        if (!originalStore()) return false;
        var row=read(data,scope.round());
        if (confirmed().isEmpty() || child==null || child.equals(scope.round()) || child.isBlank()
                || wallet==null || !Objects.equals(wallet.get("storyPoints"),row.get("remaining"))) return false;
        if(row.containsKey("child")&&!child.equals(row.get("child")))return false;
        var before=Map.copyOf(wallet);
        row.put("state","CALLING");row.put("child",child);
        if (!save(data,scope.round(),row) || !originalStore()) return false;
        boolean returned=false, recorded=false;
        try {action.run();returned=originalStore() && before.equals(check.get()) && originalStore();}
        finally {
            // A native callback may tear down this seat or replace its receipt. Never recreate an absent slot.
            if (originalStore() && row.equals(read(data,scope.round()))) {
                row.put("state",returned?"DISPATCHED":"RECONCILING");
                recorded=save(data,scope.round(),row);
            }
        }
        return returned && recorded && originalStore();
    }
}
