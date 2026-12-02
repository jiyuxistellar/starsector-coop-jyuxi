package coop.launcher;

import java.awt.*;
import java.awt.event.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.function.LongSupplier;
import javax.imageio.ImageIO;
import javax.swing.*;
import com.formdev.flatlaf.util.UIScale;
import org.apache.log4j.Logger;

/** Purely visual, fail-open glass pane. It never receives or publishes launcher readiness. */
final class CoopStartupAnimation extends JPanel implements AutoCloseable {
    static final int DURATION_MS = 8000;
    static final String SKIP_PROPERTY = "coop.launcher.skipStartupAnimation";
    static final String RESOURCE = "/coop/launcher/startup-portrait.jpg";
    static final String TITLE = "联机MOD正在启动";
    static final String[] MESSAGES = {
        "正在初始化联机模块……", "正在校验当前系统对连接的可行性……", "正在检查本地模组环境……",
        "正在验证战役同步兼容性……", "正在准备主机/客机通信参数……", "正在装载联机启动环境……", "启动准备完成。"
    };
    private static final int[] STARTS = {650, 1550, 2550, 3550, 4550, 5550, 6600};
    private static final Logger LOG = Logger.getLogger(CoopStartupAnimation.class);
    private final JRootPane root;
    private final Avatar avatar;
    private final Component previousGlass;
    private final boolean previousGlassVisible;
    private final LongSupplier clock;
    private final Timer timer;
    private final KeyEventDispatcher keys = this::dispatchKey;
    private final HierarchyListener showing = event -> {
        if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && isShowing()) begin();
    };
    private record Artwork(BufferedImage tile, BufferedImage halo) {}
    private SwingWorker<Artwork, Void> loader;
    private BufferedImage tile;
    private BufferedImage halo;
    private long started;
    private boolean begun;
    private boolean finished;
    private boolean disposed;
    private boolean keyHook;
    private boolean fallbackQueued;
    private Component resumeFocus;

    /** Header-only addition: its exact laid-out bounds are the animation destination. */
    static final class Avatar extends JComponent {
        private BufferedImage tile;
        private boolean covered;
        Avatar() {
            setName("startupAvatar");
            int side = UIScale.scale(38);
            setPreferredSize(new Dimension(side, side));
            setMinimumSize(getPreferredSize());
            setMaximumSize(getPreferredSize());
            setToolTipText("联机启动器");
        }
        void artwork(BufferedImage value) { tile = value; repaint(); }
        @Override protected void paintComponent(Graphics graphics) {
            if (tile == null || covered) return;
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                quality(g);
                g.drawImage(tile, 0, 0, getWidth(), getHeight(), null);
            } finally { g.dispose(); }
        }
    }

    static Avatar avatar() { return new Avatar(); }

    /** Called after all the launcher's original initialization, before its setVisible(true). */
    static CoopStartupAnimation install(JFrame frame, Avatar avatar) {
        return install(frame.getRootPane(), avatar, Boolean.getBoolean(SKIP_PROPERTY),
                () -> loadTile(RESOURCE), System::nanoTime);
    }

    @FunctionalInterface interface ArtworkLoader { BufferedImage load() throws IOException; }

    /** Root-pane seam also permits real Swing lifecycle tests without a native display. */
    static CoopStartupAnimation install(JRootPane root, Avatar avatar, boolean skipIntro,
                                        ArtworkLoader artwork, LongSupplier clock) {
        if (!SwingUtilities.isEventDispatchThread()) throw new IllegalStateException("Install on EDT");
        CoopStartupAnimation animation = new CoopStartupAnimation(root, avatar, clock);
        try {
            if (!skipIntro) {
                avatar.covered = true;
                root.setGlassPane(animation);
                animation.setVisible(true);
            } else {
                animation.finished = true;
            }
            animation.loader = new SwingWorker<>() {
                @Override protected Artwork doInBackground() throws IOException {
                    return new Artwork(artwork.load(), makeHalo());
                }
                @Override protected void done() {
                    try {
                        Artwork result = get();
                        BufferedImage image = result.tile();
                        if (image == null) throw new IllegalStateException("Empty startup image");
                        // A completed/closed animation must not revive itself after late I/O.
                        if (animation.disposed) return;
                        animation.tile = image;
                        animation.avatar.artwork(image);
                        animation.halo = result.halo();
                        animation.repaint();
                    } catch (CancellationException ignored) {
                        // Expected when the user skips or closes while resources are loading.
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        animation.failOpen(ex);
                    } catch (ExecutionException | RuntimeException ex) {
                        animation.failOpen(ex);
                    }
                }
            };
            animation.loader.execute();
        } catch (RuntimeException ex) { animation.failOpen(ex); }
        return animation;
    }

    private CoopStartupAnimation(JRootPane root, Avatar avatar, LongSupplier clock) {
        this.root = root;
        this.avatar = avatar;
        this.clock = clock;
        previousGlass = root.getGlassPane();
        previousGlassVisible = previousGlass.isVisible();
        setOpaque(false);
        setLayout(null);
        // Consume pointer input without forwarding it to room or launch buttons below.
        addMouseListener(new MouseAdapter() {});
        addMouseMotionListener(new MouseMotionAdapter() {});
        addMouseWheelListener(event -> event.consume());
        addHierarchyListener(showing);
        timer = new Timer(16, event -> tick());
        timer.setCoalesce(true);
    }

    void begin() {
        if (begun || finished) return;
        try {
            begun = true;
            started = clock.getAsLong();
            KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(keys);
            keyHook = true;
            timer.start();
        } catch (RuntimeException ex) { failOpen(ex); }
    }

    void tick() {
        if (finished) return;
        try {
            Component focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
            if (focus != null && SwingUtilities.isDescendingFrom(focus, root)
                    && !SwingUtilities.isDescendingFrom(focus, this)) resumeFocus = focus;
            if (elapsedMillis() >= DURATION_MS) finish();
            else repaint();
        } catch (RuntimeException ex) { failOpen(ex); }
    }

    long elapsedMillis() { return begun ? Math.max(0, (clock.getAsLong() - started) / 1_000_000) : 0; }
    boolean isFinished() { return finished; }
    boolean timerRunning() { return timer.isRunning(); }
    boolean keyHookInstalled() { return keyHook; }

    boolean dispatchKey(KeyEvent event) {
        if (finished || !isVisible() || event.getComponent() == null
                || SwingUtilities.getRootPane(event.getComponent()) != root) return false;
        if (event.isAltDown() && event.getKeyCode() == KeyEvent.VK_F4) return false;
        if (event.getID() == KeyEvent.KEY_PRESSED && event.getKeyCode() == KeyEvent.VK_ESCAPE) finish();
        return true;
    }

    @Override public void removeNotify() {
        if (!finished) close();
        super.removeNotify();
    }

    @Override public void close() {
        disposed = true;
        finish();
        if (loader != null && !loader.isDone()) loader.cancel(true);
    }

    private void finish() {
        if (finished) return;
        finished = true;
        timer.stop();
        removeHierarchyListener(showing);
        if (keyHook) KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(keys);
        keyHook = false;
        // Keep the header's portrait even if skipped before its asynchronous image load finishes.
        if (avatar.tile == null && tile != null) avatar.artwork(tile);
        avatar.covered = false;
        avatar.repaint();
        setVisible(false);
        if (root.getGlassPane() == this) {
            root.setGlassPane(previousGlass);
            previousGlass.setVisible(previousGlassVisible);
        }
        if (resumeFocus != null && resumeFocus.isShowing()) resumeFocus.requestFocusInWindow();
        tile = null;
        halo = null;
    }

    private void failOpen(Exception ex) {
        LOG.warn("Startup visual skipped; original launcher remains available", ex);
        if (avatar.tile == null) avatar.setVisible(false);
        close();
    }

    @Override protected void paintComponent(Graphics graphics) {
        if (finished) return;
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            render(g, getWidth(), getHeight(), elapsedMillis(), destination(), tile, halo);
        } catch (RuntimeException ex) {
            if (!fallbackQueued) {
                fallbackQueued = true;
                SwingUtilities.invokeLater(() -> failOpen(ex));
            }
        } finally { g.dispose(); }
    }

    Rectangle destination() {
        if (avatar.getParent() == null || !SwingUtilities.isDescendingFrom(avatar, root))
            return new Rectangle(UIScale.scale(24), UIScale.scale(18), UIScale.scale(38), UIScale.scale(38));
        return SwingUtilities.convertRectangle(avatar.getParent(), avatar.getBounds(), this);
    }

    record Caption(String text, boolean cursor) {}
    static Caption caption(long ms) {
        int index = -1;
        for (int i = 0; i < STARTS.length; i++) if (ms >= STARTS[i]) index = i;
        if (index < 0) return new Caption("", false);
        String message = MESSAGES[index];
        double typed = clamp((ms - STARTS[index]) / (index == 6 ? 350. : 650.));
        return new Caption(message.substring(0, (int) (typed * message.length())),
                index < 6 && ms / 400 % 2 == 0);
    }

    static double clamp(double value) { return Math.max(0, Math.min(1, value)); }
    static double ease(double value) { double x = clamp(value); return x * x * (3 - 2 * x); }

    /** Same renderer is used by the integrated pane and deterministic preview evidence. */
    static void render(Graphics2D g, int width, int height, long ms, Rectangle target,
                       BufferedImage tile, BufferedImage halo) {
        quality(g);
        double scale = Math.min(width / 1000., height / 650.);
        double cx = width * .5, cy = height * .405;
        double handoff = ease((ms - 7150.) / 850.);
        double alpha = 1 - handoff;
        Composite original = g.getComposite();
        g.setComposite(AlphaComposite.SrcOver.derive((float) alpha));
        g.setPaint(new GradientPaint(0, 0, new Color(15, 18, 32), width, height, new Color(20, 24, 42)));
        g.fillRect(0, 0, width, height);
        if (halo != null) g.drawImage(halo, (int)(cx - 330 * scale), (int)(cy - 235 * scale),
                (int)(660 * scale), (int)(470 * scale), null);
        g.setColor(new Color(153, 177, 220, 22));
        g.setStroke(new BasicStroke((float)Math.max(.6, scale)));
        for (int i = 0; i < 2; i++) {
            double rx = (185 + 65 * i) * scale, ry = (48 + 19 * i) * scale;
            g.draw(new Ellipse2D.Double(cx - rx, cy - ry + 10 * scale, 2 * rx, 2 * ry));
        }
        Font base = UIManager.getFont("Label.font");
        if (base == null) base = new Font(Font.SANS_SERIF, Font.PLAIN, 14);
        g.setFont(base.deriveFont((float)(11 * scale)));
        g.setColor(new Color(129, 140, 168));
        g.drawString("群星之间 · 共赴远航", (float)(28 * scale), (float)(31 * scale));
        double heading = ease((ms - 4000.) / 850.);
        g.setComposite(AlphaComposite.SrcOver.derive((float)(alpha * heading)));
        g.setFont(base.deriveFont(Font.BOLD, (float)(27 * scale)));
        g.setColor(new Color(238, 240, 255));
        centered(g, TITLE, cx, cy + 124 * scale);
        g.setComposite(AlphaComposite.SrcOver.derive((float)alpha));
        Caption caption = caption(ms);
        g.setFont(base.deriveFont((float)(13 * scale)));
        g.setColor(new Color(178, 186, 211));
        double ty = cy + 177 * scale;
        centered(g, caption.text(), cx, ty);
        if (caption.cursor()) {
            double xx = cx + g.getFontMetrics().stringWidth(caption.text()) / 2. + 5 * scale;
            g.draw(new Line2D.Double(xx, ty - 11 * scale, xx, ty + 2 * scale));
        }
        double barY = cy + 221 * scale;
        g.setColor(new Color(51, 57, 81));
        g.fill(new RoundRectangle2D.Double(cx - 72 * scale, barY, 144 * scale, 2 * scale, 2, 2));
        g.setPaint(new GradientPaint((float)(cx - 72 * scale), (float)barY, new Color(180, 162, 232),
                (float)(cx + 72 * scale), (float)barY, new Color(158, 204, 231)));
        g.fill(new RoundRectangle2D.Double(cx - 72 * scale, barY, 144 * scale * clamp(ms / 7100.), 2 * scale, 2, 2));
        g.setComposite(original);
        if (tile == null) return;
        double motion = ms > 1000 && ms < 5350 ? Math.sin((ms - 1000) / 4350. * Math.PI) : 0;
        double t = ms / 1000.;
        double roll = Math.sin((t - 1) * 1.8) * .10 * motion;
        double yaw = Math.sin((t - 1) * 1.65) * .13 * motion;
        double pitch = Math.cos((t - 1) * 1.4) * .08 * motion;
        double size = 132 * scale * (.95 + .05 * ease(ms / 700.) + .07 * motion);
        double yy = cy - 10 * scale * motion * Math.sin(t * 1.3);
        double targetSize = Math.min(target.width, target.height);
        size += (targetSize - size) * handoff;
        double xx = cx + (target.getCenterX() - cx) * handoff;
        yy += (target.getCenterY() - yy) * handoff;
        double shine = ms > 1350 && ms < 2750 ? (ms - 1350) / 1400.
                : ms > 3450 && ms < 4550 ? (ms - 3450) / 1100. : -1;
        if (motion > .25) drawTile(g, tile, xx - 2 * scale, yy + scale, size, roll, yaw, pitch, -1, .04f);
        drawTile(g, tile, xx, yy, size, roll * (1 - handoff), yaw * (1 - handoff),
                pitch * (1 - handoff), shine, (float)ease(ms / 700.));
    }

    private static void drawTile(Graphics2D parent, BufferedImage tile, double x, double y, double size,
                                 double roll, double yaw, double pitch, double shine, float opacity) {
        Graphics2D g = (Graphics2D) parent.create();
        try {
            g.setComposite(AlphaComposite.SrcOver.derive(opacity));
            g.translate(x, y);
            g.rotate(roll);
            // Small affine projection approximates a gentle 3D tilt without a GPU dependency.
            g.shear(yaw, pitch);
            g.scale(size / tile.getWidth() * Math.cos(yaw), size / tile.getHeight() * Math.cos(pitch));
            g.translate(-tile.getWidth() / 2., -tile.getHeight() / 2.);
            g.drawImage(tile, 0, 0, null);
            if (shine >= 0 && shine <= 1) {
                double side = tile.getWidth();
                g.clip(new RoundRectangle2D.Double(0, 0, side, side, side * .43, side * .43));
                float sweep = (float)(-side + shine * side * 3);
                g.setPaint(new LinearGradientPaint(sweep - 80, 0, sweep + 100, (float)side,
                        new float[]{0,.5f,1}, new Color[]{new Color(210,236,255,0),new Color(229,243,255,94),new Color(210,236,255,0)}));
                g.fill(new Rectangle2D.Double(0, 0, side, side));
            }
        } finally { g.dispose(); }
    }

    static BufferedImage loadTile(String path) throws IOException {
        try (var stream = CoopStartupAnimation.class.getResourceAsStream(path)) {
            if (stream == null) throw new IOException("Startup artwork missing");
            BufferedImage input = ImageIO.read(stream);
            if (input == null) throw new IOException("Invalid startup artwork");
            return prepareTile(input);
        }
    }

    static BufferedImage prepareTile(BufferedImage input) {
        BufferedImage tile = new BufferedImage(320, 320, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = tile.createGraphics();
        try {
            quality(g);
            Shape mask = new RoundRectangle2D.Double(1, 1, 318, 318, 68, 68);
            g.clip(mask);
            double fill = Math.max(320. / input.getWidth(), 320. / input.getHeight());
            double w = input.getWidth() * fill, h = input.getHeight() * fill;
            g.drawImage(input, (int)((320 - w) / 2), (int)((320 - h) / 2), (int)w, (int)h, null);
            g.setPaint(new GradientPaint(0, 0, new Color(202,216,255,28), 320, 320, new Color(166,145,224,20)));
            g.fill(mask);
            g.setClip(null);
            g.setColor(new Color(227,234,255,190));
            g.setStroke(new BasicStroke(2));
            g.draw(mask);
        } finally { g.dispose(); }
        return tile;
    }

    static BufferedImage makeHalo() {
        BufferedImage image = new BufferedImage(660, 470, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setPaint(new RadialGradientPaint(300, 225, 280, new float[]{0,.45f,1},
                    new Color[]{new Color(169,151,229,31),new Color(158,179,228,15),new Color(159,195,233,0)}));
            g.fillRect(0, 0, 660, 470);
        } finally { g.dispose(); }
        return image;
    }

    private static void centered(Graphics2D g, String value, double x, double baseline) {
        g.drawString(value, (float)(x - g.getFontMetrics().stringWidth(value) / 2.), (float)baseline);
    }
    private static void quality(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
    }
}
