package coop.util;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Clock;
import java.util.List;
import java.util.Objects;

/** Compact diagnostic history. The diagnostics worker alone writes; exporters take bounded snapshots. */
public final class CoopPerformanceHistory implements AutoCloseable {
    public static final String CURRENT = "coop-performance.log", PREVIOUS = "coop-performance.log.1";
    public static final int MAX_BYTES = 2 * 1024 * 1024;
    private final Path directory;
    private final int limit;
    private final String session;
    private final Clock clock;
    private boolean opened, closed;

    public CoopPerformanceHistory(Path directory, String session) {
        this(directory, MAX_BYTES, session, Clock.systemUTC());
    }
    CoopPerformanceHistory(Path directory, int limit, String session, Clock clock) {
        this.directory = Objects.requireNonNull(directory).toAbsolutePath().normalize();
        if (limit < 256 || limit > MAX_BYTES) throw new IllegalArgumentException("history bound");
        this.limit = limit;
        this.session = Objects.requireNonNull(session).replaceAll("[^A-Za-z0-9_.-]", "_");
        if (this.session.length() > 128) throw new IllegalArgumentException("session bound");
        this.clock = Objects.requireNonNull(clock);
    }
    /** Called only by the existing background reporter. No persistent file handle survives a batch. */
    synchronized void append(String environment, List<String> rows) throws IOException {
        if (closed || rows.isEmpty()) return;
        rejectLinks(directory);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException("history directory unavailable");
        Path current = directory.resolve(CURRENT), previous = directory.resolve(PREVIOUS);
        rejectLinks(current); rejectLinks(previous);
        for(Path file:List.of(current,previous))if(Files.exists(file,LinkOption.NOFOLLOW_LINKS)
                &&(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.size(file)>limit))throw new IOException("existing history outside bound");
        if(environment.length()>16_384||environment.indexOf('\n')>=0||environment.indexOf('\r')>=0)throw new IOException("history environment bound");
        String utc = clock.instant().toString();
        String header = utc + " SESSION=" + session + " format=1 core=" + coop.build.CoopBuildInfo.VERSION + "\n"
                + utc + " " + environment + "\n";
        StringBuilder body = new StringBuilder();
        for (String row : rows) {
            if (row.length() > 16_384 || row.indexOf('\n') >= 0 || row.indexOf('\r') >= 0)
                throw new IOException("history row bound");
            body.append(utc).append(' ').append(row).append('\n');
        }
        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
        byte[] prefix = header.getBytes(StandardCharsets.UTF_8);
        if (payload.length + prefix.length > limit) throw new IOException("history batch bound");
        long size = Files.exists(current, LinkOption.NOFOLLOW_LINKS) ? Files.size(current) : 0;
        boolean writeHeader = !opened || size == 0;
        if (size + payload.length + (writeHeader ? prefix.length : 0) > limit) {
            Files.move(current, previous, StandardCopyOption.REPLACE_EXISTING);
            writeHeader = true;
        }
        try (FileChannel out = FileChannel.open(current, StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, StandardOpenOption.APPEND, LinkOption.NOFOLLOW_LINKS)) {
            if (writeHeader) write(out, prefix);
            write(out, payload);
        }
        opened = true;
    }
    private static void write(FileChannel channel, byte[] bytes) throws IOException {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        while (buffer.hasRemaining()) channel.write(buffer);
    }
    /** Reject links at every existing path component, including the leaf. */
    public static void rejectLinks(Path path) throws IOException {
        Path absolute = path.toAbsolutePath().normalize(), cursor = absolute.getRoot();
        for (Path part : absolute) {
            cursor = cursor.resolve(part);
            if (Files.isSymbolicLink(cursor)) throw new IOException("symbolic log path rejected");
        }
    }
    public record Slice(byte[] bytes, long originalBytes, long startByte, long endByte, boolean truncated) { }
    /** Byte range refers to the original file before any exporter redaction/UTF-8 replacement. */
    public static Slice readTail(Path source, int maxBytes) throws IOException {
        if (maxBytes < 1 || maxBytes > MAX_BYTES) throw new IllegalArgumentException("snapshot bound");
        rejectLinks(source);
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) throw new IOException("not a regular log");
        try (FileChannel channel = FileChannel.open(source, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long size = channel.size(), start = Math.max(0, size - maxBytes);
            ByteBuffer buffer = ByteBuffer.allocate((int)Math.min(size, maxBytes));
            channel.position(start);
            while (buffer.hasRemaining() && channel.read(buffer) > 0) { }
            byte[] bytes = java.util.Arrays.copyOf(buffer.array(), buffer.position());
            return new Slice(bytes, size, start, start + bytes.length, start > 0);
        }
    }
    public static String rangeJson(String entry,Slice slice){
        String safe=entry.replace("\\","\\\\").replace("\"","\\\"").replace("\n","\\n").replace("\r","\\r");
        return "{\"entry\":\""+safe+"\",\"size\":"+slice.originalBytes()+",\"startByte\":"+slice.startByte()+",\"endByte\":"+slice.endByte()+",\"truncated\":"+slice.truncated()+"}";
    }
    @Override public synchronized void close() { closed = true; }
}
