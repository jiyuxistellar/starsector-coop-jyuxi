package coop.launcher;

import java.lang.reflect.Method;
import java.nio.file.*;
import java.util.List;
import org.json.JSONObject;

/** Real launch records for controlled sleep children; never launches the game or Steam. */
public final class BrowserSteamLaunchIdentityTest {
    private static int assertions;
    private static void check(boolean ok,String message) { assertions++; if(!ok)throw new AssertionError(message); }
    private static JSONObject options(String role) throws Exception {
        return new JSONObject().put(CoopLauncherConfig.HOST_PORT,role.equals("HOST")?"7777":"")
                .put(CoopLauncherConfig.CONNECT_HOST,role.equals("GUEST")?"192.0.2.42":"")
                .put(CoopLauncherConfig.CONNECT_PORT,role.equals("GUEST")?"7777":"");
    }
    private static void fixture(Path source,Path game,Path project) throws Exception {
        try(var files=Files.list(source)) {
            for(Path p:files.toList())if(Files.isRegularFile(p)&&(p.toString().endsWith(".jar")
                    ||List.of("starsector.sh","compiler_directives.txt").contains(p.getFileName().toString())))
                Files.copy(p,game.resolve(p.getFileName()));
        }
        Files.createDirectories(game.resolve("jre_linux/bin"));
        Files.copy(source.resolve("jre_linux/bin/java"),game.resolve("jre_linux/bin/java"));
        Files.copy(source.resolve("jre_linux/release"),game.resolve("jre_linux/release"));
        Files.createDirectories(game.resolve("native/linux"));Files.createDirectories(game.resolve("saves/common"));
        Files.createDirectories(game.resolve("mods/coop/jars"));
        Files.copy(project.resolve("mod_info.json"),game.resolve("mods/coop/mod_info.json"));
        for(String jar:List.of("coop.jar","coop-forks.jar"))Files.copy(project.resolve("jars/"+jar),game.resolve("mods/coop/jars/"+jar));
    }
    public static void main(String[] ignored) throws Exception {
        Path source=Path.of(System.getProperty("coop.test.linuxGame"));
        Path project=Path.of(System.getProperty("coop.test.project",".")).toRealPath();
        Path work=Files.createTempDirectory("coop-steam-launch-identity-");
        Path game=Files.createDirectory(work.resolve("game"));fixture(source,game,project);
        Path cfg=game.resolve("saves/common/coop_options.json.data");
        // Invoke the metadata boundary directly, exactly as existing controlled-process tests do
        // for its legacy overload. Role values are those validated by the separate actual-JVM test.
        Method managed=BrowserGameManager.class.getDeclaredMethod("recordStarted",Process.class,String.class);
        managed.setAccessible(true);
        for(String savedRole:List.of("HOST","GUEST")) {
            String actualRole=savedRole.equals("HOST")?"GUEST":"HOST";
            String original=options(savedRole).toString();Files.writeString(cfg,original);
            Path state=Files.createDirectory(work.resolve("state-"+savedRole));
            BrowserGameManager manager=new BrowserGameManager(project,state);manager.detect(game.toString());
            Process child=new ProcessBuilder("/bin/sleep","30").start();
            try {
                managed.invoke(manager,child,actualRole);
                JSONObject record=new JSONObject(Files.readString(state.resolve("process.json")));
                check(record.getLong("pid")==child.pid(),"record binds the controlled child");
                check(record.getString("role").equals(actualRole),"launch role overrides preserved opposite direct role");
                check(record.getString("roleSource").equals("managed-steam-launch-argv"),"managed role provenance retained");
                check(Files.readString(cfg).equals(original),"managed role recording preserves direct configuration bytes");
                var identity=BrowserReportIdentity.role(new JSONObject(),record,options(savedRole),game.toRealPath().toString());
                check(identity.role().equals(actualRole),"pre-observation report fallback follows actual launched role");
                check(identity.prefix().equals(actualRole.equals("HOST")?"H-host":"G-guest"),"diagnostic filename uses actual role");
            } finally { child.destroyForcibly();child.waitFor(); }
            Process direct=new ProcessBuilder("/bin/sleep","30").start();
            try {
                manager.recordStarted(direct);
                JSONObject record=new JSONObject(Files.readString(state.resolve("process.json")));
                check(record.getString("role").equals(savedRole),"legacy direct record still reads saved configuration");
                check(record.getString("roleSource").equals("saved-launch-configuration"),"legacy role provenance preserved");
            } finally { direct.destroyForcibly();direct.waitFor(); }
        }
        System.out.println("PASS "+assertions+" assertions (actual child PID and persisted report roles; no game or Steam launch)");
    }
}
