package coop.launcher;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.Set;
import org.json.JSONObject;

/** Bounded evidence from the game invocation whose process handle actually exited. */
final class BrowserGameExit {
    private static final int LIMIT = 128 * 1024;
    private final Path output;
    private final long offset;
    private final Object fileKey;
    private BrowserLinuxMemory memory;

    private BrowserGameExit(Path output, long offset, Object fileKey) {
        this.output = output;
        this.offset = offset;
        this.fileKey = fileKey;
    }

    static BrowserGameExit beforeStart(Path output) {
        try {
            var a = Files.readAttributes(output, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (a.isRegularFile()) return new BrowserGameExit(output,a.size(),a.fileKey());
        } catch (java.nio.file.NoSuchFileException missing) {
            return new BrowserGameExit(output,0,null);
        } catch (IOException ignored) { }
        return new BrowserGameExit(output,-1,null);
    }

    void watch(Process process, String platform) {
        if ("linux".equals(platform)) {
            memory = new BrowserLinuxMemory();
            memory.watch(process);
        }
    }

    JSONObject evidence(Path root, Path core, String platform, String started, long pid, int code) throws Exception {
        JSONObject result = new JSONObject();
        // Unix convention only. A process can explicitly exit with precisely the same code.
        if (!"windows".equals(platform) && code >= 129 && code <= 192)
            result.put("posixSignalCandidate",code - 128);
        if (code == 0) return result;
        if (memory != null && "linux".equals(platform) && code == 137) {
            JSONObject observation = memory.onExit();
            if (observation != null) result.put("linuxMemory", observation);
        }
        Path fatalLog = core.resolve("hs_err_pid" + pid + ".log");
        try {
            BrowserGameManager.rejectLinks(root, fatalLog);
            var a = Files.readAttributes(fatalLog, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (a.isRegularFile() && !started.isEmpty() && !a.lastModifiedTime().toInstant().isBefore(Instant.parse(started)))
                result.put("fatalJvmLogForPid",fatalLog.getFileName().toString());
        } catch (IOException ignored) { }
        try {
            BrowserGameManager.rejectLinks(root, output);
            var a = Files.readAttributes(output, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (offset < 0 || !a.isRegularFile() || a.size() <= offset ||
                    (fileKey != null && !fileKey.equals(a.fileKey()))) return result;
            try (SeekableByteChannel stream = Files.newByteChannel(output, Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
                long end = Math.min(a.size(), stream.size());
                long start = Math.max(offset, end - LIMIT);
                if (end <= start) return result;
                stream.position(start);
                ByteBuffer text = ByteBuffer.allocate((int) (end - start));
                while (text.hasRemaining() && stream.read(text) > 0) { }
                text.flip();
                if (StandardCharsets.UTF_8.decode(text).toString().contains("java.lang.OutOfMemoryError"))
                    result.put("oomMarkerInLaunchOutput",true);
            }
        } catch (IOException ignored) { }
        return result;
    }
}
