package coop.presence;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Clock;
import java.util.List;
import java.util.Objects;

/** Fixed-name diagnostic output in the trusted forks loader, like browser status IPC.
 * Scripts supply bounded summary text, never a path, filename, file reader or reflection target.
 * The existing diagnostics daemon alone appends; this class creates no worker or global writer.
 */
public final class CoopDiagnosticHistoryFile implements AutoCloseable {
    private static final String CURRENT="coop-performance.log", PREVIOUS="coop-performance.log.1";
    private static final int MAX_BYTES=2*1024*1024;
    private static final Path PROCESS_CORE=Path.of(System.getProperty("user.dir", ".")).toAbsolutePath().normalize();
    private static final String STATUS_FILE=System.getProperty(CoopBrowserStatusFile.PROPERTY, "");
    private final Path directory;
    private final String session;
    private final Clock clock;
    private final int limit;
    private boolean opened,closed;

    public CoopDiagnosticHistoryFile(String session) throws IOException {
        this(validateProcessCore(),session,Clock.systemUTC(),MAX_BYTES);
    }
    // Controlled filesystem seam, unavailable to scripts in a different classloader/package.
    CoopDiagnosticHistoryFile(Path directory,String session,Clock clock,int limit) throws IOException {
        this.directory=Objects.requireNonNull(directory).toAbsolutePath().normalize();
        validateCore(this.directory);
        this.session=Objects.requireNonNull(session);
        if(!session.matches("[A-Za-z0-9_.-]{1,128}"))throw new IllegalArgumentException("history session bound");
        if(limit<256||limit>MAX_BYTES)throw new IllegalArgumentException("history file bound");
        this.clock=Objects.requireNonNull(clock);this.limit=limit;
    }
    private static Path validateProcessCore() throws IOException {
        validateCore(PROCESS_CORE);
        if(!STATUS_FILE.isEmpty()) {
            Path common=CoopBrowserStatusFile.validateTarget(Path.of(STATUS_FILE));
            Path root=common.getParent().getParent();
            if(!List.of(root,root.resolve("starsector-core"),root.resolve("Contents/Resources/Java")).contains(PROCESS_CORE))
                throw new IOException("diagnostic core differs from launcher game");
        }
        return PROCESS_CORE;
    }
    private static void validateCore(Path core) throws IOException {
        rejectLinks(core);
        if(!Files.isDirectory(core,LinkOption.NOFOLLOW_LINKS)||!core.toRealPath().equals(core))
            throw new IOException("diagnostic core unavailable");
        for(String name:List.of("starfarer_obf.jar","starfarer.api.jar")) {
            Path marker=core.resolve(name);rejectLinks(marker);
            if(!Files.isRegularFile(marker,LinkOption.NOFOLLOW_LINKS))throw new IOException("not a game core");
        }
    }
    private static void rejectLinks(Path path) throws IOException {
        Path cursor=path.toAbsolutePath().normalize().getRoot();
        for(Path part:path.toAbsolutePath().normalize()) {
            cursor=cursor.resolve(part);
            if(Files.isSymbolicLink(cursor))throw new IOException("symbolic diagnostic path rejected");
        }
    }
    public synchronized void append(String environment,List<String> rows) throws IOException {
        if(closed||rows.isEmpty())return;
        if(rows.size()>64)throw new IOException("diagnostic row count bound");
        validateCore(directory);
        Path current=directory.resolve(CURRENT),previous=directory.resolve(PREVIOUS);
        for(Path file:List.of(current,previous)) {
            rejectLinks(file);
            if(Files.exists(file,LinkOption.NOFOLLOW_LINKS)
                    &&(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.size(file)>limit))
                throw new IOException("existing diagnostic file outside bound");
        }
        checkRow(environment);
        String utc=clock.instant().toString();
        byte[] header=(utc+" SESSION="+session+" format=1 core="+coop.build.CoopForksBuildInfo.version()+"\n"
                +utc+" "+environment+"\n").getBytes(StandardCharsets.UTF_8);
        StringBuilder body=new StringBuilder();
        for(String row:rows){checkRow(row);body.append(utc).append(' ').append(row).append('\n');}
        byte[] payload=body.toString().getBytes(StandardCharsets.UTF_8);
        if(payload.length+header.length>limit)throw new IOException("diagnostic batch bound");
        long size=Files.exists(current,LinkOption.NOFOLLOW_LINKS)?Files.size(current):0;
        boolean prefix=!opened||size==0;
        if(size+payload.length+(prefix?header.length:0)>limit) {
            Files.move(current,previous,StandardCopyOption.REPLACE_EXISTING);prefix=true;
        }
        try(FileChannel out=FileChannel.open(current,StandardOpenOption.CREATE,StandardOpenOption.WRITE,
                StandardOpenOption.APPEND,LinkOption.NOFOLLOW_LINKS)) {
            if(prefix)write(out,header);write(out,payload);
        }
        opened=true;
    }
    private static void checkRow(String row) throws IOException {
        if(row==null||row.length()>16_384||!row.startsWith("Coop perf ")||row.indexOf('\n')>=0||row.indexOf('\r')>=0)
            throw new IOException("diagnostic summary bound");
    }
    private static void write(FileChannel out,byte[] bytes) throws IOException {
        ByteBuffer buffer=ByteBuffer.wrap(bytes);while(buffer.hasRemaining())out.write(buffer);
    }
    @Override public synchronized void close(){closed=true;}
}
