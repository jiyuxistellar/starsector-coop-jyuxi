package coop.launcher;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.UIManager;

import com.formdev.flatlaf.FlatLightLaf;
import com.formdev.flatlaf.FlatLaf;

import org.apache.log4j.Logger;

/**
 * The launcher's visual system: quiet light neutrals, precise typography, generous spacing, and
 * a focused blue action colour. The feel is premium and restrained without copying any specific
 * website layout. All visual tokens live here so behaviour stays independent of the skin.
 */
final class CoopTheme {

    private static final Logger LOG = Logger.getLogger(CoopTheme.class);

    // A warm-neutral canvas, white surfaces, graphite text, and a restrained system blue.
    static final Color BG = hex("#f5f5f7");
    static final Color CARD = hex("#ffffff");
    static final Color CARD_BORDER = hex("#dedee3");
    static final Color FIELD = hex("#ffffff");
    static final Color TEXT = hex("#1d1d1f");
    static final Color MUTED = hex("#6e6e73");
    static final Color ACCENT = hex("#0071e3");
    static final Color ACCENT_HOVER = hex("#0077ed");
    static final Color ACCENT_PRESSED = hex("#005bb5");
    static final Color ON_ACCENT = hex("#ffffff");
    static final Color OK = hex("#248a3d");
    static final Color WARN = hex("#9a6700");
    static final Color FAIL = hex("#c62828");
    static final Color INFO = hex("#6e6e73");

    static final int CARD_ARC = 16;

    /** Text used to validate the font's Chinese glyph coverage before assigning it to Swing. */
    static final String CJK_GLYPH_PROBE = "简体中文联机战役舰队设置打开星际共航启动器退出桥接服务（游戏继续运行）显示模拟日志检查连接房主加入保存错误警告提示确认取消【诊断】：，。ABC0123";

    private static volatile String uiFontFamily;

    private CoopTheme() {
    }

    /** Installs the launcher's light, low-noise theme before any component exists. */
    static void install() {
        Map<String, String> extra = new HashMap<>();
        extra.put("@background", "#f5f5f7");
        extra.put("@foreground", "#1d1d1f");
        extra.put("@accentColor", "#0071e3");
        FlatLaf.setGlobalExtraDefaults(extra);
        if (!FlatLightLaf.setup()) {
            LOG.warn("FlatLaf did not install; the window will use the default look and feel");
        }
        // Softer radii and a little more vertical room make the UI feel deliberate rather than dense.
        UIManager.put("Component.arc", 12);
        UIManager.put("Button.arc", 12);
        UIManager.put("TextComponent.arc", 10);
        UIManager.put("ComboBox.arc", 10);
        UIManager.put("Component.focusWidth", 2);
        UIManager.put("Component.minimumHeight", 32);
        UIManager.put("Component.innerFocusWidth", 0);
        UIManager.put("Component.borderColor", CARD_BORDER);
        UIManager.put("Component.disabledBorderColor", CARD_BORDER);
        UIManager.put("Component.focusColor", ACCENT);
        UIManager.put("Component.focusedBorderColor", ACCENT);
        UIManager.put("Button.default.background", ACCENT);
        UIManager.put("Button.default.foreground", ON_ACCENT);
        UIManager.put("Button.default.focusedBackground", ACCENT_HOVER);
        UIManager.put("Button.default.hoverBackground", ACCENT_HOVER);
        UIManager.put("TextField.background", FIELD);
        UIManager.put("PasswordField.background", FIELD);
        UIManager.put("FormattedTextField.background", FIELD);
        UIManager.put("Spinner.background", FIELD);
        UIManager.put("ComboBox.background", FIELD);
        UIManager.put("ComboBox.buttonBackground", FIELD);
        UIManager.put("TextArea.background", FIELD);
        UIManager.put("PasswordField.showRevealButton", true);
        UIManager.put("ScrollBar.showButtons", false);
        UIManager.put("ScrollBar.width", 10);
        UIManager.put("ScrollBar.thumbArc", 999);
        UIManager.put("ScrollBar.thumbInsets", new Insets(2, 2, 2, 2));
        UIManager.put("ScrollBar.track", BG);
        UIManager.put("ToolTip.background", CARD);
        UIManager.put("ToolTip.border", BorderFactory.createLineBorder(CARD_BORDER));
        UIManager.put("OptionPane.background", CARD);
        UIManager.put("Panel.background", BG);
        UIManager.put("Label.foreground", TEXT);
        UIManager.put("TextArea.foreground", TEXT);
        UIManager.put("TextArea.background", CARD);
        UIManager.put("CheckBox.background", CARD);
        UIManager.put("CheckBox.foreground", TEXT);
        UIManager.put("TabbedPane.background", BG);
        UIManager.put("TabbedPane.foreground", TEXT);
        UIManager.put("TabbedPane.selectedBackground", CARD);
        UIManager.put("Separator.foreground", CARD_BORDER);
        // Do not pin the UI to Segoe UI: it does not contain Chinese glyphs, and some bundled
        // Windows JRE/font configurations do not fall back from a physical font, producing tofu.
        // Prefer a known CJK-capable installed font; the logical Dialog font is the final composite
        // fallback so glyphs can be resolved from the user's installed language fonts.
        uiFontFamily = selectCjkCapableFontFamily();
        Font base = UIManager.getFont("Label.font");
        int fontSize = base == null ? 13 : Math.max(12, base.getSize());
        Font regular = new Font(uiFontFamily, Font.PLAIN, fontSize);
        Font medium = new Font(uiFontFamily, Font.BOLD, fontSize);
        int cjkMissingAt = regular.canDisplayUpTo(CJK_GLYPH_PROBE);
        LOG.info("Launcher UI font selected: " + uiFontFamily + "; CJK glyph test="
                + (cjkMissingAt < 0 ? "PASS" : "FAIL at index " + cjkMissingAt));
        if (cjkMissingAt >= 0) {
            LOG.warn("No installed UI font could display the complete Simplified Chinese probe. "
                    + "Install a Chinese-capable system font and restart the Coop launcher.");
        }
        UIManager.put("defaultFont", regular);
        UIManager.put("Label.font", regular);
        UIManager.put("Button.font", regular);
        UIManager.put("ToggleButton.font", regular);
        UIManager.put("TextField.font", regular);
        UIManager.put("PasswordField.font", regular);
        UIManager.put("TextArea.font", regular);
        UIManager.put("ComboBox.font", regular);
        UIManager.put("CheckBox.font", regular);
        UIManager.put("RadioButton.font", regular);
        UIManager.put("TabbedPane.font", medium);
        UIManager.put("Table.font", regular);
        UIManager.put("TableHeader.font", medium);
        for (String key : new String[]{"Menu.font", "MenuItem.font", "PopupMenu.font",
                "CheckBoxMenuItem.font", "RadioButtonMenuItem.font", "ToolTip.font",
                "OptionPane.font", "OptionPane.messageFont", "OptionPane.buttonFont"})
            UIManager.put(key, regular);
    }

    /**
     * Selects an actually installed font that can render Simplified Chinese, rather than assuming
     * that a Latin-oriented physical font will trigger glyph fallback in every bundled JRE.
     *
     * <p>Package-private so regression tests can assert real glyph coverage on the test host.
     */
    static String selectCjkCapableFontFamily() {
        String[] installed = GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getAvailableFontFamilyNames(Locale.ROOT);
        Map<String, String> byLowerCase = new LinkedHashMap<>();
        for (String family : installed) {
            byLowerCase.putIfAbsent(family.toLowerCase(Locale.ROOT), family);
        }
        String[] preferred = {
                "Microsoft YaHei UI", "Microsoft YaHei", "微软雅黑 UI", "微软雅黑",
                "PingFang SC", "苹方-简", "Hiragino Sans GB", "冬青黑体简体中文",
                "Noto Sans CJK SC", "Source Han Sans SC", "思源黑体 CN",
                "SimHei", "黑体", "SimSun", "宋体", "WenQuanYi Zen Hei", "文泉驿微米黑"
        };
        for (String candidate : preferred) {
            String actual = byLowerCase.get(candidate.toLowerCase(Locale.ROOT));
            if (actual == null) {
                continue;
            }
            Font font = new Font(actual, Font.PLAIN, 13);
            if (font.canDisplayUpTo(CJK_GLYPH_PROBE) < 0) {
                return actual;
            }
        }

        // Native AWT menus need a physical CJK font where one is installed;
        // Java composite glyph coverage alone does not ensure native peer mapping.
        for (String family : installed) {
            if (family.equalsIgnoreCase(Font.DIALOG) || family.equalsIgnoreCase(Font.DIALOG_INPUT)
                    || family.equalsIgnoreCase(Font.MONOSPACED) || family.equalsIgnoreCase(Font.SERIF)
                    || family.equalsIgnoreCase(Font.SANS_SERIF)) continue;
            if (new Font(family, Font.PLAIN, 13).canDisplayUpTo(CJK_GLYPH_PROBE) < 0) {
                return family;
            }
        }
        return Font.DIALOG;
    }

    /** Preserve CJK monospacing when available; never force a Latin-only log font. */
    static Font logFont(int size) {
        String[] installed = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames(Locale.ROOT);
        for (String preferred : new String[]{"Noto Sans Mono CJK SC", "Sarasa Mono SC", "Sarasa Term SC"})
            for (String actual : installed)
                if (actual.equalsIgnoreCase(preferred)) {
                    Font font = new Font(actual, Font.PLAIN, size);
                    if (font.canDisplayUpTo(CJK_GLYPH_PROBE) < 0) return font;
                }
        Font logical = new Font(Font.MONOSPACED, Font.PLAIN, size);
        return logical.canDisplayUpTo(CJK_GLYPH_PROBE) < 0 ? logical : uiFont(Font.PLAIN, size);
    }

    /** Returns a UI font with a family selected for Chinese glyph coverage. */
    static Font uiFont(int style, int size) {
        String family = uiFontFamily;
        if (family == null) {
            family = selectCjkCapableFontFamily();
        }
        return new Font(family, style, size);
    }

    // ---- surfaces -------------------------------------------------------------------------------

    /** A rounded card with a title row and a body panel the caller fills. */
    static final class Card extends JPanel {

        final JPanel header = new JPanel(new GridBagLayout());
        final JPanel body = new JPanel();
        final JLabel titleLabel;
        final JPanel trailing = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));

        Card(String title) {
            this(title, false);
        }

        Card(String title, boolean compact) {
            setOpaque(false);
            setLayout(new GridBagLayout());
            setBorder(compact ? BorderFactory.createEmptyBorder(10, 14, 10, 14)
                    : BorderFactory.createEmptyBorder(16, 18, 16, 18));

            header.setOpaque(false);
            titleLabel = new JLabel(title);
            titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD, titleLabel.getFont().getSize() + 3f));
            titleLabel.setForeground(TEXT);
            trailing.setOpaque(false);
            GridBagConstraints c = new GridBagConstraints();
            c.gridx = 0;
            c.gridy = 0;
            c.anchor = GridBagConstraints.WEST;
            c.weightx = 1;
            c.fill = GridBagConstraints.HORIZONTAL;
            header.add(titleLabel, c);
            c.gridx = 1;
            c.weightx = 0;
            c.fill = GridBagConstraints.NONE;
            c.anchor = GridBagConstraints.EAST;
            header.add(trailing, c);

            body.setOpaque(false);
            body.setLayout(new GridBagLayout());

            c = new GridBagConstraints();
            c.gridx = 0;
            c.gridy = 0;
            c.weightx = 1;
            c.fill = GridBagConstraints.HORIZONTAL;
            c.insets = new Insets(0, 0, compact ? 6 : 12, 0);
            add(header, c);
            c.gridy = 1;
            c.insets = new Insets(0, 0, 0, 0);
            add(body, c);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                // Very restrained layered shadow: depth is present, but the canvas stays calm.
                g2.setColor(new Color(29, 29, 31, 7));
                g2.fillRoundRect(1, 3, getWidth() - 2, getHeight() - 3, CARD_ARC + 2, CARD_ARC + 2);
                g2.setColor(new Color(29, 29, 31, 5));
                g2.fillRoundRect(1, 2, getWidth() - 2, getHeight() - 3, CARD_ARC + 2, CARD_ARC + 2);
                g2.setColor(CARD);
                g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 2, CARD_ARC, CARD_ARC);
                g2.setColor(CARD_BORDER);
                g2.setStroke(new BasicStroke(1f));
                g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 2, CARD_ARC, CARD_ARC);
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    /** An inline icon and label for the persistent installation status. */
    static final class StatusLabel extends JLabel {
        StatusLabel(String text, Color color) {
            setFont(getFont().deriveFont(getFont().getSize() - 1f));
            setIconTextGap(com.formdev.flatlaf.util.UIScale.scale(6));
            set(text, color);
        }

        void set(String text, Color color) {
            setText(text);
            setForeground(color);
            setIcon(CoopIcons.of(color.equals(OK) ? CoopIcons.Symbol.CHECK
                    : color.equals(WARN) || color.equals(FAIL) ? CoopIcons.Symbol.ALERT
                    : CoopIcons.Symbol.MINUS));
        }
    }

    /** A pill with a coloured dot and a short connection result. */
    static final class Chip extends JLabel {

        private Color dot = INFO;

        Chip(String text, Color dot) {
            super(text);
            this.dot = dot;
            setOpaque(false);
            setForeground(TEXT);
            setBorder(BorderFactory.createEmptyBorder(4, 22, 4, 12));
            setFont(getFont().deriveFont((float) getFont().getSize() - 0.5f));
        }

        void set(String text, Color color) {
            setText(text);
            this.dot = color;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int arc = getHeight() - 1;
                g2.setColor(hex("#f0f0f5"));
                g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
                g2.setColor(CARD_BORDER);
                g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
                int d = 8;
                int y = (getHeight() - d) / 2;
                g2.setColor(dot);
                g2.fillOval(9, y, d, d);
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    /** A small coloured circle used in front of each install row. */
    static final class Dot extends JComponent {

        private Color color;

        Dot(Color color) {
            this.color = color;
            setPreferredSize(new Dimension(10, 10));
            setMinimumSize(new Dimension(10, 10));
        }

        void set(Color color) {
            this.color = color;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                int d = Math.min(getWidth(), getHeight());
                g2.fillOval((getWidth() - d) / 2, (getHeight() - d) / 2, d, d);
            } finally {
                g2.dispose();
            }
        }
    }

    // ---- factories ------------------------------------------------------------------------------

    static JLabel muted(String text) {
        JLabel label = new JLabel(text);
        label.setForeground(MUTED);
        return label;
    }

    static JLabel small(String text) {
        JLabel label = muted(text);
        label.setFont(label.getFont().deriveFont((float) label.getFont().getSize() - 1f));
        return label;
    }

    /** Sentence-case labels remain readable at the default desktop scale. */
    static JLabel fieldLabel(String text) {
        JLabel label = new JLabel(text);
        label.setForeground(TEXT);
        label.setFont(label.getFont().deriveFont(Font.BOLD));
        return label;
    }

    static JTextField textField(String placeholder) {
        JTextField field = new JTextField();
        field.setColumns(8);
        field.putClientProperty("JTextField.placeholderText", placeholder);
        field.setForeground(TEXT);
        field.setCaretColor(TEXT);
        inputHeight(field);
        return field;
    }

    static JPasswordField passwordField(String placeholder) {
        JPasswordField field = new JPasswordField();
        field.setColumns(8);
        field.putClientProperty("JTextField.placeholderText", placeholder);
        field.setForeground(TEXT);
        field.setCaretColor(TEXT);
        inputHeight(field);
        return field;
    }

    static void inputHeight(JComponent field) {
        Dimension preferred = field.getPreferredSize();
        preferred.height = Math.max(preferred.height, com.formdev.flatlaf.util.UIScale.scale(32));
        field.setPreferredSize(preferred);
        Dimension minimum = field.getMinimumSize();
        minimum.height = preferred.height;
        field.setMinimumSize(minimum);
    }

    private static Component labelTarget(Component component) {
        if (component instanceof javax.swing.text.JTextComponent
                || component instanceof javax.swing.JComboBox<?> || component instanceof javax.swing.JSpinner) {
            return component;
        }
        if (component instanceof java.awt.Container container) {
            for (Component child : container.getComponents()) {
                Component target = labelTarget(child);
                if (target != null) {
                    return target;
                }
            }
        }
        return null;
    }

    /** The one blue button: the primary action for the current screen. */
    static JButton primary(String text) {
        JButton button = new JButton(text);
        button.putClientProperty("FlatLaf.style",
                "background: #0071e3; foreground: #ffffff; hoverBackground: #0077ed;"
                        + " pressedBackground: #005bb5; disabledBackground: #d2d2d7;"
                        + " disabledText: #6e6e73; borderWidth: 0; focusWidth: 2; arc: 12;"
                        + " margin: 9,20,9,20");
        button.setFont(button.getFont().deriveFont(Font.BOLD, (float) button.getFont().getSize() + 1f));
        return button;
    }

    /** A bordered secondary button. */
    static JButton secondary(String text) {
        JButton button = new JButton(text);
        button.putClientProperty("FlatLaf.style",
                "background: #f5f5f7; foreground: #1d1d1f; hoverBackground: #e8e8ed;"
                        + " pressedBackground: #d2d2d7; borderColor: #dedee3;"
                        + " focusedBorderColor: #0071e3; arc: 12; margin: 6,16,6,16");
        return button;
    }

    /** A borderless button for the low-key actions (refresh, open folder, toggles). */
    static JButton ghost(String text) {
        JButton button = new JButton(text);
        button.putClientProperty("JButton.buttonType", "toolBarButton");
        button.putClientProperty("FlatLaf.style",
                "toolbar.hoverBackground: #e8e8ed; toolbar.pressedBackground: #d2d2d7;"
                        + " margin: 7,12,7,12; arc: 10");
        button.setForeground(MUTED);
        return button;
    }

    /** A button that lives inside a text field's trailing slot. */
    static JButton inline(String text) {
        JButton button = new JButton(text);
        button.putClientProperty("JButton.buttonType", "toolBarButton");
        button.putClientProperty("FlatLaf.style",
                "toolbar.hoverBackground: #e8e8ed; margin: 3,8,3,8; arc: 10");
        button.setForeground(ACCENT);
        return button;
    }

    static JToggleButton segment(String text) {
        JToggleButton button = new JToggleButton(text);
        button.putClientProperty("FlatLaf.style",
                "background: #f0f0f5; foreground: #6e6e73; hoverBackground: #e8e8ed;"
                        + " selectedBackground: #ffffff; selectedForeground: #1d1d1f;"
                        + " pressedBackground: #d2d2d7; borderWidth: 0; focusWidth: 1; arc: 10;"
                        + " margin: 8,22,8,22");
        button.setFont(button.getFont().deriveFont(Font.BOLD));
        button.setForeground(MUTED);
        button.addItemListener(event -> button.setForeground(button.isSelected() ? TEXT : MUTED));
        return button;
    }

    /** A wrapping, read-only, muted paragraph that never clips a long sentence. */
    static JTextArea paragraph(String text) {
        JTextArea area = new JTextArea(text);
        area.setEditable(false);
        area.setFocusable(false);
        area.setOpaque(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setForeground(MUTED);
        area.setBorder(BorderFactory.createEmptyBorder());
        area.setFont(UIManager.getFont("Label.font"));
        return area;
    }

    static void trailing(JTextField field, JComponent component) {
        field.putClientProperty("JTextField.trailingComponent", component);
    }

    static Component vgap(int px) {
        return Box.createVerticalStrut(px);
    }

    static Component hgap(int px) {
        return Box.createHorizontalStrut(px);
    }

    static Color statusColor(CoopInstallCheck.Status status) {
        return switch (status) {
            case OK -> OK;
            case INFO -> INFO;
            case WARN -> WARN;
            case FAIL -> FAIL;
        };
    }

    static Color hex(String value) {
        return Color.decode(value);
    }

    /** A {@link FlowLayout} whose preferred height accounts for wrapped rows. */
    static final class WrapLayout extends FlowLayout {

        WrapLayout(int hgap, int vgap) {
            super(FlowLayout.LEFT, hgap, vgap);
        }

        @Override
        public Dimension preferredLayoutSize(java.awt.Container target) {
            return layoutSize(target, true);
        }

        @Override
        public Dimension minimumLayoutSize(java.awt.Container target) {
            Dimension minimum = layoutSize(target, false);
            minimum.width -= getHgap() + 1;
            return minimum;
        }

        private Dimension layoutSize(java.awt.Container target, boolean preferred) {
            synchronized (target.getTreeLock()) {
                java.awt.Container container = target;
                while (container.getSize().width == 0 && container.getParent() != null) {
                    container = container.getParent();
                }
                int targetWidth = container.getSize().width;
                if (targetWidth == 0) {
                    targetWidth = Integer.MAX_VALUE;
                }
                Insets insets = target.getInsets();
                int horizontalInsetsAndGap = insets.left + insets.right + getHgap() * 2;
                int maxWidth = targetWidth - horizontalInsetsAndGap;
                Dimension dim = new Dimension(0, 0);
                int rowWidth = 0;
                int rowHeight = 0;
                for (int i = 0; i < target.getComponentCount(); i++) {
                    Component m = target.getComponent(i);
                    if (!m.isVisible()) {
                        continue;
                    }
                    Dimension d = preferred ? m.getPreferredSize() : m.getMinimumSize();
                    if (rowWidth + d.width > maxWidth) {
                        addRow(dim, rowWidth, rowHeight);
                        rowWidth = 0;
                        rowHeight = 0;
                    }
                    if (rowWidth != 0) {
                        rowWidth += getHgap();
                    }
                    rowWidth += d.width;
                    rowHeight = Math.max(rowHeight, d.height);
                }
                addRow(dim, rowWidth, rowHeight);
                dim.width += horizontalInsetsAndGap;
                dim.height += insets.top + insets.bottom + getVgap() * 2;
                return dim;
            }
        }

        private void addRow(Dimension dim, int rowWidth, int rowHeight) {
            dim.width = Math.max(dim.width, rowWidth);
            if (dim.height > 0) {
                dim.height += getVgap();
            }
            dim.height += rowHeight;
        }
    }

    /** A panel for a vertical scroll pane: as wide as the viewport, as tall as it needs. */
    static final class ScrollColumn extends JPanel implements javax.swing.Scrollable {

        ScrollColumn() {
            super(new java.awt.BorderLayout());
            setOpaque(false);
        }

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(java.awt.Rectangle visible, int orientation, int dir) {
            return 24;
        }

        @Override
        public int getScrollableBlockIncrement(java.awt.Rectangle visible, int orientation, int dir) {
            return visible.height;
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        @Override
        public boolean getScrollableTracksViewportHeight() {
            return false;
        }
    }

    // ---- form grid ------------------------------------------------------------------------------

    /**
     * Two-column form layout over a {@link GridBagLayout}: each cell is a label above its field, and
     * a cell may span both columns. Weights are set so fields stretch and never collapse.
     */
    static final class Form {

        private final JPanel target;
        private int row;

        Form(JPanel target) {
            this.target = target;
            target.setLayout(new GridBagLayout());
        }

        void pair(String leftLabel, JComponent left, String rightLabel, JComponent right) {
            add(cell(leftLabel, left), 0, 1, 0.5, new Insets(0, 0, 10, 6));
            add(cell(rightLabel, right), 1, 1, 0.5, new Insets(0, 6, 10, 0));
            row++;
        }

        void full(String label, JComponent component) {
            add(cell(label, component), 0, 2, 1.0, new Insets(0, 0, 10, 0));
            row++;
        }

        void raw(JComponent component) {
            add(component, 0, 2, 1.0, new Insets(0, 0, 0, 0));
            row++;
        }

        private JPanel cell(String label, JComponent component) {
            JPanel cell = new JPanel(new GridBagLayout());
            cell.setOpaque(false);
            GridBagConstraints c = new GridBagConstraints();
            c.gridx = 0;
            c.gridy = 0;
            c.weightx = 1;
            c.anchor = GridBagConstraints.WEST;
            c.fill = GridBagConstraints.HORIZONTAL;
            c.insets = new Insets(0, 2, 4, 0);
            if (label != null) {
                JLabel fieldLabel = fieldLabel(label);
                Component target = labelTarget(component);
                fieldLabel.setLabelFor(target == null ? component : target);
                cell.add(fieldLabel, c);
                c.gridy = 1;
            }
            c.insets = new Insets(0, 0, 0, 0);
            cell.add(component, c);
            return cell;
        }

        private void add(JComponent component, int x, int span, double weight, Insets insets) {
            GridBagConstraints c = new GridBagConstraints();
            c.gridx = x;
            c.gridy = row;
            c.gridwidth = span;
            c.weightx = weight;
            c.fill = GridBagConstraints.HORIZONTAL;
            c.anchor = GridBagConstraints.NORTHWEST;
            c.insets = insets;
            target.add(component, c);
        }
    }
}
