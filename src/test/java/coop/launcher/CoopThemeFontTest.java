package coop.launcher;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.Font;

import org.junit.jupiter.api.Test;

/** Regression tests for launcher fonts on systems whose bundled JRE has incomplete font fallback. */
class CoopThemeFontTest {

    @Test
    void selectedUiFontCanDisplaySimplifiedChinese() {
        String family = CoopTheme.selectCjkCapableFontFamily();
        Font font = new Font(family, Font.PLAIN, 13);
        assertEquals(-1, font.canDisplayUpTo(CoopTheme.CJK_GLYPH_PROBE),
                () -> "Selected font " + family + " cannot display the Chinese UI glyph probe");
    }

    @Test
    void selectedUiFontStillSupportsBoldAndRegularStyles() {
        String family = CoopTheme.selectCjkCapableFontFamily();
        assertEquals(-1, new Font(family, Font.PLAIN, 13).canDisplayUpTo("房主加入联机"));
        assertEquals(-1, new Font(family, Font.BOLD, 13).canDisplayUpTo("设置检查连接"));
    }
}
