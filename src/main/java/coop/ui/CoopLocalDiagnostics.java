package coop.ui;

import coop.CoopModPlugin;
import coop.build.CoopBuildInfo;
import coop.diag.LocalDiagExport;
import coop.presence.Flight;
import java.io.*;
import java.nio.file.*;
import java.util.UUID;

/** Only a local intel button creates a session. No login, peer name or log text enters the recorder. */
final class CoopLocalDiagnostics {
    private CoopLocalDiagnostics() {}
    private record Session(Path folder, String seat) {}
    private static volatile Session current;
    private static volatile Thread closing;
    private static volatile boolean busy;
    static volatile String status = "尚未开启。可直接导出当前快照。";
    static volatile boolean success;

    static boolean recording() { return Flight.on(); }
    static boolean busy() { return busy; }

    private static void snapshot(CoopSessionIntelModel model, boolean only) {
        Flight.log("SESSION", only ? "INTEL_ONLY" : "INTEL_SNAPSHOT", "READ", "INFO",
                only ? "NO_EARLIER_TRACE" : "LOCAL_ONLY","","","","",
                "role",model.localRole(),"historySize",model.history().size(),"eventSize",model.events().size());
        var link = model.localLink();
        if (link != null) {
            Flight.log("SESSION","INTEL_LINK","READ","INFO","LOCAL_ONLY","","","","",
                    "rttMs",link.rttMillis(),"p95Ms",link.p95RttMillis(),"loss",link.lossPercent(),
                    "cadenceHz",link.cadenceHz());
        }
        int i=0;
        for(var sample:model.history()) {
            Flight.log("SESSION","INTEL_HISTORY","READ","INFO","LOCAL_ONLY","","","","",
                    "n",i++,"rttMs",sample.rttMillis(),"loss",sample.lossPercent());
        }
    }

    private static void begin(boolean only) throws IOException {
        CoopSessionIntelModel model = CoopSessionIntelFeed.currentModel();
        String seat = switch(model.localRole()) {case HOST -> "H";case GUEST -> "G";default -> "LOCAL";};
        String id = UUID.randomUUID().toString().replace("-","");
        Path tmp = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize();
        if(tmp.toString().startsWith("\\\\") || !Flight.plain(tmp)) throw new IOException();
        Path root = Files.createTempDirectory(tmp,"coop-local-");
        Path session = Files.createDirectory(Files.createDirectory(root.resolve("sessions")).resolve(id));
        Files.createDirectory(session.resolve(seat));
        try(InputStream in=CoopLocalDiagnostics.class.getResourceAsStream("/reference/points.tsv")){
            if(in!=null)Files.copy(in,session.resolve("points.tsv"));
        }
        Files.writeString(session.resolve("record.on"),id,StandardOpenOption.CREATE_NEW);
        Flight.start(session,seat,CoopBuildInfo.GIT_COMMIT);
        if(!Flight.on()) throw new IOException();
        current=new Session(session,seat);
        closing=null;
        try {
            snapshot(model,only);
            CoopModPlugin.observeLocalInstall();
        } catch(RuntimeException|LinkageError ex) {
            Flight.caught("RUNTIME_READ","UNAVAILABLE",ex);
        }
    }
    private static void seal(){
        if(current!=null && Flight.on()) closing=Flight.detach();
    }
    // Feed callbacks can run with the feed monitor held. Never wait for the UI or disk here.
    static void sessionClosed(){
        if(current==null||busy)return;
        try {seal();} catch(RuntimeException|LinkageError ignored){}
        current=null;
        closing=null;
        success=false;
        status="本次联机会话已结束。新会话需重新开启记录。";
    }
    static synchronized void toggle(){
        if(busy)return;
        success=false;
        try {
            if (recording()) {
                seal();
                status="已停止。现在可导出，重新开始将另开记录。";
            } else {
                begin(false);
                status="正在本机记录。复现后点一键导出，或随时停止。";
            }
        } catch(Exception|LinkageError unavailable){
            status="未能切换记录，请检查本机临时目录和模组安装。";
        }
    }
    private static synchronized Session prepare() throws IOException {
        if(busy)throw new IOException();
        if(current==null)begin(true);
        else if(recording())snapshot(CoopSessionIntelFeed.currentModel(),false);
        seal();
        busy=true;
        success=false;
        status="正在后台生成本机报告。稍后重开联机会话页查看结果。";
        return current;
    }
    private static LocalDiagExport.Result write(Session requested,Path output)throws IOException {
        try {
            Thread writer=closing;
            if(writer!=null){
                writer.join(5000);
                if(writer.isAlive())throw new IOException();
            }
            return LocalDiagExport.export(requested.folder(),output,requested.seat());
        } catch(InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException(ex);
        }
    }
    private static synchronized void complete(LocalDiagExport.Result result) {
        success=result!=null&&result.zip()!=null;
        if(success){
            status="已导出 "+result.zip().getFileName()+"。"+result.message();
            current=null;
            closing=null;
        } else status=result==null?"未生成报告，请检查桌面路径和可用空间后重试。":result.message();
        busy=false;
    }
    /** Resolve the desktop and process the sealed local files away from the game loop. */
    static synchronized void request(java.util.concurrent.Callable<Path> destination) {
        if(busy)return;
        try{
            Session requested=prepare();
            Thread task=new Thread(()->{
                LocalDiagExport.Result result=null;
                try{result=write(requested,destination.call());}
                catch(Exception|LinkageError ignored){}
                finally{complete(result);}
            },"coop-local-export");
            task.setDaemon(true);
            task.start();
        } catch(Exception|LinkageError unavailable){complete(null);}
    }
    static CoopDiagnosticReportExporter.ExportResult exportNow(Path output)throws IOException {
        Session requested=prepare();
        LocalDiagExport.Result result=null;
        try {
            result=write(requested,output);
            if(result.zip()==null)throw new IOException(result.message());
            return new CoopDiagnosticReportExporter.ExportResult(result.zip(),0,Files.size(result.zip()));
        } finally { complete(result); }
    }
}
