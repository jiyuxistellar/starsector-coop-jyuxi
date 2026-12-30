package coop.diag;

import java.util.*;
import java.io.*;
import static coop.diag.Report.*;

/** Read-only interpretations. No inferred write, payment, ACK or action. */
final class Interpret {
    final Snapshot snap;
    final List<String> saves=new ArrayList<>();
    final Map<String,String> disposition=new LinkedHashMap<>();
    final Map<String,Integer> totals=new LinkedHashMap<>();
    final Map<String,Group> groups=new LinkedHashMap<>();
    static final class Group {
        Event publication;
        int published;
        final Map<String,List<Event>> seats=new LinkedHashMap<>();
    }
    static boolean good(Event e){return e.is("result","INFO OK")&&!e.yes("conflict")&&!e.yes("ambiguous");}
    static String outcome(Event e){
        String v=e.first("outcome");
        if(v.isEmpty()&&e.is("point","PERSONAL_RESULT"))v=e.g("reason");
        return Event.unknown(v)?"":v.toUpperCase(Locale.ROOT);
    }
    static String saveKey(Event e){
        if(!e.first("saveGen").isEmpty()&&!e.f("saveGen").equals(e.g("generation")))return "";
        if(!e.first("genState").isEmpty()&&!e.is("genState","PUBLISHED"))return "";
        if(e.first("op").isEmpty()||!e.f("id").matches("[a-f0-9]{20}|[1-9][0-9]{0,18}")||
                e.g("build").isEmpty()||!e.is("seat","H"))return "";
        return String.join("/",e.stream(),e.g("build"),e.g("op"),e.f("id"),e.g("generation"),
            e.first("world","worldId"),e.first("branch","branchId"),e.first("room","roomId"),e.f("term"));
    }
    void saveStatus(Event e,String text){
        disposition.put(e.id(),text);
        saves.add(e.id()+"  单 "+val(e.g("op"))+"，检查点 "+val(e.f("id"))+"，档代 "+val(e.g("generation"))+
                   "，席 "+val(e.role())+"  "+text);
    }
    void accept(Event e){
        String k=saveKey(e);
        if(k.isEmpty()){saveStatus(e,"SAVE_KEY_GAP 缺本段房主同单同代检查点证据或字段不一致，保留本点原值");return;}
        var g=groups.computeIfAbsent(k,ignored->new Group());
        if(e.is("point","PUBLISHED_LOCAL")){
            if(e.is("stage","WRITE")&&e.yes("published")&&good(e)){
                g.publication=e;g.published++;
            }else saveStatus(e,"PUBLISH_UNPROVEN 未见明确本地发布");
        }else if(Evidence.person(e.role()))g.seats.computeIfAbsent(e.role(),ignored->new ArrayList<>()).add(e);
        else saveStatus(e,"SAVE_ACTOR_GAP 未知实际对象，不能按席确认");
    }
    void resolve(Group g){
        Event pub=g.publication;
        if(pub!=null){
            if(g.published!=1)saveStatus(pub,"PUBLICATION_AMBIGUOUS 多条发布，不能唯一关联");
            else if(g.seats.isEmpty())saveStatus(pub,"ACK_UNKNOWN 已发布，至快照未见同单分席确认，最后状态 "+val(pub.g("reason")));
            else disposition.put(pub.id(),"本地已发布，分席结果见各自回读");
        }
        for(var list:g.seats.values()){
            Event person=null,last=list.get(list.size()-1);
            boolean conflict=false,terminal=false;
            boolean linked=pub!=null&&g.published==1&&pub.seq<list.get(0).seq&&
                (pub.role().isEmpty()||pub.role().equals(last.role()));
            String status="ACK_UNKNOWN 未见确认";
            for(Event e:list){
                String o=outcome(e);
                if(terminal)conflict=true;
                if(e.is("point","PERSONAL_RESULT")){
                    if(person!=null&&!outcome(person).equals("DEFERRED")&&!outcome(person).equals(o))conflict=true;
                    person=e;
                    status=o.equals("DEFERRED")&&good(e)?"PENDING 仍在处理，回报待复核":"ACK_UNKNOWN 见个人回报 "+val(o)+"，至快照未见匹配确认";
                }else{
                    if(person!=null&&((!outcome(person).isEmpty()&&!o.isEmpty()&&!outcome(person).equals(o))||!good(person)||!person.is("stage","WRITE")||
                        (!person.f("conn").isEmpty()&&!person.f("conn").equals(e.f("conn")))))conflict=true;
                    if(!e.is("stage","READBACK")||!e.is("result","OK")||!good(e)||!e.is("reason","RECORDED")||
                          (!o.equals("SAVED")&&e.yes("complete"))){
                        status="REPORT_UNPROVEN 房主接纳及结果不明确";
                    }else{
                        status=switch(o){
                            case "SAVED" -> "SEAT_CONFIRMED 本席已确认。"+(e.yes("complete")?"记录明确全员完成":e.no("complete")?"全员仍未齐":"全员状态未知");
                            case "ABANDONED" -> "CONFIRMED_FAILURE 已确认放弃，本席未完成";
                            case "DEFERRED" -> "PENDING 已接收延期，仍在处理";
                            default -> "REPORT_UNPROVEN 已见接收，个人结果未证";
                        };
                        terminal=o.equals("SAVED")||o.equals("ABANDONED");
                    }
                    if(!status.startsWith("REPORT_UNPROVEN")&&(person==null||outcome(person).isEmpty()||!linked)){
                        status="REPORT_ONLY 房主本点 "+val(o)+"，"+(!linked?"未联到唯一同单本地发布。":"")+
                           (person==null||outcome(person).isEmpty()?"缺同席明确 PERSONAL_RESULT。":"")+"不推导整链终态";
                    }
                }
                disposition.put(e.id(),conflict?"CONFLICT 结果不一致":status);
            }
            if(conflict)status="CONFLICT 结果不一致，停止推导终态";
            if(!linked&&!status.startsWith("REPORT_ONLY"))
                status+="。未联到唯一同单本地发布，发布链未证";
            else if(linked)status+="。本地发布 "+pub.id();
            if(person!=null)status+="。个人回报 "+person.id();
            saveStatus(last,status);
        }
    }
    String describe(Event e){
        if(e.is("topic","CR")&&e.is("point","OWNER_VERIFIED")){
            StringJoiner missing=new StringJoiner("、");
            if(e.first("ledger","ledgerId","op").isEmpty())missing.add("原账");
            if(!Evidence.person(e.f("payer")))missing.add("承担者");
            if(!Event.number(e.f("actualDebit")))missing.add("逐笔实扣");
            if(!e.yes("applied"))missing.add("实际生效");
            if(!e.yes("reserve")||!e.no("deployed"))missing.add("留队及未部署的明确读数");
            return "原舰 "+val(e.g("ship"))+"，原账键 "+val(e.first("ledger","ledgerId","op"))+"，角色 "+val(e.f("role"))+
                "，核对依据 "+val(e.f("basis"))+"。"+(missing.length()>0?"OWNER_DEBIT_UNKNOWN 本点缺 "+missing+"。":"本点费用另核。")+
                "战备读回和战术差不证明实扣。核原证 "+e.id();
        }
        if(e.is("topic","BATTLE LOSS")&&e.is("point","LOSS_CONTENT LOSS_APPLIED"))
            return (e.is("point","LOSS_CONTENT")?"战损内容核对":"战损应用标记核对")+"，原单 "+val(e.g("op"))+"，本次 "+val(e.first("actual"))+
                "，分支 "+val(e.g("result"))+"，重试 "+val(e.f("retry"))+"。另一读数独立核对。原证 "+e.id();
        if(e.is("topic","CAREER")&&e.is("point","CARD_VIEW"))
            return "卡片读回 "+val(e.f("status"))+"，对象 "+val(e.f("target"))+"，版本 "+val(e.f("versionBefore"))+
                " → "+val(e.f("versionAfter"))+"，变化 "+val(e.f("changed"))+"。未归因于邻近的办理";
        if(e.is("topic","CAREER")&&e.is("point","ACT_EXECUTE")&&e.is("stage","RETURN"))
            return "办理已返回 "+val(e.first("outcome","decision"))+"，来源版本 "+val(e.f("sourceVersion"))+
              "，版本 "+val(e.f("versionBefore"))+" → "+val(e.f("versionAfter"))+"，已生效 "+val(e.f("applied"))+"，读回 "+val(e.f("readback"));
        if(e.is("topic","CAREER")&&(e.is("point","ACT_RECEIPT ACT_RECORDED")||e.is("stage","ACT_RECORDED")))return "仅核本点登记，办理与生效另核";
        if(e.is("topic","CAREER")&&(e.is("stage","WAIT")||e.is("reason","WAIT")||e.is("outcome","WAIT")))return "待处理，未证明生效";
        if(e.is("topic","PAUSE")&&e.is("point","HOST_MANUAL HOST_SCREEN PAUSE_EFFECTIVE"))
            return (e.is("point","HOST_MANUAL")?"本地持有":e.is("point","HOST_SCREEN")?"屏幕持有":"已查询的合并暂停")+
                "，前 "+val(e.f("before"))+"，后 "+val(e.f("after"))+"，持有 "+val(e.f("held"))+"，层 "+val(e.f("layer"))+"，合并 "+val(e.f("actual"));
        if(e.is("topic","SAVE")&&e.is("point","PREVIOUS_CUT CUT_READBACK PROBE_BUILT REPLY_VERIFIED"))
            return e.is("point","PREVIOUS_CUT")?"上次存档":e.is("point","CUT_READBACK")?"仅暂存读回":"连接代检查";
        return "";
    }
    Interpret(Snapshot s){
        snap=s;
        for(Event e:s.timeline){
            if(e.is("topic","SAVE")&&e.is("point","PUBLISHED_LOCAL PERSONAL_RESULT REPORT_ACCEPTED"))accept(e);
            else{
                String desc=describe(e);
                if(!desc.isEmpty()){
                    disposition.put(e.id(),desc);
                    totals.merge(e.g("point")+"  "+desc,1,Integer::sum);
                }
            }
        }
        groups.values().forEach(this::resolve);
    }
    String overview(){
        StringBuilder b=new StringBuilder();
        if(!totals.isEmpty())b.append("\n办理、暂停、战损、原舰与代次观察（分席原值见 03，登记不推定资产变化）\n");
        totals.forEach((k,n)->b.append(k).append(" ×").append(n).append('\n'));
        if(!saves.isEmpty())b.append("\n房主保存观察（截至快照，检查点不代替档代，确认不证明冷读或设备持久化）\n");
        for(String r:saves)b.append(r).append('\n');
        return b.toString();
    }
    static String marker(Event e){
        if(!e.is("topic","START BATTLE SESSION"))return "";
        String events="ROOM_READY TARGET_CREATED TARGET_RANGE BOTH_READY DIAG_READY CONTACT_READY CONTACT ENGAGE";
        return e.is("point",events)?e.g("point"):e.is("stage",events)?e.g("stage"):"";
    }
    static String scene(Event e){
        if(e.g("build").isEmpty()||e.first("sceneId","op").isEmpty())return "";
        return String.join("/",e.stream(),e.g("build"),e.first("world","worldId"),e.first("branch","branchId"),
            e.first("room","roomId"),e.first("sceneId","op"),e.f("profile"),e.f("mode").equals("D")?"D":"");
    }
    void timing(Report report,Writer w)throws IOException{
        head(w,"双席就绪事件,本席阶段事件,同段实耗ms,依据及边界,原证,席位,运行段,阶段,诊断就绪事件,可接敌事件,真实接敌事件,操作号,monoNs,UTC");
        Map<String,Event> ready=new HashMap<>();
        Set<String> multi=new HashSet<>();
        boolean any=false;
        for(Event e:snap.timeline){
            String m=marker(e);if(m.isEmpty())continue;
            any=true;
            String k=scene(e),ms="",why;
            Event start=ready.get(k);
            boolean ok=good(e)&&!e.no("ready")&&!e.no("bothReady")&&!e.no("ok");
            if(m.equals("BOTH_READY")){
                if(!k.isEmpty()&&ok){
                    if(ready.put(k,e)!=null)multi.add(k);
                    start=e;
                }
                if(!ok&&!k.isEmpty()){ready.remove(k);start=null;}
                why=ok?"已见双席就绪记录，须有后续同场实际阶段才能计时":"就绪条件未证";
            }else if(Set.of("ROOM_READY","TARGET_CREATED","TARGET_RANGE").contains(m)){
                why="仅见单席就绪、创建或感知范围，不替代双席就绪或接敌";
            }else if(!ok||k.isEmpty()||start==null||multi.contains(k)||!report.a.compatible(e,start)){
                why="缺同场同席同段唯一双席就绪时基或本步未证，耗时未知";
            }else{
                ms=report.delta(start,e);
                why=ms.isEmpty()?"单调时刻缺失或回退，耗时未知":"同段单调实耗，1–3 分钟仅目标";
            }
            csv(w,start==null||multi.contains(k)?"":start.id(),e.id(),ms,why,originalPath(e),e.g("seat"),e.g("run"),m,
                m.equals("DIAG_READY")&&ok?e.id():"",m.equals("CONTACT_READY")&&ok?e.id():"",
                (m.equals("CONTACT")||m.equals("ENGAGE"))&&ok?e.id():"",e.g("op"),e.g("monoNs"),e.utcDate());
        }
        if(!any)csv(w,"","","","未见明确双席就绪及接敌时点，不能计算。最后记录见 04 段表","","","","","","","","","","");
    }
    static String originalPath(Event e){return "02-events/"+e.path+":"+e.rawLine;}
}
