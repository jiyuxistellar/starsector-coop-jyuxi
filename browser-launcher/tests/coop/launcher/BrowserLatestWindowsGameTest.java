package coop.launcher;

import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;
import org.json.JSONObject;

/** Actual latest Windows archive bytes; foreign executable is not run on Linux. */
public final class BrowserLatestWindowsGameTest {
    private static int assertions;
    private static void check(boolean ok,String name) {assertions++;if(!ok)throw new AssertionError(name);}
    private static String sha(byte[] bytes) throws Exception {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
    public static void main(String[] args) throws Exception {
        Path archive=Path.of(System.getProperty("coop.test.latestWindowsGame"));
        Path project=Path.of(System.getProperty("coop.test.project"));
        Path work=Files.createTempDirectory("coop-latest-win-");String old=System.getProperty("os.name");
        try {
            Path game=work.resolve("中文 Windows game"),payload=work.resolve("payload");
            Files.createDirectories(game);Files.createDirectories(payload.resolve("jars"));
            JSONObject baseline=new JSONObject(Files.readString(project.resolve("compatibility/game-098a-rc8-cn-20261015.json")));
            try(ZipFile zip=new ZipFile(archive.toFile())) {
                var entries=zip.entries();
                while(entries.hasMoreElements()) {
                    ZipEntry entry=entries.nextElement();String n=entry.getName();if(entry.isDirectory())continue;
                    if(!(n.endsWith(".jar")||n.equals("vmparams")||n.equals("starsector.exe")||n.equals("jre/release")
                            ||n.equals("jre/bin/java.exe")||n.equals("jre/bin/javaw.exe")||n.endsWith("compiler_directives.txt")))continue;
                    Path target=game.resolve(n).normalize();if(!target.startsWith(game))throw new IllegalArgumentException("invalid archive fixture path");
                    Files.createDirectories(target.getParent());try(var stream=zip.getInputStream(entry)){Files.copy(stream,target);}
                }
                for(String n:List.of("starfarer_obf.jar","starfarer.api.jar","fs.common_obf.jar","fs.sound_obf.jar"))
                    check(sha(Files.readAllBytes(game.resolve("starsector-core/"+n))).equals(baseline.getJSONObject("coreJars").getString(n)),"latest archive exact supported Chinese engine "+n);
                byte[] exe=Files.readAllBytes(game.resolve("jre/bin/java.exe"));
                int pe=(exe[60]&255)|((exe[61]&255)<<8)|((exe[62]&255)<<16)|((exe[63]&255)<<24);
                check(exe[0]=='M'&&exe[1]=='Z'&&exe[pe]=='P'&&exe[pe+1]=='E'&&(exe[pe+4]&255)==0x64&&(exe[pe+5]&255)==0x86,"archive Java is an actual Windows x64 PE executable");
            }
            Files.createDirectories(game.resolve("starsector-core/native/windows"));
            for(String n:List.of("mod_info.json","coop.version"))Files.copy(project.resolve(n),payload.resolve(n));
            for(String n:List.of("coop.jar","coop-forks.jar","coop-launcher.jar"))Files.copy(project.resolve("jars/"+n),payload.resolve("jars/"+n));
            System.setProperty("os.name","Windows 10");
            BrowserPlatform.Layout layout=BrowserPlatform.inspect(game,"windows");
            check(layout.javaVersion().equals("17.0.10"),"actual latest game release metadata is Java17.0.10, not old Java");
            check(layout.gameVersion().equals("0.98a-RC8"),"actual archived engine reports target game version");
            check(layout.java().equals(game.resolve("jre/bin/java.exe").toRealPath()),"native plan uses this game's Java");
            check(!BrowserPlatform.nativeCommand(layout).isEmpty(),"actual optimized vmparams are safely parsed");
            BrowserGameManager manager=new BrowserGameManager(payload,work.resolve("state"));
            JSONObject detected=manager.detect(game.resolve("starsector-core").toString());
            check(detected.getJSONObject("engine").getString("profile").equals("windows-cn-20261015-0.98a-RC8"),"latest optimized archive maps to existing Chinese engine profile");
            check(detected.getJSONObject("engine").getBoolean("coopCompatible"),"known latest engine eligible with current core and Forks");
            JSONObject installed=manager.install();
            check(installed.getBoolean("canLaunch")&&installed.getBoolean("integrity"),"latest exact game fixture passes full install/startup eligibility");
            Path common=game.resolve("starsector-core/fs.common_obf.jar");byte[] before=Files.readAllBytes(common);
            Files.write(common,new byte[]{0},StandardOpenOption.APPEND);
            check(!manager.verify().getBoolean("canLaunch"),"changed latest engine is still blocked");Files.write(common,before);
            check(manager.verify().getBoolean("canLaunch"),"restoring actual engine restores launch eligibility");
        } finally {
            System.setProperty("os.name",old);
            try(var paths=Files.walk(work)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}
        }
        System.out.println("PASS "+assertions+" assertions; actual latest Windows archive/static native plan, no Windows executable or game entry claim");
    }
}
