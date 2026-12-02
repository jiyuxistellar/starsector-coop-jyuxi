package coop.launcher;

import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.plaf.basic.BasicButtonUI;

/** Actual Swing menu/action/Java2D contracts; no native Windows tray or display acceptance. */
public final class BrowserChineseSwingMenuTest {
    private static int assertions;
    private static void check(boolean value, String reason) { assertions++; if (!value) throw new AssertionError(reason); }
    private static void edt(Runnable task) throws Exception { if (EventQueue.isDispatchThread()) task.run(); else EventQueue.invokeAndWait(task); }
    private static JButton item(CoopSwingTrayMenu menu, int index) { return (JButton) menu.content().getComponent(index); }

    private static void actionsAndFonts(boolean browser) throws Exception {
        AtomicInteger opens = new AtomicInteger(), exits = new AtomicInteger();
        AtomicBoolean callbacksOnEdt = new AtomicBoolean(true);
        Font font = CoopTheme.uiFont(Font.PLAIN, browser ? 13 : 17);
        Runnable open = () -> { opens.incrementAndGet(); callbacksOnEdt.compareAndSet(true, EventQueue.isDispatchThread()); };
        Runnable exit = () -> { exits.incrementAndGet(); callbacksOnEdt.compareAndSet(true, EventQueue.isDispatchThread()); };
        CoopSwingTrayMenu menu = browser ? BrowserTray.menu(font, open, exit) : CoopTray.menu(font, open, exit);
        edt(() -> {
            check(menu.content().getComponentCount() == 2, "two actual Swing actions");
            check(menu.content().getFont().equals(font), "menu has its explicit CJK font");
            check(item(menu, 0).getText().equals(browser ? "打开星际共航启动器" : "显示启动器"), "complete Chinese open caption");
            check(item(menu, 1).getText().equals(browser ? "退出桥接服务（游戏继续运行）" : "退出启动器"), "complete Chinese exit caption");
            check(opens.get() == 0 && exits.get() == 0, "construction performs no operation");
            for (int i = 0; i < 2; i++) {
                JButton button = item(menu, i);
                check(button.getFont().equals(font), "button has explicit font before any window exists");
                check(font.canDisplayUpTo(button.getText()) < 0, "font covers actual complete caption");
                check(button.getUI() instanceof BasicButtonUI, "actual button uses Swing Java2D painter");
                check(button.getActionListeners().length == 1, "one action binding per button");
                check(button.getAccessibleContext().getAccessibleName().equals(button.getText()), "accessible caption stays Chinese");
            }
            menu.content().setFont(new Font(Font.SANS_SERIF, Font.BOLD, 25));
            check(item(menu, 0).getFont().equals(font) && item(menu, 1).getFont().equals(font), "buttons do not inherit parent font changes");
            item(menu, 0).doClick(0); check(opens.get() == 1 && exits.get() == 0, "open invokes only open callback");
            item(menu, 1).doClick(0); check(opens.get() == 1 && exits.get() == 1, "exit invokes only exit callback");
            item(menu, 0).getActionMap().get("activate").actionPerformed(new ActionEvent(menu, 0, "keyboard-enter"));
            check(opens.get() == 2 && exits.get() == 1, "keyboard Enter invokes the same selected action");
            menu.content().getActionMap().get("dismiss").actionPerformed(new ActionEvent(menu, 0, "escape"));
            check(opens.get() == 2 && exits.get() == 1, "Escape dismisses without either operation");
            check(callbacksOnEdt.get(), "mouse and keyboard operation callbacks execute on EDT");
            check(!menu.hasWindow(), "menu model and actions do not create a display peer");
        });
        menu.close(); menu.close();
        edt(() -> {
            check(menu.isClosed(), "close is terminal and idempotent");
            check(!item(menu, 0).isEnabled() && !item(menu, 1).isEnabled(), "closed buttons are disabled");
            for (ActionListener action : item(menu, 0).getActionListeners()) action.actionPerformed(new ActionEvent(menu, 0, "late-open"));
            for (ActionListener action : item(menu, 1).getActionListeners()) action.actionPerformed(new ActionEvent(menu, 0, "late-exit"));
            check(opens.get() == 2 && exits.get() == 1, "late callbacks cannot execute after close");
        });
        menu.showAt(new Point(10, 10));
        MouseEvent right = new MouseEvent(menu.content(), MouseEvent.MOUSE_RELEASED, 42L, 0, 1, 1, 10, 10, 1, true, MouseEvent.BUTTON3);
        menu.triggerListener().mouseReleased(right);
        edt(() -> check(!menu.hasWindow(), "late tray popup events cannot recreate a closed window"));
    }

    private static void placement() {
        Rectangle[] screens = { new Rectangle(0, 0, 1920, 1040), new Rectangle(-1920, -200, 1920, 1080), new Rectangle(0, 0, 390, 844) };
        for (Rectangle screen : screens) for (Point point : new Point[] {new Point(screen.x, screen.y), new Point(screen.x + screen.width - 1, screen.y + screen.height - 1), new Point(Integer.MAX_VALUE, Integer.MAX_VALUE)}) {
            Rectangle placed = CoopSwingTrayMenu.placement(point, new Dimension(350, 82), screen);
            check(screen.contains(placed), "popup remains within taskbar-adjusted/negative-coordinate display");
            check(placed.width == 350 && placed.height == 82, "normal readable dimensions retained");
        }
        Rectangle tiny = CoopSwingTrayMenu.placement(new Point(100,100), new Dimension(350,82), new Rectangle(0,0,100,50));
        check(tiny.equals(new Rectangle(0,0,100,50)), "oversized popup is bounded on a small display");
        try { CoopSwingTrayMenu.placement(new Point(), new Dimension(10,10), new Rectangle()); throw new AssertionError("empty bounds accepted"); }
        catch (IllegalArgumentException expected) { check(true, "invalid display bounds rejected"); }
    }

    private static void java2dProof() throws Exception {
        Font font = BrowserTray.menuFont();
        CoopSwingTrayMenu menu = BrowserTray.menu(font, () -> {}, () -> {});
        BufferedImage[] rendered = new BufferedImage[1];
        edt(() -> {
            JPanel panel = menu.content(); Dimension preferred = panel.getPreferredSize();
            panel.setSize(preferred); panel.doLayout();
            rendered[0] = new BufferedImage(preferred.width, preferred.height, BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = rendered[0].createGraphics();
            try { graphics.setColor(Color.WHITE); graphics.fillRect(0,0,preferred.width,preferred.height); panel.printAll(graphics); }
            finally { graphics.dispose(); }
            for (int i = 0; i < 2; i++) {
                JButton button = item(menu, i); Rectangle bounds = button.getBounds(); int ink = 0;
                for (int y = bounds.y + 5; y < bounds.y + bounds.height - 5; y++) for (int x = bounds.x + 8; x < bounds.x + bounds.width - 8; x++)
                    if ((rendered[0].getRGB(x,y) & 0xffffff) < 0x909090) ink++;
                check(ink > 80, "actual Swing menu caption paints visible Java2D glyphs");
                check(button.getFontMetrics(font).stringWidth(button.getText()) <= bounds.width - 28, "complete Chinese caption fits without clipping");
            }
        });
        Path project = Path.of(System.getProperty("coop.test.project", ".")).toAbsolutePath().normalize();
        Path report = project.resolve("reports/FIX271/T1"); Files.createDirectories(report);
        check(ImageIO.write(rendered[0], "png", report.resolve("actual-swing-menu-java2d.png").toFile()), "actual menu Java2D proof saved");
        check(rendered[0].getWidth() > 200 && rendered[0].getHeight() > 40, "proof contains complete two-item menu");
        menu.close(); edt(() -> {});
    }

    public static void main(String[] args) throws Exception {
        check(GraphicsEnvironment.isHeadless(), "Swing/Java2D fixture is independent of a native desktop");
        actionsAndFonts(true); actionsAndFonts(false); placement(); java2dProof();
        System.out.println("PASS " + assertions + " assertions (actual Swing actions/fonts/Java2D, EDT, dismissal/close and screen geometry; native Windows tray acceptance unverified)");
    }
}
