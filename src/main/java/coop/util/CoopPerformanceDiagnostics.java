package coop.util;

import java.lang.management.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** Bounded, observation-only diagnostics. Percentiles are logarithmic bucket upper bounds. */
public final class CoopPerformanceDiagnostics {
    public enum Stage { CAPTURE, ENCODE, NET_FLUSH, REPLICA_ADVANCE, REPLICA_RENDER, REPLICA_APPLY, GC_PAUSE, FRAME_INTERVAL, FRAME_THREAD_CPU, COMBAT_CALLBACK, GAME_THREAD_CPU,
        COMBAT_INBOUND, REPLICA_FLUSH, REPLICA_PRESENTATION, REPLICA_NATIVE_STEP_SAMPLED, REPLICA_NATIVE_WEAPON_STEP_SAMPLED }
    public enum DetailKind { REPLICA, PEER, RECOVERY }
    private static final boolean ENABLED=!Boolean.getBoolean("coop.diagnostics.disabled");
    private static final Histogram[] TIMES=new Histogram[Stage.values().length];
    private static final Peer[] PEERS=new Peer[8];
    private static final long[] CAPACITY=new long[8];
    private static volatile boolean started;
    private static ScheduledExecutorService reporter;
    private static coop.presence.CoopDiagnosticHistoryFile history;
    private static String historyEnvironment="Coop perf environment unavailable";
    private static volatile String lastCombatRole="NONE",lastCombatMode="inactive";
    private static boolean historyFailureReported;
    private static volatile boolean stopped;
    private static final CoopPerformanceDetailBuffer DETAILS=new CoopPerformanceDetailBuffer();
    // At most eight transport lifecycles; closed sources are released after their final report.
    private static final List<CoopNetworkDiagnostics> NETWORKS=new ArrayList<>();
    private static long omittedNetworkLifecycles;
    public static void network(CoopNetworkDiagnostics source){
        if(!ENABLED||source==null)return;
        try{synchronized(NETWORKS){
            if(NETWORKS.contains(source))return;
            if(NETWORKS.size()>=8){
                var it=NETWORKS.iterator();while(it.hasNext()){if(it.next().closed()){it.remove();omittedNetworkLifecycles++;break;}}
            }
            if(NETWORKS.size()<8)NETWORKS.add(source);else omittedNetworkLifecycles++;
        }ensureStarted();}catch(RuntimeException|LinkageError ignored){}
    }
    public static void context(String role,String mode){
        lastCombatRole="HOST".equals(role)?"HOST":"GUEST".equals(role)?"GUEST":"NONE";
        lastCombatMode="authority".equals(mode)?"authority":"replica".equals(mode)?"replica":"inactive";
    }
    private static void emit(String row,List<String> rows){CoopLog.info(CoopPerformanceDiagnostics.class,row);rows.add(row);}
    private static synchronized void closeHistory(){
        stopped=true;
        DETAILS.close();
        var worker=reporter;if(worker!=null)worker.shutdown();
        var file=history;if(file!=null)file.close();
    }
    static {for(int i=0;i<TIMES.length;i++)TIMES[i]=new Histogram();for(int i=0;i<PEERS.length;i++)PEERS[i]=new Peer();}
    private CoopPerformanceDiagnostics(){}
    public static boolean enabled(){return ENABLED&&!stopped;}
    public static long start(){return enabled()?System.nanoTime():0;}
    public static void elapsed(Stage stage,long start){if(enabled()&&start!=0)sample(stage,Math.max(0,System.nanoTime()-start));}
    public static void sample(Stage stage,long nanos){if(!enabled())return;try{TIMES[stage.ordinal()].add(nanos);ensureStarted();}catch(RuntimeException|LinkageError ignored){}}
    /** Reuses an already generated low-frequency row; no game-thread file I/O or writer lock. */
    public static void battleDetail(DetailKind kind,String text){
        if(!enabled())return;
        try{if(DETAILS.offer(kind,text))ensureStarted();}catch(RuntimeException|LinkageError ignored){}
    }
    public static void capacity(int kind,long count){if(!ENABLED||count<=0||kind<0||kind>=CAPACITY.length)return;try{synchronized(CAPACITY){CAPACITY[kind]+=count;}ensureStarted();}catch(RuntimeException|LinkageError ignored){}}
    public static void udp(int slot,long pending,long peak,long oldest,long sent,long zero,long errors){
        if(!ENABLED||slot<0||slot>=PEERS.length)return;
        try{var p=PEERS[slot];synchronized(p){p.active=true;p.pending=pending;p.peak=Math.max(p.peak,peak);p.oldest=Math.max(p.oldest,oldest);p.sent+=sent;p.zero+=zero;p.errors+=errors;}ensureStarted();}catch(RuntimeException|LinkageError ignored){}
    }
    public static void receivedState(int slot,String battle,long sample,long now){
        if(!ENABLED||slot<0||slot>=PEERS.length)return;
        try{var p=PEERS[slot];synchronized(p){if(!Objects.equals(p.battle,battle)){p.battle=battle;p.receivedAt=0;p.lastSample=Long.MIN_VALUE;}
            if(sample<=p.lastSample)return;p.lastSample=sample;
            if(p.receivedAt>0&&now>=p.receivedAt)p.gaps.add(TimeUnit.MILLISECONDS.toNanos(now-p.receivedAt));p.receivedAt=now;p.active=true;}ensureStarted();}catch(RuntimeException|LinkageError ignored){}
    }
    private static void ensureStarted(){
        if(!ENABLED||started||stopped)return; synchronized(CoopPerformanceDiagnostics.class){if(!ENABLED||started||stopped)return;started=true;
        var executor=Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"coop-light-diagnostics");t.setDaemon(true);return t;});
        reporter=executor;
        try{Runtime.getRuntime().addShutdownHook(new Thread(CoopPerformanceDiagnostics::closeHistory,"coop-performance-history-close"));}catch(RuntimeException ignored){}
        executor.scheduleWithFixedDelay(()->{try{report();}catch(RuntimeException|LinkageError ignored){}},10,10,TimeUnit.SECONDS);}
    }
    private static boolean environment;
    private static void installGcPauseRecording(){
        if(!Boolean.getBoolean("coop.diagnostics.gcPauses"))return;
        jdk.jfr.consumer.RecordingStream candidate=null;
        try{candidate=new jdk.jfr.consumer.RecordingStream();final var stream=candidate;
            stream.enable("jdk.GCPhasePause").withThreshold(java.time.Duration.ZERO);
            stream.onEvent("jdk.GCPhasePause",e->sample(Stage.GC_PAUSE,e.getDuration().toNanos()));
            Runtime.getRuntime().addShutdownHook(new Thread(stream::close,"coop-gc-diagnostics-close"));
            var thread=new Thread(()->{try(stream){stream.start();}catch(RuntimeException|LinkageError ex){CoopLog.info(CoopPerformanceDiagnostics.class,"Coop perf GC event stream stopped");}},"coop-gc-pause-stream");
            thread.setDaemon(true);thread.start();
            CoopLog.info(CoopPerformanceDiagnostics.class,"Coop perf GC pause recording enabled (JFR)");
        }catch(RuntimeException|LinkageError ex){
            if(candidate!=null)try{candidate.close();}catch(RuntimeException|LinkageError ignored){}
            CoopLog.info(CoopPerformanceDiagnostics.class,"Coop perf GC pause recording unavailable; collection-time fallback only");}
    }
    private static long gcCount=-1,gcMillis=-1;
    private static String cpuName(){
        String cpu=System.getenv("PROCESSOR_IDENTIFIER");
        if(System.getProperty("os.name","").startsWith("Windows")){
            try{var process=new ProcessBuilder("reg","query","HKLM\\HARDWARE\\DESCRIPTION\\System\\CentralProcessor\\0","/v","ProcessorNameString").redirectErrorStream(true).start();
                if(process.waitFor(2,TimeUnit.SECONDS)){String output=new String(process.getInputStream().readAllBytes(),java.nio.charset.Charset.defaultCharset());
                    for(String line:output.split("\\R")){int at=line.indexOf("REG_SZ");if(at>=0){cpu=line.substring(at+6).trim();break;}}}
                else process.destroyForcibly();
            }catch(Exception ignored){}
        }else try{for(String l:Files.readAllLines(Path.of("/proc/cpuinfo")))if(l.startsWith("model name")){cpu=l.substring(l.indexOf(':')+1).trim();break;}}catch(Exception ignored){}
        return cpu==null?"unavailable":cpu;
    }
    private static void report(){
        if(stopped)return;
        var rows=new ArrayList<String>();
        if(!environment){environment=true;installGcPauseRecording();String cpu=cpuName();
            historyEnvironment="Coop perf environment cpu="+cpu+" processors="+Runtime.getRuntime().availableProcessors()
                    +" java="+System.getProperty("java.version")+" heapMaxBytes="+Runtime.getRuntime().maxMemory()+" os="+System.getProperty("os.name")
                    +" gcCollectors="+ManagementFactory.getGarbageCollectorMXBeans().stream().map(GarbageCollectorMXBean::getName).toList()+" percentiles=bucket-upper-bound(<=12.5% bucket width) gcTime=collection-time-not-STW-pause";
            emit(historyEnvironment,rows);}
        rows.add("Coop perf context lastCombatRole="+lastCombatRole+" lastCombatMode="+lastCombatMode);
        // Drain the independent short queue before acquiring the history/file monitor.
        // The source already logged each row once; do not emit it into starsector.log again.
        var details=DETAILS.drain();rows.addAll(details);
        boolean activity=!details.isEmpty();
        synchronized(NETWORKS){
            var it=NETWORKS.iterator();while(it.hasNext()){
                var source=it.next();for(String row:source.drainRows()){activity=true;emit(row,rows);}
                if(source.closed())it.remove();
            }
            if(omittedNetworkLifecycles>0){emit("Coop perf omittedNetworkLifecycles="+omittedNetworkLifecycles,rows);omittedNetworkLifecycles=0;}
        }
        for(var s:Stage.values()){var snap=TIMES[s.ordinal()].drain();if(snap.count>0){activity=true;emit("Coop perf stage="+s+" "+snap+(s==Stage.FRAME_INTERVAL?" callbackFps="+(snap.total==0?0:1_000_000_000.0*snap.count/snap.total)+" (observed callbacks; not GPU profiler)":""),rows);}}
        long[] cap; synchronized(CAPACITY){cap=CAPACITY.clone();Arrays.fill(CAPACITY,0);}
        long sum=0;for(long n:cap)sum+=n;
        if(sum>0){activity=true;emit("Coop perf capacity omittedSamples ships="+cap[0]+" missiles="+cap[1]+" projectiles="+cap[2]+" weapons="+cap[3]+" beams="+cap[4]+" hitHistoryEvictions="+cap[5]+" missileEndHistoryEvictions="+cap[6]+" removalsDeferred="+cap[7],rows);}
        for(int i=0;i<PEERS.length;i++){var p=PEERS[i];String line; synchronized(p){if(!p.active)continue;p.active=false;activity=true;
            line="Coop perf udp slot="+i+" pendingBytes="+p.pending+" peakPendingBytes="+p.peak+" oldestObservedMs="+p.oldest/1_000_000.0+" sent="+p.sent+" zeroWrites="+p.zero+" errors="+p.errors+" appliedStateGap="+p.gaps.drain();
            p.peak=p.pending;p.oldest=0;p.sent=p.zero=p.errors=0;}
            emit(line,rows);}
        if(activity){long count=0,ms=0;for(var gc:ManagementFactory.getGarbageCollectorMXBeans()){if(gc.getCollectionCount()>0)count+=gc.getCollectionCount();if(gc.getCollectionTime()>0)ms+=gc.getCollectionTime();}
            emit("Coop perf memory heapUsedBytes="+(Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory())+" heapMaxBytes="+Runtime.getRuntime().maxMemory()+" gcCountDelta="+(gcCount<0?-1:Math.max(0,count-gcCount))+" gcCollectionMsDelta="+(gcMillis<0?-1:Math.max(0,ms-gcMillis))+" STW_pause=see_GC_PAUSE_stage_if_available",rows);gcCount=count;gcMillis=ms;}
        try{synchronized(CoopPerformanceDiagnostics.class){
            if(stopped)return;
            if(history==null)history=new coop.presence.CoopDiagnosticHistoryFile(UUID.randomUUID().toString());
            // The trusted file writer deliberately accepts at most64 rows per batch.
            for(int offset=0;offset<rows.size();offset+=64)
                history.append(historyEnvironment,rows.subList(offset,Math.min(rows.size(),offset+64)));
            historyFailureReported=false;}
        }catch(java.io.IOException|RuntimeException|LinkageError ex){if(!historyFailureReported){historyFailureReported=true;CoopLog.info(CoopPerformanceDiagnostics.class,"Coop perf independent history unavailable kind="+ex.getClass().getSimpleName()+"; diagnostic sampling continues");}}
    }
    private static final class Peer {boolean active;String battle="";long lastSample=Long.MIN_VALUE,receivedAt,pending,peak,oldest,sent,zero,errors;final Histogram gaps=new Histogram();}
    /** Fixed 512 counters. No allocation/sort/logging on sample; logarithmic sub-buckets. */
    public static final class Histogram {
        private final long[] bins=new long[512];private long count,max,total;
        static int index(long value){if(value<=0)return 0;int e=63-Long.numberOfLeadingZeros(value);long base=1L<<e;int part=(int)(((value-base)/(double)base)*8);return Math.min(511,e*8+part);}
        static long upper(int index){int e=index/8,part=index%8;double v=Math.scalb(1.0,e)*(1+(part+1)/8.0);return v>=Long.MAX_VALUE?Long.MAX_VALUE:(long)Math.ceil(v);}
        public synchronized void add(long value){value=Math.max(0,value);bins[index(value)]++;count++;max=Math.max(max,value);total+=value;}
        public synchronized Snapshot drain(){var s=new Snapshot(count,total,max,quantile(.5),quantile(.95),quantile(.99));Arrays.fill(bins,0);count=total=max=0;return s;}
        private long quantile(double q){if(count==0)return 0;long target=(long)Math.ceil(count*q),n=0;for(int i=0;i<bins.length;i++){n+=bins[i];if(n>=target)return Math.min(max,upper(i));}return max;}
    }
    public record Snapshot(long count,long total,long max,long p50,long p95,long p99){public String toString(){return "samples="+count+" meanUs="+(count==0?0:total/(double)count/1000)+" p50Us="+p50/1000.0+" p95Us="+p95/1000.0+" p99Us="+p99/1000.0+" maxUs="+max/1000.0;}}
}
