package coop.util;

import coop.presence.CoopDiagnosticHistoryFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.lang.management.ManagementFactory;
import java.lang.reflect.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

public class CoopBattleDetail282Test {
    @TempDir Path temp;
    static Field field(String name)throws Exception{var f=CoopPerformanceDiagnostics.class.getDeclaredField(name);f.setAccessible(true);return f;}
    static void invoke(String name)throws Exception{var m=CoopPerformanceDiagnostics.class.getDeclaredMethod(name);m.setAccessible(true);m.invoke(null);}
    static CoopPerformanceDetailBuffer buffer()throws Exception{return (CoopPerformanceDetailBuffer)field("DETAILS").get(null);}

    @Test void boundedRowsRetainNewestScopesAndSanitizeOnlyABoundedPrefix(){
        var b=new CoopPerformanceDetailBuffer();
        for(int i=0;i<65;i++)assertTrue(b.offer(CoopPerformanceDiagnostics.DetailKind.PEER,"observedAtMillis="+i+" battle=b"+i+" player=p"));
        var rows=b.drain();assertEquals(33,rows.size());assertEquals("Coop perf detailOmitted=33",rows.get(0));
        assertTrue(rows.get(1).contains("observedAtMillis=33"));assertTrue(rows.get(32).contains("battle=b64"));assertTrue(b.drain().isEmpty());
        assertTrue(b.offer(CoopPerformanceDiagnostics.DetailKind.REPLICA,"battle=old\r\n\t\u0000\u200e\u2028\u2029"+" ".repeat(100_000)+"must-not-copy"));
        String row=b.drain().get(0);assertTrue(row.endsWith("truncated=true"));assertFalse(row.contains("must-not-copy"));assertTrue(row.length()<16_384);
        assertFalse(row.chars().anyMatch(c->Character.isISOControl(c)||Character.getType(c)==Character.FORMAT||c==0x2028||c==0x2029));
        assertFalse(b.offer(null,"ignored"));assertFalse(b.offer(CoopPerformanceDiagnostics.DetailKind.PEER,null));
        b.close();b.close();assertFalse(b.offer(CoopPerformanceDiagnostics.DetailKind.RECOVERY,"late"));assertTrue(b.drain().isEmpty());
    }
    @Test void concurrentProducersRemainBoundedAndClosedQueueCannotReopen()throws Exception{
        var b=new CoopPerformanceDetailBuffer();var start=new CountDownLatch(1);var threads=new ArrayList<Thread>();
        for(int p=0;p<4;p++){int id=p;var t=new Thread(()->{try{start.await();for(int i=0;i<100;i++)b.offer(CoopPerformanceDiagnostics.DetailKind.PEER,"battle=b player=p"+id+" tick="+i);}catch(InterruptedException e){throw new AssertionError(e);}});threads.add(t);t.start();}
        start.countDown();for(var t:threads){t.join(5000);assertFalse(t.isAlive());}
        var rows=b.drain();assertEquals(33,rows.size());assertEquals("Coop perf detailOmitted=368",rows.get(0));
        var late=new Thread(()->b.offer(CoopPerformanceDiagnostics.DetailKind.REPLICA,"late"));
        synchronized(b){late.start();b.close();}late.join(5000);assertFalse(late.isAlive());
        assertTrue(b.drain().isEmpty());assertFalse(b.offer(CoopPerformanceDiagnostics.DetailKind.PEER,"later"));
    }
    public static void blockedHistoryProbe(Path temp)throws Exception{
        invoke("ensureStarted");
        var reporter=(ExecutorService)field("reporter").get(null);reporter.shutdownNow();assertTrue(reporter.awaitTermination(5,TimeUnit.SECONDS));buffer().drain();
        Path core=Files.createDirectory(temp.resolve("core"));Files.write(core.resolve("starfarer_obf.jar"),new byte[]{1});Files.write(core.resolve("starfarer.api.jar"),new byte[]{1});
        var constructor=CoopDiagnosticHistoryFile.class.getDeclaredConstructor(Path.class,String.class,Clock.class,int.class);constructor.setAccessible(true);
        var writer=constructor.newInstance(core,"detail282",Clock.fixed(Instant.parse("2026-11-13T08:00:00Z"),ZoneOffset.UTC),2*1024*1024);
        Object oldHistory,oldEnvironment; synchronized(CoopPerformanceDiagnostics.class){oldHistory=field("history").get(null);oldEnvironment=field("environment").get(null);field("history").set(null,writer);field("environment").set(null,true);}
        var error=new AtomicReference<Throwable>();Thread reporting=null;
        var network=new CoopNetworkDiagnostics("GUEST",8);
        try{
            CoopPerformanceDiagnostics.battleDetail(CoopPerformanceDiagnostics.DetailKind.REPLICA,"observedAtMillis=123 battle=first localPlayer=p role=GUEST");
            for(int i=0;i<31;i++)CoopPerformanceDiagnostics.battleDetail(CoopPerformanceDiagnostics.DetailKind.PEER,"observedAtMillis=200 battle=first row="+i);
            for(var stage:CoopPerformanceDiagnostics.Stage.values())CoopPerformanceDiagnostics.sample(stage,1000);
            for(int i=0;i<8;i++){
                CoopPerformanceDiagnostics.udp(i,0,0,0,1,0,0);
                network.queue(i,1,true,true,0,0,0,0);network.event(i,1,CoopNetworkDiagnostics.Event.ATTACH,CoopNetworkDiagnostics.Failure.NONE);
            }
            CoopPerformanceDiagnostics.network(network);
            synchronized(writer){
                reporting=new Thread(()->{try{invoke("report");}catch(Throwable e){error.set(e);}},"blocked-history-fixture");reporting.start();
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);boolean blocked=false;
                while(System.nanoTime()<deadline){var info=ManagementFactory.getThreadMXBean().getThreadInfo(reporting.getId());if(info!=null&&info.getLockInfo()!=null&&info.getLockInfo().getIdentityHashCode()==System.identityHashCode(writer)){blocked=true;break;}Thread.yield();}
                assertTrue(blocked,"actual report must wait inside the history writer while holding the file monitor");
                var done=new CountDownLatch(1);var producer=new Thread(()->{try{CoopPerformanceDiagnostics.battleDetail(CoopPerformanceDiagnostics.DetailKind.PEER,"observedAtMillis=456 battle=second player=p role=authority");}finally{done.countDown();}});producer.start();
                assertTrue(done.await(5,TimeUnit.SECONDS),"producer must not acquire the history/file monitor");producer.join();
            }
            reporting.join(5000);assertFalse(reporting.isAlive());assertNull(error.get());invoke("report");
            String text=Files.readString(core.resolve("coop-performance.log"));
            assertTrue(text.lines().count()>64,"the real writer must receive multiple legal batches, not one oversized append");
            assertEquals(1,text.split("observedAtMillis=123",-1).length-1);assertEquals(1,text.split("observedAtMillis=456",-1).length-1);
            assertTrue(text.contains("2026-11-13T08:00:00Z Coop perf detail=REPLICA observedAtMillis=123 battle=first"));assertTrue(text.contains("battle=second"));
            Path current=core.resolve("coop-performance.log");Files.move(current,core.resolve("saved.log"));Files.createDirectory(current);
            CoopPerformanceDiagnostics.battleDetail(CoopPerformanceDiagnostics.DetailKind.RECOVERY,"observedAtMillis=789 battle=failed-write");
            invoke("report");assertTrue(buffer().drain().isEmpty(),"write failure must not requeue unbounded history");
            Files.delete(current);CoopPerformanceDiagnostics.battleDetail(CoopPerformanceDiagnostics.DetailKind.PEER,"observedAtMillis=900 battle=recovered-write");invoke("report");
            assertTrue(Files.readString(current).contains("battle=recovered-write"));assertFalse(Files.readString(current).contains("battle=failed-write"));
        }finally{network.close();if(reporting!=null)reporting.join(5000);synchronized(CoopPerformanceDiagnostics.class){field("history").set(null,oldHistory);field("environment").set(null,oldEnvironment);}writer.close();buffer().drain();}
    }
    @Test void blockedWriterDisabledAndBothShutdownRacesAreVerifiedInIsolatedProcesses()throws Exception{
        var paths=new LinkedHashSet<String>(List.of(System.getProperty("java.class.path").split(java.util.regex.Pattern.quote(java.io.File.pathSeparator))));
        for(ClassLoader loader=Thread.currentThread().getContextClassLoader();loader!=null;loader=loader.getParent())if(loader instanceof java.net.URLClassLoader urls)for(var url:urls.getURLs())if(url.getProtocol().equals("file"))paths.add(Path.of(url.toURI()).toString());
        String classpath=String.join(java.io.File.pathSeparator,paths);
        for(String mode:List.of("history","disabled","close-race","late-race")){
            Path log=temp.resolve(mode+".log");var command=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin","java").toString()));
            if(mode.equals("disabled"))command.add("-Dcoop.diagnostics.disabled=true");
            command.addAll(List.of("-cp",classpath,"coop.combat.CoopDiagnostics282ModeProbe",mode,temp.resolve(mode).toString()));
            var process=new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
            try{assertTrue(process.waitFor(20,TimeUnit.SECONDS),mode+" did not terminate");assertEquals(0,process.exitValue(),Files.readString(log));assertTrue(Files.readString(log).contains("passed "+mode));}
            finally{process.destroyForcibly();}
        }
    }
}
