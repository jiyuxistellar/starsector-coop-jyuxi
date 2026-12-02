package coop.diagnostics;

import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CoopDesktopDirectoryTest {
    @TempDir Path temp;
    @Test void windowsUsesPhysicalRedirectedKnownFolderRatherThanGuessingHomeDesktop() throws Exception {
        Path home=temp.resolve("玩家 home"), redirected=temp.resolve("OneDrive - 团队/桌面");
        assertEquals(redirected,CoopDesktopDirectory.select("Windows 11",home,redirected.toString(),""));
        assertNotEquals(home.resolve("Desktop"),redirected);
        assertEquals(home,CoopDesktopDirectory.select("Windows 11",home,home.toString(),""),"an explicit Windows KnownFolder redirection remains authoritative");
    }
    @Test void missingWindowsKnownFolderDoesNotFallBackToHiddenFolderOrInstallRoot() {
        assertThrows(IOException.class,()->CoopDesktopDirectory.select("windows",temp,"",""));
    }
    @Test void linuxReadsLocalizedDesktopWithHomeAndSpacesWithoutAddingSubfolder() throws Exception {
        Path home=temp.resolve("中文 用户");
        assertEquals(home.resolve("桌面 文件"),CoopDesktopDirectory.select("linux",home,"","# comment\nXDG_DESKTOP_DIR=\"$HOME/桌面 文件\"\n"));
        assertEquals(home.resolve("桌面"),CoopDesktopDirectory.select("linux",home,"","XDG_DESKTOP_DIR=\"${HOME}/桌面\""));
    }
    @Test void xdgAbsoluteRedirectIsUsedAsLiteralPath() throws Exception {
        Path redirected=temp.resolve("外部盘/桌面");
        assertEquals(redirected,CoopDesktopDirectory.select("linux",temp.resolve("home"),"","XDG_DESKTOP_DIR=\""+redirected+"\" # localized"));
    }
    @Test void xdgConfigurationCannotExecuteCommandsOrExpandUnknownVariables() {
        for(String line:new String[]{"XDG_DESKTOP_DIR=\"$(touch /tmp/not-executed)\"","XDG_DESKTOP_DIR=\"`touch /tmp/not-executed`\"","XDG_DESKTOP_DIR=\"$OTHER/Desktop\"","XDG_DESKTOP_DIR=\"$HOME/Desktop\"; touch /tmp/not-executed"})
            assertThrows(IOException.class,()->CoopDesktopDirectory.select("linux",temp,"",line));
    }
    @Test void disabledDesktopNeverBecomesHomeDirectory() {
        assertThrows(IOException.class,()->CoopDesktopDirectory.select("linux",temp,"","XDG_DESKTOP_DIR=\"$HOME\""));
    }
    @Test void malformedRelativeDesktopDoesNotBecomeWorkingDirectory() {
        assertThrows(IOException.class,()->CoopDesktopDirectory.select("linux",temp,"","XDG_DESKTOP_DIR=\"relative/Desktop\""));
    }
    @Test void macAndUnconfiguredLinuxUseOnlyDesktopNotExportsSubfolder() throws Exception {
        assertEquals(temp.resolve("Desktop"),CoopDesktopDirectory.select("Mac OS X",temp,"",""));
        assertEquals(temp.resolve("Desktop"),CoopDesktopDirectory.select("linux",temp,"",""));
    }
}
