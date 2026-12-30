package coop.ui;

import coop.net.CoopConnectionRole;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import java.util.zip.ZipFile;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class CoopSessionIntelExportButtonTest {
    @TempDir Path temp;
    @AfterEach
    void restoreGlobals() {
        CoopSessionIntelFeed.uninstall();
    }

    @Test
    void exportButtonHasNoSecondConfirmationAndWritesReportWhenPressed() throws Exception {
        Path directory = Files.createDirectory(temp.resolve("OneDrive 桌面"));
        CoopSessionIntel intel = new CoopSessionIntel(() -> directory);
        CoopSessionIntelFeed feed = new CoopSessionIntelFeed(() -> 1_700_000_000_000L);
        CoopSessionIntelFeed.install(feed);
        feed.publishSession(CoopConnectionRole.HOST, "等待加入者", "Guest-QA");
        feed.noteEvent("network", "peer endpoint 203.0.113.45:7777", null);

        assertFalse(intel.doesButtonHaveConfirmDialog(CoopSessionIntel.BUTTON_EXPORT_REPORT),
                "export is intentionally one click");
        intel.buttonPressConfirmed(CoopSessionIntel.BUTTON_EXPORT_REPORT, null);

        for(int n=0;n<500 && CoopLocalDiagnostics.busy();n++)Thread.sleep(20);
        assertFalse(CoopLocalDiagnostics.busy());
        assertTrue(CoopSessionIntel.lastExportStatusForTest().startsWith("已导出 "),
                CoopSessionIntel.lastExportStatusForTest());
        assertTrue(Files.isDirectory(directory));
        try (Stream<Path> files = Files.list(directory)) {
            Path archive = files.filter(p -> p.getFileName().toString().endsWith(".zip"))
                    .findFirst().orElseThrow();
            assertTrue(Files.size(archive) > 0);
            assertEquals(directory, archive.getParent(), "report is directly on the isolated physical Desktop");
            assertTrue(archive.getFileName().toString().startsWith("Coop-H-"), "real feed supplies the role");
            try (ZipFile zip = new ZipFile(archive.toFile(), StandardCharsets.UTF_8)) {
                assertNotNull(zip.getEntry("04-integrity/manifest.tsv"));
                String report = new String(zip.getInputStream(zip.getEntry("00-summary.txt")).readAllBytes(), StandardCharsets.UTF_8);
                assertTrue(report.contains("本机记录代号 H"), report);
                assertTrue(report.contains("之前未开启记录"), report);
                for(var item:java.util.Collections.list(zip.entries())){
                    String content=new String(zip.getInputStream(item).readAllBytes(),StandardCharsets.UTF_8);
                    assertFalse(content.contains("203.0.113.45:7777")||content.contains("Guest-QA"),item.getName());
                }
            }
        }
        assertFalse(Files.exists(temp.resolve("logs/coop-diagnostics")), "no nested legacy log folder is created");
        assertFalse(Files.exists(directory.resolve("exports")), "no Desktop subfolder is created");
    }

    @Test
    void ignoresUnrelatedIntelButtonIds() {
        String before = CoopSessionIntel.lastExportStatusForTest();
        new CoopSessionIntel().buttonPressConfirmed(new Object(), null);
        assertEquals(before, CoopSessionIntel.lastExportStatusForTest());
    }
}
