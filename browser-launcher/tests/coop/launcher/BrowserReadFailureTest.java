package coop.launcher;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;
import org.json.*;

/** Real game-file fixtures and authenticated loopback HTTP; never starts the native game. */
public final class BrowserReadFailureTest {
    private static int assertions;
    private static void yes(boolean value, String reason) {
        assertions++; if (!value) throw new AssertionError(reason);
    }
    private static final String BAD = "{\n \"password\": \"do-not-echo-this-fixture\",\n \"value\": ,\n}";
    private static void copyGame(Path source, Path game) throws Exception {
        try (var files=Files.list(source)) {
            for (Path p:files.toList()) if(Files.isRegularFile(p) && (p.toString().endsWith(".jar")
                    || Set.of("starsector.sh","compiler_directives.txt").contains(p.getFileName().toString())))
                Files.copy(p,game.resolve(p.getFileName()));
        }
        Files.createDirectories(game.resolve("jre_linux/bin"));
        Files.copy(source.resolve("jre_linux/release"),game.resolve("jre_linux/release"));
        Files.copy(source.resolve("jre_linux/bin/java"),game.resolve("jre_linux/bin/java"));
        Path natives = Files.createDirectories(game.resolve("native/linux"));
        try (var files = Files.list(source.resolve("native/linux"))) {
            for (Path file : files.toList()) Files.copy(file, natives.resolve(file.getFileName()));
        }
    }
    private static String failure(Callable operation) throws Exception {
        try { operation.run(); } catch(Exception e) { return e.getMessage(); }
        throw new AssertionError("operation unexpectedly accepted invalid input");
    }
    private static void copyGameAssets(Path project, Path targetMod) throws IOException {
        for (String folder : List.of("data", "graphics")) {
            Path source = project.resolve(folder);
            try (var files = Files.walk(source)) {
                for (Path file : files.toList()) {
                    Path target = targetMod.resolve(folder).resolve(source.relativize(file));
                    if (Files.isDirectory(file)) Files.createDirectories(target);
                    else Files.copy(file, target);
                }
            }
        }
    }
    private interface Callable { void run() throws Exception; }
    private record Response(int status, String headers, byte[] bytes) {
        JSONObject json() throws Exception { return new JSONObject(new String(bytes,StandardCharsets.UTF_8)); }
    }
    private static final class Http implements AutoCloseable {
        final BrowserBridge bridge;
        final Thread thread;
        final URI origin;
        String cookie="", csrf="";
        Http(Path project, Path state, BrowserGameOperations manager) throws Exception {
            bridge=new BrowserBridge(project,state,project.resolve("browser-launcher/web"),0,manager);
            origin=URI.create(bridge.url());
            thread=new Thread(()->{try{bridge.serve();}catch(IOException e){throw new RuntimeException(e);}},"read-failure-http");
            thread.start();
        }
        Response request(String path, JSONObject value, boolean auth) throws Exception {
            byte[] body=value==null?new byte[0]:value.toString().getBytes(StandardCharsets.UTF_8);
            String h=(value==null?"GET":"POST")+" "+path+" HTTP/1.1\r\nHost: "+origin.getRawAuthority()
                    +"\r\nOrigin: "+origin+"\r\nConnection: close\r\n"
                    +(auth?"Cookie: "+cookie+"\r\nX-Coop-CSRF: "+csrf+"\r\n":"")
                    +(value==null?"":"Content-Type: application/json\r\nContent-Length: "+body.length+"\r\n")+"\r\n";
            byte[] bytes;
            try(Socket socket=new Socket(origin.getHost(),origin.getPort())) {
                socket.setSoTimeout(15000); socket.getOutputStream().write(h.getBytes(StandardCharsets.US_ASCII));
                socket.getOutputStream().write(body); socket.getOutputStream().flush();
                bytes=socket.getInputStream().readAllBytes();
            }
            String all=new String(bytes,StandardCharsets.ISO_8859_1); int split=all.indexOf("\r\n\r\n");
            return new Response(Integer.parseInt(all.split(" ")[1]),all.substring(0,split),Arrays.copyOfRange(bytes,split+4,bytes.length));
        }
        void pair() throws Exception {
            var page=request("/",null,false);
            var m=Pattern.compile("name=\"coop-local-pairing\" content=\"([^\"]+)\"").matcher(new String(page.bytes(),StandardCharsets.UTF_8));
            yes(m.find(),"same-origin handoff present");
            Response result=request("/api/v1/session",new JSONObject().put("code",m.group(1)),false);
            yes(result.status()==200,"pairing succeeds independently of configuration");
            var c=Pattern.compile("(?im)^Set-Cookie: (coop_session=[^;\\r\\n]+)").matcher(result.headers());
            if(!c.find())throw new AssertionError("cookie missing"); cookie=c.group(1);csrf=result.json().getString("csrf");
        }
        public void close() throws Exception { bridge.close(); thread.join(5000); yes(!thread.isAlive(),"server closes"); }
    }
    public static void main(String[] args) throws Exception {
        boolean baseline=args.length>0 && args[0].equals("--baseline");
        Path project=Path.of(System.getProperty("coop.test.project")).toRealPath();
        Path game=Files.createTempDirectory("coop-read-errors-中文-");
        Path state=Files.createTempDirectory("coop-read-state-");
        Path desktop=Files.createDirectory(state.resolve("桌面"));
        copyGame(Path.of(System.getProperty("coop.test.linuxGame")),game);
        var manager=new BrowserGameManager(project,state,()->desktop);
        manager.detect(game.toString());
        Path installed=Files.createDirectories(game.resolve("mods/coop"));
        Path jars=Files.createDirectories(installed.resolve("jars"));
        for(String name:List.of("coop.jar","coop-forks.jar"))Files.copy(project.resolve("jars/"+name),jars.resolve(name));
        copyGameAssets(project, installed);
        String original=Files.readString(project.resolve("mod_info.json"));
        String commented=original.replaceFirst("\\{","{ # game metadata comment\n");
        Path meta=installed.resolve("mod_info.json"); Files.writeString(meta,commented);
        if(baseline) {
            String message=failure(manager::status);
            yes(message.contains("Missing value"),"baseline rejects legal commented Coop metadata");
            System.out.println("BASELINE commented Coop metadata: "+message);
        } else {
            yes(manager.status().getBoolean("installed"),"legal comments accepted in installed Coop metadata");
            yes(manager.status().getBoolean("statusComplete"),"commented metadata does not invalidate status");
            yes(Files.readString(meta).equals(commented),"metadata bytes are not rewritten");
            yes(!manager.verify().getBoolean("canLaunch"),"comment support does not bypass payload integrity");
        }
        Files.writeString(meta,original);
        Path enabled=game.resolve("mods/enabled_mods.json");
        String valid="{\"enabledMods\":[\"coop\"]}";
        Files.writeString(enabled,valid);
        if(!baseline)yes(manager.verify().getBoolean("canLaunch"),"exact unmodified payload passes launch guards");
        List<Path> invalidFiles=List.of(enabled,meta,state.resolve("process.json"),state.resolve("process-exit.json"),
                game.resolve(".coop-browser-backups/latest.json"),
                game.resolve(".coop-browser-backups/00000000-0000-0000-0000-000000000001/manifest.json"));
        for(Path invalid:invalidFiles) {
            Files.createDirectories(invalid.getParent());
            if(invalid.getFileName().toString().equals("process-exit.json")) Files.writeString(state.resolve("process.json"),"{\"pid\":0}");
            if(invalid.getFileName().toString().equals("manifest.json"))Files.writeString(game.resolve(".coop-browser-backups/latest.json"),"{\"transaction\":\"00000000-0000-0000-0000-000000000001\"}");
            Files.writeString(invalid,BAD);
            if(baseline) {
                yes(failure(manager::status).contains("Missing value"),"baseline status is blocked by "+invalid.getFileName());
            } else {
                JSONObject s=manager.status();
                yes(!s.getBoolean("statusComplete"),"failed read cannot report complete status");
                yes(s.getString("message").contains(invalid.getFileName().toString()),"diagnostic identifies failing file");
                yes(!s.toString().contains("do-not-echo-this-fixture"),"configuration values are not echoed");
                yes(s.getString("message").contains("character") && s.getString("message").contains("line"),"safe parser location retained");
                yes(!manager.verify().getBoolean("canLaunch"),"failed read blocks launch");
                yes(Files.readString(invalid).equals(BAD),"invalid file is retained verbatim");
                if(invalid.equals(enabled)) {
                    yes(failure(manager::install).contains("enabled_mods.json"),"repair preflight identifies damaged enabled list");
                    yes(Files.readString(enabled).equals(BAD),"repair never replaces a damaged enabled list");
                    failure(manager::launch);
                    yes(Files.readString(enabled).equals(BAD),"launch rejection retains damaged input");
                }
            }
            if(invalid.equals(enabled))Files.writeString(enabled,valid); else if(invalid.equals(meta))Files.writeString(meta,original); else Files.delete(invalid);
            if(invalid.getFileName().toString().equals("manifest.json"))Files.delete(game.resolve(".coop-browser-backups/latest.json"));
        }
        // Fresh bridge, no previous successful status: export must remain usable while status fails.
        Files.writeString(enabled,BAD);
        try(Http http=new Http(project,state,manager)) {
            http.pair();
            yes(http.request("/api/v1/status",null,false).status()==401,"diagnostic failure never bypasses authentication");
            Response exported=http.request("/api/v1/logs/export",new JSONObject().put("confirm",true),true);
            if(baseline) {
                yes(exported.status()==409,"baseline first-status precondition blocks log export");
                System.out.println("BASELINE malformed enabled_mods: first log export HTTP "+exported.status());
            } else {
                yes(exported.status()==200 && exported.json().getBoolean("saved"),"first request exports despite unreadable status");
                Path report=Path.of(exported.json().getString("localPath"));
                yes(report.getParent().equals(desktop),"report is saved directly to injected Desktop");
                try(ZipFile z=new ZipFile(report.toFile())) {
                    String json=new String(z.getInputStream(z.getEntry("status.json")).readAllBytes(),StandardCharsets.UTF_8);
                    yes(json.contains("enabled_mods.json") && !json.contains("do-not-echo-this-fixture"),"report contains safe file-scoped status error");
                }
                Response status=http.request("/api/v1/status",null,true);
                yes(status.status()==200 && !status.json().getBoolean("statusComplete"),"HTTP status remains available with explicit read failure");
                yes(status.json().getString("bridgeVersion").equals(BrowserBuildInfo.BROWSER_VERSION),"running bridge identity remains available");
                yes(!status.json().getJSONObject("game").getBoolean("statusKnown"),"unknown process state is explicit");
                String oldCsrf=http.csrf;http.csrf="invalid";
                yes(http.request("/api/v1/logs/export",new JSONObject().put("confirm",true),true).status()==403,"CSRF remains enforced during read failure");
                http.csrf=oldCsrf;
                Files.writeString(enabled,valid);
                yes(http.request("/api/v1/status",null,true).json().getBoolean("statusComplete"),"same session recovers after repairing file");
            }
        }
        if(!baseline) {
            Path options=game.resolve("saves/common/coop_options.json.data");Files.createDirectories(options.getParent());Files.writeString(options,BAD);
            try(var rooms=new BrowserRoomService()) {
                String message=failure(()->rooms.setGameRoot(game));
                yes(message.contains("coop_options.json.data") && !message.contains("do-not-echo-this-fixture"),"room configuration read identifies file without values");
                yes(failure(()->rooms.setGameRoot(game)).contains("coop_options.json.data"),"same root does not publish defaults after failed read");
                yes(Files.readString(options).equals(BAD),"room read retains damaged configuration");
                Files.writeString(options,"{\"coop.seed\":\"MN-42\"}");rooms.setGameRoot(game);
                yes(!rooms.config().getBoolean("preview"),"repaired same root is retried");
            }
        }
        if(!baseline) {
            Path payload=Files.createTempDirectory("coop-commented-payload-");Files.createDirectories(payload.resolve("jars"));
            for(String name:List.of("coop.jar","coop-forks.jar","coop-launcher.jar"))Files.copy(project.resolve("jars/"+name),payload.resolve("jars/"+name));
            copyGameAssets(project, payload);
            Files.writeString(payload.resolve("mod_info.json"),commented);
            var commentedManager=new BrowserGameManager(payload,Files.createTempDirectory("coop-commented-state-"),()->desktop);
            yes(commentedManager.detect(game.toString()).getJSONObject("engine").getBoolean("candidate"),"payload fingerprint reads legal metadata comments");
            yes(commentedManager.install().getBoolean("canLaunch"),"installation, status and verification agree on commented payload");
            Files.writeString(payload.resolve("mod_info.json"),commented.replace("\"coop\"","\"not-coop\""));
            yes(failure(commentedManager::install).contains("身份"),"metadata parser does not relax mod identity validation");
        }
        System.out.println("PASS "+assertions+" assertions");
    }
}
