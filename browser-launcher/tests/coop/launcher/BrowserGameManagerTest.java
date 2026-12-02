package coop.launcher;

import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import java.io.*;
import org.json.*;

/** Integration checks against bytes of the supplied Linux release, with an isolated writable copy. */
public final class BrowserGameManagerTest {
    private static int assertions;
    private static void yes(boolean value, String message) {
        assertions++; if (!value) throw new AssertionError(message);
    }
    private static void refused(RunnableEx action, String message) throws Exception {
        assertions++; try { action.run(); } catch (Exception expected) { return; }
        throw new AssertionError(message);
    }
    interface RunnableEx { void run() throws Exception; }
    private static void gameFixture(Path source,Path game) throws Exception {
        try (var entries = Files.list(source)) {
            for (Path p : entries.toList()) if (Files.isRegularFile(p) && (p.toString().endsWith(".jar")
                    || p.getFileName().toString().equals("starsector.sh") || p.getFileName().toString().equals("compiler_directives.txt")))
                Files.copy(p, game.resolve(p.getFileName()));
        }
        Files.createDirectories(game.resolve("jre_linux/bin"));
        Files.copy(source.resolve("jre_linux/release"), game.resolve("jre_linux/release"));
        Files.copy(source.resolve("jre_linux/bin/java"), game.resolve("jre_linux/bin/java"));
        Path natives = game.resolve("native/linux");
        Files.createDirectories(natives);
        try (var files = Files.list(source.resolve("native/linux"))) {
            for (Path file : files.toList()) Files.copy(file, natives.resolve(file.getFileName()));
        }
    }
    public static void main(String[] args) throws Exception {
        Path game = Files.createTempDirectory("coop-game-integration-");
        Path source = Path.of(args[0]).toRealPath(), payload = Path.of(args[1]).toRealPath();
        // Layout and engine checks use exact release bytes, not mocked version metadata.
        gameFixture(source,game);
        Path state = Files.createTempDirectory("coop-manager-state-");
        boolean candidate = new JSONObject(Files.readString(payload.resolve("mod_info.json"))).getString("version").equals(BrowserBuildInfo.CORE_VERSION);
        Path desktop=Files.createDirectories(state.resolve("OneDrive 桌面"));
        BrowserGameManager manager = new BrowserGameManager(payload, state,()->desktop);
        yes(manager.status().getBoolean("preview"), "no-game preview");
        refused(manager::launch, "preview cannot launch");
        refused(() -> manager.detect(state.toString()), "arbitrary folder is not game");
        JSONObject detected = manager.detect(game.toString());
        yes(detected.getString("gameVersion").equals("0.98a-RC8"), "engine version");
        yes(!detected.getBoolean("installed"), "game alone is not coop installed");
        yes(detected.getJSONObject("engine").getBoolean("coopCompatible") == candidate, "only bounded browser candidate enables known Linux profile");
        Path nestedLauncher = game.resolve("mods/coop/CoopBrowser/platforms/linux");
        Files.createDirectories(nestedLauncher);
        yes(manager.detect("  \"" + nestedLauncher + "\"  ").getString("root").equals(game.toString()), "pasted quoted mod launcher directory resolves owning install");
        Path otherGame = Files.createTempDirectory("coop-nearby-integration-");
        gameFixture(source,otherGame);
        Path nearbyLauncher = otherGame.resolve("mods/coop/CoopBrowser/platforms/linux");
        Files.createDirectories(nearbyLauncher);
        String priorHome = System.getProperty("coop.browser.home");
        try {
            System.setProperty("coop.browser.home", nearbyLauncher.toString());
            BrowserGameManager nearby = new BrowserGameManager(payload,state);
            yes(nearby.status().getString("root").equals(game.toString()),"previous selection restored before automatic detection");
            yes(nearby.detect("").getString("root").equals(otherGame.toString()),"launcher-adjacent install preferred over another saved selection");
        } finally {
            if (priorHome == null) System.clearProperty("coop.browser.home"); else System.setProperty("coop.browser.home",priorHome);
            manager.detect(game.toString());
        }
        Path legacyPayload = payload.getParent().resolve("baseline/source");
        if (Files.isRegularFile(legacyPayload.resolve("mod_info.json"))) {
            BrowserGameManager legacy = new BrowserGameManager(legacyPayload,Files.createTempDirectory("coop-legacy-state-"));
            yes(!legacy.detect(game.toString()).getJSONObject("engine").getBoolean("coopCompatible"), "delivered 0.2.63 payload stays blocked on Linux");
        }
        Path fingerprintJar = game.resolve("fs.common_obf.jar"); long originalLength = Files.size(fingerprintJar);
        Files.write(fingerprintJar,new byte[]{0},StandardOpenOption.APPEND);
        yes(!manager.verify().getJSONObject("engine").getBoolean("coopCompatible"), "same game version with changed engine fingerprint rejected");
        try (var channel = java.nio.channels.FileChannel.open(fingerprintJar,StandardOpenOption.WRITE)) { channel.truncate(originalLength); }
        yes(manager.verify().getJSONObject("engine").getBoolean("coopCompatible") == candidate, "exact engine restored to bounded profile");
        Files.createDirectories(game.resolve("mods"));
        String priorEnabled = "{\"enabledMods\":[\"unrelated\"],\"other\":\"keep\"}";
        Files.writeString(game.resolve("mods/enabled_mods.json"), priorEnabled);
        Files.createDirectories(game.resolve("mods/coop/jars"));
        Files.writeString(game.resolve("mods/coop/jars/coop.jar"), "original-player-jar");
        JSONObject installed = manager.install();
        yes(installed.getBoolean("installed"), "installed real payload");
        yes(installed.getBoolean("integrity"), "core sha integrity");
        yes(installed.getBoolean("canLaunch") == candidate, "only exact candidate payload can pass compatibility gate");
        yes(!Files.exists(game.resolve("mods/Nexerelin")), "optional compile jars never install as full mod");
        JSONObject enabled = new JSONObject(Files.readString(game.resolve("mods/enabled_mods.json")));
        yes(enabled.getJSONArray("enabledMods").toString().contains("unrelated"), "unrelated enabled preserved");
        yes(enabled.getString("other").equals("keep"), "unknown settings preserved");
        yes(enabled.getJSONArray("enabledMods").toString().contains("coop"), "coop enabled");
        if (!candidate) refused(manager::launch, "incompatible core cannot launch");
        refused(() -> manager.launch(true), "native-only cannot accidentally load coop");
        BrowserGameManager restored = new BrowserGameManager(payload,state);
        yes(restored.status().getString("root").equals(game.toString()), "root recovered after bridge refresh/restart");
        Files.createDirectories(game.resolve("saves/common"));
        Files.writeString(game.resolve("saves/common/coop_options.json.data"), "{\"coop.password\":\"sensitive-secret\"}");
        Files.writeString(game.resolve("starsector.log"), "connection sensitive-secret\ncoop.password=second-secret\n"
                + "coop://127.0.0.1:7777/?pw=historical+invite&seed=test\n"
                + "coop%3A%2F%2F127.0.0.1%3A7777%2F%3Fpw%3Dencoded-invite\n"
                + "http://localhost/?pw=query-old&seed=x\n"
                + "{\"password\":\"json-old\",\"sessionId\":\"session-old\",\"token\":\"token-old\"}\n"
                + "Authorization: Bearer auth-old\nCookie: session=cookie-old\n");
        String lines = manager.logs(20).toString();
        yes(!lines.contains("sensitive-secret") && !lines.contains("second-secret"), "live log redaction");
        for (String secret : List.of("historical+invite", "encoded-invite", "query-old", "json-old", "session-old", "token-old", "auth-old", "cookie-old"))
            yes(!lines.contains(secret), "historical credential redaction " + secret);
        JSONObject export = manager.exportLogs();
        yes(Path.of(export.getString("path")).getParent().equals(desktop), "report goes directly to OS Desktop fixture");
        yes(Files.isRegularFile(manager.exportFile(export.getString("filename"))), "bounded report export");
        try (ZipFile z = new ZipFile(export.getString("path"))) {
            var all = z.entries();
            while (all.hasMoreElements()) {
                ZipEntry e = all.nextElement(); String text = new String(z.getInputStream(e).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
                yes(!text.contains("sensitive-secret"), "export secret redaction " + e.getName());
                yes(!e.getName().contains("campaign.xml"), "no save data");
            }
        }
        Path save = game.resolve("saves/save_test"); Files.createDirectories(save);
        Files.writeString(save.resolve("descriptor.xml"), "<save />"); Files.writeString(save.resolve("campaign.xml"), "<campaign />");
        for (String n : List.of("descriptor.xml", "campaign.xml"))
            Files.setLastModifiedTime(save.resolve(n),java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()-20000));
        JSONObject withSave = manager.exportLogs(true);
        yes(withSave.getBoolean("includeSave"), "quiet newest save included when explicitly requested");
        try (ZipFile z = new ZipFile(withSave.getString("path"))) {
            yes(z.getEntry("saves/save_test/campaign.xml") != null, "save zip entry");
        }
        Files.setLastModifiedTime(save.resolve("campaign.xml"),java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()));
        yes(!manager.exportLogs(true).getBoolean("includeSave"), "active save skipped");
        Files.setLastModifiedTime(save.resolve("campaign.xml"),java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()-20000));
        Path externalSave = Files.createTempFile("coop-outside-save-", ".xml");
        Files.createSymbolicLink(save.resolve("external.xml"), externalSave);
        refused(() -> manager.exportLogs(true), "save symlink escape rejected");
        Files.delete(save.resolve("external.xml"));
        // This is a real non-game process fixture solely for lifecycle error handling, not a game launch test.
        Files.createDirectory(state.resolve("process.json"));
        BrowserPlatform.Layout nativeLayout = BrowserPlatform.inspect(game,"linux");
        List<String> detached = BrowserGameManager.detachedCommand(nativeLayout,List.of("/bin/sleep","20"));
        yes(detached.get(0).endsWith("/setsid"), "Linux detached execution uses fixed setsid");
        Process fixture = new ProcessBuilder(detached).start();
        long limit = System.currentTimeMillis()+1000;
        String session = "", parentSession = Files.readString(Path.of("/proc/self/stat")).split(" ")[5];
        while(System.currentTimeMillis()<limit) {
            session = Files.readString(Path.of("/proc/"+fixture.pid()+"/stat")).split(" ")[5];
            if (!session.equals(parentSession)) break;
            Thread.onSpinWait();
        }
        yes(!session.equals(parentSession), "Linux child has independent session and retains exec pid");
        try {
            JSONObject started = manager.recordStarted(fixture);
            yes(started.getBoolean("started") && started.getLong("startedPid") == fixture.pid(), "created process remains reported after persistence failure");
            yes(!started.getString("trackingWarning").isEmpty(), "tracking persistence warning explicit");
            yes(manager.status().getJSONObject("process").getBoolean("running"), "in-memory handle survives tracking write error");
            try {
                System.setProperty("coop.browser.home",nearbyLauncher.toString());
                yes(manager.detect("").getString("root").equals(game.toString()),"automatic discovery keeps currently running installation");
            } finally {
                if (priorHome == null) System.clearProperty("coop.browser.home"); else System.setProperty("coop.browser.home",priorHome);
            }
            refused(manager::install, "tracking write error cannot allow install over a running process");
            refused(manager::launch, "tracking write error cannot allow duplicate launch");
        } finally { fixture.destroyForcibly(); fixture.waitFor(); Files.delete(state.resolve("process.json")); }
        refused(() -> manager.exportFile("../../etc/passwd"), "export path traversal");
        final int[] writes = {0};
        manager.restoreFaultForTests((index,target) -> { if (++writes[0] == 2) throw new IOException("injected second restore write failure"); });
        refused(manager::rollback, "partial rollback I/O failure reported");
        JSONObject latest = new JSONObject(Files.readString(game.resolve(".coop-browser-backups/latest.json")));
        Path manifestFile = game.resolve(".coop-browser-backups/" + latest.getString("transaction") + "/manifest.json");
        yes(new JSONObject(Files.readString(manifestFile)).getString("state").equals("rolling-back"), "retryable rollback state persisted");
        refused(manager::install, "new install blocked while rollback incomplete");
        manager.restoreFaultForTests((index,target) -> { });
        manager.rollback();
        yes(Files.readString(game.resolve("mods/coop/jars/coop.jar")).equals("original-player-jar"), "rollback prior jar");
        yes(Files.readString(game.resolve("mods/enabled_mods.json")).equals(priorEnabled), "rollback exact original enabled bytes");
        yes(Files.readString(game.resolve("saves/common/coop_options.json.data")).contains("sensitive-secret"), "rollback preserves player options");
        manager.install();
        latest = new JSONObject(Files.readString(game.resolve(".coop-browser-backups/latest.json")));
        manifestFile = game.resolve(".coop-browser-backups/" + latest.getString("transaction") + "/manifest.json");
        String goodManifest = Files.readString(manifestFile);
        JSONObject tampered = new JSONObject(goodManifest);
        tampered.getJSONArray("files").put(new JSONObject().put("path", "starfarer_obf.jar").put("existed", false)
                .put("installedSha256", "0".repeat(64)));
        Files.writeString(manifestFile,tampered.toString());
        refused(manager::rollback, "manifest cannot target engine core");
        yes(Files.size(game.resolve("starfarer_obf.jar")) > 1000, "engine core untouched by tampered manifest");
        Files.writeString(manifestFile,goodManifest);
        Files.writeString(game.resolve("mods/coop/mod_info.json"), "{\"id\":\"coop\",\"version\":\"edited\"}");
        refused(manager::rollback, "rollback does not overwrite user edit after install");
        Files.delete(game.resolve("mods/coop/mod_info.json"));
        Path outside = Files.createTempFile("coop-outside-", ".txt");
        Files.createSymbolicLink(game.resolve("mods/coop/mod_info.json"), outside);
        refused(manager::install, "install symlink escape");
        yes(Files.size(outside)==0, "outside target untouched");
        System.out.println("PASS BrowserGameManagerTest assertions=" + assertions + " game=" + game);
    }
}
