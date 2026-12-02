package coop.launcher;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import javax.imageio.ImageIO;

/** Installed-font coverage and offscreen Java2D proof; never claims a native Windows menu was rendered. */
public final class BrowserChineseFontTest {
    private static final String BROWSER_CAPTIONS = "打开星际共航启动器退出桥接服务（游戏继续运行）";
    private static final String DESKTOP_CAPTIONS = "显示启动器退出启动器星际共航联机模拟器";
    private static final String LOG_SAMPLE = "中文日志：连接状态正常；舰队、战役、武器、护盾。pid=42 / 日志导出 [测试]";
    private static final Set<String> LOGICAL = Set.of("dialog", "dialoginput", "monospaced", "serif", "sansserif");
    private static int assertions;

    private static void check(boolean ok, String reason) {
        assertions++;
        if (!ok) throw new AssertionError(reason);
    }

    private static void covers(Font font, String text, String reason) {
        check(font != null && font.canDisplayUpTo(text) < 0, reason);
    }

    private static void physicalFamilyWinsWhenAvailable(Font uiFont) {
        boolean physicalCoverage = false;
        for (String family : GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames(Locale.ROOT)) {
            if (LOGICAL.contains(family.toLowerCase(Locale.ROOT))) continue;
            if (new Font(family, Font.PLAIN, 13).canDisplayUpTo(CoopTheme.CJK_GLYPH_PROBE) < 0) {
                physicalCoverage = true;
                break;
            }
        }
        check(!physicalCoverage || !LOGICAL.contains(uiFont.getFamily(Locale.ROOT).toLowerCase(Locale.ROOT)),
                "an installed physical CJK family is preferred over a logical composite for native-menu reuse");
    }

    private static void draw(Graphics2D graphics, Font font, String text, int baseline, int width) {
        graphics.setFont(font);
        check(font.getStringBounds(text, graphics.getFontRenderContext()).getWidth() <= width - 64,
                "offscreen proof line fits without clipping");
        graphics.drawString(text, 32, baseline);
    }

    private static Path writeOffscreenProof(Font plain, Font bold, Font menu, Font logs) throws Exception {
        Path project = Path.of(System.getProperty("coop.test.project", ".")).toAbsolutePath().normalize();
        Path report = Path.of(System.getProperty("coop.test.report", project.resolve("reports/FONT268").toString()));
        Files.createDirectories(report);
        BufferedImage image = new BufferedImage(1200, 420, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(Color.WHITE); graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setColor(new Color(0x1d1d1f));
            draw(graphics, bold.deriveFont(28f), "星际共航 中文字体离屏检查", 44, image.getWidth());
            draw(graphics, plain.deriveFont(14f), "Browser tray model font: " + menu.getFamily(Locale.ROOT), 82, image.getWidth());
            draw(graphics, menu.deriveFont(24f), "打开星际共航启动器   |   退出桥接服务（游戏继续运行）", 124, image.getWidth());
            draw(graphics, plain.deriveFont(14f), "Desktop UI font: " + plain.getFamily(Locale.ROOT), 169, image.getWidth());
            draw(graphics, plain.deriveFont(24f), "显示启动器   |   退出启动器   |   房主与加入者的联机设置", 211, image.getWidth());
            draw(graphics, plain.deriveFont(14f), "Log font: " + logs.getFamily(Locale.ROOT), 256, image.getWidth());
            draw(graphics, logs.deriveFont(20f), LOG_SAMPLE, 295, image.getWidth());
            draw(graphics, bold.deriveFont(26f), "加粗中文：设置、检查、连接、会话日志与自愿赞赏", 349, image.getWidth());
            draw(graphics, plain.deriveFont(14f), "OFFSCREEN JAVA2D ONLY - no native Windows/macOS menu peer or game acceptance", 395, image.getWidth());
        } finally { graphics.dispose(); }
        Path png = report.resolve("font-glyph-proof.png");
        check(ImageIO.write(image, "png", png.toFile()), "offscreen proof is written as PNG");
        check(Files.size(png) > 1024, "offscreen proof contains rendered content");
        BufferedImage decoded = ImageIO.read(png.toFile());
        check(decoded != null && decoded.getWidth() == 1200 && decoded.getHeight() == 420,
                "offscreen proof decodes with its intended dimensions");
        Files.writeString(report.resolve("font-glyph-proof.txt"),
                "Scope: installed fonts and offscreen Java2D only; native Windows/macOS menu rendering is unverified.\n"
                + "OS: " + System.getProperty("os.name") + "\nJava: " + System.getProperty("java.version")
                + "\nUI family: " + plain.getFamily(Locale.ROOT) + "\nMenu family: " + menu.getFamily(Locale.ROOT)
                + "\nLog family: " + logs.getFamily(Locale.ROOT) + "\nProbe: " + CoopTheme.CJK_GLYPH_PROBE + "\n",
                StandardCharsets.UTF_8);
        return png;
    }

    public static void main(String[] args) throws Exception {
        check(GraphicsEnvironment.isHeadless(), "font proof runs in the headless Java2D process, separate from native menu model checks");
        Font plain = CoopTheme.uiFont(Font.PLAIN, 13), bold = CoopTheme.uiFont(Font.BOLD, 13);
        Font menu = BrowserTray.menuFont(), logs = CoopTheme.logFont(12);
        covers(plain, CoopTheme.CJK_GLYPH_PROBE, "regular UI font covers the complete shared Chinese probe");
        covers(bold, CoopTheme.CJK_GLYPH_PROBE, "bold UI font covers the complete shared Chinese probe");
        covers(menu, BROWSER_CAPTIONS, "browser tray font covers every actual Chinese menu label and fullwidth punctuation");
        covers(plain, DESKTOP_CAPTIONS, "desktop UI font covers every actual legacy tray caption");
        covers(logs, LOG_SAMPLE, "selected log font covers Chinese, ASCII log fields and punctuation");
        check(plain.getStyle() == Font.PLAIN && plain.getSize() == 13, "regular UI font retains requested size and style");
        check(bold.getStyle() == Font.BOLD && bold.getSize() == 13, "bold UI font retains requested size and style");
        check(menu.getStyle() == Font.PLAIN && menu.getSize() == 13, "browser tray requests a readable regular menu font");
        check(logs.getStyle() == Font.PLAIN && logs.getSize() == 12, "log font retains requested size and style");
        physicalFamilyWinsWhenAvailable(plain);
        Path png = writeOffscreenProof(plain, bold, menu, logs);
        System.out.println("Offscreen Java2D proof: " + png);
        System.out.println("PASS " + assertions + " assertions (actual installed-font coverage and offscreen Java2D; native Windows menu unverified)");
    }
}
