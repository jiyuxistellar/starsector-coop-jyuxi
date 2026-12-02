package coop.presence;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Tiny, write-only status IPC. Loaded with coop-forks.jar in the trusted system loader.
 * The game thread offers immutable scalars; all path checks and file I/O run on one daemon.
 * No configuration means no worker, file access or status publication. */
public final class CoopBrowserStatusFile {
    public static final String PROPERTY = "coop.browser.statusFile";
    public static final String FILE_NAME = "coop_browser_status.json";
    private static final String CONFIGURED = System.getProperty(PROPERTY, "").trim();
    private static final Set<String> STATES = Set.of("NONE", "WAITING", "CONNECTING", "HANDSHAKING", "LOBBY", "ACTIVE", "RECONNECTING", "REJECTED");
    private static final Set<String> ROLES = Set.of("NONE", "HOST", "GUEST");
    private static final class Holder {
        static final Publisher INSTANCE = createPublisher();
        private static Publisher createPublisher() {
            try { return new Publisher(Path.of(CONFIGURED)); }
            catch (RuntimeException ex) { return null; }
        }
    }
    public static boolean enabled() { return !CONFIGURED.isEmpty(); }
    /** -1 means not known from an authoritative roster. No names, IDs, tokens or passwords. */
    public static void publish(String connectionStatus, String role, int players) {
        if (!enabled()) return;
        try {
            Publisher publisher = Holder.INSTANCE;
            if (publisher != null) publisher.offer(connectionStatus, role, players, System.currentTimeMillis());
        } catch (RuntimeException | LinkageError ignored) {
            // An optional diagnostic channel must never change gameplay or take down the pump.
        }
    }

    record Snapshot(String connectionStatus, String role, int players, long capturedAt) {
        Snapshot {
            if (!STATES.contains(connectionStatus) || !ROLES.contains(role)
                    || players < -1 || players == 0 || players > 4 || capturedAt <= 0) {
                throw new IllegalArgumentException("unsupported browser status snapshot");
            }
        }
    }
    /** Package-visible only to the filesystem regression test; no public arbitrary-path writer. */
    static final class Publisher implements AutoCloseable {
        private final Path target;
        private final AtomicReference<Snapshot> latest = new AtomicReference<>();
        private final ScheduledExecutorService worker;
        private volatile long writtenAt;
        private volatile boolean rejected;
        Publisher(Path target) {
            this.target = target;
            worker = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r,"coop-browser-status-writer"); thread.setDaemon(true); return thread;
            });
            worker.scheduleWithFixedDelay(this::flush,0,1,TimeUnit.SECONDS);
        }
        void offer(String status,String role,int players,long capturedAt) {
            if (!rejected) latest.set(new Snapshot(status,role,players,capturedAt));
        }
        private void flush() {
            Snapshot snapshot = latest.getAndSet(null);
            if (snapshot == null || rejected) return;
            Path temporary = null;
            try {
                Path parent = validateTarget(target);
                ProcessHandle current = ProcessHandle.current();
                Instant start = current.info().startInstant().orElseThrow(() -> new IOException("missing JVM start instant"));
                String json = "{\"apiVersion\":1,\"pid\":" + current.pid()
                        + ",\"startedAt\":\"" + start + "\",\"updatedAt\":" + snapshot.capturedAt()
                        + ",\"connectionStatus\":\"" + snapshot.connectionStatus()
                        + "\",\"role\":\"" + snapshot.role() + "\",\"players\":"
                        + (snapshot.players() < 0 ? "null" : snapshot.players()) + "}\n";
                temporary = Files.createTempFile(parent,"coop_browser_status-",".tmp");
                try { Files.setPosixFilePermissions(temporary,PosixFilePermissions.fromString("rw-------")); }
                catch (UnsupportedOperationException ignored) { /* Windows uses directory ACLs. */ }
                Files.writeString(temporary,json,StandardCharsets.UTF_8);
                validateTarget(target); // Recheck fixed destination and parents immediately before rename.
                Files.move(temporary,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                temporary = null;
                writtenAt = snapshot.capturedAt();
            } catch (IOException | RuntimeException ex) {
                // Fail closed. No unsafe fallback path, arbitrary filename, non-atomic overwrite or retry storm.
                rejected = true;
                latest.set(null);
            } finally {
                if (temporary != null) try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
            }
        }
        long writtenAt() { return writtenAt; }
        boolean rejected() { return rejected; }
        int pendingCount() { return latest.get() == null ? 0 : 1; }
        @Override public void close() { worker.shutdownNow(); latest.set(null); }
    }
    static Path validateTarget(Path requested) throws IOException {
        if (!requested.isAbsolute() || !requested.normalize().equals(requested)
                || !FILE_NAME.equals(requested.getFileName().toString())) throw new IOException("invalid status filename");
        Path common = requested.getParent();
        Path saves = common == null ? null : common.getParent();
        Path root = saves == null ? null : saves.getParent();
        if (root == null || !"common".equals(common.getFileName().toString())
                || !"saves".equals(saves.getFileName().toString())
                || !root.toRealPath().equals(root)) throw new IOException("invalid status directory");
        Path cursor = root;
        for (Path part : root.relativize(requested)) {
            cursor = cursor.resolve(part);
            if (Files.isSymbolicLink(cursor)) throw new IOException("symlinked status path");
            if (Files.exists(cursor,LinkOption.NOFOLLOW_LINKS)) {
                BasicFileAttributes attrs = Files.readAttributes(cursor,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                if (cursor.equals(requested) ? !attrs.isRegularFile() : !attrs.isDirectory()) throw new IOException("invalid status path type");
            }
        }
        if (!Files.isDirectory(common,LinkOption.NOFOLLOW_LINKS)) throw new IOException("status directory not prepared by launcher");
        Path core = root.resolve("starfarer_obf.jar");
        if (!Files.isRegularFile(core,LinkOption.NOFOLLOW_LINKS)) core = root.resolve("starsector-core/starfarer_obf.jar");
        if (!Files.isRegularFile(core,LinkOption.NOFOLLOW_LINKS)) core = root.resolve("Contents/Resources/Java/starfarer_obf.jar");
        Path corePart = root;
        for (Path part : root.relativize(core)) {
            corePart = corePart.resolve(part);
            if (Files.isSymbolicLink(corePart)) throw new IOException("symlinked engine marker");
        }
        if (!Files.isRegularFile(core,LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(core) || !core.toRealPath().startsWith(root)) throw new IOException("not a game data root");
        return common;
    }
    private CoopBrowserStatusFile() {}
}
