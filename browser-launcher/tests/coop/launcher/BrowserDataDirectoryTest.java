package coop.launcher;

import java.nio.channels.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;

public final class BrowserDataDirectoryTest {
    public static void main(String[] args) throws Exception {
        for (Class<?> c : new Class<?>[]{BrowserDataDirectory.class, BrowserBridge.class,
                BrowserSteamService.class, BrowserSakuraService.class, BrowserDataDirectoryTest.class}) {
            Path source = Path.of(c.getProtectionDomain().getCodeSource().getLocation().toURI());
            System.out.println(c.getName() + " " + source);
            if (!source.equals(Path.of(args[0]))) throw new AssertionError("wrong class");
        }
        Path home = Path.of(args[1]).toRealPath();
        var method = BrowserBridge.class.getDeclaredMethod("defaultState", Path.class);
        method.setAccessible(true);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(home.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        Path expected = Path.of(System.getProperty("user.home"), ".starsector-coop-browser",
                "instances", hash.substring(0,24));
        if (!expected.equals(method.invoke(null, home))) throw new AssertionError("default");
        System.out.println("default hash OK " + hash.substring(0,24));
        Path state = BrowserDataDirectory.prepare(args[2], home, home.resolve("payload").toRealPath());
        Path lock = state.resolve("instance.lock");
        try (FileChannel a = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS);
             FileLock held = a.tryLock();
             FileChannel b = FileChannel.open(lock, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            if (held == null) throw new AssertionError("first lock");
            try {
                if (b.tryLock() != null) throw new AssertionError("second lock");
            } catch (OverlappingFileLockException expectedConflict) {
                System.out.println("same-directory lock conflict OK");
            }
        }
    }
}
