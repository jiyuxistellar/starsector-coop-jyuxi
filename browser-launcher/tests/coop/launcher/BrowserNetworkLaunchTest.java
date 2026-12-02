package coop.launcher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** Managed tunnel argv tests, including execution in an isolated JVM rather than the game. */
public final class BrowserNetworkLaunchTest {
    private static int assertions;
    @FunctionalInterface interface Action { void run() throws Exception; }
    private static void check(boolean condition,String message) {
        assertions++; if (!condition) throw new AssertionError(message);
    }
    private static void refused(Action action,Class<? extends Exception> type,String message) throws Exception {
        assertions++;
        try { action.run(); throw new AssertionError(message); }
        catch (Exception failure) { if (!type.isInstance(failure)) throw failure; }
    }
    private static BrowserPlatform.Layout layout(String main) {
        Path root=Path.of(System.getProperty("java.home")).toAbsolutePath();
        return new BrowserPlatform.Layout(root,root,root.resolve("bin/java"),root.resolve("unused"),
                "linux",List.of(),List.of(),main,"17.0.10","x86_64","0.98a-RC8");
    }
    private static String run(List<String> command) throws Exception {
        Process child=new ProcessBuilder(command).redirectErrorStream(true).start();
        if (!child.waitFor(15,TimeUnit.SECONDS)) {
            child.destroyForcibly(); throw new AssertionError("property probe exceeded deadline");
        }
        String text=new String(child.getInputStream().readAllBytes(),StandardCharsets.UTF_8).trim();
        check(child.exitValue()==0,"isolated property probe exited successfully: "+text);
        return text;
    }
    public static void main(String[] ignored) throws Exception {
        String main=PropertyProbe.class.getName();
        BrowserPlatform.Layout layout=layout(main);
        String executable=Path.of(System.getProperty("java.home"),"bin",
                System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("win")?"java.exe":"java").toString();
        List<String> original=List.of(executable,"-Dcoop.hostPort=7777","-Dcoop.connectHost=old.example",
                "-Dcoop.connectPort=7890","-Dcoop.portMapping=auto","-Dcoop.newGameSeed=MN-42",
                "-Dcoop.hostPort.extra=preserved","-cp",System.getProperty("java.class.path"),main);
        check(BrowserPlatform.withNetworkProperties(layout,original,Map.of())==original,
                "empty managed configuration retains exact direct argv");
        var guest=Map.of("coop.connectHost","127.0.0.1","coop.connectPort","25001","coop.portMapping","off");
        List<String> guestCommand=BrowserPlatform.withNetworkProperties(layout,original,guest);
        check(guestCommand.stream().noneMatch(s->s.startsWith("-Dcoop.hostPort=")),"guest removes stale host role");
        check(guestCommand.stream().filter(s->s.startsWith("-Dcoop.connectHost=")).count()==1,"guest address has one owner");
        check(guestCommand.get(guestCommand.size()-1).equals(main),"managed flags precede main class");
        check(guestCommand.contains("-Dcoop.hostPort.extra=preserved"),"related-looking unrelated property retained");
        check(original.contains("-Dcoop.portMapping=auto"),"saved direct argv input was not mutated");
        check(run(guestCommand).equals("#|127.0.0.1|25001|off|MN-42|preserved"),"actual guest JVM sees complete tunnel tuple");
        List<String> hostCommand=BrowserPlatform.withNetworkProperties(layout,original,
                Map.of("coop.hostPort","7778","coop.portMapping","off"));
        check(hostCommand.stream().noneMatch(s->s.startsWith("-Dcoop.connectHost=")||s.startsWith("-Dcoop.connectPort=")),
                "host removes stale guest role");
        check(run(hostCommand).equals("7778|#|#|off|MN-42|preserved"),"actual host JVM sees complete host tuple");
        var duplicate=new ArrayList<>(original); duplicate.add(1,"-Dcoop.hostPort=9999");
        check(BrowserPlatform.withNetworkProperties(layout,duplicate,guest).stream().noneMatch(s->s.startsWith("-Dcoop.hostPort=")),
                "all stale role occurrences replaced");
        refused(()->BrowserPlatform.withNetworkProperties(layout,original,null),IOException.class,"null tuple refused");
        refused(()->BrowserPlatform.withNetworkProperties(layout,List.of("java","different.Main"),guest),IOException.class,"wrong main refused");
        refused(()->BrowserPlatform.withNetworkProperties(layout,original,Map.of("java.library.path","/tmp")),IOException.class,"arbitrary JVM property refused");
        refused(()->BrowserPlatform.withNetworkProperties(layout,original,Map.of("coop.hostPort","7777","coop.portMapping","auto")),IOException.class,"mapping cannot be silently enabled");
        refused(()->BrowserPlatform.withNetworkProperties(layout,original,Map.of("coop.hostPort","7777")),IOException.class,"incomplete host refused");
        refused(()->BrowserPlatform.withNetworkProperties(layout,original,Map.of("coop.connectPort","7777","coop.portMapping","off")),IOException.class,"incomplete guest refused");
        refused(()->BrowserPlatform.withNetworkProperties(layout,original,Map.of("coop.hostPort","7777","coop.connectHost","127.0.0.1","coop.connectPort","7777","coop.portMapping","off")),IOException.class,"mixed role refused");
        for (String address:List.of("example.com","127.0.0.2","localhost","::1","127.0.0.1\n-Dx=y"))
            refused(()->BrowserPlatform.withNetworkProperties(layout,original,Map.of("coop.connectHost",address,"coop.connectPort","7777","coop.portMapping","off")),IOException.class,"noncanonical target refused");
        for (String port:List.of("0","65536","-1","1 2","1\n-Dx=y","1;id","999999999999999999999","0077","+77"))
            refused(()->BrowserPlatform.withNetworkProperties(layout,original,Map.of("coop.hostPort",port,"coop.portMapping","off")),IOException.class,"invalid port refused");
        for (String port:List.of("1","65535"))
            check(BrowserPlatform.withNetworkProperties(layout,original,Map.of("coop.hostPort",port,"coop.portMapping","off")).contains("-Dcoop.hostPort="+port),"valid port boundary retained");
        StubGame oldBackend=new StubGame();
        oldBackend.launchWithNetwork(Map.of());
        check(oldBackend.launches==1,"legacy backend still handles empty direct launch");
        refused(()->oldBackend.launchWithNetwork(guest),UnsupportedOperationException.class,"legacy backend cannot silently discard Steam mode");
        check(oldBackend.launches==1,"unsupported Steam mode never launches direct by accident");
        System.out.println("PASS "+assertions+" assertions (managed tunnel JVM argv; no native game or Steam connection)");
    }
    public static final class PropertyProbe {
        public static void main(String[] ignored) {
            System.out.println(String.join("|",List.of("coop.hostPort","coop.connectHost","coop.connectPort",
                    "coop.portMapping","coop.newGameSeed","coop.hostPort.extra").stream()
                    .map(key->System.getProperty(key,"#")).toList()));
        }
    }
    private static final class StubGame implements BrowserGameOperations {
        int launches;
        public JSONObject progress(){return new JSONObject();}
        public JSONObject status(){return new JSONObject();}
        public JSONObject verify(){return new JSONObject();}
        public JSONObject logs(int limit){return new JSONObject();}
        public JSONObject roomStatus(){return new JSONObject();}
        public JSONObject detect(String path){return new JSONObject();}
        public JSONObject install(boolean optional){return new JSONObject();}
        public JSONObject rollback(){return new JSONObject();}
        public JSONObject launch(){launches++;return new JSONObject();}
        public JSONObject openLogFolder(){return new JSONObject();}
        public JSONObject exportLogs(boolean includeSave){return new JSONObject();}
    }
}
