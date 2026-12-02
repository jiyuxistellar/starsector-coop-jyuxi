package coop.launcher;

import java.awt.*;
import java.awt.event.*;
import java.util.Objects;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.plaf.basic.BasicButtonUI;

/** One tray's Java2D-painted menu. No native AWT menu peer ever draws its captions. */
final class CoopSwingTrayMenu implements AutoCloseable {
    private final AtomicBoolean closed = new AtomicBoolean();
    private final JPanel panel = new JPanel(new GridLayout(0, 1));
    private final JButton[] buttons;
    private JDialog window;
    private boolean observingOutsideClicks;
    private final AWTEventListener outsideClick = event -> {
        if (event instanceof MouseEvent mouse && mouse.getID() == MouseEvent.MOUSE_PRESSED
                && window != null && window.isVisible() && mouse.getSource() instanceof Component source
                && !SwingUtilities.isDescendingFrom(source, window)) dismissOnEdt();
    };

    static CoopSwingTrayMenu create(Font font, String openCaption, String exitCaption,
                                   Runnable open, Runnable exit) {
        if (EventQueue.isDispatchThread()) return new CoopSwingTrayMenu(font, openCaption, exitCaption, open, exit);
        FutureTask<CoopSwingTrayMenu> task = new FutureTask<>(
                () -> new CoopSwingTrayMenu(font, openCaption, exitCaption, open, exit));
        try { EventQueue.invokeAndWait(task); return task.get(); }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new IllegalStateException(failure); }
        catch (Exception failure) { throw new IllegalStateException("Cannot create tray menu", failure); }
    }

    private CoopSwingTrayMenu(Font font, String openCaption, String exitCaption, Runnable open, Runnable exit) {
        Objects.requireNonNull(font); Objects.requireNonNull(open); Objects.requireNonNull(exit);
        panel.setFont(font); panel.setBackground(Color.WHITE);
        panel.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(new Color(0xbfc4ca)), new EmptyBorder(4, 4, 4, 4)));
        buttons = new JButton[] { button(openCaption, font, open), button(exitCaption, font, exit) };
        for (JButton button : buttons) panel.add(button);
        panel.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "dismiss");
        panel.getActionMap().put("dismiss", new AbstractAction() { public void actionPerformed(ActionEvent event) { dismiss(); } });
        for (int i = 0; i < buttons.length; i++) {
            final int current = i;
            for (int direction : new int[] {-1, 1}) {
                String key = direction < 0 ? "previous-item" : "next-item";
                buttons[i].getInputMap().put(KeyStroke.getKeyStroke(direction < 0 ? KeyEvent.VK_UP : KeyEvent.VK_DOWN, 0), key);
                buttons[i].getActionMap().put(key, new AbstractAction() { public void actionPerformed(ActionEvent event) {
                    if (!closed.get()) buttons[Math.floorMod(current + direction, buttons.length)].requestFocusInWindow();
                } });
            }
        }
    }

    private JButton button(String caption, Font font, Runnable action) {
        JButton button = new JButton(Objects.requireNonNull(caption));
        // BasicButtonUI paints text through Java2D using this exact font. Native menu font
        // conversion in the Windows tray popup is deliberately not part of this path.
        button.setUI(new BasicButtonUI()); button.setFont(font); button.setForeground(new Color(0x1d1d1f));
        button.setBackground(Color.WHITE); button.setHorizontalAlignment(SwingConstants.LEFT);
        button.setBorder(new EmptyBorder(8, 14, 8, 14)); button.setFocusPainted(true);
        button.setOpaque(true); button.setRolloverEnabled(true);
        button.addChangeListener(event -> button.setBackground(button.getModel().isRollover() || button.hasFocus()
                ? new Color(0xeaf3ff) : Color.WHITE));
        button.addActionListener(event -> {
            if (closed.get()) return;
            dismissOnEdt(); action.run();
        });
        button.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "activate");
        button.getActionMap().put("activate", new AbstractAction() { public void actionPerformed(ActionEvent event) {
            if (!closed.get()) button.doClick(0);
        } });
        return button;
    }

    JPanel content() { return panel; }
    boolean isClosed() { return closed.get(); }
    boolean hasWindow() { return window != null; }

    MouseListener triggerListener() {
        return new MouseAdapter() {
            private void popup(MouseEvent event, boolean released) {
                if (event.isPopupTrigger() || released && event.getButton() == MouseEvent.BUTTON3)
                    showAt(new Point(event.getXOnScreen(), event.getYOnScreen()));
            }
            @Override public void mousePressed(MouseEvent event) { popup(event, false); }
            @Override public void mouseReleased(MouseEvent event) { popup(event, true); }
        };
    }

    void showAt(Point requested) {
        Point anchor = new Point(Objects.requireNonNull(requested));
        onEdt(() -> {
            if (closed.get() || GraphicsEnvironment.isHeadless()) return;
            try {
                if (window == null) {
                    window = new JDialog((Frame) null);
                    window.setUndecorated(true); window.setType(Window.Type.POPUP);
                    window.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
                    window.setAlwaysOnTop(true); window.setAutoRequestFocus(true);
                    window.setContentPane(panel);
                    window.addWindowFocusListener(new WindowAdapter() {
                        @Override public void windowLostFocus(WindowEvent event) { dismissOnEdt(); }
                    });
                }
                window.pack(); Rectangle placed = placement(anchor, window.getSize(), usableScreen(anchor));
                window.setBounds(placed);
                if (!observingOutsideClicks) {
                    Toolkit.getDefaultToolkit().addAWTEventListener(outsideClick, AWTEvent.MOUSE_EVENT_MASK);
                    observingOutsideClicks = true;
                }
                window.setVisible(true); window.toFront(); window.requestFocus();
                buttons[0].requestFocusInWindow();
            } catch (RuntimeException | LinkageError failure) {
                dismissOnEdt(); if (window != null) { window.dispose(); window = null; }
                System.out.println("托盘菜单暂时无法显示；可从浏览器继续使用启动器。");
            }
        });
    }

    static Rectangle placement(Point anchor, Dimension requested, Rectangle usable) {
        if (usable.width < 1 || usable.height < 1) throw new IllegalArgumentException("Empty tray display area");
        int width = Math.max(1, Math.min(requested.width, usable.width));
        int height = Math.max(1, Math.min(requested.height, usable.height));
        long x = anchor.x, y = anchor.y;
        if (x + width > (long) usable.x + usable.width) x -= width;
        if (y + height > (long) usable.y + usable.height) y -= height;
        x = Math.max(usable.x, Math.min(x, (long) usable.x + usable.width - width));
        y = Math.max(usable.y, Math.min(y, (long) usable.y + usable.height - height));
        return new Rectangle((int) x, (int) y, width, height);
    }

    private static Rectangle usableScreen(Point anchor) {
        GraphicsEnvironment graphics = GraphicsEnvironment.getLocalGraphicsEnvironment();
        GraphicsConfiguration chosen = graphics.getDefaultScreenDevice().getDefaultConfiguration();
        for (GraphicsDevice device : graphics.getScreenDevices()) for (GraphicsConfiguration config : device.getConfigurations())
            if (config.getBounds().contains(anchor)) chosen = config;
        Rectangle bounds = new Rectangle(chosen.getBounds()); Insets insets = Toolkit.getDefaultToolkit().getScreenInsets(chosen);
        bounds.x += insets.left; bounds.y += insets.top;
        bounds.width -= insets.left + insets.right; bounds.height -= insets.top + insets.bottom;
        return bounds;
    }

    void dismiss() { onEdt(this::dismissOnEdt); }
    private void dismissOnEdt() {
        if (observingOutsideClicks) {
            Toolkit.getDefaultToolkit().removeAWTEventListener(outsideClick); observingOutsideClicks = false;
        }
        if (window != null) window.setVisible(false);
    }
    private static void onEdt(Runnable action) {
        if (EventQueue.isDispatchThread()) action.run(); else EventQueue.invokeLater(action);
    }
    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        onEdt(() -> {
            dismissOnEdt(); for (JButton button : buttons) button.setEnabled(false);
            if (window != null) { window.dispose(); window = null; }
        });
    }
}
