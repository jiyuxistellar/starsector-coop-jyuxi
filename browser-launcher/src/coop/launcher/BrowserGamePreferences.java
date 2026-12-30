package coop.launcher;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.*;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** A local Linux option. No discovery, migration, preference reads or bridge JVM property. */
final class BrowserGamePreferences {
    private static final Path WORKSPACE = Path.of("/workspace");
    private static final String OPTION = "--game-prefs-dir";
    private static final String PROPERTY = "-Djava.util.prefs.userRoot";
    private static final String OWNER = ".coop-game-prefs";
    private final Path game, home, payload, state, root;
    private final String identity;
    private FileLock active;

    static Path request(String[] args) throws IOException {
        if (args.length == 0) return null;
        if (!"--data-dir".equals(args[0])) {
            if (Arrays.stream(args).anyMatch(s -> s.startsWith(OPTION))) throw new IOException(OPTION + " 需要先指定 --data-dir");
            return null;
        }
        if (args.length == 2) return null;
        if (args.length != 4 || !OPTION.equals(args[2]))
            throw new IOException("用法：--data-dir <启动器目录> [--game-prefs-dir <本席偏好目录>]");
        BrowserDataDirectory.parse(args[1]);
        String value = args[3];
        if (value.isBlank() || value.codePoints().anyMatch(Character::isISOControl))
            throw new IOException(OPTION + " 需要本席专用绝对目录");
        Path path = Path.of(value);
        if (!path.startsWith(WORKSPACE) || path.equals(WORKSPACE) || !path.normalize().toString().equals(value)
                || path.getName(1).toString().startsWith("coop-browser-data-"))
            throw new IOException(OPTION + " 必须是 /workspace 下独立于启动器状态的规范绝对目录");
        for (Path part : path)
            if (part.toString().equals(".java") || part.toString().equals(".userPrefs"))
                throw new IOException(OPTION + " 应指定原偏好根，不能指定 Java 内部子目录");
        return path;
    }

    private BrowserGamePreferences(Path home, Path payload, Path state, Path root) throws Exception {
        this.home = home;
        this.payload = payload;
        this.state = state;
        this.root = root;
        game = BrowserPlatform.installRoot(home, "linux");
        if (!game.startsWith(WORKSPACE) || state.startsWith(game) || game.startsWith(state)
                || root.startsWith(game) || game.startsWith(root) || root.startsWith(payload)
                || payload.startsWith(root) || !payload.equals(home.resolve("payload")))
            throw new IOException("游戏偏好根、启动器状态与本席安装必须分开");
        checkRoot();
        identity = fingerprint();
        // Before the bridge takes the lock, check the local pairing without writing either side.
        Path file = state.resolve("instance.lock");
        if (Files.notExists(file, NOFOLLOW_LINKS)) checkPair(null);
        else {
            BrowserDataDirectory.checkFile(file);
            try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, NOFOLLOW_LINKS)) {
                checkPair(channel);
            }
        }
    }

    static BrowserGamePreferences check(Path home, Path payload, Path state, Path requested) throws Exception {
        if (requested == null) return null;
        try {
            return new BrowserGamePreferences(home, payload, state, requested);
        } catch (FileSystemException e) {
            throw new IOException("无法核验本席游戏偏好根，请检查目录及其访问权限");
        }
    }

    private Path marker() { return root.resolve(OWNER); }

    private String fingerprint() throws Exception {
        // A copied marker or replaced directory must not silently acquire a seat.
        String key = game + "\0" + home + "\0" + payload + "\0" + state + "\0" + root
                + "\0" + Files.getAttribute(state, "unix:ino", NOFOLLOW_LINKS)
                + "\0" + Files.getAttribute(root, "unix:ino", NOFOLLOW_LINKS);
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(key.getBytes(StandardCharsets.UTF_8)));
    }

    private void checkRoot() throws IOException {
        if (System.getProperty("java.util.prefs.userRoot") != null)
            throw new IOException("已存在 Java 用户偏好根设置，拒绝重复指定");
        Path part = WORKSPACE;
        for (Path name : WORKSPACE.relativize(root)) {
            part = part.resolve(name);
            if (!Files.isDirectory(part, NOFOLLOW_LINKS))
                throw new IOException("游戏偏好根必须已存在，路径不能含链接");
        }
        if (!root.equals(root.toRealPath())) throw new IOException("游戏偏好根路径不一致");
        try { BrowserDataDirectory.checkDirectory(root); }
        catch (IOException e) { throw new IOException("游戏偏好根必须是本人独占且可读写的私有目录"); }
        // Inspect only the dedicated root's entry names and the two fixed directory attributes.
        // Never enumerate the Java store or open its files.
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(root)) {
            for (Path entry : entries) {
                String name = entry.getFileName().toString();
                if (!name.equals(OWNER) && !name.equals(".java"))
                    throw new IOException("游戏偏好根含不兼容内容，请核对本席专用目录");
            }
        }
        Path java = root.resolve(".java");
        for (Path dir : List.of(java, java.resolve(".userPrefs"))) {
            if (Files.notExists(dir, NOFOLLOW_LINKS)) break;
            if (!Files.isDirectory(dir, NOFOLLOW_LINKS) || !Files.getOwner(dir, NOFOLLOW_LINKS).equals(Files.getOwner(root, NOFOLLOW_LINKS))
                    || !Files.isReadable(dir) || !Files.isWritable(dir) || !Files.isExecutable(dir))
                throw new IOException("游戏偏好子目录不可用或归属不符");
        }
    }

    private void verifyMarker() throws IOException {
        Path path = marker();
        try {
            BrowserDataDirectory.checkFile(path);
            try (var in = Files.newInputStream(path, NOFOLLOW_LINKS)) {
                if (Arrays.equals(in.readNBytes(identity.length()+1), identity.getBytes(StandardCharsets.US_ASCII))) return;
            }
        } catch (IOException e) {
            throw new IOException("本席游戏偏好目录标记缺失或不可用");
        }
        throw new IOException("游戏偏好目录已绑定其他安装或席位，或路径已更换");
    }

    // The existing private lock file is empty for legacy installations. Its optional 64-byte
    // digest pins the reverse direction without adding any names to the state allowlist.
    private boolean checkPair(FileChannel channel) throws IOException {
        boolean blank = channel == null || channel.size() == 0;
        if (blank && Files.notExists(marker(), NOFOLLOW_LINKS)) return false;
        if (blank || channel.size() != identity.length())
            throw new IOException("游戏偏好目录与本席绑定信息不完整");
        // Report an existing foreign binding before a mismatch with the current seat's lock.
        verifyMarker();
        ByteBuffer data = ByteBuffer.allocate(identity.length());
        if (channel.read(data, 0) != data.capacity()
                || !Arrays.equals(data.array(), identity.getBytes(StandardCharsets.US_ASCII)))
            throw new IOException("本席已绑定其他游戏偏好目录，或目录已更换");
        return true;
    }

    /** Use the very same channel while holding the existing instance lock. */
    void bind(FileLock lock) throws Exception {
        if (lock == null || !lock.isValid() || lock.isShared()) throw new IOException("本席实例锁不可用");
        validate(game);
        FileChannel channel = lock.channel();
        if (!checkPair(channel)) {
            try (FileChannel file = FileChannel.open(marker(), Set.of(StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE, NOFOLLOW_LINKS), PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rw-------")))) {
                ByteBuffer data = StandardCharsets.US_ASCII.encode(identity);
                while (data.hasRemaining()) file.write(data);
                file.force(true);
                data.rewind();
                while (data.hasRemaining()) channel.write(data, data.position());
                channel.force(true);
            } catch (IOException e) {
                throw new IOException("无法建立本席游戏偏好目录标记，启动已停止");
            }
        }
        if (!checkPair(channel)) throw new IOException("无法确认本席偏好目录绑定");
        active = lock;
    }

    private void validate(Path selected) throws Exception {
        if (!game.equals(selected) || !game.equals(BrowserPlatform.installRoot(home, "linux")))
            throw new IOException("所选游戏与启动器所在安装不符，无法使用本席偏好目录");
        BrowserDataDirectory.recheck(state, home, payload);
        checkRoot();
        if (!identity.equals(fingerprint())) throw new IOException("本席目录已更换，请重新核对");
    }

    List<String> arguments(BrowserPlatform.Layout layout, List<String> command) throws Exception {
        if (!"linux".equals(layout.platform()) || command.size() < 2
                || !command.get(command.size()-1).equals(layout.mainClass())
                || command.stream().anyMatch(s -> s.equals(PROPERTY) || s.startsWith(PROPERTY + "=")))
            throw new IOException("游戏启动计划或偏好参数冲突，启动已停止");
        validate(layout.root());
        if (active == null || !active.isValid() || !checkPair(active.channel()))
            throw new IOException("本席偏好目录绑定已失效，启动已停止");
        List<String> result = new ArrayList<>(command);
        result.add(result.size()-1, PROPERTY + "=" + root);
        return List.copyOf(result);
    }
}
