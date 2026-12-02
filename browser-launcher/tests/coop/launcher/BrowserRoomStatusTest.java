package coop.launcher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/** IPC validation with a real OS process fixture; this is not a game or multiplayer runtime test. */
public final class BrowserRoomStatusTest {
    private static int assertions;
    private static BrowserGameManager manager;
    private static Path statusFile;
    private static Process process;

    private static void yes(boolean value, String message) {
        assertions++;
        if (!value) throw new AssertionError(message);
    }
    private interface Action { void run() throws Exception; }
    private static void refused(Action action,String reason) throws Exception {
        assertions++;
        try { action.run(); } catch(IOException | IllegalArgumentException expected) {return;}
        throw new AssertionError(reason);
    }

    private static JSONObject sample() throws Exception {
        return new JSONObject().put("apiVersion",1).put("pid",process.pid())
                .put("startedAt",process.info().startInstant().orElseThrow().toString())
                .put("updatedAt",System.currentTimeMillis()).put("connectionStatus","ACTIVE")
                .put("role","HOST").put("players",3);
    }

    private static void write(JSONObject value) throws Exception {
        Files.writeString(statusFile,value.toString(),StandardCharsets.UTF_8);
    }

    private static void rejected(String reason) throws Exception {
        JSONObject result=manager.roomStatus();
        yes(!result.getBoolean("verified"),reason + " remains unverified");
        yes(result.isNull("players"),reason + " does not invent player count");
        yes(!result.optString("message",result.optString("error","")).isBlank(),reason + " explains unknown status");
        yes(result.optString("connectionStatus").equals("UNKNOWN") && result.optString("role").equals("UNKNOWN"),reason + " hides unverified session fields");
    }

    private static void copyFixture(Path source,Path game) throws Exception {
        try(var entries=Files.list(source)) {
            for(Path p:entries.toList()) if(Files.isRegularFile(p) && (p.toString().endsWith(".jar")
                    || p.getFileName().toString().equals("starsector.sh")
                    || p.getFileName().toString().equals("compiler_directives.txt")))
                Files.copy(p,game.resolve(p.getFileName()));
        }
        Files.createDirectories(game.resolve("jre_linux/bin"));
        Files.copy(source.resolve("jre_linux/release"),game.resolve("jre_linux/release"));
        Files.copy(source.resolve("jre_linux/bin/java"),game.resolve("jre_linux/bin/java"));
        Files.createDirectories(game.resolve("native/linux"));
        Files.createDirectories(game.resolve("saves/common"));
    }

    public static void main(String[] args) throws Exception {
        if(args.length!=2)throw new IllegalArgumentException("Pass extracted Linux game root and Coop payload root");
        Path temporary=Files.createTempDirectory("coop-room-ipc-");
        Path game=Files.createDirectories(temporary.resolve("game"));
        Path state=Files.createDirectories(temporary.resolve("state"));
        Path outside=Files.createDirectories(temporary.resolve("outside"));
        try {
            copyFixture(Path.of(args[0]).toRealPath(),game);
            manager=new BrowserGameManager(Path.of(args[1]).toRealPath(),state);
            manager.detect(game.toString());
            statusFile=game.resolve("saves/common/coop_browser_status.json");
            rejected("missing status file");

            process=new ProcessBuilder("/bin/sleep","90").start();
            manager.recordStarted(process);
            write(sample());
            JSONObject fresh=manager.roomStatus();
            yes(fresh.getBoolean("verified"),"fresh matching process status verified");
            yes(fresh.getInt("players")==3,"exact real IPC player count returned");
            yes(fresh.getString("role").equals("HOST"),"explicit host role returned");
            yes(fresh.getString("connectionStatus").equals("ACTIVE"),"explicit connection state returned");
            write(sample().put("password","ipc-secret-must-not-leak").put("html","<img src=x onerror=alert(1)>")
                    .put("message","<script>ipc-source-message</script>").put("extra",new JSONObject().put("token","ipc-extra-token")));
            JSONObject sanitized=manager.roomStatus();
            yes(sanitized.getBoolean("verified"),"valid observation ignores untrusted extra fields");
            yes(!sanitized.has("password") && !sanitized.has("html") && !sanitized.has("extra"),"extra secrets and HTML fields never pass through");
            yes(!sanitized.toString().contains("ipc-secret-must-not-leak") && !sanitized.toString().contains("ipc-extra-token")
                    && !sanitized.toString().contains("<img") && !sanitized.toString().contains("<script>"),"all output fields use bounded known schema");
            write(sample().put("players",JSONObject.NULL));
            yes(manager.roomStatus().getBoolean("verified") && manager.roomStatus().isNull("players"),"explicit unknown count allowed without fabrication");
            write(sample().put("role","GUEST").put("players",JSONObject.NULL));
            JSONObject guest=manager.roomStatus();
            yes(guest.getBoolean("verified") && guest.isNull("players") && guest.getString("role").equals("GUEST"),"guest unknown authoritative roster remains null");

            write(sample().put("updatedAt",System.currentTimeMillis()-6000));rejected("expired heartbeat");
            write(sample().put("updatedAt",System.currentTimeMillis()+2000));rejected("future heartbeat");
            write(sample().put("pid",process.pid()+100000));rejected("wrong process id");
            write(sample().put("startedAt",Instant.EPOCH.toString()));rejected("reused PID start mismatch");
            for(Object value:List.of(-1,0,5,"3",3.5,true)) {
                write(sample().put("players",value));rejected("invalid player count " + value);
            }
            for(String key:List.of("apiVersion","pid","updatedAt")) {
                write(sample().put(key,"1"));rejected("string numeric field " + key);
            }
            Files.writeString(statusFile,sample().toString().replace("\"apiVersion\":1","\"apiVersion\":1.0"));rejected("floating schema version");
            write(sample().put("pid",process.pid()+0.25));rejected("fractional PID");
            write(sample().put("updatedAt",System.currentTimeMillis()+0.25));rejected("fractional heartbeat time");
            write(sample().put("apiVersion",2));rejected("unsupported schema version");
            write(sample().put("startedAt",123));rejected("numeric start time");
            write(sample().put("connectionStatus",123));rejected("numeric connection state");
            write(sample().put("connectionStatus","invented-success"));rejected("unknown connection state");
            write(sample().put("role",123));rejected("numeric role");
            write(sample().put("role","administrator"));rejected("unknown role");
            JSONObject missing=sample();missing.remove("pid");write(missing);rejected("missing required field");
            missing=sample();missing.remove("players");write(missing);rejected("missing players field");
            write(sample().put("padding","x".repeat(17000)));rejected("over-size status file");
            Files.writeString(statusFile,"{broken",StandardCharsets.UTF_8);rejected("malformed JSON");

            Path external=outside.resolve("coop_browser_status.json");
            Files.writeString(external,sample().toString());
            Files.delete(statusFile);Files.createSymbolicLink(statusFile,external);rejected("status symlink");
            Files.delete(statusFile);
            Path common=game.resolve("saves/common"),parked=game.resolve("saves/common-real");
            Files.move(common,parked);
            Files.createSymbolicLink(common,outside);rejected("parent symlink outside install");
            Files.delete(common);
            Files.writeString(parked.resolve("coop_browser_status.json"),sample().toString());
            Files.createSymbolicLink(common,parked);rejected("parent symlink inside install");
            Files.delete(common);Files.move(parked,common);
            write(sample());
            process.destroyForcibly();process.waitFor();
            rejected("terminated process");
            Files.delete(statusFile);Files.createDirectory(statusFile);rejected("directory instead of file");
            Files.delete(statusFile);

            BrowserPlatform.Layout layout=BrowserPlatform.inspect(game,"linux");
            List<String> nativeArgv=BrowserPlatform.nativeCommand(layout);
            List<String> injected=BrowserPlatform.withBrowserStatus(layout,nativeArgv);
            String flag="-Dcoop.browser.statusFile=" + statusFile;
            int main=injected.indexOf("com.fs.starfarer.StarfarerLauncher");
            yes(main>0 && injected.get(main-1).equals(flag),"fixed IPC property inserted before native main class");
            yes(injected.stream().filter(s->s.startsWith("-Dcoop.browser.statusFile=")).count()==1,"exactly one fixed IPC property");
            yes(!nativeArgv.contains(flag),"original argv remains immutable");
            List<String> reinjected=BrowserPlatform.withBrowserStatus(layout,injected);
            yes(reinjected.stream().filter(s->s.startsWith("-Dcoop.browser.statusFile=")).count()==1,"IPC property injection is idempotent");
            yes(reinjected.get(reinjected.indexOf("com.fs.starfarer.StarfarerLauncher")-1).equals(flag),"idempotent property retains fixed registered root");
            List<String> altered=new ArrayList<>(nativeArgv);
            altered.add(altered.indexOf("com.fs.starfarer.StarfarerLauncher"),"-Dcoop.browser.statusFile=/tmp/foreign-status.json");
            refused(()->BrowserPlatform.withBrowserStatus(layout,altered),"preexisting arbitrary IPC property refused");
            Files.createSymbolicLink(statusFile,external);
            refused(()->BrowserPlatform.withBrowserStatus(layout,nativeArgv),"IPC injection refuses status-file symlink");
            Files.delete(statusFile);
            Files.move(common,parked);
            Files.createSymbolicLink(common,outside);
            refused(()->BrowserPlatform.withBrowserStatus(layout,nativeArgv),"IPC injection refuses parent symlink outside install");
            Files.delete(common);
            Files.createSymbolicLink(common,parked);
            refused(()->BrowserPlatform.withBrowserStatus(layout,nativeArgv),"IPC injection refuses parent symlink inside install");
            Files.delete(common);Files.move(parked,common);
            System.out.println("PASS BrowserRoomStatusTest assertions="+assertions+" (real process fixture, no game or network session)");
        } finally {
            if(process!=null&&process.isAlive()){process.destroyForcibly();process.waitFor();}
            try(var paths=Files.walk(temporary)) {
                for(Path path:paths.sorted(java.util.Comparator.reverseOrder()).toList())Files.deleteIfExists(path);
            }
        }
    }
}
