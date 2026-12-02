package coop.launcher;

import java.nio.file.*;
import java.util.*;
import org.json.*;

/** Exact uploaded metadata and declared JARs; no graphical/native mod initialization claim. */
public final class BrowserOptionalModsTest {
    private static int assertions;
    private static void yes(boolean value, String label) {
        assertions++; if (!value) throw new AssertionError(label);
    }
    private static JSONObject row(JSONObject status, String id) throws Exception {
        JSONArray rows = status.getJSONArray("checks");
        for (int i = 0; i < rows.length(); i++) if (id.equals(rows.getJSONObject(i).optString("id"))) return rows.getJSONObject(i);
        throw new AssertionError("missing check " + id);
    }
    private static void tree(Path source, Path target) throws Exception {
        try (var entries = Files.walk(source)) {
            for (Path path : entries.toList()) {
                Path dest = target.resolve(source.relativize(path));
                if (Files.isDirectory(path)) Files.createDirectories(dest);
                else Files.copy(path, dest, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }
    private static void enabled(Path game, String... ids) throws Exception {
        Files.createDirectories(game.resolve("mods"));
        Files.writeString(game.resolve("mods/enabled_mods.json"), new JSONObject().put("enabledMods", new JSONArray(List.of(ids))).toString());
    }
    private static void gameFixture(Path source, Path target) throws Exception {
        try (var entries = Files.list(source)) {
            for (Path file : entries.toList()) if (Files.isRegularFile(file) && (file.toString().endsWith(".jar")
                    || Set.of("starsector.sh", "compiler_directives.txt").contains(file.getFileName().toString())))
                Files.copy(file, target.resolve(file.getFileName()));
        }
        Files.createDirectories(target.resolve("jre_linux/bin"));
        Files.copy(source.resolve("jre_linux/release"), target.resolve("jre_linux/release"));
        Files.copy(source.resolve("jre_linux/bin/java"), target.resolve("jre_linux/bin/java"));
        Path natives = target.resolve("native/linux");
        Files.createDirectories(natives);
        try (var files = Files.list(source.resolve("native/linux"))) {
            for (Path file : files.toList()) Files.copy(file, natives.resolve(file.getFileName()));
        }
    }
    public static void main(String[] args) throws Exception {
        Path project = Path.of(System.getProperty("coop.test.project")).toRealPath();
        Path nativeGame = Path.of(System.getProperty("coop.test.linuxGame")).toRealPath();
        Path fixtures = project.resolve("browser-launcher/tests/fixtures/optional-mods");
        for (var spec : BrowserOptionalMods.SUPPORTED) {
            var metadata = BrowserOptionalMods.parse(Files.readString(fixtures.resolve(spec.label() + ".json")));
            yes(spec.id().equals(metadata.getString("id")), "original package ID " + spec.label());
            yes(spec.supports(BrowserOptionalMods.version(metadata)), "original object version " + spec.label());
        }
        String literal = "https://example.test/#keep//also/*literal*/";
        JSONObject quoted = BrowserOptionalMods.parse("\ufeff{ # line\n'url':'" + literal + "', /* block */ \"escaped\":\"say \\\"#//\\\"\", 'version':'1.2.3',}");
        yes(literal.equals(quoted.getString("url")), "comment syntax inside strings retained");
        yes("say \"#//\"".equals(quoted.getString("escaped")), "escaped quote retained");
        yes("1.2.3".equals(BrowserOptionalMods.version(quoted)), "short version retained");
        boolean rejected = false;
        try { BrowserOptionalMods.parse("{ /* never closed"); } catch (JSONException expected) { rejected = true; }
        yes(rejected, "unfinished block comment rejected");

        Path game = Files.createTempDirectory("coop-three-mods-中文-");
        gameFixture(nativeGame, game);
        var manager = new BrowserGameManager(project, Files.createTempDirectory("coop-optional-state-"));
        manager.detect(game.toString());
        yes(manager.install().getBoolean("canLaunch"), "Coop remains independently launchable without optional mods");
        Map<String, Path> directories = new HashMap<>();
        for (var spec : BrowserOptionalMods.SUPPORTED) {
            Path dir = game.resolve("mods/中文 " + spec.label() + " " + spec.version());
            Files.createDirectories(dir);
            Files.copy(fixtures.resolve(spec.label() + ".json"), dir.resolve("mod_info.json"));
            tree(project.resolve("offline-mods/" + spec.label() + "/jars"), dir.resolve("jars"));
            directories.put(spec.label(), dir);
        }
        enabled(game, "coop", "lw_lazylib", "MagicLib", "nexerelin");
        JSONObject all = manager.verify();
        yes(all.getBoolean("canLaunch"), "all three exact original manifests and declared JARs pass startup preflight");
        for (var spec : BrowserOptionalMods.SUPPORTED) {
            yes(row(all, spec.label()).getString("label").contains(spec.version()), "audited version visible " + spec.label());
            yes(row(all, spec.label()).getString("detail").contains(BrowserOptionalMods.version(BrowserOptionalMods.parse(Files.readString(fixtures.resolve(spec.label() + ".json"))))), "actual installed version visible " + spec.label());
            yes("pass".equals(row(all, spec.label()).getString("status")), "enabled complete optional mod passes " + spec.label());
            yes(Files.readString(directories.get(spec.label()).resolve("mod_info.json")).equals(Files.readString(fixtures.resolve(spec.label() + ".json"))), "original metadata untouched " + spec.label());
        }
        Path nexInfo = directories.get("Nexerelin").resolve("mod_info.json");
        String originalNex = Files.readString(nexInfo);
        var nex = BrowserOptionalMods.parse(originalNex);
        for (String version : List.of("0.12.2d", "0.12.2D", "0.12.2e")) {
            Files.writeString(nexInfo, nex.put("version", version).toString());
            JSONObject verification = manager.verify();
            JSONObject check = row(verification, "Nexerelin");
            boolean supported = !version.endsWith("e");
            yes(check.getString("label").contains("0.12.2c（支持）、0.12.2d（支持）"), "both supported versions in launcher");
            yes(check.getString("status").equals(supported ? "pass" : "warn"), "version " + version);
            yes(check.getString("detail").contains(version + "（支持）") == supported, "installed version label " + version);
            yes(verification.getBoolean("canLaunch"), "a version hint alone does not block launch");
        }
        Files.writeString(nexInfo, originalNex);
        enabled(game, "coop", "MagicLib", "nexerelin");
        JSONObject missing = manager.verify();
        yes(!missing.getBoolean("canLaunch"), "missing enabled LazyLib blocks dependent mod launch");
        yes("fail".equals(row(missing, "MagicLib").getString("status")), "MagicLib dependency failure explained");
        yes(row(missing, "Nexerelin").getString("detail").contains("LazyLib"), "Nexerelin dependency failure explained");
        enabled(game, "coop", "lw_lazylib", "MagicLib", "nexerelin");
        Path kotlin = directories.get("LazyLib").resolve("jars/internal/Kotlin-Runtime.jar");
        byte[] kotlinBytes = Files.readAllBytes(kotlin); Files.delete(kotlin);
        yes(!manager.verify().getBoolean("canLaunch"), "missing nested runtime JAR blocks launch");
        Files.write(kotlin, new byte[]{1, 2, 3});
        yes(!manager.verify().getBoolean("canLaunch"), "corrupt JAR blocks launch");
        Files.write(kotlin, kotlinBytes);
        yes(manager.verify().getBoolean("canLaunch"), "complete JAR restored");
        Path duplicate = Files.createDirectories(game.resolve("mods/old-backup"));
        Files.copy(fixtures.resolve("LazyLib.json"), duplicate.resolve("mod_info.json"));
        yes(!manager.verify().getBoolean("canLaunch"), "duplicate real mod ID blocks enabled optional mod");
        Files.delete(duplicate.resolve("mod_info.json")); Files.delete(duplicate);
        Path unrelated = Files.createDirectories(game.resolve("mods/MagicLib-Addon"));
        Files.writeString(unrelated.resolve("mod_info.json"), "{id:'not-magic',name:'MagicLib Addon',version:'1'}");
        yes(manager.verify().getBoolean("canLaunch"), "name substring does not create false duplicate");
        Path malformed = Files.createDirectories(game.resolve("mods/unrelated-broken"));
        Files.writeString(malformed.resolve("mod_info.json"), "{ broken");
        yes(manager.verify().getBoolean("canLaunch"), "unrelated invalid metadata does not crash optional inspection");
        Path magicInfo = directories.get("MagicLib").resolve("mod_info.json");
        String original = Files.readString(magicInfo);
        Files.writeString(magicInfo, original.replace("'6'", "'7'"));
        JSONObject newer = manager.verify();
        yes(newer.getBoolean("canLaunch"), "different library version is reported without bypassing normal game/network validation");
        yes("warn".equals(row(newer, "MagicLib").getString("status")), "unaudited optional version is a warning");
        yes(row(newer, "MagicLib").getString("detail").contains("1.5.7"), "actual version distinguished from audited version");
        Files.writeString(magicInfo, "{ broken");
        yes(!manager.verify().getBoolean("canLaunch"), "enabled malformed optional metadata blocks instead of throwing out all status");
        Files.writeString(magicInfo, original);
        yes(manager.verify().getBoolean("canLaunch"), "metadata repair restores preflight");
        enabled(game, "coop");
        Files.delete(kotlin);
        yes(manager.verify().getBoolean("canLaunch"), "disabled optional dependency does not force optional mod installation");
        System.out.println("PASS " + assertions + " assertions (exact optional metadata/declared JAR preflight; no native game entered)");
    }
}
