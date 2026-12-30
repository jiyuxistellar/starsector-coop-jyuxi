package coop.diag;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.function.Predicate;
import static coop.diag.LocalDiagExport.Archive;

/** Human and machine views are projections of the very same accepted records. */
final class Report {
    final Snapshot s; final Evidence a; final Interpret r;
    static final String HEADER="展示序,事件号,席位,运行段,席序,UTC,本地时间,monoNs,跨席误差ms,构建,专项,阶段,结果,原因,动作,操作号,存档代,回合,原舰,角色,父事件,诊断点,源码,规则,关联编号,脱敏事实,输出原证,输入行,连接代,存档阶段,检查点,前值事件,实际对象,观察边界";
    static final Map<String,String> labels=new LinkedHashMap<>();
    static {
        for(String row:"""
            LOSS 战损 ASSET 资产 ACCEPTED 已受理 DECLINED 已拒绝 DEFERRED 延期 ABANDONED 已放弃 SAVED 已报告写成 ACT_RECORDED 已登记 ROOM_READY 本席就绪 TARGET_CREATED 已创建目标 TARGET_RANGE 感知范围
            SESSION 会话与环境 START 开局 BATTLE 战斗 CR 战备 REWARD 奖励 SAVE 共同保存 CAREER 生涯 PAUSE 暂停 INPUT 游戏操作 ERROR 异常 MARK 主动标记
            OK 已记录成功 INFO 观察 HOLD 拦截或等待 SKIP 跳过 FAIL 失败 UNKNOWN 未知
            END 结束 STOP 停止 EXIT 退出 BEGIN 开始 RUN_START 启动运行段 BOOT 启动 INIT 初始化 LOAD 加载 LOADED 已加载 INSTALL 安装 MODE 模式 CONFIG 配置
            NEW_GAME 新局 CREATE 创建 GRANT 发放 SELECT 选择 TARGET 目标选择 PICK 选舰 CLICK 游戏内点击 CALLBACK 回调观测 ENTER 进入 CAMPAIGN 进入战役 READY 就绪 BOTH_READY 双席就绪 DIAG_READY 诊断就绪 CONTACT_READY 可接敌 CONTACT 实际接敌 ENGAGE 交战
            INVITE 邀请 ACCEPT 接受 COMMIT 正式提交 COMMITTED 已提交 SCENE_READY 场景就绪 DEPLOY 部署 DEPLOYED 实派生效 RESERVE 留队 OBSERVE 观察登记 FIRST_FRAME 首帧 NEXT_FRAME 次帧 FRAME 帧内观察
            SOURCE 来源读取 READ 读取 LOOKUP 映射查询 BIND 绑定 WITNESS 见证 FILTER 筛选 COLLECT 名册收集 ROSTER 名册 REGISTER 登记 FREEZE 冻结 SEAL 封账 RETURN 返回战役 SETTLE 结算 RESULT 战果 ROUND 本轮
            RECOVERY 恢复 REPAIR 维修 WAIT 等待 QUOTE 报价 EXECUTE 执行 CHARGE 计费 DEBIT 扣款 PAYMENT 支付 RECHECK 复核 RETRY 重试 DEDUP 去重 REMOVE 移除 REPLACE 替换
            PREFLIGHT 预检 BARRIER 屏障 CUT 保存切点 REQUEST 请求 GENERATED 已生成 QUEUED 已排队 ENQUEUE 入队 DEQUEUE 出队 SEND 发出动作 SENT 已发出 RECEIVED 已收到 ARRIVED 已抵达 PARSE 解析 PROCESSED 已处理 HANDLE 处理 DECISION 判定
            REJECT 拒绝 REJECTED 已拒绝 DENY 不允许 TEMP_WRITE 临时写入 WRITE 写入 WRITTEN 已写入 VERIFY 校验 PUBLISH 发布动作 PUBLISHED 已发布 POINTER 有效指针 READBACK 读回 SYNC 同步 ACK 确认 ACKED 已确认 RECEIPT 回执 CONFIRMED 已确认 UNLOCK 解锁 COLD_READ 冷读 REJOIN 重联 RECONNECT 重连
            ACQUIRE 取得控制 RELEASE 交还控制 TIMEOUT 期限到达 CANCEL 取消 DISPLAY 界面显示 REFRESH 刷新 CHECK 检查 FALLBACK 降级 EXCEPTION 捕获异常
            SOURCE_NULL 来源为空 NO_BINDING 尚无绑定 NO_CHANGE 未变化 UNCHANGED 采到但无变化 NOT_TRIGGERED 未触发 NOT_EVALUATED 短路未求值 NOT_OBSERVED 未采到 NO_ACCESS 不可观察 NULL 已证空值 NONE 无附加原因
            CONFLICT 冲突 AFTER_CUT 切点后 BEFORE_CUT 切点前 MISSING 缺项 NOT_FOUND 未找到 DUPLICATE 重复 EXPIRED 已到期 INVALID 无效 SKIPPED 已跳过 VALID 有效
            """.strip().split("\\R")){
            String[] v=row.strip().split(" +");for(int i=0;i<v.length;i+=2)labels.put(v[i],v[i+1]);
        }
    }
    Report(Snapshot snap){s=snap;a=new Evidence(snap);r=new Interpret(s);}
    static String val(String v){return v==null||v.isBlank()?"未证":v;}
    static String cn(String v){return labels.containsKey(v)?labels.get(v)+" ["+v+"]":val(v);}
    static String html(String x){return x.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&#39;");}
    static String cell(String x){
        String t=x==null?"":x;
        if(!t.isEmpty()&&("=+-@\t\r\n".indexOf(t.charAt(0))!=-1)&&!Event.number(t))t="'"+t;
        return "\""+t.replace("\"","\"\"")+"\"";
    }
    static void csv(Writer w,Object... args)throws IOException{
        for(int i=0;i<args.length;i++){if(i!=0)w.write(",");w.write(cell(String.valueOf(args[i])));}w.write("\r\n");
    }
    static void head(Writer w,String v)throws IOException{w.write("\ufeff"+v+"\r\n");}
    String label(Event e){return cn(e.g("topic"))+" · "+cn(e.g("stage"))+" · "+cn(e.g("result"))+" · "+cn(e.g("reason"));}
    String loc(Event e){return val(e.g("build"))+" / "+val(e.g("point"))+" / "+(e.code.isEmpty()?"符号未证":e.code+(e.g("source").isEmpty()?"（同版点表）":""));}
    String original(Event e){return "02-events/"+e.path+":"+e.rawLine;}
    String linked(Event e){return a.flags.getOrDefault(e.id(),"");}
    String row(Event e){return e==null?"未采到明确关联":e.ref+"  "+label(e)+"  "+loc(e)+"  "+e.g("data");}
    String focus(Event e){return "操作 "+val(e.g("op"))+"，连接代 "+val(e.f("conn"))+"，存档代 "+val(e.g("generation"))+"，存档阶段 "+val(e.generationScope())+"，回合 "+val(e.g("round"))+"，原舰 "+val(e.g("ship"));}
    String summary(){
        return (s.timeline.stream().anyMatch(Event::simulated)?"【模拟】仅虚构离线业务事实，构建与位置仅属模拟应用，不是实际游戏证据。\n":"")+"星际共航 · 本机诊断 R2 · 普通模组版\n测试 "+s.test+"    "+s.status()+"    事件 "+s.events.size()+"    分组 "+a.findings.size()+"    缺口类型 "+s.issues.size()+"\n"+
            "本机记录代号 "+s.localSeat+"（开启时角色，H 房主、G 客席、LOCAL 未知）。测试编号只标识本次本地记录。未读取其他机器。\n"+
            "共同保存只按同一随机申请的 requestId 摘要对照。缺标记不能关联，匹配也不证明写盘、到账或全员成功。其他编号按本机记录隔离。\n"+
            "生产修复基点 bdd48a38ca7fabdffeacc59d79032e9d5982bead。实际观测版本见各段。模拟样本只代表虚构记录，不证明真人行为。\n"+
            "先看本页，再按事件号核对 01 时间线、02 原始事件、03 专项、04 断点及 05 规则。完整性仅指快照，不表示业务通过。\n"+
            "各席各段按输入顺序，UTC 只辅助展示。未标误差时跨席误差未知。故障号按展示顺序编号，不能由前后顺序推定因果。\n"+
            "实载证明、授权、奖池、原舰恢复与费用均需分项核对。报告不补账、不发回执、不修复游戏状态。\n"+
            (a.findings.isEmpty()?"现有记录未命中已实现规则，未观测的环节仍待证。\n":"")+r.overview();
    }
    String detail(Evidence.Finding b){
        Event e=b.first; StringBuilder t=new StringBuilder();
        t.append(b.id+" 〔"+b.kind+"〕"+b.code+"  "+b.title+"\n");
        t.append("席位 "+e.g("seat")+"，运行段 "+e.g("run")+"，线程 "+val(e.f("thread"))+"，角色 "+val(e.role())+"，"+focus(e)+"\n");
        t.append("版本与位置 "+loc(e)+"，实载摘要 "+val(s.jars.get(e.stream()))+"，阶段 "+label(e)+"\n");
        t.append("首次观测 "+e.ref+"  "+val(e.utcDate())+"，末次 "+b.last.id()+"，共 "+b.count+" 次\n");
        t.append("最后有证正常点 "+row(a.lastOk(e))+"\n");
        t.append("直接前置 "+row(a.prior(e))+"\n");
        t.append("初次差异或观察边界 "+row(e)+"\n");
        t.append("规则 "+val(e.ruleAt)+"，适用依据 "+val(e.f("basis"))+"，已求值 "+val(e.f("evaluated"))+"，合法例外 "+val(e.f("exceptionAllowed"))+"，子条件 "+val(e.f("check"))+"\n");
        t.append("预期 "+val(e.f("expected"))+"，实际 "+val(e.f("actual"))+"，单位 "+val(e.f("unit"))+"。"+b.why+"\n");
        if(!e.g("exception").isEmpty()||!e.g("stack").isEmpty())t.append("异常 "+val(e.g("exception"))+"，脱敏栈 "+val(e.g("stack"))+"，栈截断 "+val(e.first("stackTruncated","truncated"))+"\n");
        Event cause=a.linked(e,"causeEvent");
        t.append("直接原因 "+(cause==null?"仅见当次原因码 "+cn(e.g("reason"))+"，上游因果未证":row(cause))+"\n");
        for(String k:List.of("sourceEvent","writerEvent","readEvent","lastValidEvent")){
            Event p=a.linked(e,k);if(p!=null)t.append("取值来源 "+k+" "+row(p)+"\n");
        }
        var downstream=a.after(e);
        List<String> screens=new ArrayList<>();
        for(Event p:a.children.getOrDefault(e.id(),List.of())){
            if(!a.subject(p,e)||!p.g("parent").equals(e.id())||!p.is("stage","DISPLAY REFRESH SHOW SHOWN")||!Interpret.good(p))continue;
            String screen=p.first("display","displayed","shown","actual","after");
            if(!screen.isEmpty())screens.add(p.id()+" "+screen+" "+original(p));
            if(screens.size()==10)break;
        }
        t.append("已观察到的后续显示 "+(screens.isEmpty()?"未证":String.join("，",screens))+"\n");
        t.append("本点等待 "+val(e.first("waiting","pending"))+"，提示 "+val(e.first("shown","display","displayed"))+
                "，到账 "+val(e.first("credited","actualCredit"))+"，逐笔扣费 "+val(e.first("actualDebit"))+
                "，维修许可 "+val(e.first("repairAllowed"))+"，维修执行 "+val(e.first("repairExecuted"))+"。仅列原字段，不从读数差推算。\n");
        t.append("已证业务后果 "+(e.no("effectKnown")?"未证":val(e.first("effect")))+"。未知后果未作推断，显示不能证明资产或持久状态。\n");
        t.append("显式关联的同对象记录（限十项，关联本身不证明原因）\n");
        if(downstream.isEmpty())t.append("  暂无已关联后续记录。\n");
        for(Event p:downstream)t.append("  "+row(p)+"\n");
        t.append("假设与缺证 未观测的上游写入、业务成败和外部结果均未知。"+need(e)+"\n");
        return t.toString();
    }
    static String need(Event e){
        return switch(e.g("topic")){
            case "CR","REWARD","BATTLE","LOSS","ASSET"->"补同轮原舰的来源读值、映射变更、名册封账、实际扣款及逐项回执。费用未证不作零费。";
            case "SAVE","CAREER"->"补同操作生成点、子类、切点、版本、已生效变化、去重依据、发布指针和逐席确认。先核旧档有效性。";
            case "PAUSE"->"补取得与交还控制的持有者、作用域及其他未释放来源。";
            case "ERROR"->"补首次抛出、捕获及后续降级点。不可见的原生内部位置未知。";
            default->"补同一操作或父事件指向的前后检查点，不按相邻时间匹配。";
        };
    }
    String coverage(){
        StringBuilder out=new StringBuilder("覆盖与盲区（次数只统计实际记录）\n");
        out.append("专项\tH\tG\tLOCAL\t明确未触发\t采到未变\t短路未求值\n");
        Map<String,int[]> counts=new TreeMap<>();for(String t:Event.topics)counts.put(t,new int[6]);
        for(Event e:s.timeline){
            int[] n=counts.computeIfAbsent(e.g("topic"),k->new int[6]);n[Snapshot.SEATS.indexOf(e.g("seat"))]++;
            if(e.is("reason","NOT_TRIGGERED"))n[3]++;
            if(e.no("changed")||e.is("reason","NO_CHANGE UNCHANGED"))n[4]++;
            if(e.is("reason","NOT_EVALUATED")||e.is("evaluated","NOT_EVALUATED"))n[5]++;
        }
        counts.forEach((k,n)->{out.append(cn(k));for(int x:n)out.append("\t"+x);out.append("\n");});
        out.append("0 表示未采到事件，不能证明未触发。标为未触发须有原记录。原生回调不等于点击。未见自然迟帧不能验迟帧修复。\n");
        out.append("原版和争霸 D、单敌和普通场以实际配置和模式分列，缺字段未知。冷读须另段并核实同世界、分支、代次和个人状态。\n");
        for(var r:s.runs.entrySet())out.append(r.getKey()+" 主 JAR 实载 "+val(s.jars.get(r.getKey()))+"\n");
        if(!s.issues.isEmpty())out.append("读取缺口（首次样例）\n");
        s.issues.forEach((k,n)->out.append(k+" ×"+n+" "+s.last.getOrDefault(k,"")+"\n"));
        return out.toString();
    }
    void write(Archive z)throws IOException{
        String cov=coverage();
        z.put("00-summary.txt",w->{
            w.write(summary()+"\n");
            for(var b:a.findings)w.write(b.id+" "+b.kind+" "+b.title+"  "+b.first.id()+" ×"+b.count+"\n");
            for(var b:a.findings)w.write("\n"+detail(b));
            w.write("\n"+cov);
        });
        z.put("00-index.html",w->htmlReport(w,cov));
        z.put("01-timeline.csv",w->{
            head(w,HEADER);
            for(Event e:s.timeline)csv(w,e.index,e.id(),e.g("seat"),e.g("run"),e.seq,e.utcDate(),e.timeLocal(),e.g("monoNs"),e.first("clockErrorMs","clockSkewMs"),e.g("build"),cn(e.g("topic")),cn(e.g("stage")),cn(e.g("result")),cn(e.g("reason")),e.first("action","actionId"),e.g("op"),e.g("generation"),e.g("round"),e.g("ship"),e.role(),e.g("parent"),e.g("point"),e.code,e.ruleAt,linked(e),e.g("data"),original(e),e.inputLine,e.f("conn"),e.generationScope(),e.f("id"),e.f("priorEvent"),e.f("actor"),r.disposition.getOrDefault(e.id(),""));
        });
        for(Snapshot.Chunk c:s.chunks)z.put("02-events/"+c.path,w->{for(Event e:c.events)w.write(Flat.json(e.m)+"\n");});
        z.put("02-events/exporter/events.jsonl",w->{
            w.write(Flat.json(Map.of("v","1","testId",s.test,"seat","exporter","seq","1","utc",Instant.now().toString(),"point","SNAPSHOT","result",s.status(),"records",""+s.events.size(),"redactions",""+s.redactions,"issues",""+s.issues.size()))+"\n");
        });
        z.put("01-timeline/shared-save.tsv",w->{
            w.write("requestId\tseat\tevent\tpoint\tresult\tutc\n");
            for(Event e:s.timeline)if(e.is("topic","SAVE")&&e.f("requestId").matches("[0-9a-f]{20}"))
                w.write(String.join("\t",e.f("requestId"),e.g("seat"),e.id(),e.g("point"),e.g("result"),e.g("utc"))+"\n");
        });
        specialized(z);integrity(z,cov);symbols(z);
    }
    void htmlReport(Writer w,String cov)throws IOException{
        w.write("""
        <!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
        <title>同机诊断 · 本地快照</title>
        <style>
        body{font:15px/1.62 "Microsoft YaHei",sans-serif;background:#f6f7fa;color:#15273c;margin:3vw}a{color:#07558b}
        h1,h2{line-height:1.35}summary{cursor:pointer;padding:9px;font-weight:bold}details{border-left:3px solid #ca7531;background:white;margin:8px 0}
        pre{white-space:pre-wrap;overflow-wrap:anywhere;padding:10px;font:14px/1.65 Consolas,monospace}th,td{padding:7px;text-align:left;vertical-align:top;max-width:48em;overflow-wrap:anywhere}
        table{background:white;border-collapse:collapse;min-width:1350px}th{background:#133956;color:white}tr:nth-child(even){background:#e9f1f6}
        input,select{font:inherit;padding:7px;max-width:100%}input{width:min(540px,80%)}.scroll{overflow:auto;max-height:72vh}thead{position:sticky;top:0}
        </style><body><h1>本地诊断快照</h1><nav><a href="#events">筛选时间线</a> · <a href="#coverage">覆盖与盲区</a> · <a href="01-timeline.csv">CSV</a> · <a href="04-integrity/manifest.tsv">校验清单</a></nav>
        """);
        w.write("<pre>"+html(summary())+"</pre><h2>首差、拦截与证据边界</h2>");
        for(var b:a.findings){
            w.write("<details><summary>"+html(b.id+"  "+b.kind+" · "+b.title+"  "+b.first.id()+" ×"+b.count)+"</summary><pre>"+html(detail(b))+"</pre><a href=\"#r"+b.first.index+"\">首条时间线</a> · <a href=\"02-events/"+b.first.path+"\">原证段</a></details>");
        }
        w.write("<h2 id=\"coverage\">覆盖与盲区</h2><pre>"+html(cov)+"</pre>");
        w.write("""
        <h2 id="events">双席时间线</h2>
        <label>席位 <select id="seat"><option value="">全部</option><option>H</option><option>G</option><option>LOCAL</option></select></label>
        <label>筛选 <input id="q" placeholder="动作、操作号、代次、回合、原舰、事件号，空格多条件"></label> <span id="count"></span>
        <div class="scroll"><table><thead><tr><th>事件号及原始输出行</th><th>席位 / UTC</th><th>动作与结果</th><th>业务键</th><th>位置及脱敏事实</th></tr></thead><tbody>
        """);
        for(Event e:s.timeline){
            w.write("<tr id=\"r"+e.index+"\" data-seat=\""+e.g("seat")+"\"><td><a href=\"02-events/"+e.path+"\">"+e.id()+" #"+e.rawLine+"</a><br>"+linked(e)+"</td><td>"+e.g("seat")+" "+html(e.utcDate())+"</td><td>"+html(label(e))+"</td><td>"+html(focus(e)+" "+e.g("actor")+" 父 "+val(e.g("parent")))+"</td><td>"+html(loc(e)+" "+e.g("data"))+"</td></tr>");
        }
        w.write("""
        </tbody></table></div><script>
        const seat=document.getElementById('seat'),q=document.getElementById('q'),rows=[...document.querySelectorAll('tbody tr')];
        function filter(){let n=0,ws=q.value.toLowerCase().trim().split(/\\s+/);for(const tr of rows){tr.hidden=!!(seat.value&&seat.value!==tr.dataset.seat)||!ws.every(w=>tr.textContent.toLowerCase().includes(w));if(!tr.hidden)n++}document.getElementById('count').textContent=n+' 条'}
        seat.onchange=q.oninput=filter;filter()
        </script></body></html>
        """);
    }
    void table(Archive z,String name,Predicate<Event> include,String fields)throws IOException{
        z.put("03-topics/"+name+".csv",w->{
            head(w,"事件号,席位,运行段,UTC,专项,阶段,结果,原因,操作号,存档代,回合,原舰,直接父事件,同段父至本步ms,原证,诊断点,"+fields.replace(' ',',' )+",全部已采事实");
            var keys=fields.split(" ");
            for(Event e:s.timeline)if(include.test(e)){
                Event p=s.events.get(e.g("parent"));
                String elapsed=delta(p,e);
                var values=new ArrayList<Object>(List.of(e.id(),e.g("seat"),e.g("run"),e.utcDate(),cn(e.g("topic")),cn(e.g("stage")),cn(e.g("result")),cn(e.g("reason")),e.g("op"),e.g("generation"),e.g("round"),e.g("ship"),e.g("parent"),elapsed,original(e),e.g("point")));
                for(String k:keys)values.add(e.value(k));
                values.add(e.g("data"));csv(w,values.toArray());
            }
        });
    }
    String delta(Event p,Event e){
        if(p==null||!p.stream().equals(e.stream())||!a.compatible(e,p)||p.g("monoNs").isEmpty()||e.g("monoNs").isEmpty())return "";
        var d=new java.math.BigDecimal(e.g("monoNs")).subtract(new java.math.BigDecimal(p.g("monoNs")));
        return d.signum()<0?"":d.movePointLeft(6).toPlainString();
    }
    void specialized(Archive z)throws IOException{
        table(z,"01-start-battle",e->e.is("topic","START BATTLE INPUT MARK"),"profile mode preset seed size age system fuel supplies crew credits wolf kite targetId targetCount grantCount createCount distance reinforcements actor control trigger selected readyMs elapsedMs durationMs deadlineMs remainingMs waiting");
        table(z,"02-save-career",e->e.is("topic","SAVE CAREER"),"actor room conn saveGen genState id outcome complete sourceVersion target selection status changed before after decision world branch saveKind subtype subType sender receiver targetId msgSeq retry generated queued sent received processed cut cutRelation versionBefore versionAfter sideEffect applied dedup rebuildable basis budgetMs elapsedMs remainingMs recheck published pointer oldValid unlocked canContinue ackSeen allAck readback parentGeneration");
        table(z,"03-pause",e->e.is("topic","PAUSE")||!e.f("paused").isEmpty(),"actor layer before after held actual pauseSource pauseOwner holder requester scope overlap holders acquired released pausedBefore pausedAfter paused remaining controlReturned");
        table(z,"04-cr-repair",e->e.is("topic","CR BATTLE LOSS ASSET"),"actor ledger ledgerId battle payer role basis actual applied read written flagRead bodyRead outcome owner memberId mirrorId entityId trackerId nativeSource sourceBefore sourceAfter witness bound committed deployed reserve registered rosterCount baseCr effectiveCr tacticalCr damage disabled cost due paid owed actualDebit supplies repair repairAllowed repairExecuted retry receipt readback");
        table(z,"05-reward",e->e.is("topic","REWARD")||!e.f("eligible").isEmpty(),"owner item eligible committed deployed registered confirmed pool loot xp contract personal due paid paidBefore paidAfter receipt retry");
        table(z,"06-receipts",e->e.is("topic","SAVE CAREER REWARD CR LOSS ASSET"),"actor conn id outcome complete owner world branch versionBefore versionAfter written applied actualDebit readback published receiptSeen ackSeen allAck retry");
        z.put("03-topics/07-ready.csv",w->r.timing(this,w));
        z.put("03-topics/dictionary.txt",w->w.write("""
            V1 R2 · 原始流与所有视图均为 UTF-8。CSV 首行列名，已防止电子表格执行公式。识别号请按文本导入，原证以 02 JSONL 为准。
            v 版本，testId 本次编号，run 独立运行段，seq 段内递增序号，eventId=席位.运行段.序号，parent 明确父事件。
            utc UTC 时间，zone 偏移，monoNs 本段单调纳秒，clockErrorMs 跨席误差毫秒。跨段不得用单调时间相减。
            actor 行为者，owner 归属，authority 权威，sender/receiver 发送/接收，world/branch/room/conn/term 世界、分支、房间、连接代和任期。
            action 动作，op 业务号，generation 存档代次，round 战斗轮次，ship 原舰。匿名键只按同一语义关联，未采到不得猜测。
            topic 专项，stage 阶段，result 本步记录结果，reason 原因码，point 诊断点，source 版本源码位置，data 为 key=value 脱敏事实。
            sourceEvent 取值，writerEvent 写入，lastValidEvent 上次有效，causeEvent 显式原因。各自引用事件号，父子关系不自动证明因果。
            expected/actual 预期/实测，before/after 前后读数，basis 依据，check 子条件，rule 规则，evaluated 是否求值，exceptionAllowed 合法例外。
            *Ms 毫秒，*Ns 纳秒，count 和 *Count 次数，*Seq 序号。unit 明示计量，未注明的 CR、距离、费用沿原值，不推定百分数或币种。
            REWARD / POOL_DRAW 的 lostCount 表示已核对的原舰损失数。记录丢弃按 dropped、droppedCount、droppedEvents 依次取首个已知值。其他事件还可使用旧丢弃别名 lostCount。同一事件只计一次。
            cut 与采集切点关系，subtype 业务子类，sideEffect 实际副作用，dedup 去重，rebuildable 可重建，published 共同发布，ackSeen 见确认，allAck 全部确认。
            reserve 留队，deployed 实派，registered 已登记，rosterCount 本轮登记数，due 应承担，paid 已承担，owed 待付，actualDebit 实扣，receipt 回执，eligible 资格。
            PAYLOAD_CHECK 仅核安装。installedJar 主包、addonHash 单敌、dependencyHash 依赖、apiHash API、scriptHash 启动参数均为 SHA-256。旧 gameHash/hash 和 game/javaVersion 摘要只在该点按格式单列。java 仅版本。CLASS_LOADED 实载另核。
            conn 是连接代，generation 只指档代，与已记录的 saveGen 必须相同。genState 指对应档代观察状态。PREVIOUS_CUT 上次、CUT_READBACK 暂存、PUBLISHED_LOCAL 已发布待个人结果。id 检查点、op 请求分开，PERSONAL_RESULT 记房主登记、REPORT_ACCEPTED 记回读。SAVED、DEFERRED、ABANDONED 分别为写成回报、延期、放弃。complete 只指全员。
            ACT_EXECUTE 的 RETURN 核 outcome，ACT_RECEIPT 登记另核。sourceVersion、versionBefore、versionAfter、before、after、readback 分列。HOST_MANUAL、HOST_SCREEN 分来源，PAUSE_EFFECTIVE 只记已查询的合并值 actual。同一匿名 scopeId 内 holder 是持有状态，切换时仍可见上一次合并值。
            LOSS 战损、CR 战备、ASSET 资产回执。ledger 原账、payer 承担者、battle 战斗。战损内容与 applied 标志需逐点核写入、读取与重试。来源关联必须同席同轮同原舰、同一对象。不得用另一原舰补证。
            BOTH_READY 双席就绪、DIAG_READY 诊断就绪、CONTACT_READY 可接敌、CONTACT 或 ENGAGE 实际接敌。仅同场同段同席时基可计时。ROOM_READY、TARGET_CREATED、TARGET_RANGE 单列。
            空栏表示无可用值，不等于零或否。NOT_EVALUATED 短路未求值，NOT_TRIGGERED 明确未触发，NOT_OBSERVED 未采到，NO_ACCESS 无观察权限，NULL 已证空值，UNBOUND 尚未绑定，UNCHANGED 已采未变。
            """));
    }
    void integrity(Archive z,String cov)throws IOException{
        z.put("04-integrity/status.txt",w->w.write(summary()+cov+
            "\n仅按本次目录内约定的三席位流截至快照文件长度的 LF 闭合行导出。未读取用户完整存档、截图、原文日志或其他会话。\n"+
            "未见正常收尾只标未见，不能推断异常退出原因。最后完整行表示此刻可读，不能证明断电持久性。\n"+
            "带丢弃计数的事件 "+s.lossSignals+" 条。断号和丢弃为不同信号，不能相加，未合计丢失量，已剔除字段数 "+s.redactions+"。\n"+
            "manifest.tsv 覆盖除清单自身外全部文件，生成后逐项校验大小、SHA-256 及 CRC，ZIP 摘要由调用端另存。\n"));
        z.put("04-integrity/segments.csv",w->{
            head(w,"席位及运行段,原分段,快照字节,实际读取字节,最后闭合行结束偏移,尾部未纳入字节,输入闭合行,未收录行,有证记录数,首事件,末次可用事件,末次UTC");
            for(var c:s.chunks){
                var l=c.events;Event end=l.isEmpty()?null:l.get(l.size()-1);
                csv(w,c.stream,c.path,c.bytes,c.seen,c.end,Math.max(0,c.bytes-c.end),c.lines,c.bad,l.size(),l.isEmpty()?"":l.get(0).id(),end==null?"":end.id(),end==null?"":end.utcDate());
            }
        });
        z.put("04-integrity/environment.csv",w->{
            head(w,"席位,运行段,构建,事件号,安装摘要,实载主JAR,附加包,配置,依赖,游戏,Java,模式,跨席误差ms,原证,环境事实,实际对象,制品,API摘要,启动参数摘要,前值事件,诊断点");
            for(Event e:s.timeline)if(e.is("topic","SESSION")||e.is("point","PAYLOAD_CHECK ENABLED_CONFIG INSTALL_COMPARE CLASS_LOADED")||!e.first("loadedJar","installedJar","clockErrorMs").isEmpty()){
                boolean install=e.is("point","PAYLOAD_CHECK");
                boolean installed=install||e.is("point","ENABLED_CONFIG INSTALL_COMPARE");
                csv(w,e.g("seat"),e.g("run"),e.g("build"),e.id(),e.first("installedJar","installHash"),installed?"":e.first("loadedJar","loadedSha","loadedHash"),e.first("addonJar","addon","addonHash"),e.first("configHash","config"),e.first("dependencyHash","dependencies"),install?e.f("gameVersion"):e.first("gameVersion","game"),install?e.f("java"):e.first("java","javaVersion"),e.first("profile","mode"),e.f("clockErrorMs"),original(e),e.g("data"),e.role(),e.artifact(),
                    install?e.first("apiHash","gameHash","apiJarHash","game"):"",install?e.first("scriptHash","hash","vmHash","vmScriptHash","javaVersion"):"",e.f("priorEvent"),e.g("point"));
            }
        });
    }
    void symbols(Archive z)throws IOException{
        z.put("05-code/points.csv",w->{
            head(w,"构建,点号,位置,规则,事件号,原证,时间线展示序,关联分组,来源");
            for(Event e:s.timeline)csv(w,e.g("build"),e.g("point"),e.code,e.ruleAt,e.id(),original(e),e.index,linked(e),!e.g("source").isEmpty()?"原事件":!e.code.isEmpty()?"同版点表":"未证");
            for(var row:s.points.entrySet())if(!s.seenPoints.contains(row.getKey())&&!s.conflicting.contains(row.getKey())){
                var p=row.getValue();csv(w,p.build(),p.name(),p.code(),p.rule(),"","","","","静态点表，未采到事件");
            }
        });
        z.put("05-code/state-stack.csv",w->{
            head(w,"事件号,父事件,值来源,写入事件,最近有效值事件,前值,后值,读回,异常类,脱敏栈,位置,原证,脱敏事实,前值事件,连接代,存档代,存档阶段,实际对象,制品,栈截断");
            for(Event e:s.timeline)if(!e.first("priorEvent","generation","conn","exception","stack","before","after","readback","sourceEvent","writerEvent","lastValidEvent").isEmpty()||e.is("topic","ERROR"))
                csv(w,e.id(),e.g("parent"),e.f("sourceEvent"),e.f("writerEvent"),e.f("lastValidEvent"),e.f("before"),e.f("after"),e.f("readback"),e.g("exception"),e.g("stack"),e.code,original(e),e.g("data"),e.f("priorEvent"),e.f("conn"),e.g("generation"),e.generationScope(),e.role(),e.artifact(),e.first("stackTruncated","truncated"));
        });
        z.put("05-code/rules.txt",w->{
            w.write("""
            本地规则 V1 · R2 · 所有判断以输入时已记录的业务值为界。未调用游戏对象，不调整预算。
            RULE_MISMATCH 明示规则、已求值、无例外且预期与实测不同。数值按十进制相等比较，其他枚举完全比较，仅用于明示相等约定。缺条件时降为 VALUE_DIFFERENCE。
            ROSTER_COUNT 同轮原舰已实派、身份唯一、授权有效、采集结束、明确要求纳入且无排除时登记应恰一次。RESERVE_DEBIT 仅针对明确留队且本轮未部署却按出战项实扣，无合法例外的记录。
            OWNER_DEBIT_UNKNOWN 原舰核对点缺少实际收费依据，单独保留原单与角色。DEBIT_UNPROVEN 逐笔实扣、原账、承担者、同席同轮原舰、计费依据或无例外条件缺失。不能将战术值、汇总差或未知当成扣款。
            ACT_RESULT_UNKNOWN 仅有登记。ACT_OUTCOME_UNKNOWN 调用结果未证。PENDING 仍在处理，ACK_UNKNOWN 未见确认，CONFIRMED_FAILURE 明确放弃，SEAT_CONFIRMED 本席已确认。均以同段同单同检查点为限。
            前值须有已知对象且同版本同段同点，启动还核配置、实际席与制品。同步父查询可以另有对象，不能自动认作上次读数。后续显示只取同对象显式直接子事件。
            EXCEPTION、OBSERVED_FAILURE、DEADLINE 仅报告已见异常、失败及期限分支。DECISION 和 CONFLICT_GUARD 分开列举拦截与有据冲突保护。保护本身不判缺陷。
            RECEIVE_UNKNOWN、ACK_UNKNOWN、PAUSE_SCOPE 和 UNKNOWN 均是证据边界。跨席用明确引用或同业务唯一配对，不能用时差、舰名、同键不同轮次补证。
            分组限定同席同段、同版本、点位、操作、代次、回合、原舰、原因与规则。无操作号独列。前后关系仅沿兼容显式引用，关联不等于因果。跨段冷读另核原档标识。
            业务规则和真实异常来源以本版点位及事件为准。以下为内置术语，未知代码保留原枚举。
            """);
            for(var row:labels.entrySet())w.write(row.getKey()+"\t"+row.getValue()+"\n");
        });
    }
}
