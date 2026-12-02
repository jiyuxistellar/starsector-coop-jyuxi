package coop.diagnostics;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.Objects;

/** A previously created report and its canonical parent/file identity, never an arbitrary browser path. */
public record CoopSavedReport(Path path, Path directory, Object directoryKey, Object fileKey,
                              long size, FileTime modified) {
    public static CoopSavedReport capture(Path file) throws IOException {
        Path path = file.toAbsolutePath().normalize();
        Path parent = path.getParent().toRealPath();
        if (!parent.equals(path.getParent()) || Files.isSymbolicLink(path)) throw new IOException("报告路径已重定向");
        var directory = Files.readAttributes(parent, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        var report = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!directory.isDirectory() || !report.isRegularFile()) throw new IOException("报告不是普通文件");
        return new CoopSavedReport(path,parent,directory.fileKey(),report.fileKey(),report.size(),report.lastModifiedTime());
    }
    public Path validatedPath() throws IOException {
        if (!directory.toRealPath().equals(directory) || Files.isSymbolicLink(path)) throw new IOException("报告目录或文件已被替换");
        var parent = Files.readAttributes(directory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        var file = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!parent.isDirectory() || !file.isRegularFile()
                || directoryKey != null && !Objects.equals(directoryKey,parent.fileKey())
                || fileKey != null && !Objects.equals(fileKey,file.fileKey())
                || file.size()!=size || !file.lastModifiedTime().equals(modified))
            throw new IOException("报告已变化，请重新导出；原桌面文件不会被覆盖");
        return path;
    }
}
