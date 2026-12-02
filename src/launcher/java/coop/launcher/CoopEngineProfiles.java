package coop.launcher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Local RC8 engine identities, shared by both launcher entry points. */
final class CoopEngineProfiles {
    static final String GAME_VERSION = "0.98a-RC8";
    private static final String WINDOWS_CN_MASTER = "windows-cn-master-20261015";
    private static final String WINDOWS_CN_OPTIMIZED = "windows-cn-20261015";
    private static final String MAC_IVAN = "macos-cn-ivan-20260521";
    private static final List<String> FILES = List.of("starfarer_obf.jar", "starfarer.api.jar", "fs.common_obf.jar", "fs.sound_obf.jar");
    private static final Map<String,String[]> PROFILES = Map.of(
            // Official Windows English RC8 installer, distinct from both localized packages.
            "windows-en", new String[]{"5dd222b9e266d2ac2d63b3dad4983eb05caaf5a247d7dfb82aaeba47ea774cc8", "a7ba18f3476ffe704729bd0a7a47443f035fea98a32ac2930eae8b391d013c2a", "5a26d047baefc6dcd763121a17d170e3b864bfb19a83d11f645ba8be49f1641b", "d70e2760c9785770818607edd7be502ac75f7b87f8af5770c178a8d723c96dab"},
            "windows", new String[]{"8ae5516bf879ec068d206714fd67b90ebfa113c990f9e473357a5923b9700d6a", "0798e624c949657ab524188928bb13d618a70cb451dc7da9789545569a05081b", "864124c5c6ea34fc182a750f29505f2b6d53141d2e2098f421401c6f9c5af66c", "14562a3e15bc53ce2f4051afc8aa9067ea4adab0443f42b6319d7841dea98162"},
            // Original Chinese Windows build used by the core regression/compiler baseline.
            // This is a distinct exact four-JAR profile, never a version-only exception.
            WINDOWS_CN_OPTIMIZED, new String[]{"8d4de3c9430b6a183dac0df83b229ced26f0a6c19e015ee5070ee76ee04f3fc5", "769c8e9478df6303f3be1fb2514049e3d40453bc5478f4e0271da7c836e3ee2e", "8731d6ce8759b67dae92b465a958e68b05ac8b50eccafa9d7fa99ae405e29cba", "14562a3e15bc53ce2f4051afc8aa9067ea4adab0443f42b6319d7841dea98162"},
            WINDOWS_CN_MASTER, new String[]{"2e207732388bfb8290406362647c3578e00a4fdb6c1a4b9ef04a68001f69ed82", "769c8e9478df6303f3be1fb2514049e3d40453bc5478f4e0271da7c836e3ee2e", "b04b6f0203241f70e513fcd25b97b905e073eaa8acf8d2eacc83efe5966d6d13", "81df15baebf134eb3a9feca017223fa3e4a310704c7ab180f5aa1bbd4cc409fc"},
            "linux", new String[]{"3d41d31d4840158491426f0570f42d71c176d9bc9cc84605a284e4c76c8b91b0", "432c58660be37ff8b345c293ea53687dc61f179646e95baed36f7f3b2568b55a", "83f4367bfb55416f25614f5a5ccf2199de35cb5c1599e630f6cd54538843cf9c", "c2d071f24b84e7227fced0a43d0f531f133b7d979d7c7784f66af11ce436cf21"},
            MAC_IVAN, new String[]{
                    "2c41eb71acd5862438a3e032b0659d738cc90313ee8ec12a6902314c9a78cd5a",
                    "16dda4c8932158a441b36110d8d1c6dd4b7cf899a88dfc01be68759b32c2db69",
                    "10d89e113f6d1627cc7bc90b692e8a7f450fdd820c5a4ac5edaecd6710afe708",
                    "79e5bc71236333541674e2b9093642ac5a2d68d9e55cb8a71f299fd389ba1573"},
            "macos", new String[]{"a0f8fa3cf4f551eec188ff6dc4d3702ad38b760ff8a568e6c49675fe4665f149", "6ac6c78c6116946d487376426340d019938f986ceae1391ae1fa599e890e3185", "10d89e113f6d1627cc7bc90b692e8a7f450fdd820c5a4ac5edaecd6710afe708", "79e5bc71236333541674e2b9093642ac5a2d68d9e55cb8a71f299fd389ba1573"});


    // The upstream font branches share one set of runtime JARs. Test the complete set on each host OS.
    private static final Map<List<String>, String> UNIX_CN_REVISIONS = Map.of(
            List.of(PROFILES.get(WINDOWS_CN_MASTER)), "2026.10.15",
            List.of(
                    "40c328006dc1cd2d5290bd4b661a635cbe9c395ad301979317af3c45893fbfc6",
                    "769c8e9478df6303f3be1fb2514049e3d40453bc5478f4e0271da7c836e3ee2e",
                    "b04b6f0203241f70e513fcd25b97b905e073eaa8acf8d2eacc83efe5966d6d13",
                    "81df15baebf134eb3a9feca017223fa3e4a310704c7ab180f5aa1bbd4cc409fc"), "2026.10.20",
            List.of(
                    "dfbf01e4fa3cbb4a61e881c6a3ad0afe64f88587a2bb467ae5b4b27078f77715",
                    "3711ca2f5346bb86869c92cece2dc853df45e850beb9660895e389f8b3e4bdb2",
                    "50ffba7d95b6ae7d22939c69fa6fb46f2c5817330ff6f59dc1f31ece9f25cd5b",
                    "81df15baebf134eb3a9feca017223fa3e4a310704c7ab180f5aa1bbd4cc409fc"), "2026.09.01");

    private static final List<String> LINUX_CN_STARTUP_20261020 = List.of(
            "ca5d6badb38f501731a0a1a3d55160e3159773a94490cd44fb5a6c47a1a7aff4",
            "769c8e9478df6303f3be1fb2514049e3d40453bc5478f4e0271da7c836e3ee2e",
            "8731d6ce8759b67dae92b465a958e68b05ac8b50eccafa9d7fa99ae405e29cba",
            "14562a3e15bc53ce2f4051afc8aa9067ea4adab0443f42b6319d7841dea98162");

    record Inspection(String profile, Map<String,String> hashes, String edition, String localizationWarning) {
        Inspection(String profile, Map<String,String> hashes, String edition) {
            this(profile, hashes, edition, "");
        }
        boolean supported() { return !profile.equals("unknown"); }
    }
    private CoopEngineProfiles() { }

    static Inspection inspect(Path root, Path core, String platform) throws IOException {
        Path base = root.toRealPath();
        Path dir = core.toAbsolutePath().normalize();
        if (!dir.startsWith(base)) throw new IOException("引擎目录超出游戏路径");
        Path current = base;
        for (Path component : base.relativize(dir)) {
            current = current.resolve(component);
            if (Files.isSymbolicLink(current)) throw new IOException("引擎目录含符号链接");
        }
        Map<String,String> hashes = new LinkedHashMap<>();
        for (String file : FILES) {
            Path path = dir.resolve(file);
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("缺少引擎文件或文件类型错误：" + file);
            hashes.put(file, sha256(path));
        }
        List<String> identity = List.copyOf(hashes.values());
        boolean unix = platform.equals("linux") || platform.equals("macos");
        // This exact upstream optimization build has only been validated on the Linux layout.
        if (platform.equals("linux") && identity.equals(LINUX_CN_STARTUP_20261020)) {
            return new Inspection("linux-cn-startup-2026.10.20-" + GAME_VERSION, hashes,
                    "远星汉化组中文引擎 v2026.10.20（启动优化版）");
        }
        if (unix) {
            String revision = UNIX_CN_REVISIONS.get(identity);
            if (revision != null) {
                return new Inspection(platform + "-cn-" + revision + "-" + GAME_VERSION, hashes,
                        "远星汉化组中文引擎 v" + revision);
            }
        }
        for (var entry : PROFILES.entrySet()) {
            String key = entry.getKey();
            if (!key.equals(platform) && !key.startsWith(platform + "-")) continue;
            if (identity.equals(List.of(entry.getValue()))) {
                if (key.equals(WINDOWS_CN_MASTER) || key.equals(WINDOWS_CN_OPTIMIZED)) {
                    var localization = key.equals(WINDOWS_CN_OPTIMIZED)
                            ? CoopChineseEdition.optimized(dir) : CoopChineseEdition.ordinary(dir);
                    return new Inspection(key + "-" + GAME_VERSION, hashes, localization.label(), localization.warning());
                }
                String edition = "";
                if (key.equals(MAC_IVAN)) edition = "Ivan Mac 汉化版（2026.05.21）";
                else if (unix && hasChineseStrings(dir)) edition = "远星汉化组中文资源（平台原版引擎）";
                return new Inspection(key + "-" + GAME_VERSION, hashes, edition);
            }
        }
        return new Inspection("unknown", hashes, "");
    }

    private static boolean hasChineseStrings(Path core) {
        Path data = core.resolve("data");
        Path strings = data.resolve("strings");
        Path file = strings.resolve("strings.json");
        try {
            if (!Files.isDirectory(data, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isDirectory(strings, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 65536) return false;
            String hash = sha256(file);
            return hash.equals("dd9ed36fd8ede07e3abfc6c373eaa6b89a64a55dc0e9e7b4c0a096087d732409")
                    || hash.equals("e7ea5f0d0f1b3ad1649dd0e7215ffa120c8a51baf93de9b13e81e5f8aeb1636f");
        } catch (IOException unavailable) {
            return false;
        }
    }

    static String sha256(Path file) throws IOException {
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] buffer = new byte[65536];
            int read;
            while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read);
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
