package coop.ui;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopNativeChineseFontsTest {
    private final Path fonts = Path.of(System.getProperty("coop.test.project", "."), "graphics", "coop", "cjk");

    @Test
    void resolvesFontRegistrationFromTheEngineOnTheTestClasspath() throws ReflectiveOperationException {
        var handle = CoopNativeChineseFonts.fontRegistration(getClass().getClassLoader());
        assertEquals(java.lang.invoke.MethodType.methodType(void.class, String.class, String.class), handle.type());
    }

    @Test
    void rejectsAnUnknownEngineWithoutARegistrationMethod() {
        var empty = new ClassLoader(null) {};
        assertThrows(NoSuchMethodException.class, () -> CoopNativeChineseFonts.fontRegistration(empty));
    }

    @Test
    void localizedFontsKeepPriorityAcrossSupportedLineEndings() throws Exception {
        String stock = "common lineHeight=15\nchar id=63 width=7";
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(stock.getBytes(StandardCharsets.UTF_8)));
        assertTrue(CoopNativeChineseFonts.matchesStock("\uFEFF" + stock.replace("\n","\r\n") + "\r\n", digest));
        assertFalse(CoopNativeChineseFonts.matchesStock(stock + "\nchar id=20013 width=15", digest));
    }

    @Test
    void originalQuestionMarkKeepsItsMetrics() throws Exception {
        CoopBitmapFont font = CoopBitmapFont.parse(Files.readString(fonts.resolve("insignia15LTaa.fnt")));
        assertEquals(new CoopBitmapFont.Glyph(63,88,39,7,11,0,2,8), font.glyph('?'));
    }

    @Test
    void everyNativeFaceContainsVisibleLobbyPursuitAndReconnectGlyphs() throws Exception {
        var rows = Files.readAllLines(fonts.resolve("fonts.txt"));
        assertEquals(12,rows.size());
        for (String row : rows) {
            String[] f = row.split(" ");
            CoopBitmapFont font = CoopBitmapFont.parse(Files.readString(fonts.resolve(f[0] + ".fnt")));
            var image = ImageIO.read(fonts.resolve(font.pageFile()).toFile());
            assertEquals(Integer.parseInt(f[5]),image.getWidth(),f[0]);
            assertEquals(Integer.parseInt(f[6]),image.getHeight(),f[0]);
            int stockHeight = Integer.parseInt(f[4]);
            for (int cp : "等待房主准备就绪追击断线重连领取待处理战后事项你好远星者欢迎来到势力争霸贸易商船舰队背景→".codePoints().distinct().toArray()) {
                var glyph = font.glyph(cp);
                String id = f[0] + "/" + Character.toString(cp);
                assertNotNull(glyph,id);
                assertTrue((glyph.y() >= stockHeight || glyph.x() >= Integer.parseInt(f[3])) && glyph.xAdvance() > 0,id);
                assertTrue(hasInk(image,glyph.x(),glyph.y(),glyph.width(),glyph.height()),id);
            }
            assertFalse(hasInk(image,0,0,Integer.parseInt(f[3]),stockHeight), f[0]);
        }
    }

    private static boolean hasInk(BufferedImage image, int x, int y, int width, int height) {
        for (int j=y; j<y+height; j++)
            for (int i=x; i<x+width; i++)
                if ((image.getRGB(i,j) >>> 24) != 0) return true;
        return false;
    }
}
