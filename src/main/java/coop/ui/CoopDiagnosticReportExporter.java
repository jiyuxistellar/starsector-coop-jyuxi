package coop.ui;

import coop.ui.CoopSessionIntelFeed.BridgeEvent;
import coop.diagnostics.CoopReportNames;
import coop.ui.CoopSessionIntelModel.Event;
import coop.ui.CoopSessionIntelModel.HistoryPoint;
import coop.ui.CoopSessionIntelModel.LinkSample;
import coop.ui.CoopSessionIntelModel.Reachability;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Creates a one-click, self-contained support archive. IP addresses and source log text are kept verbatim. */
public final class CoopDiagnosticReportExporter {
    public static final int MAX_LOG_FILES = 4;
    public static final int MAX_LOG_BYTES = 2 * 1024 * 1024;
    /** Bound the candidate list while still allowing fallback when one of the first logs disappears. */
    static final int MAX_DISCOVERED_LOG_CANDIDATES = 64;
    private static final DateTimeFormatter DISPLAY_TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME
            .withZone(ZoneId.systemDefault());

    private CoopDiagnosticReportExporter() { }

    public record ExportResult(Path archive, int includedLogFiles, long bytesWritten) { }

    private record LogAttachment(Path source, String entryName, byte[] bytes, coop.util.CoopPerformanceHistory.Slice slice) { }

    /** Export the currently published session snapshot, bridge event ring and discoverable game logs. */
    public static ExportResult exportCurrent() throws IOException {
        return exportCurrent(defaultOutputDirectory());
    }

    /** Explicit output boundary for controlled callers; feed, log collection and ZIP handling stay real. */
    static ExportResult exportCurrent(Path outputDirectory) throws IOException {
        CoopSessionIntelFeed feed = CoopSessionIntelFeed.active();
        CoopSessionIntelModel model = feed == null ? CoopSessionIntelModel.empty() : feed.snapshot();
        List<BridgeEvent> events = feed == null ? List.of() : feed.bridgeEvents(CoopSessionIntelFeed.MAX_BRIDGE_EVENTS);
        Map<String, String> properties = safeRuntimeProperties();
        return export(outputDirectory, model, events, discoverGameLogs(), properties,
                Instant.now(), currentVersion());
    }

    static Path defaultOutputDirectory() throws IOException {
        return coop.diagnostics.CoopDesktopDirectory.directory();
    }

    /** Package-private pure seam used to verify report creation without a running game. */
    static ExportResult export(Path outputDirectory, CoopSessionIntelModel model,
                               List<BridgeEvent> bridgeEvents, List<Path> logFiles,
                               Map<String, String> properties, Instant generatedAt,
                               String version) throws IOException {
        Objects.requireNonNull(outputDirectory, "outputDirectory");
        Objects.requireNonNull(generatedAt, "generatedAt");
        Files.createDirectories(outputDirectory);

        CoopSessionIntelModel snapshot = model == null ? CoopSessionIntelModel.empty() : model;

        List<Path> candidates = logFiles == null ? List.of() : logFiles;
        List<LogAttachment> attachments = new ArrayList<>();
        int skippedCandidates = 0,ordinaryLogs=0,historyLogs=0;
        for (Path source : candidates) {
            boolean history=source!=null&&isPerformanceHistory(source);
            if(history?historyLogs>=2:ordinaryLogs>=MAX_LOG_FILES)continue;
            if (source == null) {
                skippedCandidates++;
                continue;
            }
            try {
                if (!Files.isRegularFile(source,java.nio.file.LinkOption.NOFOLLOW_LINKS) || !Files.isReadable(source)) {
                    skippedCandidates++;
                    continue;
                }
                var slice=coop.util.CoopPerformanceHistory.readTail(source,MAX_LOG_BYTES);
                byte[] bytes=slice.bytes();
                if(slice.truncated())bytes=("[前文已截断；原文件字节范围 "+slice.startByte()+".."+slice.endByte()+" / "+slice.originalBytes()+"]\n"+new String(bytes,StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
                String fileName = source.getFileName() == null ? "game.log" : source.getFileName().toString();
                String entryName = String.format(Locale.ROOT, "logs/%02d-%s", attachments.size() + 1,
                        safeZipName(fileName));
                attachments.add(new LogAttachment(source, entryName, bytes,slice));if(history)historyLogs++;else ordinaryLogs++;
            } catch (IOException | SecurityException ex) {
                // A log can rotate, be locked, or disappear between discovery and reading. The report remains useful.
                skippedCandidates++;
            }
        }

        int deferredCandidates = Math.max(0, candidates.size() - attachments.size() - skippedCandidates);
        List<Path> includedLogPaths = attachments.stream().map(LogAttachment::source).toList();
        byte[] report = renderReport(model == null ? CoopSessionIntelModel.empty() : model,
                bridgeEvents == null ? List.of() : bridgeEvents,
                properties == null ? Map.of() : properties,
                generatedAt, version == null || version.isBlank() ? "未知" : version,
                includedLogPaths);
        int logsIncluded = attachments.size();
        Path archive;
        java.io.OutputStream archiveOutput;
        while (true) {
            archive = outputDirectory.resolve(CoopReportNames.filename(snapshot.localRole().name(),
                    version, generatedAt, ZoneId.systemDefault(),
                    UUID.randomUUID().toString().replace("-", "").substring(0, 12)));
            try {
                archiveOutput = Files.newOutputStream(archive,
                        StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                break;
            } catch (FileAlreadyExistsException collision) {
                // A report is never overwritten, even for concurrent exports at the same instant.
            }
        }
        try (ZipOutputStream zip = new ZipOutputStream(archiveOutput, StandardCharsets.UTF_8)) {
            put(zip, "diagnostic-report.txt", report);
            put(zip, "README-分享前请检查.txt", ("Starsector Coop 诊断报告\n\n"
                    + "报告保留测试所需的完整网络地址，不会默认隐藏 IP。压缩包可能包含本机/对端 IP、端口、"
                    + "操作系统与游戏路径、游戏日志和异常堆栈。请只通过私下渠道发送给协助排查的人；公开发布前请自行检查。\n"
                    + "本报告仅复制日志尾部，单个日志最大 " + MAX_LOG_BYTES + " 字节，最多包含 " + MAX_LOG_FILES + " 个普通日志及两个独立性能日志。\n")
                    .getBytes(StandardCharsets.UTF_8));

            var ranges=new java.util.ArrayList<String>();
            for (LogAttachment attachment : attachments) {
                put(zip, attachment.entryName(), attachment.bytes());
                ranges.add(coop.util.CoopPerformanceHistory.rangeJson(attachment.entryName(),attachment.slice()));
            }
            put(zip,"logs/export-ranges.json",("{\"byteRangesBeforeRedaction\":true,\"files\":["+String.join(",",ranges)+"]}").getBytes(StandardCharsets.UTF_8));
            String readme;
            if (logsIncluded == 0) {
                readme = candidates.isEmpty()
                        ? "扫描常见位置后，没有找到游戏/崩溃日志。主诊断文本仍已导出。\n"
                        : "没有成功读取任何候选日志。主诊断文本仍已导出；候选日志可能已轮转、被锁定或无读取权限。\n";
            } else {
                readme = "已成功纳入 " + logsIncluded + " 个日志文件的尾部。原始日志内容未做 IP 脱敏。"
                        + (skippedCandidates > 0 ? "另有 " + skippedCandidates + " 个候选日志未能读取。" : "")
                        + (deferredCandidates > 0 ? "另有 " + deferredCandidates + " 个候选日志因达到数量上限未纳入。" : "") + "\n";
            }
            put(zip, "logs/读取说明.txt", readme.getBytes(StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException ex) {
            try { Files.deleteIfExists(archive); } catch (IOException ignored) { }
            if (ex instanceof IOException io) {
                throw io;
            }
            throw ex;
        }
        return new ExportResult(archive, logsIncluded, Files.size(archive));
    }

    /** Locate common Starsector log locations without walking the whole game or user directory. */
    static List<Path> discoverGameLogs() {
        Path cwd = Paths.get(System.getProperty("user.dir", ".")).toAbsolutePath().normalize();
        List<Path> directories = new ArrayList<>();
        Path gameLogs = gameLogDirectory(cwd);
        addDirectory(directories, gameLogs);
        addDirectory(directories, cwd);
        addDirectory(directories, cwd.resolve("logs"));
        addDirectory(directories, cwd.resolve("starsector-core"));
        addDirectory(directories, cwd.resolve("starsector-core/logs"));
        if (cwd.getParent() != null) {
            addDirectory(directories, cwd.getParent());
            addDirectory(directories, cwd.getParent().resolve("starsector-core"));
            addDirectory(directories, cwd.getParent().resolve("logs"));
        }
        List<Path> found = new ArrayList<>();
        for (Path dir : directories) {
            try (var files = Files.list(dir)) {
                files.filter(p->Files.isRegularFile(p,java.nio.file.LinkOption.NOFOLLOW_LINKS))
                        .filter(CoopDiagnosticReportExporter::isDiagnosticLog)
                        .forEach(found::add);
            } catch (IOException | RuntimeException ignored) {
                // Optional search location.
            }
        }
        found.sort(Comparator
                .comparingInt((Path p) -> {
                    String name = p.getFileName().toString();
                    if (p.getParent().equals(gameLogs) && (name.equals("starsector.log") || name.equals("starsector.log.1")))
                        return name.equals("starsector.log") ? -4 : -3;
                    return logPriority(name);
                })
                .thenComparing((Path p) -> p.toFile().lastModified(), Comparator.reverseOrder()));
        List<Path> unique = new ArrayList<>();
        for (Path path : found) {
            try {
                coop.util.CoopPerformanceHistory.rejectLinks(path);Path real = path.toAbsolutePath().normalize();
                if (!unique.contains(real)) unique.add(real);
            } catch (IOException ignored) {
                if (!unique.contains(path.toAbsolutePath().normalize())) unique.add(path.toAbsolutePath().normalize());
            }
            // Keep a small fallback pool: the best-ranked file may rotate or be unreadable by the time we copy it.
            if (unique.size() >= MAX_DISCOVERED_LOG_CANDIDATES) break;
        }
        return List.copyOf(unique);
    }

    private static Path gameLogDirectory(Path cwd) {
        boolean macLayout = cwd.endsWith(Paths.get("Contents", "Resources", "Java"));
        Path install = cwd;
        if (macLayout) install = cwd.getParent().getParent().getParent();
        else if (cwd.endsWith("starsector-core")) install = cwd.getParent();
        try {
            String setting = System.getProperty("com.fs.starfarer.settings.paths.logs", "");
            Path candidate = setting.isBlank() ? (macLayout ? install.resolve("logs") : cwd)
                    : cwd.resolve(setting).normalize();
            return candidate.startsWith(install) ? candidate : null;
        } catch (java.nio.file.InvalidPathException | SecurityException unavailable) {
            return null;
        }
    }

    private static boolean isDiagnosticLog(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return isPerformanceHistory(path) || name.equals("starsector.log") || name.equals("starsector.log.1") || name.matches("starsector.*\\.log")
                || name.matches("hs_err_pid\\d+\\.log");
    }

    private static boolean isPerformanceHistory(Path path){String n=path.getFileName().toString();return n.equals(coop.util.CoopPerformanceHistory.CURRENT)||n.equals(coop.util.CoopPerformanceHistory.PREVIOUS);}
    private static int logPriority(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if(lower.equals(coop.util.CoopPerformanceHistory.CURRENT))return -2;if(lower.equals(coop.util.CoopPerformanceHistory.PREVIOUS))return -1;
        if (lower.equals("starsector.log")) return 0;
        if (lower.startsWith("hs_err_pid")) return 1;
        return 2;
    }

    private static void addDirectory(List<Path> dirs, Path path) {
        try{if(path!=null)coop.util.CoopPerformanceHistory.rejectLinks(path);}catch(IOException unsafe){return;}
        if (path != null && Files.isDirectory(path,java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            Path normalized = path.toAbsolutePath().normalize();
            if (!dirs.contains(normalized)) dirs.add(normalized);
        }
    }

    private static byte[] renderReport(CoopSessionIntelModel model, List<BridgeEvent> bridgeEvents,
                                       Map<String, String> properties, Instant generatedAt,
                                       String version, List<Path> logFiles) {
        StringBuilder out = new StringBuilder(16_384);
        out.append("Starsector Coop 诊断报告\n")
                .append("生成时间：").append(DISPLAY_TIME.format(generatedAt)).append('\n')
                .append("模组版本：").append(version).append('\n')
                .append("生成器：CoopDiagnosticReportExporter\n\n")
                .append("=== 运行环境 ===\n");
        appendProperty(out, properties, "java.version", "Java 版本");
        appendProperty(out, properties, "java.vendor", "Java 供应商");
        appendProperty(out, properties, "os.name", "操作系统");
        appendProperty(out, properties, "os.version", "操作系统版本");
        appendProperty(out, properties, "os.arch", "系统架构");
        appendProperty(out, properties, "file.encoding", "默认编码");
        appendProperty(out, properties, "user.dir", "游戏工作目录");
        appendProperty(out, properties, "java.home", "Java 目录");
        appendProperty(out, properties, "coop.connectHost", "启动参数 coop.connectHost（如果由 -D 设置）");
        appendProperty(out, properties, "coop.connectPort", "启动参数 coop.connectPort（如果由 -D 设置）");
        appendProperty(out, properties, "coop.hostPort", "启动参数 coop.hostPort（如果由 -D 设置）");
        out.append("注意：不会收集 coop.password、环境变量或其他未知 JVM 属性。\n\n");

        out.append("=== 联机会话 ===\n")
                .append("本机角色：").append(model.localRole()).append('\n')
                .append("角色来源：当前游戏会话快照（无会话时标记未知）\n")
                .append("会话状态：").append(emptyAsUnknown(model.sessionState())).append('\n')
                .append("伙伴名称：").append(emptyAsUnknown(model.partnerName())).append('\n')
                .append("对端状态上报距今：").append(model.peerLinkAgeMillis() == null
                        ? "未知" : model.peerLinkAgeMillis() + " ms").append('\n');
        appendLink(out, "本机链路", model.localLink());
        appendLink(out, "对端链路", model.peerLink());
        Reachability reach = model.reachability();
        if (reach == null) {
            out.append("网络可达性：无（通常为客机或端口映射结果尚未产生）\n");
        } else {
            out.append("网络可达性等级：").append(reach.tierText()).append('\n')
                    .append("外部连接地址：").append(emptyAsUnknown(reach.externalEndpoint())).append('\n')
                    .append("运营商级 NAT：").append(reach.cgnatVerdict()).append('\n');
        }
        out.append("\n=== 链路历史（从早到晚） ===\n");
        if (model.history().isEmpty()) out.append("无历史采样。\n");
        for (int i = 0; i < model.history().size(); i++) {
            HistoryPoint point = model.history().get(i);
            out.append(String.format(Locale.ROOT, "%02d  RTT=%s ms  丢包=%s%%\n", i + 1,
                    point.rttMillis() == null ? "未知" : point.rttMillis(),
                    point.lossPercent() < 0 ? "未知" : point.lossPercent()));
        }
        out.append("\n=== 最近 UI 事件 ===\n");
        if (model.events().isEmpty()) out.append("无事件。\n");
        for (Event event : model.events()) {
            out.append('[').append(event.ageText()).append("] ").append(event.line()).append('\n');
        }
        out.append("\n=== 近期事件原始记录（最多 ").append(CoopSessionIntelFeed.MAX_BRIDGE_EVENTS)
                .append(" 条） ===\n");
        if (bridgeEvents.isEmpty()) out.append("无桥接事件记录。\n");
        for (BridgeEvent event : bridgeEvents) {
            out.append('[').append(DISPLAY_TIME.format(Instant.ofEpochMilli(event.atMillis()))).append("] ")
                    .append("kind=").append(emptyAsUnknown(event.kind()))
                    .append(" color=").append(emptyAsUnknown(event.color()))
                    .append(" text=").append(event.text()).append('\n');
        }
        out.append("\n=== 已成功纳入报告的日志清单 ===\n");
        if (logFiles.isEmpty()) out.append("没有成功纳入任何游戏或崩溃日志；详见 logs/读取说明.txt。\n");
        for (Path file : logFiles) {
            if (file != null) out.append(file.getFileName()).append(" (已包含日志尾部，最多 ")
                    .append(MAX_LOG_BYTES).append(" 字节)\n");
        }
        out.append("\n=== 分享提醒 ===\n")
                .append("此报告为测试用途，保留完整 IP/IPv6 地址、端口和未经脱敏的游戏日志。请勿直接公开上传。\n");
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void appendLink(StringBuilder out, String label, LinkSample link) {
        if (link == null) {
            out.append(label).append("：无测量数据\n");
            return;
        }
        out.append(label).append(" RTT：").append(value(link.rttMillis())).append(" ms\n")
                .append(label).append(" P95 RTT：").append(value(link.p95RttMillis())).append(" ms\n")
                .append(label).append(" 丢包：").append(link.lossPercent() < 0 ? "未知" : link.lossPercent() + "%").append('\n')
                .append(label).append(" UDP 入站：").append(link.udpInboundOk()).append('\n')
                .append(label).append(" 传输：").append(emptyAsUnknown(link.transport())).append('\n')
                .append(label).append(" 状态流频率：").append(link.cadenceHz()).append(" Hz\n")
                .append(label).append(" TCP 静默：").append(link.tcpSilenceMillis()).append(" ms\n");
    }

    private static String value(Integer value) { return value == null || value < 0 ? "未知" : value.toString(); }
    private static String emptyAsUnknown(String value) { return value == null || value.isBlank() ? "未知" : value; }
    private static void appendProperty(StringBuilder out, Map<String, String> properties, String key, String label) {
        out.append(label).append("：").append(emptyAsUnknown(properties.get(key))).append('\n');
    }

    private static Map<String, String> safeRuntimeProperties() {
        Properties system = System.getProperties();
        Map<String, String> result = new LinkedHashMap<>();
        for (String key : List.of("java.version", "java.vendor", "os.name", "os.version", "os.arch",
                "file.encoding", "user.dir", "java.home", "coop.connectHost", "coop.connectPort", "coop.hostPort")) {
            try {
                String value = system.getProperty(key);
                if (value != null) result.put(key, value);
            } catch (SecurityException ignored) { }
        }
        return result;
    }

    private static String currentVersion() {
        Package p = CoopDiagnosticReportExporter.class.getPackage();
        String version = p == null ? null : p.getImplementationVersion();
        return version == null || version.isBlank() ? coop.build.CoopBuildInfo.VERSION : version;
    }

    private static byte[] readTail(Path source, int maxBytes) throws IOException {
        long size = Files.size(source);
        if (size <= maxBytes) return Files.readAllBytes(source);
        try (FileChannel channel = FileChannel.open(source, StandardOpenOption.READ)) {
            channel.position(size - maxBytes);
            ByteBuffer buffer = ByteBuffer.allocate(maxBytes);
            while (buffer.hasRemaining() && channel.read(buffer) > 0) { }
            String tail = StandardCharsets.UTF_8.decode(ByteBuffer.wrap(buffer.array(), 0, buffer.position())).toString();
            int firstNewline = tail.indexOf('\n');
            if (firstNewline >= 0) tail = "[前文已截断：只保留该日志最后 " + maxBytes + " 字节]\n" + tail.substring(firstNewline + 1);
            return tail.getBytes(StandardCharsets.UTF_8);
        }
    }

    private static String safeZipName(String value) {
        return value.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static void put(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            in.transferTo(zip);
        }
        zip.closeEntry();
    }
}
