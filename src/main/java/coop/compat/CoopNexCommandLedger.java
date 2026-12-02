package coop.compat;

import coop.net.CoopJson;
import java.util.*;

/** Saved receipts for host-approved native actions. Interrupted mutations are never replayed. */
public final class CoopNexCommandLedger {
    public static final String KEY="coop.nex.commandLedger.v1";
    public static final int MAX_RECORDS=4096,MAX_PENDING=32,MAX_PENDING_PER_PLAYER=8;
    public enum Status { WAITING,RUNNING,APPLIED,REJECTED,UNCERTAIN,REVIEWED }
    public record Offer(String id,String action,String asset,String argument,String revision,String label,String effects) {
        public Offer {
            text(id,160);text(action,80);text(asset,160);text(argument,1024);text(revision,1024);text(label,1024);text(effects,1024);
            if(id.isBlank()||action.isBlank()||asset.isBlank())throw new IllegalArgumentException("blank offer");
        }
        public Map<String,Object> data(){return Map.of("id",id,"action",action,"asset",asset,"argument",argument,"revision",revision,"label",label,"effects",effects);}
        public static Offer from(Map<String,Object> m){return new Offer(str(m,"id"),str(m,"action"),str(m,"asset"),str(m,"argument"),str(m,"revision"),str(m,"label"),str(m,"effects"));}
    }
    public record Receipt(String id,String owner,Offer offer,Status status,String detail,long revision) {
        public Receipt {text(id,160);text(owner,160);text(detail,2048);Objects.requireNonNull(offer);Objects.requireNonNull(status);if(id.isBlank()||owner.isBlank()||revision<0)throw new IllegalArgumentException("receipt");}
        public Map<String,Object> data(){return Map.of("id",id,"owner",owner,"offer",offer.data(),"status",status.name(),"detail",detail,"revision",revision);}
        public static Receipt from(Map<String,Object> m){return new Receipt(str(m,"id"),str(m,"owner"),Offer.from(map(m.get("offer"))),Status.valueOf(str(m,"status")),str(m,"detail"),number(m,"revision"));}
    }
    @FunctionalInterface public interface Executor { String execute(Offer offer) throws Exception; }
    public static final class PreconditionFailed extends Exception { public PreconditionFailed(String detail){super(detail);} }
    private final Map<String,Object> saved;
    private final LinkedHashMap<String,Receipt> rows=new LinkedHashMap<>();
    private long revision;
    private static String key(String owner,String id){text(owner,160);text(id,160);return owner+'\n'+id;}
    public CoopNexCommandLedger(Map<String,Object> saved) {
        this.saved=Objects.requireNonNull(saved);Object raw=saved.get(KEY);
        if(raw!=null) {
            if(!(raw instanceof String))throw new IllegalStateException("invalid saved command ledger");
            Map<String,Object> root=CoopJson.parseObject((String)raw);revision=number(root,"revision");
            if(!(root.get("rows") instanceof List<?> list)||list.size()>MAX_RECORDS)throw new IllegalStateException("invalid saved receipts");
            for(Object item:list){Receipt row=Receipt.from(map(item));if(rows.put(key(row.owner(),row.id()),row)!=null)throw new IllegalStateException("duplicate saved receipt");}
            for(var e:new ArrayList<>(rows.entrySet())) if(e.getValue().status()==Status.RUNNING) {
                Receipt old=e.getValue();rows.put(e.getKey(),new Receipt(old.id(),old.owner(),old.offer(),Status.UNCERTAIN,"执行中存档已恢复，须核对主机原生结果；禁止自动重做",++revision));
            }
            persist();
        }
    }
    private void persist(){saved.put(KEY,json(Map.of("revision",revision,"rows",rows.values().stream().map(Receipt::data).toList())));}
    public Receipt find(String owner,String id){return rows.get(key(owner,id));}
    public List<Receipt> view(String owner){return rows.values().stream().filter(r->owner==null||r.owner().equals(owner)).toList();}
    public boolean assetUncertain(String asset){return rows.values().stream().anyMatch(r->r.status()==Status.UNCERTAIN&&r.offer().asset().equals(asset));}
    private Receipt put(String owner,String id,Offer offer,Status status,String detail){Receipt r=new Receipt(id,owner,offer,status,detail,++revision);rows.put(key(owner,id),r);persist();return r;}
    public Receipt submit(String owner,String id,Offer offer){
        Receipt old=find(owner,id);if(old!=null){if(!old.offer().equals(offer))throw new IllegalArgumentException("request id reused");return old;}
        if(rows.size()>=MAX_RECORDS)throw new IllegalStateException("操作记录达到上限，禁止覆盖旧回执");
        long pending=rows.values().stream().filter(r->r.status()==Status.WAITING||r.status()==Status.RUNNING).count();
        long owned=rows.values().stream().filter(r->r.owner().equals(owner)&&(r.status()==Status.WAITING||r.status()==Status.RUNNING)).count();
        if(pending>=MAX_PENDING||owned>=MAX_PENDING_PER_PLAYER||assetUncertain(offer.asset()))return put(owner,id,offer,Status.REJECTED,"等待数量已满或此资产有未核对的执行结果");
        return put(owner,id,offer,Status.WAITING,"等待主机确认；费用与收益属于主机原生资产");
    }
    public Receipt decide(String owner,String id,boolean approve,Executor executor){
        Receipt old=find(owner,id);if(old==null)throw new IllegalArgumentException("unknown request");if(old.status()!=Status.WAITING)return old;
        if(!approve||assetUncertain(old.offer().asset()))return put(owner,id,old.offer(),Status.REJECTED,"主机拒绝或资产等待核对");
        put(owner,id,old.offer(),Status.RUNNING,"主机正在执行原生命令");
        try{return put(owner,id,old.offer(),Status.APPLIED,text(executor.execute(old.offer()),2048));}
        catch(PreconditionFailed ex){return put(owner,id,old.offer(),Status.REJECTED,text(ex.getMessage(),2048));}
        catch(Exception|LinkageError ex){return put(owner,id,old.offer(),Status.UNCERTAIN,"原生命令结果不确定，请主机核对；禁止自动重试："+ex.getClass().getSimpleName());}
    }
    public Receipt reviewed(String owner,String id){Receipt old=find(owner,id);if(old==null||old.status()!=Status.UNCERTAIN)throw new IllegalArgumentException("not uncertain");return put(owner,id,old.offer(),Status.REVIEWED,"主机已手动核对原生状态并解除限制；本次没有再次执行");}
    public static String text(String s,int cap){if(s==null||s.length()>cap||s.indexOf('\n')>=0||s.indexOf('\r')>=0||s.indexOf('\0')>=0)throw new IllegalArgumentException("invalid text");return s;}
    @SuppressWarnings("unchecked") public static Map<String,Object> map(Object v){if(!(v instanceof Map<?,?>))throw new IllegalArgumentException("expected object");return (Map<String,Object>)v;}
    public static String str(Map<String,Object> m,String k){if(!(m.get(k) instanceof String s))throw new IllegalArgumentException("expected string "+k);return text(s,4096);}
    public static long number(Map<String,Object> m,String k){if(!(m.get(k) instanceof Number n)||n.longValue()<0)throw new IllegalArgumentException("expected nonnegative number");return n.longValue();}
    public static String json(Object v){
        if(v instanceof String s)return "\""+CoopJson.escape(s)+"\"";
        if(v instanceof Long||v instanceof Integer)return v.toString();
        if(v instanceof List<?> list)return "["+String.join(",",list.stream().map(CoopNexCommandLedger::json).toList())+"]";
        if(v instanceof Map<?,?> m){List<String> pairs=new ArrayList<>();for(var e:new TreeMap<>(map(m)).entrySet())pairs.add(json(e.getKey())+":"+json(e.getValue()));return "{"+String.join(",",pairs)+"}";}
        throw new IllegalArgumentException("unsupported JSON value");
    }
}
