package coop.launcher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.MessageDigest;
import java.util.*;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Linux launcher storage only. No search, migration or fallback. */
final class BrowserDataDirectory {
    private static final Path WORKSPACE = Path.of("/workspace");
    private static final String PREFIX = WORKSPACE + "/coop-browser-data-";
    private static final String OWNER = ".coop-installation";
    private static final Set<String> SUBDIRS = Set.of("logs", "steam", "sakura");
    private static final Set<String> FILES = Set.of(OWNER, "game.json", "process.json",
            "process-exit.json", "instance.json", "instance.lock", "transport.json");
    private static final Set<PosixFilePermission> PRIVATE = PosixFilePermissions.fromString("rwx------");
    private static final FileAttribute<?> FILE_MODE =
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));

    static Path parse(String value) throws IOException {
        if (!"Linux".equals(System.getProperty("os.name")) || value == null
                || !value.startsWith(PREFIX)
                || value.substring(PREFIX.length()).isBlank()
                || value.codePoints().anyMatch(Character::isISOControl)
                || value.substring(PREFIX.length()).contains("/")) {
            throw new IOException("--data-dir 仅支持 Linux 专用绝对目录 /workspace/coop-browser-data-<席位>");
        }
        if (System.getProperty("coop.browser.state") != null || System.getenv("COOP_BROWSER_STATE") != null)
            throw new IOException("--data-dir 与原状态目录选项冲突");
        return Path.of(value);
    }

    static void checkDirectory(Path path) throws IOException {
        PosixFileAttributes a = Files.readAttributes(path, PosixFileAttributes.class, NOFOLLOW_LINKS);
        if (!a.isDirectory() || !a.permissions().equals(PRIVATE)
                || !a.owner().getName().equals(System.getProperty("user.name"))
                || !Files.isReadable(path) || !Files.isWritable(path) || !Files.isExecutable(path))
            throw new IOException("需要本人所有的私有可用目录，禁止链接或文件占位：" + path);
    }

    static void checkFile(Path file) throws IOException {
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)
                || !Files.getOwner(file, NOFOLLOW_LINKS).getName().equals(System.getProperty("user.name"))
                || !Integer.valueOf(1).equals(Files.getAttribute(file, "unix:nlink", NOFOLLOW_LINKS))
                || !Files.isReadable(file) || !Files.isWritable(file))
            throw new IOException("启动器文件不可用或存在链接：" + file);
    }

    static org.json.JSONObject instanceMarker(Path file) throws IOException {
        checkFile(file);
        try (var in = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            byte[] data = in.readNBytes(8193);
            if (data.length > 8192) throw new IOException("实例标记过大");
            return new org.json.JSONObject(StandardCharsets.UTF_8.newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(data)).toString());
        } catch (org.json.JSONException malformed) {
            throw new IOException("无法校验实例标记");
        }
    }

    private static void inspect(Path root, String identity, Path home, Path payload) throws IOException {
        checkDirectory(root);
        Path owner = root.resolve(OWNER);
        if (!Files.isRegularFile(owner, NOFOLLOW_LINKS))
            throw new IOException("拒绝使用无安装标记的现成目录");
        checkFile(owner);
        if (Files.size(owner) != identity.length() || !Files.readString(owner).equals(identity))
            throw new IOException("目录属于其他安装或席位");
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(root)) {
            for (Path entry : entries) {
                String name = entry.getFileName().toString();
                if (SUBDIRS.contains(name)) {
                    checkDirectory(entry);
                    try (DirectoryStream<Path> children = Files.newDirectoryStream(entry)) {
                        for (Path child : children) checkFile(child);
                    }
                } else if (name.equals("instance.json")) {
                    org.json.JSONObject marker = instanceMarker(entry);
                    if (!home.toString().equals(marker.optString("home"))
                            || !payload.toString().equals(marker.optString("payload")))
                        throw new IOException("实例标记与当前安装冲突");
                } else if (FILES.contains(name)) {
                    checkFile(entry);
                } else {
                    throw new IOException("专用目录存在不兼容内容：" + name);
                }
            }
        }
    }

    private static String identity(Path root, Path home, Path payload) throws Exception {
        String key = home + "\0" + payload + "\0" + root;
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(key.getBytes(StandardCharsets.UTF_8)));
    }

    static void recheck(Path root, Path home, Path payload) throws Exception {
        inspect(root, identity(root, home, payload), home, payload);
    }

    static Path prepare(String value, Path home, Path payload) throws Exception {
        Path root = parse(value);
        if (!Files.isDirectory(WORKSPACE, NOFOLLOW_LINKS) || !WORKSPACE.toRealPath().equals(WORKSPACE)
                || home.startsWith(root) || payload.startsWith(root) || root.startsWith(home)
                || root.startsWith(payload))
            throw new IOException("工作区不可用或数据目录与安装目录重叠");
        String identity = identity(root, home, payload);
        FileAttribute<?> mode = PosixFilePermissions.asFileAttribute(PRIVATE);
        if (Files.notExists(root, NOFOLLOW_LINKS)) {
            Files.createDirectory(root, mode);
            checkDirectory(root);
            Path owner = Files.createFile(root.resolve(OWNER), FILE_MODE);
            Files.writeString(owner, identity, StandardOpenOption.WRITE, NOFOLLOW_LINKS);
        }
        inspect(root, identity, home, payload);
        for (String name : SUBDIRS) {
            Path dir = root.resolve(name);
            if (Files.notExists(dir, NOFOLLOW_LINKS)) Files.createDirectory(dir, mode);
            checkDirectory(dir);
        }
        return root;
    }

    /** The shell calls only this local preflight before opening its log. */
    public static void main(String[] args) throws Exception {
        if (args.length != 1 && args.length != 3) throw new IOException("--data-dir 需要一个目录");
        Path requested = args.length == 1 ? null : BrowserGamePreferences.request(
                new String[]{"--data-dir", args[0], args[1], args[2]});
        Path home = Path.of(System.getProperty("coop.browser.home")).toRealPath();
        Path payload = Path.of(System.getProperty("coop.browser.payload", home.resolve("payload").toString())).toRealPath();
        Path state = prepare(args[0], home, payload);
        if (requested != null) BrowserGamePreferences.check(home, payload, state, requested);
        if (!"1".equals(System.getenv("COOP_BROWSER_FOREGROUND")))
            System.out.println(Files.createTempFile(state.resolve("logs"), "browser-", ".log", FILE_MODE));
    }
}
