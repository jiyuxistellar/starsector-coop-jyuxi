package coop.presence;

import java.io.*;
import java.time.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.regex.Pattern;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Local opt-in observer. No game objects cross the writer queue. No messages or untrusted text. */
public final class Flight {
    private Flight() {}
    private static final Pattern CODE=Pattern.compile("[A-Z][A-Z0-9_]{0,75}");
    private static final Pattern KEY=Pattern.compile("[a-zA-Z][a-zA-Z0-9_]{0,39}");
    private static final Pattern HEX=Pattern.compile("[a-f0-9]{64}");
    private static volatile Sink sink;
    private static final Set<String> seats=Set.of("H","G","LOCAL");
    private static final ThreadLocal<MessageDigest> digest=ThreadLocal.withInitial(()->{
        try{return MessageDigest.getInstance("SHA-256");} catch(Exception e){throw new IllegalStateException();}
    });
    // Only a synchronous collection may supply a cut relation. Never match by proximity.
    private static final ThreadLocal<String> collecting=new ThreadLocal<>(), cause=new ThreadLocal<>();
    public static void endRegistration(){cause.remove();}
    private static final ThreadLocal<String> inbound=new ThreadLocal<>();
    public static String receive(String room,String sender,long seq){
        if(!on())return null;
        String old=inbound.get();
        inbound.set(hash("op",message(room,sender,seq)));return old;
    }
    public static void received(String old){if(old==null)inbound.remove();else inbound.set(old);}
    public static boolean registration(){return on()&&cause.get()!=null;}
    public static void enter(String request){if(on())collecting.set(hash("op",request));}
    public static void leave(){collecting.remove();}
    public static String message(String room,String sender,long seq){
        if(!on()||room==null||room.isEmpty()||sender==null||sender.isEmpty()||seq<0)return "";
        return "M|"+hash("room",room)+"|"+hash("actor",sender)+"|"+seq;
    }
    public static boolean on(){return sink!=null;}
    public static String hash(String domain,String value){
        var w=sink;
        if(w==null||value==null||value.isEmpty())return "";
        try {return HexFormat.of().formatHex(digest.get().digest((w.id+"|"+domain+"|"+value).getBytes(StandardCharsets.UTF_8)),0,10);}
        catch(RuntimeException|LinkageError e){return "";}
    }
    public static String ref(Object obj){return obj==null?"NULL":hash("ref",Integer.toHexString(System.identityHashCode(obj)));}
    public static String code(String text){return text!=null && CODE.matcher(text).matches()?text:"UNKNOWN";}
    public static boolean plain(Path p){
        try {
            Path norm=p.toAbsolutePath().normalize();
            return Files.isDirectory(norm,NOFOLLOW_LINKS)&&norm.toRealPath().equals(norm)&&!Files.isSymbolicLink(norm);
        }catch(Exception e){return false;}
    }
    public static boolean active(Path folder,String id) {
        try {
            Path marker=folder.resolve("record.on");
            return plain(folder)&&Files.isRegularFile(marker,NOFOLLOW_LINKS)&&Files.size(marker)==32&&Files.readString(marker).equals(id);
        }catch(Exception e){return false;}
    }
    private static boolean hookInstalled;
    public static synchronized void start(Path folder,String seat,String build){
        if(sink!=null)return;
        try {
            String id=folder.getFileName().toString();
            if(!id.matches("[0-9a-f]{32}")||!build.matches("[0-9a-f]{12}")||!seats.contains(seat)
                ||!folder.getParent().endsWith("sessions")||!active(folder,id)||!plain(folder.resolve(seat)))return;
            Sink w=new Sink(id,seat,build,folder);
            w.worker.start();sink=w;
            try {if(!hookInstalled){Runtime.getRuntime().addShutdownHook(new Thread(Flight::finish,"coop-flight-flush"));hookInstalled=true;}}
            catch(RuntimeException ignored){}
            log("SESSION","RECORD_OPEN","START","OK","OPT_IN","","","","","java",Runtime.version().feature());
        }catch(Exception|LinkageError ignored){sink=null;}
    }
    public static synchronized Thread detach(){
        Sink w=sink;
        if(w==null)return null;
        log("SESSION","RECORD_CLOSE","STOP","INFO","REQUESTED","","","","");
        sink=null;w.close=true;
        return w.worker;
    }
    public static void finish(){
        Thread worker=detach();
        if(worker==null)return;
        try{worker.join(800);}catch(InterruptedException e){Thread.currentThread().interrupt();}
    }
    public static void link(String status,String role,int count){
        try{Sink w=sink;if(w!=null){
            String x=code(status)+"_"+code(role);
            if(!w.link.equals(x)||count!=w.members){
                w.link=x; w.members=count;
                log("SESSION","NET_STATE","READ","INFO","PUMP","","","","","state",code(status),"role",code(role),"players",count);
            }
        }}catch(RuntimeException|LinkageError ignored){}
    }
    private static String value(Object o){
        if(o==null)return "NULL";
        if(o instanceof Double dv&&!Double.isFinite(dv)||o instanceof Float fv&&!Float.isFinite(fv))return "UNAVAILABLE";
        if(o instanceof Boolean || o instanceof Integer || o instanceof Long || o instanceof Byte ||
           o instanceof Float || o instanceof Double || o instanceof Short)return o.toString();
        if(o instanceof Enum<?> e)return code(e.name());
        if(o instanceof String s){
            if(s.isBlank())return "UNKNOWN";
            if(CODE.matcher(s).matches()||HEX.matcher(s).matches()||s.matches("[a-f0-9]{20}"))return s;
            return hash("opaque",s);
        }
        return "UNAVAILABLE";
    }
    private static String safeFrame(StackTraceElement el){
        String c=el.getClassName();
        if(!c.matches("(coop|internal.p5.start|desk|com.fs.starfarer|java|jdk|org.lwjgl|org.json)\\.[\\w.$]+"))return "external";
        String method=el.getMethodName();
        return c+"."+(method.matches("[\\w$<>]+")?method:"other")+"#"+el.getLineNumber();
    }
    private static String where(){
        return StackWalker.getInstance().walk(s->s.filter(f->(!f.getClassName().startsWith(Flight.class.getName()) || switch (f.getMethodName()) {
                case "start","finish","run" -> true;
                default -> false;
            }) && !f.getClassName().endsWith(".CoopLog") && f.getLineNumber()>0)
            .findFirst().map(f->safeFrame(f.toStackTraceElement())).filter(v->!v.equals("external")).orElse(""));
    }
    private static String type(Throwable e){
        String s=e.getClass().getName();
        return s.matches("(java|javax|jdk|coop|internal.p5.start|com.fs.starfarer|org.lwjgl|org.json)\\.[\\w.$]+")?s:"OtherException";
    }
    private static String stack(Throwable t,boolean[] omissions) {
        StringJoiner s=new StringJoiner("|");
        int n=0;boolean shortStack=false;
        for(int i=0;t!=null && i<12 && n<125;i++,t=t.getCause()){
            s.add((i==0?"":"causedBy=")+type(t));n++;
            for(var el:t.getStackTrace()){
                if(n>=125){shortStack=true;break;}
                String fr=safeFrame(el);
                if(el.getLineNumber()>0&&!fr.equals("external")){s.add(fr);n++;}else shortStack=true;
            }
        }
        omissions[0]=shortStack||t!=null;
        return s.toString();
    }
    private static boolean changed(String key,String value) {
        Sink w=sink;if(w==null)return false;
        synchronized(w.samples){
            if(w.samples.size()>=4096)w.samples.remove(w.samples.keySet().iterator().next());
            return !value.equals(w.samples.put(key,value));
        }
    }
    /** One verification call, never global state. The pair check is not a publication.
     * Only a matching v3 request can label a cold sequence as a shared generation. */
    public static final class Cold {
        private String kind="UNKNOWN", request="", marker="";
        private Long generation;
        public void pair(String type,String key,long sequence,String value,boolean matched){
            kind=type;
            request=key==null || key.isBlank() ? "" : key;
            if(matched && type.equals("SHARED") && !request.isEmpty()) generation=sequence;
            if(value!=null) marker=hash("marker",value.substring(0,64)); // validated digest prefix
            log("SAVE","COLD_PAIR","CHECK",!matched?"HOLD":value==null?"INFO":"OK",
                    !matched?"PAIR_MISMATCH":value==null?"NO_MARKER":"PAIR_MATCH",request,"","","",
                    "saveKind",kind,value==null?"validation":"matched",value==null?(matched?"BOTH_ABSENT":"ORPHAN_GENERATION"):matched,
                    "saveGeneration",generation,
                    value==null?null:"saveId",marker);
        }
        public void domain(String key,String stamp){
            if(!stamp.startsWith("text/"))return;
            if(key.equals("coop.campaignId") || key.equals("coop.world.lineage.v1")){
                boolean world=key.equals("coop.campaignId");
                log("SAVE","COLD_DOMAIN","READ","INFO",world?"CAMPAIGN_STAMP":"LINEAGE_STAMP",request,"","","",
                        "saveId",marker,world?"worldId":"branch",hash(world?"campaignStamp":"lineageStamp",stamp));
            }
        }
        public void skipped(String reason){
            log("SAVE","WORLD_CHECK","CHECK","SKIP",reason,request,"","","","saveKind",kind,
                    marker.isEmpty()?null:"saveId",marker,"saveGeneration",generation,
                    "evaluated",false,"comparison","NOT_EVALUATED");
        }
        public void compared(String expected,String actual,boolean same,String reason){
            log("SAVE","WORLD_CHECK","CHECK",same?"OK":"HOLD",reason,request,"","","",
                    "saveKind",kind,marker.isEmpty()?null:"saveId",marker,"saveGeneration",generation,
                    "world",hash("worldState",expected),"observed",hash("worldState",actual),
                    "evaluated",true,"comparison",same?"MATCH":"MISMATCH","verified",same);
        }
    }
    public static boolean resume(boolean ok) {
        log("SAVE","EXISTING_CR_GUARD","CHECK",ok?"OK":"HOLD","AS_READ","","","","","verified",ok);
        return ok;
    }
    public static void hull(String id,Object member,float cr,float hp,String fit,String hullId) {
        try{
            String type=hullId==null?"UNKNOWN":hullId.equals("wolf")?"WOLF":hullId.equals("kite")?"KITE":"OTHER";
            String digest=hash("fit",fit),m=ref(member);
            if(changed("hull"+m,cr+"/"+hp+"/"+digest+"/"+hash("ship",id)))
                log("CR","FLEET_SNAPSHOT","CHANGE","INFO","CAPTURE_ONLY","","","",id,"member",m,"hp",hp,"cr",cr,"kind",type,"observed",digest);
        }catch(RuntimeException|LinkageError ignored){}
    }
    public static void readiness(Object member,Float base,Float effective,float selected){
        try{
            String m=ref(member);
            if(changed("cr"+m,base+"/"+effective+"/"+selected))
                log("CR","FLEET_CR","CHANGE","INFO","EXISTING_READ","","","","","member",m,"base",base,"effective",effective,"cr",selected);
        }catch(RuntimeException|LinkageError ignored){}
    }
    public static void selection(Object engine,Map<String,?> owned,Map<String,?> selected){
        try{
            String e=ref(engine);
            for(var entry:owned.entrySet()){
                String id=entry.getKey();
                if(id==null)continue;
                boolean yes=selected.containsKey(id);
                String m=ref(entry.getValue());
                if(changed("sel"+e+hash("ship",id),m+"/"+yes))
                    log("BATTLE","DEPLOY_SELECTION","READ","INFO",yes?"SELECTED":"NOT_SELECTED_HERE","","","",id,"engine",e,"member",m,"selected",yes);
            }
        }catch(RuntimeException|LinkageError ignored){}
    }
    /** No exception message, player labels, arbitrary thread name, payload, paths or files. */
    public static void caught(String point,String next,Throwable t){
        if(!on()||t==null)return;
        try{put("ERROR",point,"CATCH","FAIL",next,"","","","",t,new Object[0]);}
        catch(RuntimeException|LinkageError ignored){}
    }
    public static void log(String topic,String point,String stage,String result,String reason,String op,String round,String actor,String ship,Object... facts){
        if(!on())return;
        try{put(topic,point,stage,result,reason,op,round,actor,ship,null,facts);}
        catch(RuntimeException|LinkageError ignored){Sink w=sink;if(w!=null)w.dropped.incrementAndGet();}
    }
    // Observe each evaluated term exactly once. Never evaluate a skipped term to populate a trace.
    private record Frame(String round,long frame,boolean first){}
    private static final ThreadLocal<Frame> context=new ThreadLocal<>();
    public static void frame(String round,long frame,boolean missing){if(on())context.set(new Frame(round,frame,missing));}
    public static void endFrame(){if(context.get()!=null)context.remove();}
    public static boolean term(String point,boolean value) {
        if(on()){
            Frame f=context.get();
            log("BATTLE",point,"EVALUATED","INFO","SHORT_CIRCUIT","",f==null?"":f.round,"","","value",value,"frame",f==null?null:f.frame,"first",f==null?null:f.first,"evaluated",true);
        }
        return value;
    }
    public static boolean equality(boolean same) {
        if(on())log("CAREER","POLL_COMPARISON","CHECK","INFO",same?"SAME":"CHANGED","","","","","same",same);
        return same;
    }
    public static void changeFlagForCr(String reason,boolean active){
        if(on() && changed("ledgerActive",reason+"/"+active))log("CR","CR_ACTIVE","CHANGE","INFO",reason,"","","","","active",active);
    }
    public static void changeFlag(String point,boolean flag) {
        Sink w=sink;
        if(w!=null && !Objects.equals(w.switches.put(point,flag),flag))log("PAUSE",point,"CHANGE","INFO","SCOPE_ONLY","","","","","held",flag);
    }
    public static <T>T source(String point,T actual,T expected,String key,String round,String owner,String id){
        if(on())log("BATTLE",point,"READ",actual==expected?"OK":"SKIP",actual==null?"SOURCE_NULL":actual==expected?"EXACT_REF":"OTHER_REF",key,round,owner,id,"source",ref(actual),"expected",ref(expected));
        return actual;
    }
    public static <T> T absent(String point){
        if(on()){
            Frame f=context.get();
            log("BATTLE",point,"FILTER","SKIP","NO_WITNESS","",f==null?"":f.round,"","","frame",f==null?null:f.frame);
        }
        return null;
    }
    public static void roster(String point,String round,Set<String> ids){
        if(on())try {
            if(ids.isEmpty())log("REWARD",point,"READ","INFO","EMPTY","",round,"","");
            for(String player:ids)log("REWARD",point,"READ","OK","ELIGIBLE","",round,player,"","count",ids.size());
        }catch(RuntimeException|LinkageError ignored){}
    }
    public static Float number(String s){
        if(s!=null)try{return Float.valueOf(s);}catch(RuntimeException ignored){}
        return null;
    }
    public static void config() {
        Sink w=sink;if(w==null)return;
        try{
            Path p=w.dir.resolve("expected.sha");
            if(!plain(w.dir)||!Files.isRegularFile(p,NOFOLLOW_LINKS)||Files.size(p)>420)return;
            var expected=Files.readString(p).split(" ");
            Path config=Path.of("").toAbsolutePath().getParent().resolve("mods/enabled_mods.json");
            if(expected.length!=5||!plain(config.getParent())||!Files.isRegularFile(config,NOFOLLOW_LINKS)||Files.size(config)>262144)return;
            String sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(config)));
            boolean same=expected[4].equals(sha);
            log("SESSION","CONFIG_READ","READ",same?"OK":"HOLD","FILE_AT_MOD_LOAD","","","","","configHash",sha,"matched",same);
        }catch(Exception|LinkageError ex){caught("CONFIG_GAP","NO_HASH",ex);}
    }
    public static void loaded(Class<?> type,String kind){
        if(!on())return;
        try {
            String entry=type.getName().replace('.','/')+".class";
            String sum;
            try(InputStream in=type.getResourceAsStream("/"+entry)){
                sum=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(in.readAllBytes()));
            }
            String jar="";
            try {
                var url=type.getProtectionDomain().getCodeSource().getLocation();
                if(url!=null && "file".equals(url.getProtocol())){
                    Path file=Path.of(url.toURI()).normalize();
                    Path mods=Path.of("").toAbsolutePath().getParent().resolve("mods");
                    if(file.startsWith(mods)&&plain(file.getParent())&&Files.isRegularFile(file,NOFOLLOW_LINKS)
                        &&file.getFileName().toString().endsWith(".jar")&&Files.size(file)<200_000_000L){
                        MessageDigest md=MessageDigest.getInstance("SHA-256");
                        try(InputStream stream=Files.newInputStream(file,NOFOLLOW_LINKS)){
                            byte[] buf=new byte[65536];int n;
                            while((n=stream.read(buf))>0)md.update(buf,0,n);
                        }
                        jar=HexFormat.of().formatHex(md.digest());
                    }
                }
            }catch(Exception|LinkageError ignored){}
            Sink w=sink;
            if(w!=null)w.compare(kind,jar);
            log("SESSION","CLASS_LOADED","READ",jar.isEmpty()?"UNKNOWN":"OK",kind,"","","","","artifact",kind,"hash",sum,kind.equals("MAIN")?"loadedJar":kind.equals("SINGLE")?"addonHash":"dependencyHash",jar);
        }catch(Exception|LinkageError e){caught("CLASS_UNREADABLE","NO_HASH",e);}
    }
    private static String asKey(String key){
        return switch(key){
            case "lossCount" -> "lostCount";
            case "radius" -> "threshold";
            case "range" -> "limit";
            case "resolved" -> "complete";
            case "restore" -> "requester";
            case "submitted" -> "committed";
            case "shared" -> "scope";
            case "ageMs" -> "durationMs";
            case "api" -> "apiHash";
            case "asked" -> "requester";
            case "asset" -> "item";
            case "assetField" -> "key";
            case "assets" -> "amount";
            case "batch" -> "phase";
            case "body" -> "entity";
            case "capMs" -> "timeoutMs";
            case "checkpoint" -> "id";
            case "choice" -> "selection";
            case "code" -> "classCode";
            case "cutMs" -> "startedMs";
            case "effects" -> "sideEffects";
            case "elapsedNs" -> "elapsedMs";
            case "enabled" -> "active";
            case "eventCount" -> "count";
            case "expectedVersion" -> "oldVersion";
            case "fit" -> "observed";
            case "forks" -> "dependencyHash";
            case "gate" -> "check";
            case "guest" -> "remote";
            case "hasBaseline" -> "prior";
            case "home" -> "fleet";
            case "host" -> "local";
            case "installedAddon" -> "addonHash";
            case "keyHeld" -> "held";
            case "limitMs" -> "budgetMs";
            case "limitNs" -> "budgetMs";
            case "manual" -> "callback";
            case "match" -> "matched";
            case "max" -> "limit";
            case "mayDefer" -> "permittedSkip";
            case "newer" -> "changed";
            case "nowMs" -> "timeMs";
            case "offset" -> "previous";
            case "opResultPresent" -> "found";
            case "outcomes" -> "result";
            case "paired" -> "matched";
            case "parked" -> "held";
            case "peer" -> "receiver";
            case "peers" -> "participants";
            case "penalty" -> "debit";
            case "pilot" -> "selector";
            case "players" -> "count";
            case "prepare" -> "ready";
            case "proof" -> "basis";
            case "publish" -> "published";
            case "rc8" -> "gameVersion";
            case "reason" -> "reasonCode";
            case "rebuild" -> "rebuildable";
            case "recorded" -> "written";
            case "records" -> "count";
            case "remainingNs" -> "remainingMs";
            case "requestSeq" -> "seqNo";
            case "retreat" -> "retreated";
            case "rev" -> "version";
            case "revised" -> "changed";
            case "rows" -> "count";
            case "screen" -> "layer";
            case "seat" -> "actor";
            case "seats" -> "participants";
            case "seq" -> "msgSeq";
            case "single" -> "preset";
            case "slot" -> "n";
            case "snapshotPart" -> "segment";
            case "state" -> "status";
            case "submit" -> "committed";
            case "success" -> "ok";
            case "tactical" -> "tacticalCr";
            case "total" -> "amount";
            case "unbound" -> "bindingBefore";
            case "unresolved" -> "pending";
            case "verdict" -> "decision";
            case "vm" -> "scriptHash";
            case "withdrawn" -> "removed";
            case "worldState" -> "worldId";
            case "writing" -> "active";
            case "action" -> "actionKind";
            case "revision" -> "sourceVersion";
            default -> key;
        };
    }
    private static void put(String topic,String point,String stage,String result,String reason,String op,String round,String actor,String ship,Throwable error,Object[] facts){
        Sink w=sink;if(w==null)return;
        StringBuilder data=new StringBuilder(), scope=new StringBuilder();String gen="";
        boolean hasSeat=false, hasTarget=false, hasConfig=false;
        String profile="",artifact="",checkpoint="";
        boolean[] omissions=error==null?null:new boolean[1];
        String chain=error==null?"":stack(error,omissions);
        for(int i=0;i+1<facts.length;i+=2){
            if(!(facts[i] instanceof String key)||!KEY.matcher(key).matches())continue;
            String scalar=value(facts[i+1]);
            if(key.equals("saveGeneration")){
                if(facts[i+1] instanceof Number && !scalar.startsWith("-"))gen=hash("generation",scalar);
                continue;
            }
            if(key.equals("conn")&&(facts[i+1]==null||scalar.startsWith("-")))continue;
            if(key.equals("unbound")&&facts[i+1] instanceof Boolean v)scalar=String.valueOf(!v);
            if(key.endsWith("Ns")&&facts[i+1] instanceof Number n)scalar=Double.toString(n.doubleValue()/1_000_000d);
            if(data.length()>0)data.append(' ');
            // A previous reading is evidence only within the same known identity.
            // Retain the coarser change key to record disappearance and reappearance.
            String field=asKey(key);
            if(field.equals("id")&&facts[i+1] instanceof Number n&&n.longValue()>0)checkpoint=scalar;
            if(field.equals("actor"))hasSeat=scalar.equals("H")||scalar.equals("G1");
            if(field.equals("profile"))profile=scalar;
            if(field.equals("artifact"))artifact=scalar;
            if(field.equals("config")||field.equals("configHash"))hasConfig=HEX.matcher(scalar).matches();
            if(field.equals("target")||field.equals("member")||field.equals("engine")||field.equals("scopeId")||field.equals("holder"))
                hasTarget|=scalar.matches("[a-f0-9]{20}");
            // The effective holder changes on the same coordinator. Keep its scope identity.
            if(!(field.equals("holder")&&topic.equals("PAUSE")&&point.equals("PAUSE_EFFECTIVE")))switch(field){
                case "actionId","actor","artifact","battle","battleId","branch","branchId","classCode",
                     "config","configHash","conn","controlId","dialogId","engine","entity","fleet",
                     "generation","holder","id","item","ledger","ledgerId","member","memberId",
                     "mirror","mode","objectId","op","original","owner","payer","peer",
                     "preset","profile","publishedGen","receiver","room","roomId","round","saveGen","saveId",
                     "sceneId","scope","scopeId","selection","ship","sourceVersion","stagedGen","target",
                     "targetId","taskId","term","tracker","trackerId","tx","world","worldId" ->
                    scope.append('/').append(field).append('=').append(scalar);
            }
            data.append(asKey(key)).append('=').append(scalar);
        }
        if(topic.equals("SAVE") && (!blank(op)||point.equals("PREVIOUS_CUT"))){
            String request=hash("op",op), genState="";
            synchronized(w.stagedGenerations){
                // Readback may validate a just-staged marker. Only the host's existing
                // publication with a specific checkpoint can connect a personal result.
                if(point.equals("CUT_READBACK")&&!gen.isEmpty()){
                    genState="STAGED";
                    if(w.stagedGenerations.size()>=64){
                        String first=w.stagedGenerations.keySet().iterator().next();
                        w.stagedGenerations.remove(first);w.publications.remove(first);
                    }
                    w.stagedGenerations.put(request,gen);w.publications.remove(request);
                }else if(point.equals("PREVIOUS_CUT"))genState="PREVIOUS";
                else if(point.equals("COLD_PAIR")||point.equals("WORLD_CHECK"))genState="COLD";
                else if(point.equals("CUT_FINISH")&&reason.equals("ABORT")){
                    w.stagedGenerations.remove(request);w.publications.remove(request);
                }else if(point.equals("HOST_PUBLICATION")||point.equals("PUBLISHED_LOCAL")){
                    gen=w.stagedGenerations.getOrDefault(request,"");
                    genState="PUBLISHED";
                    if(point.equals("PUBLISHED_LOCAL")&&!checkpoint.isEmpty()&&!gen.isEmpty())
                        w.publications.put(request,checkpoint);
                }else if((point.equals("REPORT_ACCEPTED")||point.equals("PERSONAL_RESULT"))
                        &&!checkpoint.isEmpty()&&checkpoint.equals(w.publications.get(request))){
                    gen=w.stagedGenerations.getOrDefault(request,"");genState="PUBLISHED";
                }
            }
            if(!gen.isEmpty())data.append(" saveGen=").append(gen).append(" genState=").append(genState);
        }
        // Only non-secret, randomly generated common-save transaction UUIDs may
        // produce a cross-machine comparison key. Never correlate by player or room.
        if("SAVE".equals(topic)&&op!=null&&op.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
                &&switch(point){
                    case "CUT_INSPECT","CUT_READBACK","CUT_FINISH","GUEST_HOLD","GUEST_ACCEPT","GUEST_RELEASE",
                         "HOST_PUBLICATION","PUBLISHED_LOCAL","PUBLICATION_IN","REPORT_ACCEPTED",
                         "PERSONAL_RESULT","COLD_PAIR","WORLD_CHECK" -> true;
                    default -> false;
                }){
            var id=digest.get().digest(("Coop/diagnostic/common-save/v1/"+op).getBytes(StandardCharsets.UTF_8));
            if(!data.isEmpty())data.append(' ');
            data.append("requestId=").append(HexFormat.of().formatHex(id,0,10));
        }
        String received=inbound.get();
        if(received!=null&&!received.isEmpty()&&("CAREER".equals(topic)||error!=null))data.append(" trigger=").append(received);
        String current=collecting.get();
        if(current!=null&&!current.isEmpty()&&("SAVE".equals(topic)||"CAREER".equals(topic)||error!=null))
            data.append(" cut=").append(current).append(" cutRelation=SYNCHRONOUS_COLLECTION");
        if(stage.equals("CHANGE")&&(topic.equals("PAUSE")||point.equals("FRAME_ENTERED"))&&!changed("level"+point+scope,data.toString()))return;
        String src=where();
        String tail=attr("topic",code(topic))+attr("point",code(point))+attr("stage",code(stage))
            +attr("result",code(result))+attr("reason",code(reason))+attr("source",src)
            +attr("op",hash("op",op))+attr("round",hash("round",round))+attr("ship",hash("ship",ship))
            +attr("actor",hash("actor",actor))+attr("generation",gen)+(error==null?"":attr("exception",type(error))+attr("stack",chain));
        String key=topic+"/"+point+"/"+hash("op",op)+"/"+hash("round",round)+"/"+hash("ship",ship)+"/"+hash("actor",actor);
        String changeKey=point.equals("PILOT_MODE")||point.equals("SINGLE_GATE")?topic+"/"+point+"/"+hash("round",round):key;
        // A method name alone is not an object identity. Never pair unrelated reads.
        boolean linkable=(hasTarget||!blank(op)||!blank(round)||!gen.isEmpty())
                && (blank(ship)||(!blank(actor)&&!blank(round))) && !topic.equals("INPUT");
        boolean hasProfile=profile.equals("V")||profile.equals("D");
        if(topic.equals("SESSION")){
            linkable=switch(point){
                case "PAYLOAD_CHECK","ENABLED_CONFIG" -> hasSeat&&hasProfile;
                case "D_DEPENDENCY" -> hasSeat && profile.equals("D") && !blank(op);
                case "INSTALL_COMPARE","CLASS_LOADED" -> hasProfile&&(!w.seat.equals("launcher")||hasSeat)
                        && artifact.matches("MAIN|SINGLE|FORKS|API|SCRIPT|VM")&&!blank(reason)&&!reason.equals("UNKNOWN");
                case "CONFIG_READ","RUNTIME_CONFIG","MOD_EFFECTIVE" -> !w.seat.equals("launcher")&&(hasConfig||hasProfile);
                default -> false;
            };
            scope.append("/object=").append(reason);
        }
        if(error!=null){
            data.append(" caught=true downgrade=").append(code(reason)).append(" truncated=").append(omissions[0]);
        }
        w.offer(changeKey,linkable?key+"/"+gen+scope:null,tail,data.toString().strip(),stage.equals("CHANGE"),error!=null||result.equals("FAIL")||result.equals("HOLD"),topic.equals("INPUT"));
    }
    private static boolean blank(String s){return s==null||s.isEmpty();}
    /** No callback, no application state and no user-entered text held here. */
    public static boolean first(String domain,String id) {
        Sink w=sink;if(w==null||blank(id))return false;
        return changed(domain+"/"+hash("op",id),"seen");
    }
    public static String saveOutcome(String value){
        if ("saved".equals(value))return "SAVED";
        if ("deferred".equals(value))return "DEFERRED";
        if ("abandoned".equals(value))return "ABANDONED";
        return "UNKNOWN";
    }
    /** Identity-preserving observation of a boolean already evaluated at its call site. */
    public static boolean check(String topic,String point,String reason,String op,String round,String actor,String ship,boolean value){
        if(on())log(topic,point,"VERIFY",value?"OK":"HOLD",reason,op,round,actor,ship,"expected",true,"actual",value);
        return value;
    }
    public static boolean blocker(String topic,String point,String reason,String op,String round,String actor,String ship){
        if(on())log(topic,point,"CHECK","HOLD",reason,op,round,actor,ship,"shortCircuit",true);
        return false;
    }
    public static String outcome(String value){
        if(value==null)return "UNKNOWN";
        return switch(value){
            case "ACCEPTED","DECLINED","REFUSED","APPLIED","RETRY","PENDING","REVIEW","WAIT","FAILED","DENIED","REJECTED","OK","ACTIVE","READY","STARTING","PAY","COMPLETED","APPLYING" -> value;
            case "已接取原生行星调查委托" -> "SURVEY_ACCEPTED";
            case "调查委托已变化","原生委托已变化","报价已失效","原生委托已离开任务队列","发布人或交货条件已变化" -> "STALE";
            case "该委托属于其他玩家","委托未接取" -> "DENIED";
            case "本人已接取旧式采购委托" -> "PROCUREMENT_ACCEPTED";
            case "正在核对本人的采购货物" -> "PROCUREMENT_CHECK";
            case "执行状态待核对" -> "PENDING_REVIEW";
            case "可用操作已变化，请刷新" -> "STALE";
            case "请求编号冲突" -> "CONFLICT";
            default -> "OTHER";
        };
    }
    public static void observeCard(String player,String target,String state,String revision){
        Sink w=sink;if(w==null)return;
        String key=hash("actor",player)+"/"+hash("target",target);
        String rev=hash("rev",revision),stateKey=hash("card-state",state);
        synchronized(w.views){
            String v=rev+"/"+stateKey;
            if(w.views.size()>1024)w.views.remove(w.views.keySet().iterator().next());
            String old=w.views.put(key,v);
            String previous=old==null?"UNKNOWN":old.split("/",-1)[0];
            String preceding=w.expectRead.remove(key);
            if(!v.equals(old)||preceding!=null){
                log("CAREER","CARD_VIEW","READBACK","INFO","RETURNED_CARD","","",player,"","target",hash("target",target),
                     "status",outcome(state),"observed",stateKey,"versionBefore",previous,"versionAfter",rev,
                     "changed",old==null?"UNKNOWN":!old.equals(v),"basis","VISIBLE_VIEW","request",preceding);
            }
        }
    }
    public static void afterAct(String player,String target,String request){
        Sink w=sink;if(w==null)return;
        synchronized(w.views){
            if(w.expectRead.size()>1024)w.expectRead.remove(w.expectRead.keySet().iterator().next());
            w.expectRead.put(hash("actor",player)+"/"+hash("target",target),hash("op",request));
        }
    }
    private static String attr(String k,String v){
        return ",\""+k+"\":\""+v.replace("\\","\\\\").replace("\"","\\\"").replace("\n"," ").replace("\r"," ")+"\"";
    }
    private static final class Sink implements Runnable {
        final String id,seat,build,run=UUID.randomUUID().toString().replace("-","").substring(0,16);
        final Path folder,dir;
        final Thread worker;
        final LinkedHashMap<String,String> views=new LinkedHashMap<>(),expectRead=new LinkedHashMap<>();
        // Session lifetime only. Neither the clear request ID nor a connection generation is stored here.
        final LinkedHashMap<String,String> stagedGenerations=new LinkedHashMap<>();
        final Map<String,String> publications=new HashMap<>();
        final ConcurrentMap<String,Boolean> switches=new ConcurrentHashMap<>();
        final ArrayBlockingQueue<String> queue=new ArrayBlockingQueue<>(4096);
        final LinkedHashMap<String,String> samples=new LinkedHashMap<>(),states=new LinkedHashMap<>(),last=new LinkedHashMap<>();
        final AtomicLong dropped=new AtomicLong();
        volatile boolean close;
        volatile String link="UNKNOWN";
        volatile int members=-1;
        volatile String load="UNKNOWN";
        boolean mainOK,singleOK;
        synchronized void compare(String kind,String jar) {
            try{
                Path p=dir.resolve("expected.sha");
                if(!plain(dir)||!Files.isRegularFile(p,NOFOLLOW_LINKS)||Files.size(p)>420)return;
                var expected=Files.readString(p).split(" ");
                if(expected.length!=5||!build.equals(expected[0])||jar.isEmpty())return;
                int i=switch(kind){case "MAIN"->1;case "SINGLE"->2;default->3;};
                // Flight can be defined by either of the two shipped class loaders.
                boolean mainClassCopy=i==3&&expected[1].equals(jar);
                boolean equal=expected[i].equals(jar);
                if(!mainClassCopy&&!equal)load="MISMATCH";
                if(i==1)mainOK=equal;
                if(i==2)singleOK=equal;
                if("NONE".equals(expected[2]))singleOK=true;
                if(mainOK&&singleOK&&!load.equals("MISMATCH"))load="MATCH";
                log("SESSION","INSTALL_COMPARE","CHECK",mainClassCopy?"UNKNOWN":equal?"OK":"HOLD",mainClassCopy?"ALSO_IN_MAIN":kind,"","","","","artifact",kind,"hash",jar,
                   "installed",true,"evaluated",!mainClassCopy,"matched",mainClassCopy?null:equal);
            }catch(IOException|RuntimeException|LinkageError ex){caught("LOAD_GAP","NO_HASH",ex);}
        }
        long seq,bytes,flushed,reported; int part;
        Sink(String id,String seat,String build,Path folder){
            this.id=id;this.seat=seat;this.build=build;this.folder=folder;this.dir=folder.resolve(seat);
            worker=new Thread(this,"coop-flight-local");worker.setDaemon(true);
        }
        synchronized void offer(String key,String previousKey,String tail,String data,boolean change,boolean important,boolean input){
            if(close)return;
            if(change&&(tail+data).equals(states.get(key)))return;
            if(!important&&queue.remainingCapacity()<192){dropped.incrementAndGet();return;}
            long mono=System.nanoTime();
            Instant utc=Instant.now();
            String eid=seat+"."+run+"."+(++seq);
            long missed=dropped.get();
            String details=(data.isEmpty()?"":data+" ")+"thread=Thread-"+Thread.currentThread().getId()
                +(previousKey==null||last.get(previousKey)==null?"":" priorEvent="+last.get(previousKey))+(missed>reported?" dropped="+(missed-reported):"")
                +(input?" actionId="+hash("action",eid):"");
            String line="{\"v\":1"+attr("testId",id)+attr("seat",seat)+attr("run",run)+",\"seq\":"+seq+
                attr("utc",utc.toString())+attr("zone",ZoneId.systemDefault().getRules().getOffset(utc).getId())+
                ",\"monoNs\":"+mono+attr("build",build)+attr("eventId",eid)+attr("parent",Objects.toString(cause.get(),""))+
                attr("data",details)+tail+"}\n";
            if(!queue.offer(line)){seq--;dropped.incrementAndGet();return;}
            if(key.startsWith("BATTLE/OPEN_REGISTER/")&&tail.contains("\"stage\":\"BEFORE\""))cause.set(eid);
            reported=missed;
            if(last.size()>4096)last.remove(last.keySet().iterator().next());
            if(previousKey!=null)last.put(previousKey,eid);
            if(change){
                if(states.size()>2048)states.remove(states.keySet().iterator().next());
                states.put(key,tail+data);
            }
        }
        private OutputStream open() throws IOException{
            if(!plain(dir)||part>=128||Files.getFileStore(dir).getUsableSpace()<32L*1024*1024)throw new IOException();
            Path p=dir.resolve("events-"+run+"-"+String.format(Locale.ROOT,"%04d",part++)+".jsonl");
            bytes=0;
            return new BufferedOutputStream(Files.newOutputStream(p,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,NOFOLLOW_LINKS));
        }
        void health(String state)throws IOException{
            if(!plain(dir))throw new IOException();
            Path tmp=Files.createTempFile(dir,"health-",".tmp");
            try {
                Files.writeString(tmp,state+" "+System.currentTimeMillis()+" "+flushed+" "+dropped.get()+" "+link+" "+run+" "+load,NOFOLLOW_LINKS,StandardOpenOption.WRITE);
                Files.move(tmp,dir.resolve("health.txt"),StandardCopyOption.REPLACE_EXISTING);
            }finally{Files.deleteIfExists(tmp);}
        }
        @Override public void run(){
            OutputStream out=null;
            try {
                out=open();
                long next=System.nanoTime();
                while(!close||!queue.isEmpty()){
                    String line=queue.poll(125,TimeUnit.MILLISECONDS);
                    int batch=0;
                    if(line!=null)do{
                        byte[] b=line.getBytes(StandardCharsets.UTF_8);
                        if(bytes+b.length>4L*1024*1024){out.close();out=open();}
                        out.write(b);bytes+=b.length;flushed++;
                    }while(++batch<256&&(line=queue.poll())!=null);
                    out.flush();
                    if(System.nanoTime()-next>=0){
                        if(!close&&!active(folder,id)){
                            synchronized(this){
                                if(sink==this){
                                    log("SESSION","RECORD_CLOSE","STOP","INFO","OPT_OUT","","","","");
                                    sink=null;
                                }
                                close=true;
                            }
                        }
                        health("WRITING");next=System.nanoTime()+500_000_000L;
                    }
                }
                health(reported!=dropped.get()?"INCOMPLETE":"STOPPED");
            }catch(Exception|LinkageError ex){dropped.incrementAndGet();try{health("INCOMPLETE");}catch(Exception ignored){}}
            finally{if(sink==this)sink=null;if(out!=null)try{out.close();}catch(IOException ignored){}}
        }
    }
}
