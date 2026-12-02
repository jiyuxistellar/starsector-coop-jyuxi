package coop.launcher;

import java.io.IOException;
import java.net.Socket;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;
import org.json.JSONObject;

/** Actual manager, local HTTP and ZIP files; native folder display and IDM integration remain unverified. */
public final class BrowserReportExportTest {
    private static int assertions;
    private static void check(boolean ok,String reason) {assertions++;if(!ok)throw new AssertionError(reason);}
    private record Session(String cookie,String csrf) { }
    private record Reply(int status,Map<String,List<String>> headers,byte[] body) {
        JSONObject json() throws Exception {return new JSONObject(new String(body,StandardCharsets.UTF_8));}
        String header(String name) {for(var e:headers.entrySet())if(e.getKey()!=null&&e.getKey().equalsIgnoreCase(name))return e.getValue().get(0);return "";}
    }
    private static final class Operations implements BrowserGameOperations {
        final BrowserGameManager manager;Path revealed;
        Operations(BrowserGameManager manager){this.manager=manager;}
        public JSONObject progress()throws Exception{return manager.progress();}
        public JSONObject status()throws Exception{return manager.status();}
        public JSONObject verify()throws Exception{return manager.verify();}
        public JSONObject logs(int max)throws Exception{return manager.logs(max);}
        public JSONObject roomStatus()throws Exception{return manager.roomStatus();}
        public JSONObject detect(String path)throws Exception{return manager.detect(path);}
        public JSONObject install(boolean optional)throws Exception{return manager.install(optional);}
        public JSONObject rollback()throws Exception{return manager.rollback();}
        public JSONObject launch()throws Exception{return manager.launch();}
        public JSONObject openLogFolder()throws Exception{return manager.openLogFolder();}
        public JSONObject exportLogs(boolean save)throws Exception{return manager.exportLogs(save);}
        public JSONObject revealExport(String filename)throws Exception {
            revealed=manager.exportFile(filename);
            return new JSONObject().put("requested",true).put("directory",revealed.getParent().toString());
        }
    }
    private static final class Server implements AutoCloseable {
        final BrowserBridge bridge;final URI origin;final Thread thread;final AtomicReference<Throwable> failure=new AtomicReference<>();
        Server(Path project,Path temporary,Operations operations)throws Exception {
            Path web=Files.createDirectories(temporary.resolve("web"));
            Files.writeString(web.resolve("index.html"),"<html><head></head><body>export fixture</body></html>");
            bridge=new BrowserBridge(project,temporary.resolve("状态 exports"),web,0,operations);origin=URI.create(bridge.url());
            thread=new Thread(()->{try{bridge.serve();}catch(Throwable error){failure.set(error);}},"report-export-http-test");thread.start();
        }
        Reply call(String path,JSONObject body,Session session,boolean csrf)throws Exception {
            byte[] payload=body==null?new byte[0]:body.toString().getBytes(StandardCharsets.UTF_8);
            StringBuilder head=new StringBuilder((body==null?"GET":"POST")+" "+path+" HTTP/1.1\r\nHost: "+origin.getRawAuthority()+"\r\nOrigin: "+origin+"\r\nConnection: close\r\n");
            if(session!=null){head.append("Cookie: ").append(session.cookie()).append("\r\n");if(csrf)head.append("X-Coop-CSRF: ").append(session.csrf()).append("\r\n");}
            if(body!=null)head.append("Content-Type: application/json\r\nContent-Length: ").append(payload.length).append("\r\n");
            head.append("\r\n");byte[] raw;
            try(Socket socket=new Socket(origin.getHost(),origin.getPort())) {
                socket.setSoTimeout(15000);socket.getOutputStream().write(head.toString().getBytes(StandardCharsets.US_ASCII));socket.getOutputStream().write(payload);socket.getOutputStream().flush();
                ByteArrayOutputStream result=new ByteArrayOutputStream();socket.getInputStream().transferTo(result);raw=result.toByteArray();
            }
            int divider=-1;for(int i=0;i+3<raw.length;i++)if(raw[i]=='\r'&&raw[i+1]=='\n'&&raw[i+2]=='\r'&&raw[i+3]=='\n'){divider=i;break;}
            if(divider<0)throw new IOException("HTTP header boundary missing");
            String[] lines=new String(raw,0,divider,StandardCharsets.US_ASCII).split("\r\n");Map<String,List<String>> headers=new HashMap<>();
            for(int i=1;i<lines.length;i++){int colon=lines[i].indexOf(':');headers.put(lines[i].substring(0,colon),List.of(lines[i].substring(colon+1).trim()));}
            return new Reply(Integer.parseInt(lines[0].split(" ")[1]),headers,Arrays.copyOfRange(raw,divider+4,raw.length));
        }
        Session pair()throws Exception {
            var page=call("/",null,null,false);var match=Pattern.compile("name=\"coop-local-pairing\" content=\"([^\"]+)\"").matcher(new String(page.body(),StandardCharsets.UTF_8));
            if(!match.find())throw new AssertionError("page handoff missing");
            Reply paired=call("/api/v1/session",new JSONObject().put("code",match.group(1)),null,false);check(paired.status()==200,"local automatic handoff succeeds");
            return new Session(paired.header("Set-Cookie").split(";",2)[0],paired.json().getString("csrf"));
        }
        public void close()throws Exception {bridge.close();thread.join(5000);check(!thread.isAlive()&&failure.get()==null,"export HTTP server closes cleanly");}
    }
    private static JSONObject options(String role)throws Exception {
        return new JSONObject().put(CoopLauncherConfig.HOST_PORT,role.equals("HOST")?"7777":"")
                .put(CoopLauncherConfig.CONNECT_HOST,role.equals("GUEST")?"192.0.2.42":"")
                .put(CoopLauncherConfig.CONNECT_PORT,"7777").put(CoopLauncherConfig.PASSWORD,"E3-PRIVATE-PASSWORD");
    }
    private static void fixture(Path source,Path game,Path project)throws Exception {
        try(var files=Files.list(source)){for(Path p:files.toList())if(Files.isRegularFile(p)&&(p.toString().endsWith(".jar")||List.of("starsector.sh","compiler_directives.txt").contains(p.getFileName().toString())))Files.copy(p,game.resolve(p.getFileName()));}
        Files.createDirectories(game.resolve("jre_linux/bin"));Files.copy(source.resolve("jre_linux/bin/java"),game.resolve("jre_linux/bin/java"));Files.copy(source.resolve("jre_linux/release"),game.resolve("jre_linux/release"));
        Files.createDirectories(game.resolve("native/linux"));Files.createDirectories(game.resolve("saves/common"));Files.createDirectories(game.resolve("mods/coop/jars"));
        Files.copy(project.resolve("mod_info.json"),game.resolve("mods/coop/mod_info.json"));
        for(String name:List.of("coop.jar","coop-forks.jar"))Files.copy(project.resolve("jars/"+name),game.resolve("mods/coop/jars/"+name));
        Files.writeString(game.resolve("starsector.log"),"diagnostic fixture only\npassword=E3-PRIVATE-PASSWORD\nAuthorization: Bearer E3-PRIVATE-TOKEN\ncoop://host?pw=E3-OLD-INVITE\n");
    }
    private static String text(ZipFile zip,String name)throws Exception{return new String(zip.getInputStream(zip.getEntry(name)).readAllBytes(),StandardCharsets.UTF_8);}
    private static void archive(Path file,String prefix,String source)throws Exception {
        check(Files.isRegularFile(file)&&Files.size(file)>0,"saved report exists before any browser transfer");
        check(file.getFileName().toString().startsWith(prefix+"_"),"report basename has the resolved host/guest/unknown prefix");
        try(ZipFile zip=new ZipFile(file.toFile())) {
            check(zip.getEntry("report.txt")!=null&&zip.getEntry("report-identity.json")!=null&&zip.getEntry("status.json")!=null,"ZIP has human and structured identity plus diagnostic status");
            JSONObject identity=new JSONObject(text(zip,"report-identity.json"));
            check(identity.getString("roleSource").equals(source),"archive records the actual role-provenance source");
            check(text(zip,"report.txt").contains("Role               "+identity.getString("role").toLowerCase(Locale.ROOT)),"human report role matches structured metadata");
            check(text(zip,"report.txt").contains("Mod version        "+identity.getString("coreVersion")),"human report contains the exact installed core version");
            for(var entries=zip.entries();entries.hasMoreElements();) {
                var entry=entries.nextElement();if(entry.isDirectory())continue;String contents=text(zip,entry.getName());
                check(!contents.contains("E3-PRIVATE-PASSWORD")&&!contents.contains("E3-PRIVATE-TOKEN")&&!contents.contains("E3-OLD-INVITE"),"diagnostic entry redacts password, auth token and historical invitation");
            }
        }
    }
    private static JSONObject exported(Server server,Session session)throws Exception {
        Reply reply=server.call("/api/v1/logs/export",new JSONObject().put("confirm",true).put("includeSave",false),session,true);
        check(reply.status()==200,"confirmed HTTP export succeeds independently of optional browser transfer");
        JSONObject result=reply.json();check(result.getBoolean("saved")&&!result.has("path"),"HTTP confirms saved state and removes the private adapter field");
        check(result.getString("localPath").contains("OneDrive 桌面"),"authenticated result identifies the redirected Unicode Desktop");
        return result;
    }
    private static void pureIdentityRules()throws Exception {
        JSONObject empty=new JSONObject(),host=options("HOST"),guest=options("GUEST");
        check(BrowserReportIdentity.role(empty,empty,host,"root").role().equals("HOST"),"unambiguous saved host configuration resolves host");
        check(BrowserReportIdentity.role(empty,empty,guest,"root").role().equals("GUEST"),"unambiguous saved guest configuration resolves guest");
        check(BrowserReportIdentity.role(empty,empty,new JSONObject(),"root").role().equals("UNKNOWN"),"empty configuration does not default to a host UI tab");
        check(BrowserReportIdentity.role(empty,empty,host.put(CoopLauncherConfig.CONNECT_HOST,"other"),"root").role().equals("UNKNOWN"),"conflicting host/guest configuration stays unknown");
        JSONObject launch=new JSONObject().put("root","root").put("pid",42).put("role","GUEST");
        check(BrowserReportIdentity.role(empty,launch,options("HOST"),"root").source().equals("last-bridge-launch"),"last matching launch outranks subsequently changed UI configuration");
        check(BrowserReportIdentity.role(empty,launch,options("HOST"),"different").role().equals("HOST"),"last launch from a different game root cannot supply the role");
        check(BrowserReportIdentity.role(new JSONObject().put("verified",true).put("role","HOST"),launch,guest,"root").liveVerified(),"verified current publisher outranks last launch and saved configuration");
        check(!BrowserReportIdentity.role(new JSONObject().put("verified","true").put("role","HOST"),empty,guest,"root").liveVerified(),"a string verified flag never becomes a trusted live role");
        check(BrowserReportIdentity.savedRole(new JSONObject().put(CoopLauncherConfig.CONNECT_HOST,true)).role().equals("UNKNOWN"),"malformed saved host type cannot fabricate a guest role");
        check(BrowserReportIdentity.role(empty,new JSONObject().put("root","root").put("pid",42.5).put("role","HOST"),guest,"root").source().equals("saved-launch-configuration"),"malformed launch PID cannot outrank valid saved configuration");
        var role=BrowserReportIdentity.savedRole(guest);String name=BrowserReportIdentity.filename(role,"0.2.70",Instant.parse("2026-11-11T02:45:00.123Z").toEpochMilli(),ZoneId.of("Asia/Shanghai"),"abcdef123456");
        check(name.equals("G-guest_20261111-104500-123_v0.2.70_abcdef123456.zip"),"role, local timestamp, version and unique suffix have one exact shared format");
        check(BrowserReportIdentity.allowedFilename(name)&&BrowserReportIdentity.allowedFilename("coop-browser-diagnostics-12345678-1234-1234-1234-123456789012.zip"),"strict report resolver accepts both new and existing UUID names");
        check(!BrowserReportIdentity.allowedFilename("../outside.zip")&&!BrowserReportIdentity.allowedFilename("G-guest_20261111-104500-123_v../outside_abcdef123456.zip"),"report basename validation rejects path traversal");
    }
    public static void main(String[] args)throws Exception {
        pureIdentityRules();
        Path project=Path.of(System.getProperty("coop.test.project")).toRealPath(),source=Path.of(System.getProperty("coop.test.linuxGame")).toRealPath();
        Path temporary=Files.createTempDirectory("coop-report-e3-");Process process=null;
        try {
            Path game=Files.createDirectories(temporary.resolve("游戏 Unicode space")),state=temporary.resolve("状态 exports");fixture(source,game,project);
            Path cfg=game.resolve("saves/common/coop_options.json.data");Files.writeString(cfg,options("GUEST").toString());
            Path desktop=Files.createDirectories(temporary.resolve("OneDrive 桌面"));
            BrowserGameManager manager=new BrowserGameManager(project,state,()->desktop);Operations operations=new Operations(manager);
            try(Server server=new Server(project,temporary,operations)) {
                Reply unauth=server.call("/api/v1/logs/export",new JSONObject().put("confirm",true),null,false);check(unauth.status()==401,"unauthenticated callers cannot export or see local paths: "+unauth.status()+" "+new String(unauth.body(),StandardCharsets.UTF_8));
                Session session=server.pair();
                check(server.call("/api/v1/game/detect",new JSONObject().put("path",game.toString()),session,true).status()==200,"real Linux game fixture is detected over HTTP");
                check(server.call("/api/v1/logs/export",new JSONObject().put("confirm",true),session,false).status()==403,"diagnostic export retains CSRF protection");
                check(server.call("/api/v1/logs/export",new JSONObject(),session,true).status()==409,"diagnostic export retains explicit confirmation");
                JSONObject first=exported(server,session);Path firstFile=Path.of(first.getString("localPath"));check(firstFile.getParent().equals(desktop),"ZIP directly on Desktop, without an exports subfolder");check(!Files.exists(state.resolve("exports")),"new export does not create a hidden exports folder");archive(firstFile,"G-guest","saved-launch-configuration");diagnosticRetention(game,manager,temporary);
                check(first.getString("filename").contains("_v"+CoopInstallCheck.readJarVersion(game.resolve("mods/coop/jars/coop.jar").toFile())+"_"),"HTTP filename uses the installed JAR version rather than a hardcoded or old reference version");
                Reply download=server.call(first.getString("download"),null,session,false);
                check(download.status()==200&&Arrays.equals(download.body(),Files.readAllBytes(firstFile)),"optional authenticated download returns the exact already-saved ZIP");
                check(download.header("Content-Disposition").contains(first.getString("filename")),"HTTP download header preserves the actual role/version filename");
                Session other=server.pair();check(server.call(first.getString("download"),null,other,false).status()==404,"other local session cannot download this report");
                check(server.call("/api/v1/logs/export/reveal",new JSONObject().put("reportId",first.getString("reportId")).put("confirm",true),other,true).status()==404,"other local session cannot reveal this report by ID");
                check(server.call("/api/v1/logs/export/reveal",new JSONObject().put("reportId",first.getString("reportId")),session,true).status()==409,"local folder reveal retains explicit confirmation");
                check(server.call("/api/v1/logs/export/reveal",new JSONObject().put("reportId",first.getString("reportId")).put("confirm",true).put("path","/etc"),session,true).status()==200
                        &&operations.revealed.equals(firstFile),"folder dispatch uses only the registered report, ignoring arbitrary client path text");
                long fixed=Instant.parse("2026-11-11T02:45:00.123Z").toEpochMilli();JSONObject sameClockA=manager.exportLogs(false,fixed,ZoneId.of("Asia/Shanghai"));Path fixedA=Path.of(sameClockA.getString("path"));byte[] old=Files.readAllBytes(fixedA);
                JSONObject sameClockB=manager.exportLogs(false,fixed,ZoneId.of("Asia/Shanghai"));check(!sameClockA.getString("filename").equals(sameClockB.getString("filename"))&&Arrays.equals(old,Files.readAllBytes(fixedA)),"same-timestamp reports receive distinct names without overwriting the earlier ZIP");
                process=new ProcessBuilder("/bin/sleep","90").start();manager.recordStarted(process);
                JSONObject launch=new JSONObject(Files.readString(state.resolve("process.json")));check(launch.getString("role").equals("GUEST")&&launch.has("coreVersion")&&launch.has("browserVersion"),"successful controlled launch persists report role and version context");
                Files.writeString(game.resolve("saves/common/coop_browser_status.json"),new JSONObject().put("apiVersion",1).put("pid",process.pid()).put("startedAt",process.info().startInstant().orElseThrow().toString()).put("updatedAt",System.currentTimeMillis()).put("role","HOST").put("connectionStatus","ACTIVE").put("players",2).toString());
                JSONObject live=exported(server,session);archive(Path.of(live.getString("localPath")),"H-host","live-game-observation");
                process.destroyForcibly();process.waitFor();process=null;Files.writeString(cfg,options("HOST").toString());
                JSONObject last=exported(server,session);archive(Path.of(last.getString("localPath")),"G-guest","last-bridge-launch");
                String oldest=first.getString("download");JSONObject latest=null;for(int i=0;i<12;i++)latest=exported(server,session);
                check(server.call(oldest,null,session,false).status()==404,"bounded optional registration evicts old references instead of failing later exports");
                check(server.call(latest.getString("download"),null,session,false).status()==200&&Files.exists(firstFile),"latest optional download works while older directly-saved files remain on disk");
                Files.writeString(state.resolve("process.json"),"broken");Files.writeString(cfg,"{broken password=E3-PRIVATE-PASSWORD");
                JSONObject unknown=exported(server,session);Path unknownFile=Path.of(unknown.getString("localPath"));archive(unknownFile,"U-unknown","unknown");
                try(ZipFile zip=new ZipFile(unknownFile.toFile())) {check(zip.getEntry("coop_options.redacted.json")==null,"malformed configuration is omitted rather than packed or replaced with invented empty settings");}
                Path installedJar=game.resolve("mods/coop/jars/coop.jar");byte[] originalJar=Files.readAllBytes(installedJar);Files.writeString(installedJar,"damaged diagnostic fixture jar");
                JSONObject damaged=exported(server,session);check(damaged.getString("filename").contains("_vunknown_"),"damaged installed JAR records unknown version while diagnostics still export");Files.write(installedJar,originalJar);
                JSONObject replace=exported(server,session);Path replaced=Path.of(replace.getString("localPath"));
                Files.delete(replaced);Files.writeString(replaced,"replacement not original report");
                check(server.call(replace.getString("download"),null,session,false).status()==404,"registered report replacement is rejected by download path identity");
                try{manager.exportFile(replaced.getFileName().toString());throw new AssertionError("replaced report accepted");}catch(IOException expected){check(true,"manager rejects replaced Desktop report");}
                Path guessed=desktop.resolve("H-host_20261111-104500-123_v0.2.71_abcdef123456.zip");Files.writeString(guessed,"not created by this bridge");
                try{manager.exportFile(guessed.getFileName().toString());throw new AssertionError("unregistered Desktop file accepted");}catch(IOException expected){check(true,"guessing a valid Desktop basename does not authorize a file read");}
                Path missingState=temporary.resolve("no Desktop hidden fallback");
                BrowserGameManager missingDesktop=new BrowserGameManager(project,missingState,()->{throw new IOException("系统桌面不可用");});missingDesktop.detect(game.toString());
                try{missingDesktop.exportLogs(false);throw new AssertionError("missing Desktop silently succeeded");}catch(IOException expected){check(expected.getMessage().contains("桌面"),"missing Desktop returns an actionable error");}
                check(!Files.exists(missingState.resolve("exports")),"missing Desktop does not silently create a hidden export folder");
                Path legacy=Files.createDirectories(state.resolve("exports")).resolve("coop-browser-diagnostics-12345678-1234-1234-1234-123456789012.zip");Files.copy(unknownFile,legacy);check(manager.exportFile(legacy.getFileName().toString()).equals(legacy),"previous UUID reports remain resolvable after upgrade");
                try{manager.exportFile("../outside.zip");throw new AssertionError("path traversal accepted");}catch(IOException expected){check(true,"public resolver rejects path traversal");}
                Path link=unknownFile.getParent().resolve("U-unknown_20261111-104500-123_vunknown_123456789abc.zip");Files.createSymbolicLink(link,temporary.resolve("outside.zip"));
                try{manager.exportFile(link.getFileName().toString());throw new AssertionError("symlink accepted");}catch(IOException expected){check(true,"public resolver rejects report symlinks");}
            }
        } finally {
            if(process!=null&&process.isAlive()){process.destroyForcibly();process.waitFor();}
            try(var paths=Files.walk(temporary)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}
        }
        System.out.println("PASS "+assertions+" assertions (actual manager/local HTTP/ZIP identity and redaction; controlled process, no game or native folder display)");
    }
private static JSONObject exportedLogRange(ZipFile zip,String entry)throws Exception {
    check(zip.getEntry("logs/export-ranges.json")!=null,"report exposes source-byte export coverage instead of implying complete logs");
    var rows=new JSONObject(text(zip,"logs/export-ranges.json")).getJSONArray("files");
    for(int i=0;i<rows.length();i++) {
        var row=rows.getJSONObject(i);
        if(entry.equals(row.optString("entry")))return row;
    }
    throw new AssertionError("Missing exported source range: "+entry);
}

private static boolean hasExportedLogRange(ZipFile zip,String entry)throws Exception {
    var rows=new JSONObject(text(zip,"logs/export-ranges.json")).getJSONArray("files");
    for(int i=0;i<rows.length();i++)if(entry.equals(rows.getJSONObject(i).optString("entry")))return true;
    return false;
}

private static void diagnosticRetention(Path game,BrowserGameManager manager,Path temporary)throws Exception {
    Path gameLog=game.resolve("starsector.log"),current=game.resolve("coop-performance.log"),rotated=game.resolve("coop-performance.log.1");
    Path gamePrior = game.resolve("starsector.log.1"), console = game.resolve("browser-game-output.log");
    byte[] original=Files.readAllBytes(gameLog);
    byte[] originalPrior = Files.exists(gamePrior) ? Files.readAllBytes(gamePrior) : null;
    byte[] originalConsole = Files.exists(console) ? Files.readAllBytes(console) : null;
    try {
        String padding = "x".repeat(3 * 1024 * 1024) + "\n";
        String noisy = "100 [Thread-2] INFO fixture - first-game-line\n" + padding
                + "900 [Thread-2] INFO fixture - latest-game-line\n";
        String rolled = "100 [Thread-2] INFO fixture - first-rotated-line\n" + padding;
        String stdout = "5 [Thread-2] WARN fixture - first OpenAL init error\r\n"
                + "coop://example.invalid?token=E3-OLD-INVITE\r\n"
                + "Authorization:\r\n    Bearer E3-PRIVATE-TOKEN\r\n"
                + "\"access_token\"\n:\n\n\"E3-PRIVATE-TOKEN\"\n"
                + "room secret without a key E3-PRIVATE-PASSWORD\n" + padding
                + "900 [Thread-2] ERROR fixture - final OpenAL stack\n";
        String quiet="200 [Thread-2] INFO coop.util.CoopPerformanceDiagnostics - battle-start-kept\n"
                +"password=E3-PRIVATE-PASSWORD\nAuthorization: Bearer E3-PRIVATE-TOKEN\n"
                +"300 [Thread-2] INFO coop.util.CoopPerformanceDiagnostics - battle-end-kept\n";
        String previous="100 [Thread-2] INFO coop.util.CoopFrameProfiler - previous-diagnostic-generation\n";
        Files.writeString(gameLog,noisy);Files.writeString(current,quiet);Files.writeString(rotated,previous);
        Files.writeString(gamePrior, rolled);
        Files.writeString(console, stdout);
        var result=manager.exportLogs(false);Path archive=Path.of(result.getString("path"));
        try(ZipFile zip=new ZipFile(archive.toFile())) {
            check(zip.getEntry("logs/coop-performance.log")!=null&&zip.getEntry("logs/coop-performance.log.1")!=null,
                    "fixed current and rotated diagnostic streams are exported together");
            String body=text(zip,"logs/coop-performance.log");
            check(body.contains("battle-start-kept")&&body.contains("battle-end-kept"),
                    "quiet diagnostic stream retains battle boundaries despite the large ordinary game log");
            check(text(zip,"logs/coop-performance.log.1").contains("previous-diagnostic-generation"),
                    "rotated diagnostic generation remains independently available");
            check(!body.contains("E3-PRIVATE-PASSWORD")&&!body.contains("E3-PRIVATE-TOKEN"),
                    "dedicated diagnostic streams use the existing credential redaction");
            check(text(zip,"logs/starsector.log").contains("latest-game-line")
                    &&text(zip,"logs/starsector.log").contains("first-game-line"),
                    "game log keeps the startup and end of a file beyond the old limit");
            check(text(zip, "logs/starsector.log.1").contains("first-rotated-line"),
                    "the full rotated game log retains startup before log rotation");
            String startup = text(zip, "logs/browser-game-output.log");
            check(startup.contains("first OpenAL init error") && startup.contains("final OpenAL stack"),
                    "console report carries both the first initialization error and the final stack");
            check(!startup.contains("E3-OLD-INVITE") && !startup.contains("E3-PRIVATE-TOKEN")
                            && !startup.contains("E3-PRIVATE-PASSWORD"),
                    "newly included log history redacts old invitations, multiline credentials and the configured password");
            for(Path file:List.of(gameLog, gamePrior, console, current, rotated)) {
                var complete=exportedLogRange(zip,"logs/"+file.getFileName());
                check(complete.getLong("size")==Files.size(file)&&complete.getLong("startByte")==0
                        &&complete.getLong("endByte")==Files.size(file)&&!complete.getBoolean("truncated"),
                        "untruncated diagnostic metadata marks the complete original byte range");
            }
        }
        // An allowed basename never authorizes following a symlink outside the
        // game root. Existing suite already requires symlink support on Linux.
        Files.delete(rotated);Path outside=temporary.resolve("external-diagnostic-secret.txt");
        Files.writeString(outside,"EXTERNAL-DIAGNOSTIC-SECRET");Files.createSymbolicLink(rotated,outside);
        var linked=manager.exportLogs(false);
        try(ZipFile zip=new ZipFile(Path.of(linked.getString("path")).toFile())) {
            check(zip.getEntry("logs/coop-performance.log.1")==null,
                    "diagnostic log symlink is omitted rather than following its target");
            check(!hasExportedLogRange(zip,"logs/coop-performance.log.1"),
                    "omitted symlink cannot be represented as an exported regular-file range");
            for(var entries=zip.entries();entries.hasMoreElements();) {
                var entry=entries.nextElement();
                if(!entry.isDirectory())check(!text(zip,entry.getName()).contains("EXTERNAL-DIAGNOSTIC-SECRET"),
                        "no report entry leaks the external symlink target");
            }
        }
    } finally {
        Files.write(gameLog,original);Files.deleteIfExists(current);Files.deleteIfExists(rotated);
        if (originalPrior == null) Files.deleteIfExists(gamePrior); else Files.write(gamePrior, originalPrior);
        if (originalConsole == null) Files.deleteIfExists(console); else Files.write(console, originalConsole);
    }
}

}
