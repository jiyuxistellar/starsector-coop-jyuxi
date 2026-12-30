package coop.diag;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.regex.Pattern;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.READ;

/** A read-only, size-bounded snapshot of one explicitly selected test. */
final class Snapshot {
    static final List<String> SEATS=List.of("H","G","LOCAL");
    static final int LINE_LIMIT=65536, MAX_FILES=1024, MAX_EVENTS=30000, MAX_STREAM=48*1024*1024;
    static final Pattern LOG=Pattern.compile("events-([a-f0-9]{16})-([0-9]{4})\\.jsonl");
    static final class Chunk {
        final String path,stream;
        final List<Event> events=new ArrayList<>();
        long bytes,seen,end,lines,bad;
        Chunk(String path,String stream){this.path=path;this.stream=stream;}
    }
    record Point(String build,String name,String code,String rule) {}
    final Path root;
    final String test;
    final List<Chunk> chunks=new ArrayList<>();
    final Map<String,List<Event>> runs=new TreeMap<>();
    final Map<String,Point> points=new TreeMap<>();
    final Set<String> conflicting=new HashSet<>();
    final Map<String,Event> events=new LinkedHashMap<>();
    final Map<String,Integer> issues=new LinkedHashMap<>();
    final Map<String,String> last=new LinkedHashMap<>();
    final Set<String> seenPoints=new HashSet<>();
    final Map<String,String> jars=new TreeMap<>();
    final List<Event> timeline=new ArrayList<>();
    long bytesRead,redactions,totalFacts,lossSignals;
    boolean capped;
    void gap(String code,String hint){
        if(issues.size()>=300&&!issues.containsKey(code))code="其他缺口（仅列前300种）";
        issues.merge(code,1,Integer::sum);
        if(!hint.isEmpty())last.putIfAbsent(code,hint);
    }
    static void cleanPath(Path p) throws IOException {
        p=p.toAbsolutePath().normalize();
        for(Path cur=p;cur!=null;cur=cur.getParent()){
            if(Files.exists(cur,NOFOLLOW_LINKS)){
                var a=Files.readAttributes(cur,BasicFileAttributes.class,NOFOLLOW_LINKS);
                if(a.isSymbolicLink()||a.isOther()||!cur.toRealPath().equals(cur.toRealPath(NOFOLLOW_LINKS)))throw new IOException("unsafe path");
            }
        }
    }
    static long length(Path p)throws IOException{
        var a=Files.readAttributes(p,BasicFileAttributes.class,NOFOLLOW_LINKS);
        if(!a.isRegularFile()||a.isSymbolicLink()||a.isOther())throw new IOException();
        return a.size();
    }
    static byte[] small(Path p,int limit)throws IOException {
        if(length(p)>limit)throw new IOException();
        try(InputStream in=Files.newInputStream(p,READ,NOFOLLOW_LINKS)){
            byte[] b=in.readNBytes(limit+1);if(b.length>limit)throw new IOException();return b;
        }
    }
    final String localSeat;
    Snapshot(Path session,String localSeat)throws IOException{
        if(!SEATS.contains(localSeat))throw new IOException();
        this.localSeat=localSeat;
        root=session.toAbsolutePath().normalize();
        cleanPath(root);
        if(!Files.isDirectory(root,NOFOLLOW_LINKS)||root.getFileName()==null)throw new IOException();
        String leaf=root.getFileName().toString(), id=leaf.matches("[a-f0-9]{32}")?leaf:"";
        Path meta=root.resolve("session.json");
        if(Files.exists(meta,NOFOLLOW_LINKS)){
            String found=Flat.read(small(meta,65536)).getOrDefault("testId","");
            if(!found.matches("[0-9a-f]{32}")||(!id.isEmpty()&&!id.equals(found)))throw new IOException();
            id=found;
        }
        if(id.isEmpty())throw new IOException();
        test=id;
    }
    void scan(){
        readPoints();
        scanSeat(localSeat);
        try {
            String health=new String(small(root.resolve(localSeat).resolve("health.txt"),512), StandardCharsets.UTF_8);
            if(!health.startsWith("STOPPED "))gap("本机写入未确认正常收尾",localSeat);
        }catch(IOException ex){gap("缺本机写入状态",localSeat);}
        if(events.isEmpty())gap("没有可验证的本机事件",localSeat);
        if(events.values().stream().anyMatch(e->e.is("point","INTEL_ONLY")))gap("仅有点击时的本机快照，之前未开启记录",localSeat);
        TreeSet<String> builds=new TreeSet<>();
        for(var row:runs.entrySet()){
            var list=row.getValue();
            if(list.isEmpty()){gap("空运行段",row.getKey());continue;}
            Event end=list.get(list.size()-1);
            if(!end.is("topic","SESSION")||!(end.is("stage","STOP END CLOSED EXIT SHUTDOWN SESSION_END SESSION_STOP RUN_END")||end.is("point","STOP SESSION_STOP SESSION_END RUN_END SESSION_CLOSED EXIT"))||end.is("result","FAIL UNKNOWN HOLD"))
                gap("未见运行段正常收尾，仅确认至最后完整行 "+row.getKey(),end.id());
            long previous=-1; Long monotonic=null;
            Set<String> segmentBuilds=new TreeSet<>();
            for(Event e:list){
                if(previous<0&&e.seq>1)gap("首序号不完整 "+row.getKey(),e.id());
                else if(previous>=0&&e.seq!=previous+1)gap("席内序号不连续 "+row.getKey(),previous+" → "+e.seq);
                previous=e.seq;
                if(!e.g("monoNs").isEmpty()){
                    long ns=Long.parseLong(e.g("monoNs"));
                    if(monotonic!=null&&ns<monotonic)gap("段内单调时间回退",e.id());
                    monotonic=ns;
                }
                if(!e.g("build").isEmpty()){builds.add(e.g("build"));segmentBuilds.add(e.g("build"));}
                for(String k:List.of("topic","stage","point","utc","zone","monoNs","build","result","reason"))
                    if(e.g(k).isEmpty())gap("事件缺字段 "+k,e.id());
                String symbol=e.g("build")+"."+e.g("point");
                Point p=points.get(symbol);
                if(p!=null&&!conflicting.contains(symbol)){
                    if(e.code.isEmpty())e.code=p.code;
                    if(e.ruleAt.isEmpty())e.ruleAt=p.rule;
                }
                if(e.code.isEmpty())gap("无同版符号，止于点号 "+e.g("point"),e.id());
                seenPoints.add(symbol);
                String jar=e.first("loadedJar","loadedSha","loadedHash");
                if(e.is("point","PAYLOAD_CHECK INSTALL_COMPARE ENABLED_CONFIG")||e.is("seat","launcher")||
                        (e.is("point","CLASS_LOADED")&&!e.artifact().equals("MAIN")))jar="";
                else
                if(jar.isEmpty()&&e.yes("loaded"))jar=e.first("jar","mainJar","coopJar","jarSha","jarSha256");
                if(jar.matches("[0-9a-f]{64}")){
                    String old=jars.putIfAbsent(e.stream(),jar);
                    if(old!=null&&!old.equals(jar))gap("同段实载摘要不同",e.id());
                }
                for(String k:List.of("parent","sourceEvent","priorEvent","causeEvent","lastValidEvent","writerEvent","readEvent","triggerEvent","firstEvent")){
                    String v=e.first(k);if(!v.isEmpty()&&(!events.containsKey(v)||e.id().equals(v)))gap("事件引用缺失或自指 "+k,e.id());
                }
                String dropped=e.first("dropped","droppedCount","droppedEvents");
                // Only the reward pool view uses lostCount for lost hulls, not recorder loss.
                if(dropped.isEmpty()&&!(e.g("topic").equals("REWARD")&&e.g("point").equals("POOL_DRAW")))
                    dropped=e.first("lostCount");
                if(dropped.matches("[1-9][0-9]{0,12}")){
                    lossSignals++;gap("记录器报告丢弃",e.id());
                }
                if(e.yes("stackTruncated")||e.yes("truncated")||e.yes("gap")||e.yes("overflow")||e.is("reason","TRUNCATED DROPPED WRITE_FAILED QUEUE_FULL IO_ERROR"))gap("上游截断或记录失败",e.id());
            }
            if(segmentBuilds.size()>1)gap("同段构建不一致",row.getKey());
            if(!row.getKey().startsWith("launcher.")&&!jars.containsKey(row.getKey()))gap("实载主 JAR 摘要未证 "+row.getKey(),end.id());
        }
        if(builds.size()>1)gap("本次观测到不同构建，禁止混判",String.join("/",builds.stream().limit(5).toList()));
        if(new HashSet<>(jars.values()).size()>1)gap("实载摘要跨席或跨段不一致，禁止混判","");
        // K-way merge respects physical stream order, never adds a causal edge by time.
        record Cursor(List<Event> list,int i){Event e(){return list.get(i);}}
        var q=new PriorityQueue<Cursor>(Comparator.<Cursor,java.time.Instant>comparing(c->c.e().time).thenComparing(c->c.e().id()));
        for(var list:runs.values())if(!list.isEmpty())q.add(new Cursor(list,0));
        while(!q.isEmpty()){
            var c=q.remove();Event e=c.e();e.index=timeline.size()+1;timeline.add(e);
            if(c.i+1<c.list.size())q.add(new Cursor(c.list,c.i+1));
        }
    }
    private void readPoints(){
        Path p=root.resolve("points.tsv");
        if(!Files.exists(p,NOFOLLOW_LINKS)){gap("未读取点表","points.tsv");return;}
        try{
            String[] rows=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(small(p,1024*1024))).toString().replaceFirst("^\ufeff","").split("\\R");
            List<String> h=Arrays.asList(rows[0].split("\t",-1));
            int b=h.indexOf("build"),k=h.indexOf("point"),s=h.indexOf("source"),r=h.indexOf("rule");
            if(b<0||k<0||s<0)throw new IOException();
            for(int i=1;i<rows.length;i++){
                if(rows[i].isBlank())continue;
                String[] x=rows[i].split("\t",-1);
                if(x.length!=h.size()||!x[b].matches("[0-9a-f]{12}")||Event.safeCode(x[k]).isEmpty()||Event.safeLoc(x[s]).isEmpty()){
                    gap("索引字段不兼容","points.tsv:"+(i+1));continue;
                }
                String id=x[b]+"."+x[k];
                Point point=new Point(x[b],x[k],x[s],r<0?"":Event.safeCode(x[r]));
                Point old=points.putIfAbsent(id,point);
                if(old!=null&&!point.equals(old)){conflicting.add(id);gap("索引同点多义，禁用回填",id);}
            }
        }catch(Exception ex){gap("未读取兼容点表，仅用事件直接位置","points.tsv");}
    }
    private void scanSeat(String seat){
        Path dir=root.resolve(seat);
        int firstCount=events.size();List<String> paths=new ArrayList<>();
        try{
            cleanPath(dir);if(!Files.isDirectory(dir,NOFOLLOW_LINKS))throw new IOException();
            try(DirectoryStream<Path> files=Files.newDirectoryStream(dir,"events-*.jsonl")){
                for(Path p:files){
                    String name=p.getFileName().toString();
                    if(!LOG.matcher(name).matches()){gap("非约定段名已排除",seat);continue;}
                    if(paths.size()>=MAX_FILES){gap("分段数量超过快照上限",seat);break;}
                    paths.add(name);
                }
            }
        }catch(Exception ex){gap("缺席或目录不可读 "+seat,"");return;}
        Collections.sort(paths);
        String prev="";int next=0;
        for(String name:paths){
            if(capped){gap("达到快照上限，余段未读",seat);break;}
            var m=LOG.matcher(name);if(!m.matches())continue;
            String run=m.group(1); int part=Integer.parseInt(m.group(2));
            if(!run.equals(prev)){next=0;prev=run;}
            if(part!=next)gap("缺轮转段 "+seat+"."+run,next+".."+(part-1));
            next=part+1;
            Chunk chunk=new Chunk(seat+"/"+name,seat+"."+run);chunks.add(chunk);
            runs.computeIfAbsent(chunk.stream,k->new ArrayList<>());
            try{cleanPath(dir);readChunk(dir.resolve(name),seat,run,chunk);}
            catch(Exception e){gap("分段不可读，仅保留已解析行",chunk.path);}
        }
        if(events.size()==firstCount)gap("无可用事件 "+seat,"");
    }
    private void readChunk(Path p,String seat,String run,Chunk c)throws IOException{
        c.bytes=length(p);
        try(FileChannel ch=FileChannel.open(p,READ,NOFOLLOW_LINKS)){
            var buf=ByteBuffer.allocate(32768);
            var row=new ByteArrayOutputStream();boolean longRow=false;
            while(c.seen<c.bytes&&!capped){
                buf.clear();buf.limit((int)Math.min(buf.capacity(),c.bytes-c.seen));
                if(ch.read(buf)<=0){gap("快照读取期间缩短",c.path);break;}
                buf.flip();
                while(buf.hasRemaining()&&!capped){
                    byte b=buf.get();
                    if(++bytesRead>MAX_STREAM||events.size()>=MAX_EVENTS||totalFacts>350000){
                        capped=true;gap("达到快照安全上限",c.path+":"+c.seen);break;
                    }
                    c.seen++;
                    if(b!='\n'){if(row.size()<LINE_LIMIT)row.write(b);else longRow=true;continue;}
                    c.lines++;c.end=c.seen;
                    try{
                        if(longRow)throw new IllegalArgumentException();
                        Event e=new Event(Flat.read(row.toByteArray()),test,seat,run,c.path,c.lines,c.events.size()+1);
                        if(events.putIfAbsent(e.id(),e)!=null){c.bad++;gap("事件号重复，保留首条",e.id());}
                        else{
                            c.events.add(e);runs.get(c.stream).add(e);totalFacts+=e.d.size();
                            if(e.redactions!=0){redactions+=e.redactions;gap("字段非白名单、重复或格式异常，已剔除",e.id());}
                        }
                    }catch(Exception ex){c.bad++;gap(longRow?"超长记录跳过":"格式损坏、跨会话或身份错位，已排除",c.path+":"+c.lines);}
                    row.reset();longRow=false;
                }
            }
            if(c.end<c.seen)gap("未闭合尾行不作证",c.path+" ["+c.end+","+c.seen+")");
            if(length(p)!=c.bytes)gap("读取期间长度变化，限快照边界",c.path);
            if(c.bytes==0)gap("空轮转段",c.path);
        }
    }
    String status(){return issues.isEmpty()?"COMPLETE":"PARTIAL";}
}
