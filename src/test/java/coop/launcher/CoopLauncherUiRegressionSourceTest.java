package coop.launcher;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Guards the two launcher regressions fixed in 0.1.26: CJK font pinning and literal \\n text. */
class CoopLauncherUiRegressionSourceTest {

    @Test
    void launcherThemeMustNotHardCodeSegoeUiAndMustKeepCjkFontSelection() throws IOException {
        String source = Files.readString(
                Path.of("src/launcher/java/coop/launcher/CoopTheme.java"), StandardCharsets.UTF_8);

        assertFalse(source.contains("new Font(\"Segoe UI\""),
                "Launcher theme must not pin every Swing control to Segoe UI");
        assertTrue(source.contains("selectCjkCapableFontFamily()"),
                "Launcher must select a font that can render the Simplified Chinese probe");
        assertTrue(source.contains("CJK glyph test="),
                "Selected-font glyph coverage must remain visible in launcher diagnostics");
    }

    @Test
    void launcherUiSourceMustNotDoubleEscapeUserVisibleLineBreaks() throws IOException {
        String source = Files.readString(
                Path.of("src/launcher/java/coop/launcher/CoopLauncherApp.java"), StandardCharsets.UTF_8);

        assertFalse(source.contains("\\\\n"),
                "Double-escaped \\\\n in Java UI strings renders as literal backslash and n");
        assertTrue(source.contains("\\n"),
                "Legitimate Java newline escapes should remain in multiline UI text");
    }
}
