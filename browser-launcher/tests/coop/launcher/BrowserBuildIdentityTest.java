package coop.launcher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.json.JSONObject;

/** Production-JAR identity gates over exact archive engine bytes; no game process is started. */
public final class BrowserBuildIdentityTest {
    private static int assertions;
    private static void check(boolean condition, String message) {
        assertions++;
        if (!condition) throw new AssertionError(message);
    }
    private static Path fixture(String property) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing fixture property " + property);
        return Path.of(value).toAbsolutePath().normalize();
    }
    private static void rewriteJarVersion(Path jar, String version) throws Exception {
        Path replacement = jar.resolveSibling(jar.getFileName() + ".identity-test");
        try (JarFile input = new JarFile(jar.toFile())) {
            Manifest manifest = new Manifest(input.getManifest());
            manifest.getMainAttributes().put(Attributes.Name.IMPLEMENTATION_VERSION, version);
            try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(replacement), manifest)) {
                var entries = input.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    if (entry.getName().equalsIgnoreCase("META-INF/MANIFEST.MF")) continue;
                    output.putNextEntry(new ZipEntry(entry.getName()));
                    if (!entry.isDirectory()) try (var bytes = input.getInputStream(entry)) { bytes.transferTo(output); }
                    output.closeEntry();
                }
            }
        }
        Files.move(replacement, jar, StandardCopyOption.REPLACE_EXISTING);
    }
    private static Path archiveFixture(Path inputs, Path game, String platform) throws Exception {
        String needle = platform.equals("windows") ? "starsector_win" : platform.equals("macos") ? "starsector_mac" : "starsector_linux";
        Path archive;
        try (var paths = Files.list(inputs)) {
            archive = paths.filter(p -> p.getFileName().toString().contains(needle) && p.toString().endsWith(".zip"))
                    .findFirst().orElseThrow();
        }
        Files.createDirectories(game);
        try (ZipFile input = new ZipFile(archive.toFile())) {
            var entries = input.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement(); String name = entry.getName();
                if (entry.isDirectory()) continue;
                if (!(name.contains("/native/") || name.startsWith("native/") || name.endsWith(".jar") || name.endsWith("starsector.sh") || name.endsWith("starsector_mac.sh")
                        || name.endsWith("/release") || name.endsWith("/bin/java") || name.endsWith("/bin/java.exe")
                        || name.equals("vmparams") || name.equals("starsector.exe")
                        || name.endsWith("compiler_directives.txt") || name.endsWith("s_icon128.icns"))) continue;
                String relative = name;
                if (platform.equals("linux") && name.startsWith("starsector/")) relative = name.substring("starsector/".length());
                if (platform.equals("macos") && name.startsWith("Starsector.app/")) relative = name.substring("Starsector.app/".length());
                Path target = game.resolve(relative).normalize();
                if (!target.startsWith(game)) throw new IOException("Archive fixture path escapes temporary game");
                Files.createDirectories(target.getParent());
                try (var bytes = input.getInputStream(entry)) { Files.copy(bytes, target); }
            }
        }
        String nativeDir = platform.equals("windows") ? "starsector-core/native/windows"
                : platform.equals("macos") ? "Contents/Resources/Java/native/macosx" : "native/linux";
        Files.createDirectories(game.resolve(nativeDir));
        return game;
    }
    private static Path payloadFixture(Path project, Path payload) throws Exception {
        Files.createDirectories(payload.resolve("jars"));
        Files.copy(project.resolve("mod_info.json"), payload.resolve("mod_info.json"));
        Files.copy(project.resolve("coop.version"), payload.resolve("coop.version"));
        for (String name : List.of("coop.jar", "coop-forks.jar", "coop-launcher.jar"))
            Files.copy(project.resolve("jars/" + name), payload.resolve("jars/" + name));
        for (String folder : List.of("data", "graphics")) {
            Path assets = project.resolve(folder);
            try (var paths = Files.walk(assets)) {
                for (Path asset : paths.filter(Files::isRegularFile).toList()) {
                    Path copy = payload.resolve(project.relativize(asset));
                    Files.createDirectories(copy.getParent());
                    Files.copy(asset, copy);
                }
            }
        }
        return payload;
    }
    private static JSONObject engine(BrowserGameManager manager) throws Exception {
        return manager.verify().getJSONObject("engine");
    }
    private static void metadataRepair(BrowserGameManager manager, Path game, Path payload) throws Exception {
        byte[] expected = Files.readAllBytes(payload.resolve("coop.version"));
        JSONObject installed = manager.install();
        Path installedMetadata = game.resolve("mods/coop/coop.version");
        check(installed.getBoolean("canLaunch"), "current payload installs without optional Version Checker mod: " + installed.optJSONArray("checks"));
        check(java.util.Arrays.equals(expected, Files.readAllBytes(installedMetadata)), "install copies derived Version Checker metadata");
        byte[] damaged = "{\"modVersion\":{\"patch\":999999}}".getBytes(StandardCharsets.UTF_8);
        Files.write(installedMetadata, damaged);
        manager.install();
        check(java.util.Arrays.equals(expected, Files.readAllBytes(installedMetadata)), "repair restores Version Checker metadata from trusted source");
        manager.rollback();
        check(java.util.Arrays.equals(damaged, Files.readAllBytes(installedMetadata)), "rollback preserves exact pre-repair metadata");
        Files.delete(payload.resolve("coop.version"));
        check(manager.install().getBoolean("canLaunch"), "old payload with optional checker file absent can still install");
        check(java.util.Arrays.equals(damaged, Files.readAllBytes(installedMetadata)), "absent optional source does not delete unrelated installed metadata");
        Files.write(payload.resolve("coop.version"), expected);
    }
    public static void main(String[] args) throws Exception {
        Path project = fixture("coop.test.project"), inputs = fixture("coop.test.inputs");
        JSONObject mod = new JSONObject(Files.readString(project.resolve("mod_info.json")));
        JSONObject release = new JSONObject(Files.readString(project.resolve("release.json")));
        check(BrowserBuildInfo.CORE_VERSION.equals(mod.getString("version")), "generated core identity matches authoritative metadata");
        check(BrowserBuildInfo.BROWSER_REVISION.equals(release.getString("browserRevision")), "generated revision matches authoritative metadata");
        String expectedBrowser = "release".equals(BrowserBuildInfo.BROWSER_REVISION) ? BrowserBuildInfo.CORE_VERSION
                : BrowserBuildInfo.CORE_VERSION + "-" + BrowserBuildInfo.BROWSER_REVISION;
        check(expectedBrowser.equals(BrowserBuildInfo.BROWSER_VERSION), "browser identity is derived");
        check("AyoKeito".equals(mod.getString("author")), "original author preserved");
        Path production = Path.of(BrowserBuildInfo.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        check(production.getFileName().toString().endsWith(".jar"), "identity test executes generated class from production JAR");
        try (JarFile jar = new JarFile(production.toFile())) {
            Attributes stamp = jar.getManifest().getMainAttributes();
            check(BrowserBuildInfo.BROWSER_VERSION.equals(stamp.getValue("Implementation-Version")), "bridge manifest matches compiled stamp");
            check(BrowserBuildInfo.CORE_VERSION.equals(stamp.getValue("Coop-Core-Version")), "bridge core manifest matches compiled stamp");
        }
        String[] parts = BrowserBuildInfo.CORE_VERSION.split("[.+-]");
        String future = parts[0] + "." + parts[1] + "." + ((parts.length >= 3 ? Integer.parseInt(parts[2]) : 0) + 1);
        Path work = Files.createTempDirectory("coop-production-identity-");
        String previousOs = System.getProperty("os.name");
        try {
            for (String variant : List.of("linux", "windows", "macos", "windows-cn-20261015")) {
                String platform = variant.startsWith("windows") ? "windows" : variant;
                Path game = archiveFixture(inputs, work.resolve(variant + "-game"), platform);
                if (variant.equals("windows-cn-20261015")) {
                    JSONObject baseline = new JSONObject(Files.readString(project.resolve("compatibility/game-098a-rc8-cn-20261015.json")));
                    for (String name : List.of("starfarer_obf.jar", "starfarer.api.jar", "fs.common_obf.jar", "fs.sound_obf.jar")) {
                        Path supplied = project.resolve("offline-deps/starsector-core/" + name);
                        Files.copy(supplied, game.resolve("starsector-core/" + name), StandardCopyOption.REPLACE_EXISTING);
                        String actual = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(supplied)));
                        check(actual.equals(baseline.getJSONObject("coreJars").getString(name)), "original Chinese engine fixture matches compiled baseline " + name);
                    }
                }
                Path payload = payloadFixture(project, work.resolve(variant + "-payload"));
                System.setProperty("os.name", platform.equals("windows") ? "Windows 10" : platform.equals("macos") ? "Mac OS X" : "Linux");
                BrowserGameManager manager = new BrowserGameManager(payload, work.resolve(variant + "-state"));
                JSONObject current = manager.detect(game.toString()).getJSONObject("engine");
                check(current.getBoolean("candidate") && current.getBoolean("coopCompatible"), variant + " accepts exact compiled release over audited engine");
                check(current.getString("profile").equals(variant + "-0.98a-RC8"), variant + " engine remains pinned to exact original hash");
                if (variant.equals("windows-cn-20261015"))
                    check(manager.install().getBoolean("canLaunch"), "host Chinese baseline can launch after normal install/verification; no game process created");
                Path core = payload.resolve("jars/coop.jar"), forks = payload.resolve("jars/coop-forks.jar");
                byte[] originalCore = Files.readAllBytes(core), originalForks = Files.readAllBytes(forks);
                rewriteJarVersion(core, future);
                check(!engine(manager).getBoolean("candidate") && !engine(manager).getBoolean("coopCompatible"), platform + " refuses wrong core JAR version");
                Files.write(core, originalCore); rewriteJarVersion(forks, future);
                check(!engine(manager).getBoolean("candidate") && !engine(manager).getBoolean("coopCompatible"), platform + " refuses wrong Forks JAR version");
                rewriteJarVersion(core, future);
                JSONObject futureInfo = new JSONObject(Files.readString(payload.resolve("mod_info.json"))).put("version", future);
                Files.writeString(payload.resolve("mod_info.json"), futureInfo.toString());
                check(future.equals(CoopInstallCheck.readJarVersion(core.toFile())) && future.equals(CoopInstallCheck.readJarVersion(forks.toFile())), platform + " future fixture has self-consistent actual JAR manifests");
                JSONObject poisoned = engine(manager);
                check(poisoned.getString("profile").equals(variant + "-0.98a-RC8") && !poisoned.getBoolean("candidate")
                        && !poisoned.getBoolean("coopCompatible"), platform + " self-consistent future payload cannot impersonate compiled candidate");
                Files.copy(project.resolve("mod_info.json"), payload.resolve("mod_info.json"), StandardCopyOption.REPLACE_EXISTING);
                Files.write(core, originalCore); Files.write(forks, originalForks);
                check(engine(manager).getBoolean("coopCompatible"), platform + " restoring current release restores identity eligibility");
                Path gameJar = BrowserPlatform.inspect(game, platform).core().resolve("fs.common_obf.jar");
                long originalLength = Files.size(gameJar); Files.write(gameJar, new byte[]{0}, StandardOpenOption.APPEND);
                check(!engine(manager).getBoolean("coopCompatible") && engine(manager).getString("profile").equals("unknown"), platform + " changed game engine bytes remain rejected");
                try (var channel = java.nio.channels.FileChannel.open(gameJar, StandardOpenOption.WRITE)) { channel.truncate(originalLength); }
                check(engine(manager).getBoolean("coopCompatible"), platform + " exact engine bytes recover after fixture restore");
                if (platform.equals("linux")) metadataRepair(manager, game, payload);
                System.setProperty("os.name", previousOs);
            }
        } finally {
            System.setProperty("os.name", previousOs);
            try (var paths = Files.walk(work)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("PASS " + assertions + " assertions; actual archived engine/JAR identities, static foreign-platform fixtures; no native game execution");
    }
}
