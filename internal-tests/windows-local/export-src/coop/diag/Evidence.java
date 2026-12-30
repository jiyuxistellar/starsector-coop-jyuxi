package coop.diag;

import java.math.BigDecimal;
import java.util.*;

/** Pure interpretation only. No timers, protocol actions, callbacks or game dependencies. */
final class Evidence {
    final Snapshot snap;
    final List<Finding> findings=new ArrayList<>();
    final Map<String,List<Event>> children=new HashMap<>();
    final Map<String,String> flags=new HashMap<>();
    final Map<String,List<Event>> byOp=new HashMap<>();
    final Map<String,Finding> groups=new LinkedHashMap<>();
    static final class Finding {
        final String id,kind,code,title,why;
        final Event first;
        Event last;int count=1;
        Finding(int n,Event e,String kind,String code,String title,String why){
            id=String.format(Locale.ROOT,"F%04d",n);first=last=e;
            this.kind=kind;this.code=code;this.title=title;this.why=why;
        }
    }
    Evidence(Snapshot s){
        snap=s;
        for(Event e:s.timeline){
            for(String name:List.of("priorEvent","lastValidEvent")){
                if(!e.f(name).isEmpty()&&!sameObject(e,s.events.get(e.f(name)),name.equals("priorEvent"))){
                    // Keep both observations, discard only an unsafe claim of identity.
                    e.d.remove(name);e.repack();
                    snap.gap("前值键不全、对象不符或前值未收录，已断开 "+name,e.id());
                }
            }
            if(!e.g("op").isEmpty())byOp.computeIfAbsent(e.g("op"),k->new ArrayList<>()).add(e);
            for(String key:List.of("parent","causeEvent","sourceEvent","writerEvent","priorEvent","triggerEvent","readEvent","lastValidEvent")){
                Event p=linked(e,key);
                if(p!=null){
                    var list=children.computeIfAbsent(p.id(),k->new ArrayList<>());
                    if(list.isEmpty()||list.get(list.size()-1)!=e)list.add(e);
                }
            }
        }
        for(Event e:s.timeline)inspect(e);
    }
    static final List<String> BOUNDARY=List.of("world","worldId","branch","branchId","room","roomId","battle","battleId","round","ship","generation","conn","term","op","sceneId","ledger","ledgerId","targetId","memberId","trackerId","objectId");
    static final List<String> OBJECT=List.of("actor","owner","profile","config","configHash","preset","mode","target","targetId","selection","sourceVersion","taskId","id","member","entity","original","tracker","mirror","item","payer","scope","dialogId","controlId","saveGen","stagedGen","publishedGen","actionId","tx","scopeId","engine","fleet","holder","classCode","receiver");
    boolean sameObject(Event e,Event p,boolean prior){
        if(!compatible(e,p)||!e.stream().equals(p.stream())||!e.g("topic").equals(p.g("topic"))||
            (prior&&!e.g("point").equals(p.g("point")))||!e.artifact().equals(p.artifact())||!e.f("actor").equals(p.f("actor")))return false;
        for(String k:BOUNDARY)if(!e.value(k).equals(p.value(k)))return false;
        for(String k:OBJECT){
            // A coordinator is identified by its scope. The current holder is the value being observed.
            if(k.equals("holder")&&e.is("topic","PAUSE")&&e.is("point","PAUSE_EFFECTIVE")&&
                    Event.anonymous(e.f("scopeId"))&&e.f("scopeId").equals(p.f("scopeId")))continue;
            if(!e.value(k).equals(p.value(k)))return false;
        }
        if(e.is("topic","SESSION")&&!e.g("reason").equals(p.g("reason")))return false;
        if(e.is("point","CONFIG_READ RUNTIME_CONFIG MOD_EFFECTIVE"))
            return !e.is("seat","launcher")&&(!e.first("configHash","config","profile").isEmpty());
        if(e.is("point","D_DEPENDENCY"))return e.f("actor").matches("H|G1")&&!e.g("op").isEmpty()&&e.is("profile","D");
        if(e.is("point","ENABLED_CONFIG PAYLOAD_CHECK INSTALL_COMPARE CLASS_LOADED")){
            if(!e.f("profile").matches("V|D"))return false;
            if(e.is("point","INSTALL_COMPARE CLASS_LOADED"))
                return e.g("reason").equals(p.g("reason"))&&e.artifact().matches("MAIN|SINGLE|FORKS|API|SCRIPT|VM")&&
                    (!e.is("seat","launcher")||e.f("actor").matches("H|G1"));
            return e.f("actor").matches("H|G1");
        }
        if(!e.g("ship").isEmpty()&&(e.role().isEmpty()||e.g("round").isEmpty()))return false;
        if(e.is("point","PAUSE_EFFECTIVE")&&!Event.anonymous(e.f("scopeId")))return false;
        for(String k:List.of("target","member","engine","holder","scopeId"))
            if(Event.anonymous(e.f(k)))return true;
        return !e.first("op","round","battle","battleId","sceneId","taskId","dialogId","controlId","ledger","ledgerId","actionId","generation").isEmpty();
    }
    boolean compatible(Event e,Event p){
        if(p==null||p==e||!p.g("build").equals(e.g("build"))||p.g("build").isEmpty())return false;
        if(p.stream().equals(e.stream())&&(p.seq>=e.seq||p.index>=e.index))return false;
        if(p.g("seat").equals(e.g("seat"))&&!p.stream().equals(e.stream())&&
            !(e.is("stage","COLD_READ LOAD REJOIN")&&e.is("topic","SAVE")&&p.is("topic","SAVE")&&
              !e.g("generation").isEmpty()&&e.g("generation").equals(p.g("generation"))&&
              !e.first("world","worldId").isEmpty()&&!e.first("branch","branchId").isEmpty()&&
              e.first("world","worldId").equals(p.first("world","worldId"))&&e.first("branch","branchId").equals(p.first("branch","branchId"))))return false;
        String jar1=snap.jars.get(e.stream()),jar2=snap.jars.get(p.stream());
        if(jar1!=null&&jar2!=null&&!jar1.equals(jar2))return false;
        for(String k:BOUNDARY){
            String a=e.first(k),b=p.first(k);
            if(!a.isEmpty()&&!b.isEmpty()&&!a.equals(b))return false;
        }
        return true;
    }
    final Set<String> reported=new HashSet<>();
    boolean subject(Event e,Event p){
        if(p==null||!compatible(e,p)||!e.stream().equals(p.stream()))return false;
        if(!e.role().equals(p.role())||!e.artifact().equals(p.artifact())||!e.f("actor").equals(p.f("actor")))return false;
        for(String k:List.of("op","ship","round","generation","battle","battleId","world","branch","room","conn","term","ledger","ledgerId","id","target","taskId","tracker","member","memberId","objectId","sourceVersion","sceneId","scopeId","profile","selection","payer","trackerId","targetId","worldId","roomId","branchId")){
            if(!e.value(k).equals(p.value(k)))return false;
        }
        return !e.first("op","round","generation","taskId","sceneId").isEmpty();
    }
    Event linked(Event e,String key){
        String id=e.first(key);
        if(id.isEmpty())return null;
        Event p=snap.events.get(id);
        if(!compatible(e,p)){if(reported.add(e.id()+"/"+key))snap.gap("父事件或来源跨边界、逆序或缺失，未关联",e.id());return null;}
        return p;
    }
    Event prior(Event e){
        for(String k:List.of("lastValidEvent","parent","priorEvent","sourceEvent")){
            Event p=linked(e,k);if(p!=null&&(subject(e,p)||k.equals("priorEvent")||k.equals("lastValidEvent")))return p;
        }return null;
    }
    Event lastOk(Event e){
        Set<String> seen=new HashSet<>();
        for(int i=0;i<32;i++){
            e=prior(e);if(e==null||!seen.add(e.id()))break;
            if(e.is("result","OK")&&!flags.containsKey(e.id()))return e;
        }
        return null;
    }
    List<Event> after(Event e){
        List<Event> out=new ArrayList<>();Set<String> seen=new HashSet<>();seen.add(e.id());
        var q=new ArrayDeque<Event>();q.add(e);
        while(!q.isEmpty()&&out.size()<10){
            for(Event child:children.getOrDefault(q.remove().id(),List.of())){
                if(subject(child,e)&&seen.add(child.id())){out.add(child);q.add(child);if(out.size()>=10)break;}
            }
        }
        return out;
    }
    private void add(Event e,String kind,String code,String title,String why){
        String op=e.first("op","action","actionId");
        String k=op.isEmpty()?e.id()+"|"+code:String.join("|",e.stream(),e.g("build"),e.g("point"),e.g("topic"),e.g("stage"),e.role(),e.f("actor"),e.artifact(),e.f("profile"),e.f("id"),e.f("room"),e.first("battle","battleId"),e.first("ledger","ledgerId"),e.f("payer"),e.f("tracker"),e.f("member"),e.f("target"),e.f("sourceVersion"),e.f("selection"),e.f("outcome"),e.f("expected"),e.f("actual"),e.g("exception"),e.g("exception").isEmpty()?"":e.code,op,e.g("round"),e.g("ship"),e.g("generation"),e.first("world"),e.first("branch"),e.first("conn"),e.first("term"),e.g("reason"),e.ruleAt,code,e.f("subtype"),e.f("item"));
        Finding f=groups.get(k);
        if(f!=null){
            f.count++;f.last=e;
        }else{
            f=new Finding(findings.size()+1,e,kind,code,title,why);findings.add(f);groups.put(k,f);
        }
        flags.merge(e.id(),f.id,(a,b)->a+" "+b);
    }
    static boolean different(String a,String b){
        if(Event.number(a)&&Event.number(b))return new BigDecimal(a).compareTo(new BigDecimal(b))!=0;
        return !a.equals(b);
    }
    static boolean positive(String v){return Event.number(v)&&new BigDecimal(v).signum()>0;}
    private void inspect(Event e){
        String exp=e.f("expected"),act=e.f("actual");
        boolean comparable=!Event.unknown(exp)&&!Event.unknown(act)&&!e.yes("exceptionAllowed")&&!e.is("evaluated","NO false FALSE 0 NOT_EVALUATED");
        boolean mismatch=comparable&&different(exp,act);
        boolean strict=e.no("exceptionAllowed")&&!Event.unknown(e.ruleAt)&&e.yes("evaluated");
        if(!e.g("exception").isEmpty()||e.is("topic","ERROR")){
            add(e,"异常","EXCEPTION","异常或降级已被记录","只确认异常点和已记录的后续动作，未见调用栈的上游仍未知。");
        }else if(reserve(e)&&chargeGaps(e).isEmpty()&&positive(e.f("actualDebit"))){
            add(e,"首差","RESERVE_DEBIT","留队舰发生出战项实扣","同一原舰本轮已证留队且未出战，实扣大于零，收费依据为本轮出战。其他费用另核。");
        }else if(e.is("topic","CR BATTLE")&&e.yes("deployed")&&e.yes("unique")&&e.yes("authorized")&&e.yes("collectionClosed")&&e.no("excluded")&&!e.g("ship").isEmpty()&&!e.g("round").isEmpty()&&e.f("rosterCount").matches("[0-9]{1,10}")&&different("1",e.f("rosterCount"))&&e.is("basis","REQUIRED REQUIRED_MEMBER REQUIRED_SURVIVOR")){
            add(e,"首差","ROSTER_COUNT","采集结束时原舰登记次数不符","已证本轮实派、唯一、应纳入且无合法排除，名册次数应为1，实际为 "+e.f("rosterCount")+"。费用与分项资格另核。");
        }else if(mismatch){
            add(e,strict?"首差":"待核差异",strict?"RULE_MISMATCH":"VALUE_DIFFERENCE",strict?"已求值规则的期望与实际不同":"记录值不同，前置或合法例外未证",
                    strict?"按同一事件明示的规则与单位比较，记录标明已求值且无例外。":"仅列数值差异，仍须核对规则适用性、单位与例外。");
        }else if(e.is("result","FAIL")){
            add(e,"实际失败","OBSERVED_FAILURE","步骤明确失败","记录证明此步骤失败，是否属于实现错误仍须结合该规则和输入。");
        }else if(e.is("stage","REJECT REJECTED DENY REFUSE REFUSED ABORT DECLINE")||e.is("result","HOLD")||e.yes("refused")||e.yes("rejected")){
            boolean guard=e.is("topic","SAVE")&&e.yes("conflict")&&e.yes("sideEffect")&&e.is("cut","AFTER AT AFTER_CUT")&&e.no("rebuildable")&&!e.first("subtype","subType").isEmpty()&&e.is("basis","CONFLICT CONFLICT_PROTECTION")&&e.no("dedup");
            add(e,"拦截或等待",guard?"CONFLICT_GUARD":"DECISION",guard?"有明确冲突保护依据":"已见拦截或等待，合理性单判",
                    guard?"记录明确为切点后或切点上的不可重建且未去重的真实变化，保留保护。不能推出已发布。":"实际分支按原原因码和子条件解释。队列非空、消息名、耗时或 HOLD 单独不足以判错。");
        }else if(e.is("stage","TIMEOUT EXPIRED")||e.is("reason","TIMEOUT DEADLINE")){
            add(e,"期限","DEADLINE","观察到期限分支","只使用原步骤的预算及重检记录，不向写盘或维修外推。");
        }else if(e.is("result","UNKNOWN")||e.is("reason","SOURCE_NULL NO_BINDING MISSING_SOURCE")){
            add(e,"缺证","UNKNOWN","状态或来源待核","仅能证明本次观察结果。未证明对象永久缺失、采样过早或上游写入有误。");
        }
        if(reserve(e)&&!chargeGaps(e).isEmpty())
            add(e,"缺证","DEBIT_UNPROVEN","留队计费证据不完整","仍缺 "+chargeGaps(e)+"。战术 CR、合计差或报价均不能代替逐笔实扣。");
        if((e.is("point","ACT_RECORDED ACT_RECEIPT")||e.is("stage","ACT_RECORDED"))&&e.first("outcome","decision","applied","readback").isEmpty()&&!returned(e))
            add(e,"缺证","ACT_RESULT_UNKNOWN","仅见登记，本点不能证明办理效果","请分查同单 ACT_EXECUTE 返回、版本变化、实际读回及凭据。");
        if(e.is("point","ACT_EXECUTE")&&e.is("stage","RETURN")&&e.first("outcome","decision").isEmpty())
            add(e,"缺证","ACT_OUTCOME_UNKNOWN","办理已返回，明确处理结果未证","登记状态或调用返回均不能代替办理结果。");
        if(e.is("topic","PAUSE")&&(!e.f("paused").isEmpty()||!e.f("pausedAfter").isEmpty())&&e.first("pauseSource","holder","pauseOwner","requester").isEmpty())
            add(e,"缺证","PAUSE_SCOPE","暂停来源不可分辨","布尔值不能区分持有者、叠加顺序和释放权限。");
        if(e.is("stage","SENT SEND_OK DISPATCHED")&&e.is("result","OK INFO")&&!hasLinked(e,"RECEIVED ARRIVED RECEIVE RECV",true))
            add(e,"缺证","RECEIVE_UNKNOWN","最后确认发出，接收情况未知","缺少可唯一关联的对端收件记录，不能据此判断丢包。");
        if((e.is("stage","WRITTEN WRITE_OK PUBLISHED APPLIED COMMIT_OK")&&e.is("result","OK")&&!hasLinked(e,"ACK ACKED CONFIRMED RECEIPT",false)&&!e.yes("allAck")&&!e.yes("ackSeen"))||e.no("ackSeen")||e.no("receiptSeen"))
            add(e,"缺证","ACK_UNKNOWN","后续确认未证","写入、发布、两席确认及冷读是不同事实。未见回执不证明未扣款，不得自动重试。");
    }
    private boolean returned(Event e){
        if(e.g("op").isEmpty()||e.role().isEmpty()||e.first("target").isEmpty())return false;
        var rows=byOp.get(e.g("op"));
        if(rows==null||rows.size()>512)return false;
        for(Event x:rows)if(x.is("point","ACT_EXECUTE")&&x.is("stage","RETURN")&&!x.first("outcome").isEmpty()
            &&x.g("build").equals(e.g("build"))&&x.stream().equals(e.stream())&&x.role().equals(e.role())&&x.f("target").equals(e.f("target"))
            &&(e.first("sourceVersion").isEmpty()||e.first("sourceVersion").equals(x.first("sourceVersion"))))return true;
        return false;
    }
    static boolean reserve(Event e){
        return e.is("topic","CR ASSET BATTLE")&&e.yes("reserve")&&e.no("deployed")&&
            (e.is("basis","DEPLOYMENT DEPLOYMENT_FEE")||e.d.containsKey("actualDebit")||e.d.containsKey("tacticalCr"));
    }
    static String chargeGaps(Event e){
        StringJoiner j=new StringJoiner("、");
        if(!Event.anonymous(e.first("ledger","ledgerId")))j.add("原账");
        if(!Event.anonymous(e.first("battle","battleId")))j.add("战斗");
        if(e.g("round").isEmpty())j.add("轮次");
        if(e.g("ship").isEmpty())j.add("原舰");
        if(!person(e.role()))j.add("实际席");
        if(!person(e.f("payer")))j.add("承担者");
        if(!e.is("basis","DEPLOYMENT DEPLOYMENT_FEE"))j.add("出战收费依据");
        if(!Event.number(e.f("actualDebit")))j.add("逐笔实扣");
        if(!e.yes("applied"))j.add("实扣生效");
        if(!e.no("exceptionAllowed"))j.add("无合法例外");
        if(e.yes("conflict")||e.yes("ambiguous")||e.is("result","HOLD SKIP FAIL UNKNOWN")||
            List.of("sameActor","sameBattle","sameShip","sameRound","sameLedger","identityMatch","sameObject","sameTracker","evaluated").stream().anyMatch(k->e.d.containsKey(k)&&!e.yes(k)))j.add("一致可核的归属与结果");
        return j.toString();
    }
    static boolean person(String v){return Event.anonymous(v)||v.matches("H|G1");}
    boolean hasLinked(Event e,String stages,boolean other){
        for(Event r:children.getOrDefault(e.id(),List.of())){
            if(!r.is("stage",stages)||!r.is("result","OK INFO")||!r.g("topic").equals(e.g("topic")))continue;
            if(other&&r.g("seat").equals(e.g("seat")))continue;
            if(e.g("op").isEmpty()||!e.g("op").equals(r.g("op"))||!e.role().equals(r.role())||
                !e.g("ship").equals(r.g("ship"))||!e.g("round").equals(r.g("round"))||!e.g("generation").equals(r.g("generation")))continue;
            if(r.g("parent").equals(e.id())||r.f("sourceEvent").equals(e.id()))return true;
        }
        String op=e.g("op");if(op.isEmpty()||e.role().isEmpty()||e.first("room","roomId").isEmpty()||e.first("conn").isEmpty()||
                e.first("sender").isEmpty()||e.first("receiver").isEmpty()||e.first("msgSeq").isEmpty())return false;
        List<Event> group=byOp.get(op);
        if(group==null||group.size()>512)return false;
        int sources=0,matches=0;
        for(Event p:group){
            if(!e.g("topic").equals(p.g("topic")))continue;
            if(e.g("stage").equals(p.g("stage")))sources++;
            if(!p.is("stage",stages)||!p.is("result","OK INFO")||!compatible(p,e))continue;
            if(other&&p.g("seat").equals(e.g("seat")))continue;
            if(!p.g("parent").isEmpty()&&!e.id().equals(p.g("parent")))continue;
            boolean match=true;
            for(String k:List.of("round","generation","ship","world","branch","room","roomId","actor","sender","receiver","conn","term","msgSeq","retry","tx","id"))
                if(!e.first(k).equals(p.first(k)))match=false;
            if(match)matches++;
        }
        return matches==1&&sources==1;
    }
}
