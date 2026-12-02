package coop.diagnostics;

import java.io.IOException;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CoopSavedReportTest {
    @TempDir Path temp;
    @Test void capturedReportKeepsExactPhysicalDesktopAndUnicodePath() throws Exception {
        Path desktop=Files.createDirectory(temp.resolve("OneDrive 桌面"));Path file=Files.writeString(desktop.resolve("G-guest.zip"),"report");
        var saved=CoopSavedReport.capture(file);assertEquals(file,saved.validatedPath());assertEquals(desktop,saved.directory());
    }
    @Test void replacedReportCannotReusePreviousDownloadIdentity() throws Exception {
        Path file=Files.writeString(temp.resolve("report.zip"),"original");var saved=CoopSavedReport.capture(file);
        Files.delete(file);Files.writeString(file,"replacement report");assertThrows(IOException.class,saved::validatedPath);
    }
    @Test void symlinkReportCannotEscapeDesktop() throws Exception {
        Path file=Files.writeString(temp.resolve("report.zip"),"original");var saved=CoopSavedReport.capture(file);
        Path outside=Files.writeString(temp.resolve("outside.txt"),"private");Files.delete(file);Files.createSymbolicLink(file,outside);
        assertThrows(IOException.class,saved::validatedPath);assertThrows(IOException.class,()->CoopSavedReport.capture(file));
    }
    @Test void renamedAndReplacedDesktopDirectoryCannotReuseRegistration() throws Exception {
        Path desktop=Files.createDirectory(temp.resolve("desktop"));Path file=Files.writeString(desktop.resolve("report.zip"),"original");var saved=CoopSavedReport.capture(file);
        Files.move(desktop,temp.resolve("old desktop"));Files.createDirectory(desktop);Files.writeString(file,"replacement");
        assertThrows(IOException.class,saved::validatedPath);
    }
    @Test void symlinkParentAndNonregularReportsAreRejected() throws Exception {
        Path real=Files.createDirectory(temp.resolve("physical")),link=temp.resolve("redirect");Files.createSymbolicLink(link,real);
        Files.writeString(real.resolve("report.zip"),"x");assertThrows(IOException.class,()->CoopSavedReport.capture(link.resolve("report.zip")));
        assertThrows(IOException.class,()->CoopSavedReport.capture(real));
    }
}
