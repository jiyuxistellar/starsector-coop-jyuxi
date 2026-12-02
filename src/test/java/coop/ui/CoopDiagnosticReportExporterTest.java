package coop.ui;

import coop.net.CoopConnectionRole;
import coop.ui.CoopSessionIntelFeed.BridgeEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class CoopDiagnosticReportExporterTest {
    @TempDir Path temp;

    @Test
    void exportsUsefulSessionStateBridgeEventsAndUnredactedGameLog() throws Exception {
        Path log = temp.resolve("starsector.log");
        Files.writeString(log,
                "TCP peer 198.51.100.42:7777 refused; IPv6=2001:db8::7\n", StandardCharsets.UTF_8);
        CoopSessionIntelModel model = new CoopSessionIntelModel(
                CoopConnectionRole.GUEST, "联机中", "TestHost",
                new CoopSessionIntelModel.LinkSample(45, 80, 2, true, "UDP", 12, 10),
                new CoopSessionIntelModel.LinkSample(55, 90, 4, false, "TCP_FALLBACK", 33, 5),
                1_250L,
                List.of(new CoopSessionIntelModel.HistoryPoint(42, 1),
                        new CoopSessionIntelModel.HistoryPoint(45, 2)),
                new CoopSessionIntelModel.Reachability("3 - 已映射", "198.51.100.42:7777", "否"),
                List.of(new CoopSessionIntelModel.Event("2 秒前", "UDP 受阻，切换到 TCP")));
        List<BridgeEvent> bridge = List.of(new BridgeEvent(1_700_000_000_000L,
                "transport", "peer=203.0.113.9:5555", "#12ABEF"));

        CoopDiagnosticReportExporter.ExportResult result = CoopDiagnosticReportExporter.export(
                temp.resolve("out"), model, bridge, List.of(log),
                Map.of("java.version", "17-test", "os.name", "TestOS",
                        "user.dir", temp.toString(), "coop.connectHost", "2001:db8::8",
                        "coop.password", "must-not-be-exported"),
                Instant.parse("2026-10-13T10:00:00Z"), "0.1.25-test");

        assertTrue(Files.isRegularFile(result.archive()));
        assertTrue(result.archive().getFileName().toString().matches("G-guest_[0-9]{8}-[0-9]{6}-[0-9]{3}_v0\\.1\\.25-test_[a-f0-9]{12}\\.zip"));
        assertEquals(1, result.includedLogFiles());
        assertTrue(result.bytesWritten() > 0);
        try (ZipFile zip = new ZipFile(result.archive().toFile(), StandardCharsets.UTF_8)) {
            String report = read(zip, "diagnostic-report.txt");
            assertTrue(report.contains("模组版本：0.1.25-test"), report);
            assertTrue(report.contains("本机角色：GUEST"), report);
            assertTrue(report.contains("198.51.100.42:7777"), report);
            assertTrue(report.contains("2001:db8::8"), report);
            assertTrue(report.contains("peer=203.0.113.9:5555"), report);
            assertTrue(report.contains("UDP 受阻，切换到 TCP"), report);
            assertFalse(report.contains("must-not-be-exported"), "password must not be collected");

            String exportedLog = read(zip, "logs/01-starsector.log");
            assertTrue(exportedLog.contains("198.51.100.42:7777"), exportedLog);
            assertTrue(exportedLog.contains("2001:db8::7"), exportedLog);
            assertTrue(read(zip, "README-分享前请检查.txt").contains("不会默认隐藏 IP"));
        }
    }

    @Test
    void reportsMissingLogsRatherThanFailingTheExport() throws Exception {
        CoopDiagnosticReportExporter.ExportResult result = CoopDiagnosticReportExporter.export(
                temp.resolve("empty-out"), CoopSessionIntelModel.empty(), List.of(), List.of(),
                Map.of(), Instant.parse("2026-10-13T10:01:00Z"), "0.1.25-test");
        try (ZipFile zip = new ZipFile(result.archive().toFile(), StandardCharsets.UTF_8)) {
            assertTrue(read(zip, "logs/读取说明.txt").contains("没有找到游戏/崩溃日志"));
            assertTrue(read(zip, "diagnostic-report.txt").contains("无历史采样"));
        }
    }

    @Test
    void reportListsOnlyLogsThatWereActuallyIncludedWhenACandidateDisappears() throws Exception {
        Path missing = temp.resolve("starsector.log");
        Path readable = temp.resolve("hs_err_pid123.log");
        Files.writeString(readable, "JVM crash log contains 203.0.113.20:7788\n", StandardCharsets.UTF_8);

        CoopDiagnosticReportExporter.ExportResult result = CoopDiagnosticReportExporter.export(
                temp.resolve("race-out"), CoopSessionIntelModel.empty(), List.of(), List.of(missing, readable),
                Map.of(), Instant.parse("2026-10-13T10:03:00Z"), "0.1.25-test");

        assertEquals(1, result.includedLogFiles());
        try (ZipFile zip = new ZipFile(result.archive().toFile(), StandardCharsets.UTF_8)) {
            String report = read(zip, "diagnostic-report.txt");
            assertTrue(report.contains("hs_err_pid123.log"), report);
            assertFalse(report.contains("starsector.log"),
                    "a candidate that vanished before reading must not be advertised as an included log");
            assertTrue(read(zip, "logs/读取说明.txt").contains("1 个"));
            assertTrue(read(zip, "logs/01-hs_err_pid123.log").contains("203.0.113.20:7788"));
        }
    }

    @Test
    void neverIncludesMoreThanFourReadableLogsAndReportsOnlyThoseFour() throws Exception {
        List<Path> candidates = new java.util.ArrayList<>();
        for (int i = 0; i < 6; i++) {
            Path log = temp.resolve("starsector-extra-" + i + ".log");
            Files.writeString(log, "test log " + i + " address=203.0.113." + (i + 1) + ":7000\n",
                    StandardCharsets.UTF_8);
            candidates.add(log);
        }

        CoopDiagnosticReportExporter.ExportResult result = CoopDiagnosticReportExporter.export(
                temp.resolve("cap-out"), CoopSessionIntelModel.empty(), List.of(), candidates,
                Map.of(), Instant.parse("2026-10-13T10:04:00Z"), "0.1.25-test");

        assertEquals(CoopDiagnosticReportExporter.MAX_LOG_FILES, result.includedLogFiles());
        try (ZipFile zip = new ZipFile(result.archive().toFile(), StandardCharsets.UTF_8)) {
            String report = read(zip, "diagnostic-report.txt");
            for (int i = 0; i < 4; i++) {
                assertTrue(zip.getEntry(String.format(java.util.Locale.ROOT, "logs/%02d-starsector-extra-%d.log", i + 1, i)) != null);
                assertTrue(report.contains("starsector-extra-" + i + ".log"), report);
            }
            assertFalse(report.contains("starsector-extra-4.log"), report);
            assertFalse(report.contains("starsector-extra-5.log"), report);
            assertTrue(read(zip, "logs/读取说明.txt").contains("另有 2 个候选日志因达到数量上限未纳入"));
        }
    }

    @Test
    void truncatesVeryLargeLogsToTheConfiguredBoundAndLabelsIt() throws Exception {
        Path log = temp.resolve("starsector.log");
        byte[] block = ("normal line 203.0.113.10:7788\n").repeat(100_000).getBytes(StandardCharsets.UTF_8);
        Files.write(log, block);
        CoopDiagnosticReportExporter.ExportResult result = CoopDiagnosticReportExporter.export(
                temp.resolve("bounded-out"), CoopSessionIntelModel.empty(), List.of(), List.of(log),
                Map.of(), Instant.parse("2026-10-13T10:02:00Z"), "0.1.25-test");
        try (ZipFile zip = new ZipFile(result.archive().toFile(), StandardCharsets.UTF_8)) {
            String tail = read(zip, "logs/01-starsector.log");
            assertTrue(tail.length() < CoopDiagnosticReportExporter.MAX_LOG_BYTES + 200);
            assertTrue(tail.contains("前文已截断"));
            assertTrue(tail.contains("203.0.113.10:7788"));
        }
    }

    @Test
    void hostAndNoSessionExportsHaveDistinctNamesAndDoNotOverwriteEarlierReports() throws Exception {
        Instant now = Instant.parse("2026-11-11T01:02:03.004Z");
        var host = new CoopSessionIntelModel(CoopConnectionRole.HOST, "联机中", "", null, null,
                null, List.of(), null, List.of());
        Path output = temp.resolve("role-out");
        var first = CoopDiagnosticReportExporter.export(output, host, List.of(), List.of(), Map.of(), now, "0.2.70");
        byte[] preserved = Files.readAllBytes(first.archive());
        var second = CoopDiagnosticReportExporter.export(output, host, List.of(), List.of(), Map.of(), now, "0.2.70");
        var unknown = CoopDiagnosticReportExporter.export(output, null, List.of(), List.of(), Map.of(), now, "../../bad");
        assertTrue(first.archive().getFileName().toString().startsWith("H-host_"));
        assertNotEquals(first.archive(), second.archive());
        assertArrayEquals(preserved, Files.readAllBytes(first.archive()));
        assertTrue(unknown.archive().getFileName().toString().matches("U-unknown_[0-9]{8}-[0-9]{6}-[0-9]{3}_vunknown_[a-f0-9]{12}\\.zip"));
        assertEquals(output, unknown.archive().getParent());
        try (ZipFile zip = new ZipFile(first.archive().toFile(), StandardCharsets.UTF_8)) {
            String report = read(zip, "diagnostic-report.txt");
            assertTrue(report.contains("本机角色：HOST"));
            assertTrue(report.contains("当前游戏会话快照"));
        }
        try (ZipFile zip = new ZipFile(unknown.archive().toFile(), StandardCharsets.UTF_8)) {
            assertTrue(read(zip, "diagnostic-report.txt").contains("本机角色：NONE"));
        }
    }

    @Test
    void customGameClassloaderWithoutPackageMetadataUsesTheCompiledCoreVersion() throws Exception {
        String typeName = "coop.ui.CoopDiagnosticReportExporter";
        byte[] bytes;
        try (var in = CoopDiagnosticReportExporter.class.getResourceAsStream("CoopDiagnosticReportExporter.class")) {
            assertNotNull(in);
            bytes = in.readAllBytes();
        }
        ClassLoader loader = new ClassLoader(CoopDiagnosticReportExporter.class.getClassLoader()) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (!name.equals(typeName)) return super.loadClass(name, resolve);
                synchronized (getClassLoadingLock(name)) {
                    Class<?> type = findLoadedClass(name);
                    if (type == null) type = defineClass(name, bytes, 0, bytes.length);
                    if (resolve) resolveClass(type);
                    return type;
                }
            }
        };
        Class<?> type = Class.forName(typeName, true, loader);
        assertNull(type.getPackage().getImplementationVersion());
        var method = type.getDeclaredMethod("currentVersion");
        method.setAccessible(true);
        assertEquals(coop.build.CoopBuildInfo.VERSION, method.invoke(null));
    }

    @Test void dedicatedHistoryBothGenerationsSurviveOrdinaryLogCapAndExposeRanges() throws Exception {
        var logs=new java.util.ArrayList<Path>();
        for(int i=0;i<4;i++)logs.add(Files.writeString(temp.resolve("starsector-"+i+".log"),"ordinary"));
        Path current=Files.writeString(temp.resolve("coop-performance.log"),"UTC SESSION=one\nSTAGE retained\n");
        Path prior=Files.writeString(temp.resolve("coop-performance.log.1"),"UTC SESSION=previous\n");logs.add(current);logs.add(prior);
        var result=CoopDiagnosticReportExporter.export(temp.resolve("history-out"),CoopSessionIntelModel.empty(),List.of(),logs,Map.of(),Instant.now(),"0.2.73");
        assertEquals(6,result.includedLogFiles());
        try(var zip=new ZipFile(result.archive().toFile())){
            assertTrue(read(zip,"logs/05-coop-performance.log").contains("STAGE retained"));assertTrue(read(zip,"logs/06-coop-performance.log.1").contains("SESSION=previous"));
            var ranges=new org.json.JSONObject(read(zip,"logs/export-ranges.json")).getJSONArray("files");assertEquals(6,ranges.length());
            var last=ranges.getJSONObject(5);assertEquals(Files.size(prior),last.getLong("size"));assertEquals(0,last.getLong("startByte"));assertFalse(last.getBoolean("truncated"));
        }
        Files.delete(prior);Files.createSymbolicLink(prior,current);var safe=CoopDiagnosticReportExporter.export(temp.resolve("history-links"),null,List.of(),List.of(prior),Map.of(),Instant.now(),"0.2.73");assertEquals(0,safe.includedLogFiles());
    }

    private static String read(ZipFile zip, String name) throws IOException {
        ZipEntry entry = zip.getEntry(name);
        assertNotNull(entry, "missing zip entry " + name);
        try (var in = zip.getInputStream(entry)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
