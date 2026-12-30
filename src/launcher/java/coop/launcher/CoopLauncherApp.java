package coop.launcher;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.GridLayout;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Container;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.LayoutManager;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JDialog;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JTabbedPane;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.SwingConstants;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

import org.apache.log4j.Logger;

import coop.config.CoopOptionsRegistry;
import coop.launcher.CoopTheme.Card;
import coop.launcher.CoopTheme.Chip;
import coop.launcher.CoopTheme.Dot;
import coop.launcher.CoopTheme.Form;
import coop.net.CoopConnectionDoctor;
import coop.net.CoopPortMapper;

/**
 * Phase 31: the co-op launcher window.
 *
 * <p>It invents no configuration of its own. Every field is a key that already resolves through
 * {@code CoopOptionsStore}, and pressing Launch writes them to
 * {@code saves/common/coop_options.json.data} and starts {@code starsector.exe}. The two things the
 * mod itself cannot reach - the {@code coop-forks.jar} classpath entry in {@code vmparams} and the
 * mod tick in {@code enabled_mods.json} - get a <b>Fix</b> button on their install row that applies
 * the edit ({@link CoopInstallFixer}), with the manual instructions kept on the row and in
 * {@code INSTALL.md} for the installs where the write is refused.
 *
 * <p>Engine-free by construction: this source set is compiled without {@code starfarer.api.jar} on
 * the classpath. The mod classes it does reuse ({@link CoopPortMapper},
 * {@link CoopConnectionDoctor}, {@link CoopOptionsRegistry}) do not link to the game API.
 *
 * <p>The compact setup screen keeps the role switch and launch bar in place. Campaign,
 * connection, installation and settings details live in owned windows; the modeless log window
 * can stay open during play without resizing setup.
 */
public final class CoopLauncherApp {

    private static final Logger LOG = Logger.getLogger(CoopLauncherApp.class);
    private static final String WINDOW_TITLE = "星际共航 · 老版本 Windows 启动器";

    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss");

    /**
     * The adopt-campaign checkbox's label. Public and named because the mod quotes it back at the
     * player: the seed-lock desync dialog tells a guest whose save is from another campaign to tick
     * this exact box, and advice that names a control the player cannot find is worse than none.
     *
     * <p>The mod cannot import this class (the launcher source set is compiled without the game API,
     * so the dependency only goes one way), so {@code coop.ui.CoopDesyncDialog} keeps its own copy and
     * {@code CoopLauncherAppTest} fails if the two ever drift.
     */
    public static final String ADOPT_CAMPAIGN_LABEL = "重新开始并加入房主当前战役（加入者）";

    /**
     * Star ages, spelled out because {@code StarAge} lives in {@code starfarer.api.jar} and the
     * launcher is compiled without it. The mod validates the value again
     * ({@code CoopNewGameChoices.parseStarAge}) and warns rather than crashing if this list ever
     * drifts from the engine's.
     */
    private static final List<String> STAR_AGES = List.of("young", "average", "old", "mixed");

    private static final List<String> SECTOR_SIZES = List.of("small", "normal");
    private static final String DEFAULT_SECTOR_SIZE = "normal";
    private static final String DEFAULT_STAR_AGE = "mixed";

    private static final int DEFAULT_PORT = 7777;
    private static final long CHECK_TIMEOUT_MILLIS = 20_000L;
    private static final int CHECK_TICK_MILLIS = 50;

    private final ExecutorService background =
            Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "coop-launcher-worker");
                thread.setDaemon(true);
                return thread;
            });

    private CoopInstallLayout layout;
    private CoopLauncherConfig config;
    private String launcherVersion = "dev";

    private JFrame frame;

    // header
    private JToggleButton hostSegment;
    private JToggleButton guestSegment;
    private JButton updateChip;

    // session card
    private JPanel sessionCard;
    private JPanel sessionBody;
    private JPanel hostForm;
    private JPanel guestForm;
    private JTextField hostPortField;
    private JPasswordField hostPasswordField;
    private JTextField hostSeedField;
    private JButton hostSeedGenerateButton;
    private JTextField publicAddressField;
    private JTextField invitePreviewField;
    private JButton copyInviteButton;
    private JComboBox<String> sectorSizeBox;
    private JComboBox<String> sectorAgeBox;
    private JComboBox<CoopCampaignPicker.Entry> campaignBox;
    private JLabel campaignFolderLabel;
    private JTextArea hostSaveHint;

    private JTextField guestInviteField;
    private JTextArea guestInviteNote;
    private JTextArea guestSaveHint;
    private JTextField guestHostField;
    private JTextField guestPortField;
    private JPasswordField guestPasswordField;
    private JTextField guestSeedField;
    private JTextField guestSectorSizeField;
    private JTextField guestSectorAgeField;
    // Keep protocol/config values separate from the localized, read-only text shown to the guest.
    private String guestSectorSizeValue = DEFAULT_SECTOR_SIZE;
    private String guestSectorAgeValue = DEFAULT_STAR_AGE;

    // connection card
    private JButton connectionButton;
    private JPanel chipRow;
    private JTextArea connectionNote;
    private JTextArea multiplayerGuideText;

    // advanced card
    private Card advancedCard;
    private JComboBox<String> portMappingBox;
    private JSpinner reconnectGraceSpinner;
    private JComboBox<String> hudCornerBox;
    private JTextField markKeyField;
    private JCheckBox diagnosticsBox;
    private JCheckBox wiretapBox;
    private JSpinner wiretapSampleSpinner;
    private JCheckBox frameProfileBox;
    private JCheckBox combatSyncWorkersBox;
    private JCheckBox bridgeEnabledBox;
    private JSpinner bridgePortSpinner;
    private JSpinner interactionDelaySpinner;
    private JCheckBox fullFidelityBox;
    private JCheckBox ffDisableBox;
    private JCheckBox clockDisableBox;
    private JCheckBox allowGameVersionMismatchBox;
    private JCheckBox adoptCampaignBox;

    // install card
    private CoopTheme.StatusLabel installSummary;
    private JButton connectionDetailsButton;
    private JPanel rowsPanel;
    private JButton showAllButton;
    private boolean showAllRows;

    // footer + drawer
    private JButton launchButton;
    private JTextArea footerHint;
    private boolean gameRunning;
    /**
     * Bumped by anything that takes the port away from a connection check in flight: a newer check,
     * a role switch, LAUNCH, the window closing. The result of an older check must not open the
     * launcher's listener afterwards.
     */
    private int checkGeneration;
    private JButton advancedToggle;
    private JButton logToggle;
    private JPanel drawer;
    private JDialog logDialog;
    private JDialog appreciationDialog;
    private JDialog settingsDialog;
    private JDialog installDialog;
    private JDialog worldDialog;
    private JDialog hostNetworkDialog;
    private JDialog guestNetworkDialog;
    private JDialog connectionDialog;
    private JButton customizeButton;
    private JTextArea worldSummary;
    private JLabel hostEndpoint;
    private JTextArea inviteFeedback;
    private JTextArea guestSummary;
    private JTextArea hostSaveDetails;
    private JTextArea connectionSummary;
    private JLabel connectionTitle;
    private JButton publicLookupButton;
    private String copiedInvite = "";
    private boolean checkingConnection;
    private boolean connectionChecked;
    private boolean addressLookupRunning;
    private CoopPortMapper connectionMapper;
    private boolean mappingCleanupPending;
    private boolean updatingConnectionAddress;
    private JTextArea statusArea;
    private JCheckBox includeSaveBox;
    private JButton bugReportButton;

    private List<CoopInstallCheck.Row> installRows = List.of();
    /** The update-check row, kept apart because it arrives on its own schedule and off the disk. */
    private CoopInstallCheck.Row updateRow;
    private String updateUrl = "";
    /**
     * Set once the player empties the host password field themselves. From then on nothing refills
     * it: a host who deliberately wants an open session should not have to fight the launcher about
     * it every time they touch the role switch.
     */
    private boolean hostPasswordCleared;
    /** True while the code, not the player, is writing the host password field. */
    private boolean writingHostPassword;
    /** True while the code, not the player, is writing the guest invite field. */
    private boolean writingGuestInvite;
    /** True while the code, not the player, is repopulating the campaign picker. */
    private boolean writingCampaignBox;
    /** True while the code, not the player, is writing the host seed field. */
    private boolean writingSeedField;
    /** True while the code, not the player, is moving the sector size and star age drop-downs. */
    private boolean writingWorldBoxes;
    /**
     * The seed for a new campaign, kept aside while a saved campaign is selected. The box itself
     * shows the picked campaign's own seed then, so this is the only copy of what the host had
     * drafted, and going back to New puts it back.
     */
    private String draftSeed = "";
    /**
     * The same for the two world drop-downs, which follow the picker for the reason the seed does: a
     * saved campaign shows the settings its own sector was generated at, and New puts the host's
     * draft back.
     */
    private String draftSectorSize = DEFAULT_SECTOR_SIZE;
    private String draftSectorAge = DEFAULT_STAR_AGE;
    /** The campaign the picker was last on, so a pick can be told from a redraw of the same pick. */
    private String pickedCampaignId = CoopCampaignPicker.NEW_CAMPAIGN_ID;

    /**
     * The co-op save list as of the last read. Never null: an install with no list reads as
     * {@link CoopSaveIndexReader.Status#ABSENT}, which is what a first session looks like and not
     * something to complain about.
     */
    private CoopSaveIndexReader.Index saveIndex = CoopSaveIndexReader.Index.absent();
    /**
     * Bumped by every save-index read, so an older one landing late cannot overwrite a newer one.
     * Reads happen on window focus, which can outrun itself when somebody alt-tabs twice.
     */
    private int saveIndexGeneration;
    /** The campaign the pasted invite names, {@code ""} for a new campaign or no invite. */
    private String invitedCampaignId = "";
    private String invitedNexWorldgen = "";
    private String invitedNexIdentity = "";
    /** True once an invite has parsed, which is when the guest's save hint has anything to say. */
    private boolean guestInviteAccepted;

    private CoopLauncherProbe.HostListener listener;
    private CoopLogTail logTail;
    private Process gameProcess;
    private javax.swing.Timer checkTimer;
    /** Keeps a successful router mapping alive while the host waits for the guest's preflight. */
    private javax.swing.Timer mappingRenewalTimer;
    private CoopStartupAnimation startupAnimation;
    private CoopStartupAnimation.Avatar startupAvatar;

    /**
     * Command-line flag the elevated copy of the launcher is started with. It means "apply the
     * install fixes as soon as the window is up, then carry on as a normal launcher": the
     * unelevated copy that asked for administrator rights has already exited, so there is nobody
     * left to press the button a second time.
     */
    static final String APPLY_FIX_FLAG = "--apply-install-fix";

    public static void main(String[] args) {
        CoopInstallLayout discovered = CoopInstallLayout.discover();
        File logFile = discovered == null
                ? new File("coop-launcher.log")
                : discovered.launcherLog();
        CoopLauncherLogging.configure(logFile);
        boolean applyFix = List.of(args).contains(APPLY_FIX_FLAG);
        LOG.info("Coop launcher starting; layout " + (discovered == null ? "not found" : discovered)
                + (applyFix ? "; asked to apply the install fixes" : ""));
        SwingUtilities.invokeLater(() -> new CoopLauncherApp().start(discovered, applyFix));
    }

    /**
     * True in the copy started by {@link #offerElevatedRelaunch}. It stops that copy from asking for
     * administrator rights again when the write fails for some reason other than permissions.
     */
    private boolean alreadyElevated;

    private void start(CoopInstallLayout discovered, boolean applyFix) {
        this.alreadyElevated = applyFix;
        CoopTheme.install();
        this.layout = discovered;
        this.launcherVersion = CoopInstallCheck.launcherVersion();
        buildFrame();
        if (layout == null) {
            append("此文件夹看起来不是有效的《远行星号》安装目录，启动器无法"
                    + "确定游戏位置。请在“安装详情”中点击“选择目录”并指向游戏目录。");
            setDrawerVisible(true);
            chooseInstallFolder();
        } else {
            adoptLayout(layout);
        }
        if (layout == null) {
            // Nothing was adopted, so prefill() - the only thing that picks a role - never ran.
            // Without this neither segment is selected: the window shows the host form while the
            // Connection button runs the guest path, and LAUNCH stays enabled with no reason in the
            // footer.
            hostSegment.setSelected(true);
            guestSegment.setSelected(false);
            onRoleChanged();
        }
        if (applyFix && layout != null) {
            // Started with administrator rights by an unelevated copy that could not write the
            // files. Both targets are safe to run: the fixer writes nothing when a file is already
            // right, so the one that was not broken reports "nothing to change".
            applyInstallFix(List.of(CoopInstallFixer.Target.VMPARAMS,
                    CoopInstallFixer.Target.ENABLED_MODS), "the elevated relaunch");
        }
        if (System.getenv("COOP_LAUNCHER_PREVIEW") == null) {
            startUpdateCheck();
        }
        if (hostSegment.isSelected() && publicAddressField.getText().trim().isEmpty()
                && System.getenv("COOP_LAUNCHER_PREVIEW") == null) {
            lookUpPublicAddress(null, true);
        }
        applyPreview();
        loadStaticHeaderArtwork();
        frame.setVisible(true);
        SwingUtilities.invokeLater(() -> {
            if (hostSegment.isSelected()) {
                campaignBox.requestFocusInWindow();
            } else {
                guestInviteField.requestFocusInWindow();
            }
        });
    }

    /** Loads only the header portrait; startup never installs an animation or input overlay. */
    private void loadStaticHeaderArtwork() {
        background.execute(() -> {
            try {
                var artwork = CoopStartupAnimation.loadTile(CoopStartupAnimation.RESOURCE);
                SwingUtilities.invokeLater(() -> startupAvatar.artwork(artwork));
            } catch (Exception | LinkageError ex) {
                LOG.warn("Header artwork unavailable; continuing with the launcher", ex);
            }
        });
    }

    /**
     * Dev only: {@code COOP_LAUNCHER_PREVIEW=host|guest} stages the window for a screenshot (role
     * selected, sample connection results). Append "-logs" to open the log window. No check runs.
     */
    private void applyPreview() {
        String preview = System.getenv("COOP_LAUNCHER_PREVIEW");
        if (preview == null || preview.isBlank()) {
            return;
        }
        LOG.info("Preview mode " + preview);
        boolean guest = preview.trim().toLowerCase(java.util.Locale.ROOT).startsWith("guest");
        boolean install = preview.trim().equalsIgnoreCase("install");
        hostSegment.setSelected(!guest);
        guestSegment.setSelected(guest);
        onRoleChanged();
        if (guest) {
            writingGuestInvite = true;
            guestInviteField.setText("coop://203.0.113.9:7777/?seed=MN-8402913377120455081&pw=k7mxq2rp4d&size=normal&age=mixed");
            writingGuestInvite = false;
            applyInviteText(guestInviteField.getText(), false);
            guestInviteField.setCaretPosition(0);
            setChips(List.of(new Chip("TCP 正常", CoopTheme.OK), new Chip("launcher " + launcherVersion, CoopTheme.OK),
                    new Chip("UDP 正常", CoopTheme.OK), new Chip("3 ms", CoopTheme.OK)));
            note("房主的启动器已通过 TCP 和 UDP 测试。请等房主启动游戏后再启动。");
        } else {
            hostSeedField.setText("MN-8402913377120455081");
            publicAddressField.setText("203.0.113.9");
            setChips(List.of(new Chip("UPnP 已映射", CoopTheme.OK), new Chip("203.0.113.9:7777", CoopTheme.OK),
                    new Chip("listening on 7777", CoopTheme.OK)));
            note("路由器已开放 203.0.113.9:7777。请复制邀请链接，并让联机伙伴点击"
                    + "“检查连接”。完整诊断信息已写入日志。");
        }
        setConnectionStatus(guest ? "已连接到房主" : "路由器已准备就绪", CoopIcons.Symbol.CHECK, CoopTheme.OK);
        connectionSummary.setText(guest ? "TCP 正常 · UDP 正常 · 3 毫秒。请等房主启动游戏后再启动。"
                : "请复制邀请链接，并让联机伙伴检查连接。");
        connectionChecked = true;
        updateLaunchGate();
        if (install) {
            showAllRows = true;
            renderRows();
            SwingUtilities.invokeLater(() -> showPanel(installDialog));
        } else if (preview.contains("logs")) {
            SwingUtilities.invokeLater(() -> setDrawerVisible(true));
        }
    }

    // ---- window ---------------------------------------------------------------------------------


    private CoopTray tray;

    private void buildFrame() {
        frame = new JFrame(WINDOW_TITLE);
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        tray=CoopTray.install(frame,this::shutdown);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent event) {
                shutdown();
            }
        });
        frame.addWindowFocusListener(new WindowAdapter() {
            @Override
            public void windowGainedFocus(WindowEvent event) {
                refreshSaveIndex("启动器窗口重新获得焦点");
            }
        });

        JPanel root = CoopLauncherUi.panel();
        root.setOpaque(true);
        root.setBackground(CoopTheme.BG);
        root.add(buildHeader(), BorderLayout.NORTH);

        JPanel setup = CoopLauncherUi.panel();
        setup.setBorder(BorderFactory.createEmptyBorder(2, 18, 0, 18));
        setup.add(buildMultiplayerGuideCard(), BorderLayout.NORTH);
        sessionCard = buildSessionCard();
        setup.add(sessionCard, BorderLayout.CENTER);
        setup.add(buildConnectionCard(), BorderLayout.SOUTH);
        JScrollPane setupScroll = CoopLauncherUi.scroll(setup);
        setupScroll.setName("setupScroll");
        JPanel workspace = CoopLauncherUi.panel();
        workspace.setBorder(BorderFactory.createEmptyBorder(0, 14, 0, 0));
        workspace.add(buildSidebar(), BorderLayout.WEST);
        workspace.add(setupScroll, BorderLayout.CENTER);
        root.add(workspace, BorderLayout.CENTER);

        advancedCard = buildAdvancedCard();
        settingsDialog = CoopLauncherUi.dialog(frame, "设置",
                CoopLauncherUi.scroll(advancedCard), 660, 520, true,
                "更改将在启动游戏时生效。");
        installDialog = CoopLauncherUi.dialog(frame, "安装",
                CoopLauncherUi.scroll(buildInstallCard()), 720, 500, false, "");
        drawer = buildDrawer();
        logDialog = CoopLauncherUi.dialog(frame, "会话日志", drawer, 760, 460, false,
                "游玩时可以保持此窗口打开。");
        appreciationDialog=CoopLauncherUi.dialog(frame,"赞赏",new CoopAppreciationPanel(),680,720,false,"");
        root.add(buildFooter(), BorderLayout.SOUTH);

        frame.setContentPane(root);
        java.awt.Rectangle screen = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getMaximumWindowBounds();
        frame.setMinimumSize(new Dimension(
                Math.min(com.formdev.flatlaf.util.UIScale.scale(820), screen.width - 24),
                Math.min(com.formdev.flatlaf.util.UIScale.scale(560), screen.height - 24)));
        // Size once from both role layouts and the active font scale. Keep a little breathing
        // room without a fixed-height empty area; subsequent edits must not resize the window.
        frame.pack();
        int preferredHeight = frame.getHeight() + com.formdev.flatlaf.util.UIScale.scale(8);
        frame.setSize(Math.min(com.formdev.flatlaf.util.UIScale.scale(1024), screen.width - 24),
                Math.min(preferredHeight, screen.height - 24));
        frame.setLocationRelativeTo(null);
    }

    private JComponent buildHeader() {
        JPanel header = CoopLauncherUi.panel();
        header.setBorder(BorderFactory.createEmptyBorder(16, 22, 0, 22));
        JLabel title = new JLabel(WINDOW_TITLE);
        title.setName("launcherTitle");
        title.setFont(title.getFont().deriveFont(Font.BOLD, title.getFont().getSize() + 8f));
        JPanel brand = new JPanel(new GridBagLayout());
        brand.setOpaque(false);
        GridBagConstraints brandLayout = new GridBagConstraints();
        brandLayout.anchor = GridBagConstraints.BASELINE;
        startupAvatar = CoopStartupAnimation.avatar();
        brandLayout.insets = new Insets(0, 0, 0, 10);
        brand.add(startupAvatar, brandLayout);
        brandLayout.insets = new Insets(0, 0, 0, 0);
        brand.add(title, brandLayout);
        JLabel version = CoopTheme.small(launcherVersion);
        version.setName("launcherVersion");
        brandLayout.insets = new Insets(0, 10, 0, 0);
        brand.add(version, brandLayout);
        updateChip = CoopTheme.ghost("发现新版本");
        updateChip.setVisible(false);
        updateChip.addActionListener(event -> {
            if (!updateUrl.isEmpty()) {
                openUrl(updateUrl);
            }
        });
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        actions.setOpaque(false);
        advancedToggle = CoopTheme.ghost("设置");
        CoopIcons.apply(advancedToggle, CoopIcons.Symbol.SETTINGS);
        advancedToggle.addActionListener(event -> showPanel(settingsDialog));
        logToggle = CoopTheme.ghost("日志");
        CoopIcons.apply(logToggle, CoopIcons.Symbol.TERMINAL);
        logToggle.addActionListener(event -> setDrawerVisible(!logDialog.isVisible()));
        actions.add(updateChip);
        actions.add(advancedToggle);
        actions.add(logToggle);
        JPanel chrome = CoopLauncherUi.panel();
        chrome.add(brand, BorderLayout.WEST);
        chrome.add(CoopLauncherUi.centered(actions), BorderLayout.EAST);
        header.add(chrome, BorderLayout.NORTH);
        header.add(new CoopTestingNoticePanel(), BorderLayout.CENTER);

        hostSegment = CoopTheme.segment("创建联机战役");
        guestSegment = CoopTheme.segment("加入联机战役");
        CoopIcons.apply(hostSegment, CoopIcons.Symbol.HOST);
        CoopIcons.apply(guestSegment, CoopIcons.Symbol.LINK);
        ButtonGroup group = new ButtonGroup();
        group.add(hostSegment);
        group.add(guestSegment);
        hostSegment.addActionListener(event -> onRoleChanged());
        guestSegment.addActionListener(event -> onRoleChanged());
        JPanel roles = new JPanel(new GridLayout(1, 2, 4, 0));
        roles.setBackground(CoopTheme.FIELD);
        roles.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(CoopTheme.CARD_BORDER),
                BorderFactory.createEmptyBorder(4, 4, 4, 4)));
        roles.add(hostSegment);
        roles.add(guestSegment);
        JPanel roleRow = CoopLauncherUi.panel();
        roleRow.setBorder(BorderFactory.createEmptyBorder(10, 0, 8, 0));
        roleRow.add(roles);
        header.add(roleRow, BorderLayout.SOUTH);
        return header;
    }

    /** Real desktop navigation, matching the web prototype while keeping existing actions intact. */
    private JComponent buildSidebar() {
        JPanel sidebar = new JPanel();
        sidebar.setOpaque(true);
        sidebar.setBackground(CoopTheme.BG);
        sidebar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 0, 1, CoopTheme.CARD_BORDER),
                BorderFactory.createEmptyBorder(18, 12, 18, 12)));
        sidebar.setLayout(new javax.swing.BoxLayout(sidebar, javax.swing.BoxLayout.Y_AXIS));
        sidebar.setPreferredSize(new Dimension(204, 380));

        JLabel eyebrow = CoopTheme.small("功能导航");
        eyebrow.setForeground(CoopTheme.MUTED);
        eyebrow.setBorder(BorderFactory.createEmptyBorder(0, 4, 12, 0));
        sidebar.add(eyebrow);
        JButton multiplayer = sidebarButton("联机", CoopIcons.Symbol.HOST, true);
        multiplayer.addActionListener(event -> {
            (hostSegment.isSelected() ? hostSegment : guestSegment).requestFocusInWindow();
            onRoleChanged();
        });
        sidebar.add(multiplayer);
        sidebar.add(javax.swing.Box.createVerticalStrut(6));
        JButton install = sidebarButton("安装", CoopIcons.Symbol.SETTINGS, false);
        install.addActionListener(event -> showPanel(installDialog));
        sidebar.add(install);
        JButton settings = sidebarButton("设置", CoopIcons.Symbol.SETTINGS, false);
        settings.addActionListener(event -> showPanel(settingsDialog));
        sidebar.add(settings);
        JButton logs = sidebarButton("运行日志", CoopIcons.Symbol.TERMINAL, false);
        logs.addActionListener(event -> showPanel(logDialog));
        sidebar.add(logs);
        JButton appreciation=sidebarButton("赞赏",CoopIcons.Symbol.HOST,false);
        appreciation.addActionListener(event -> showPanel(appreciationDialog));
        sidebar.add(appreciation);

        sidebar.add(javax.swing.Box.createVerticalGlue());
        JTextArea hint = CoopTheme.paragraph("新战役\n\n房主分享一份邀请链接。双方使用完全相同的种子和星区设置，然后在《远行星号》中选择“新游戏”。");
        hint.setForeground(CoopTheme.MUTED);
        hint.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(CoopTheme.CARD_BORDER),
                BorderFactory.createEmptyBorder(10, 10, 10, 10)));
        hint.setMaximumSize(new Dimension(Integer.MAX_VALUE, 118));
        sidebar.add(hint);
        return sidebar;
    }

    private JButton sidebarButton(String label, CoopIcons.Symbol symbol, boolean selected) {
        JButton button = selected ? CoopTheme.secondary(label) : CoopTheme.ghost(label);
        // Navigation has its own quiet, compact treatment so the full label remains visible at
        // 100% Windows scaling. Keep this distinct from the wider main-form buttons.
        button.putClientProperty("FlatLaf.style", selected
                ? "background: #e8f2ff; foreground: #0066cc; hoverBackground: #deebff;"
                        + " pressedBackground: #d2e4ff; borderWidth: 0; focusWidth: 1; arc: 10; margin: 6,8,6,8"
                : "background: #f5f5f7; foreground: #424245; hoverBackground: #e8e8ed;"
                        + " pressedBackground: #d2d2d7; borderWidth: 0; focusWidth: 1; arc: 10; margin: 6,8,6,8");
        button.setHorizontalAlignment(SwingConstants.LEFT);
        button.setIconTextGap(7);
        Dimension navSize = new Dimension(com.formdev.flatlaf.util.UIScale.scale(172),
                com.formdev.flatlaf.util.UIScale.scale(38));
        button.setPreferredSize(navSize);
        button.setMaximumSize(new Dimension(Integer.MAX_VALUE, navSize.height));
        button.setMinimumSize(new Dimension(navSize.width, navSize.height));
        button.setAlignmentX(Component.LEFT_ALIGNMENT);
        CoopIcons.apply(button, symbol);
        return button;
    }

    private JComponent buildMultiplayerGuideCard() {
        Card card = new Card("联机 · 共享战役", true);
        multiplayerGuideText = CoopTheme.paragraph("");
        multiplayerGuideText.setName("multiplayerStartGuide");
        // Keep the always-visible walkthrough compact. An unbounded JTextArea preferred width/height
        // made Swing measure this card before the scroll pane supplied its real width, which could
        // force the entire setup into a 1,800px-tall scroll area.
        multiplayerGuideText.setRows(3);
        multiplayerGuideText.setColumns(42);
        GridBagConstraints guideConstraints = new GridBagConstraints();
        guideConstraints.gridx = 0;
        guideConstraints.gridy = 0;
        guideConstraints.weightx = 1.0;
        guideConstraints.fill = GridBagConstraints.HORIZONTAL;
        guideConstraints.anchor = GridBagConstraints.WEST;
        card.body.add(multiplayerGuideText, guideConstraints);
        updateMultiplayerGuideText();
        return card;
    }

    private void updateMultiplayerGuideText() {
        if (multiplayerGuideText == null || hostSegment == null) {
            return;
        }
        if (hostSegment.isSelected()) {
            multiplayerGuideText.setText("房主 · 选择“新建联机战役”。\n"
                    + "设置种子，并分享完整邀请链接。\n"
                    + "进入“游玩”→“新游戏”→“开始联机”。");
        } else {
            multiplayerGuideText.setText("加入者 · 粘贴房主的完整邀请链接。\n"
                    + "确认设置校验码并检查连接。\n"
                    + "进入“游玩”→“新游戏”→“加入联机”。");
        }
    }

    private JPanel buildSessionCard() {
        sessionBody = new JPanel(new CardLayout());
        sessionBody.setOpaque(false);
        hostForm = buildHostForm();
        guestForm = buildGuestForm();
        sessionBody.add(hostForm, "host");
        sessionBody.add(guestForm, "guest");
        return sessionBody;
    }

    private JPanel buildHostForm() {
        JPanel panel = CoopLauncherUi.panel();
        Form form = new Form(panel);
        campaignBox = new JComboBox<>();
        campaignBox.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(javax.swing.JList<?> list, Object value,
                                                           int index, boolean selected, boolean focus) {
                Object label = value instanceof CoopCampaignPicker.Entry entry && entry.newCampaign()
                        ? "新建联机战役" : value;
                return super.getListCellRendererComponent(list, label, index, selected, focus);
            }
        });
        campaignBox.addItem(CoopCampaignPicker.newCampaignEntry(""));
        CoopTheme.inputHeight(campaignBox);
        campaignBox.addActionListener(event -> {
            if (!writingCampaignBox) {
                onCampaignPicked();
            }
        });
        customizeButton = CoopTheme.ghost("自定义");
        CoopLauncherUi.stableWidth(customizeButton, "自定义", "详情");
        customizeButton.addActionListener(event -> showPanel(worldDialog));
        form.full("战役", CoopLauncherUi.beside(campaignBox, customizeButton));
        worldSummary = CoopLauncherUi.summary(2);
        JPanel worldSummaryRow = CoopLauncherUi.panel();
        JButton copyWorldCode = CoopTheme.ghost("复制设置校验码");
        copyWorldCode.setToolTipText("复制种子、星区大小和恒星年龄的校验码。");
        copyWorldCode.addActionListener(event -> {
            String code = CoopWorldSetupCode.create(hostSeedField == null ? "" : hostSeedField.getText().trim(),
                    selected(sectorSizeBox), selected(sectorAgeBox));
            if (code.isEmpty()) {
                fail("请先生成或输入有效的星区种子。");
            } else if (setClipboard(code)) {
                append("已复制世界设置校验码：" + code);
            }
        });
        worldSummaryRow.add(worldSummary, BorderLayout.CENTER);
        worldSummaryRow.add(copyWorldCode, BorderLayout.EAST);
        form.raw(worldSummaryRow);

        JPanel world = CoopLauncherUi.panel();
        Form worldForm = new Form(world);
        hostSeedField = CoopTheme.textField("生成种子");
        hostSeedGenerateButton = CoopTheme.secondary("生成种子");
        hostSeedGenerateButton.addActionListener(event -> {
            String seed = CoopSeeds.generate();
            draftSeed = seed;
            hostSeedField.setText(seed);
            append("新种子 " + seed + "。请重新复制邀请链接并发送给联机伙伴。");
        });
        worldForm.full("星区种子", CoopLauncherUi.beside(hostSeedField, hostSeedGenerateButton));
        sectorSizeBox = combo(SECTOR_SIZES, DEFAULT_SECTOR_SIZE);
        sectorAgeBox = combo(STAR_AGES, DEFAULT_STAR_AGE);
        worldForm.pair("星区大小", sectorSizeBox, "恒星年龄", sectorAgeBox);
        campaignFolderLabel = CoopTheme.muted("");
        worldForm.raw(campaignFolderLabel);
        hostSaveDetails = CoopTheme.paragraph("");
        worldForm.raw(hostSaveDetails);
        worldDialog = CoopLauncherUi.dialog(frame, "战役设置", CoopLauncherUi.scroll(world),
                650, 340, true, "更改将在启动游戏时生效。");

        JPanel network = CoopLauncherUi.panel();
        Form networkForm = new Form(network);
        hostPortField = CoopTheme.textField(String.valueOf(DEFAULT_PORT));
        hostPortField.setText(String.valueOf(DEFAULT_PORT));
        hostPasswordField = CoopTheme.passwordField("不设密码");
        hostPasswordField.setToolTipText("密码会自动生成并包含在邀请链接中。清空此字段即可创建无密码房间。");
        hostPasswordField.getDocument().addDocumentListener(onAnyEdit(this::noticeHostPasswordCleared));
        publicAddressField = CoopTheme.textField("公网、局域网或 VPN 地址");
        publicLookupButton = CoopTheme.secondary("查询");
        CoopLauncherUi.stableWidth(publicLookupButton, "正在查询…");
        publicLookupButton.addActionListener(event -> lookUpPublicAddress(null));
        networkForm.full("联机伙伴需要连接的地址",
                CoopLauncherUi.beside(publicAddressField, publicLookupButton));
        networkForm.pair("端口", hostPortField, "密码", hostPasswordField);
        invitePreviewField = CoopTheme.textField("需要填写地址和有效种子");
        invitePreviewField.setEditable(false);
        networkForm.full("完整邀请链接", invitePreviewField);
        networkForm.raw(CoopTheme.paragraph("如果通过局域网或 VPN 联机，请填写对应地址。"
                + " 邀请链接包含地址、密码和战役设置。"));
        hostNetworkDialog = CoopLauncherUi.dialog(frame, "连接设置",
                CoopLauncherUi.scroll(network), 650, 360, true, "更改将在启动游戏时生效。");

        Card inviteCard = new Card("邀请联机伙伴", true);
        inviteCard.setName("inviteCard");
        inviteCard.remove(inviteCard.header);
        JButton edit = CoopLauncherUi.iconButton("编辑连接", CoopIcons.Symbol.EDIT);
        edit.setName("editHostConnection");
        edit.addActionListener(event -> showPanel(hostNetworkDialog));
        hostEndpoint = CoopTheme.muted("");
        hostEndpoint.putClientProperty("html.disable", true);
        hostEndpoint.setMinimumSize(new Dimension(0, hostEndpoint.getPreferredSize().height));
        copyInviteButton = CoopTheme.secondary("复制邀请链接");
        CoopIcons.apply(copyInviteButton, CoopIcons.Symbol.COPY);
        CoopLauncherUi.stableWidth(copyInviteButton, "复制邀请链接", "已复制", "正在查询…");
        copyInviteButton.addActionListener(event -> copyInvite());
        inviteFeedback = CoopLauncherUi.summary(1);
        JPanel inviteText = new JPanel(new BorderLayout(0, 5));
        inviteText.setOpaque(false);
        inviteText.add(inviteCard.titleLabel, BorderLayout.NORTH);
        inviteText.add(hostEndpoint, BorderLayout.CENTER);
        inviteText.add(inviteFeedback, BorderLayout.SOUTH);
        JPanel inviteActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        inviteActions.setOpaque(false);
        inviteActions.add(edit);
        inviteActions.add(copyInviteButton);
        new Form(inviteCard.body).raw(CoopLauncherUi.beside(inviteText,
                CoopLauncherUi.centered(inviteActions)));
        form.raw(inviteCard);
        hostSaveHint = CoopLauncherUi.summary(2);
        hostSaveHint.setBorder(BorderFactory.createEmptyBorder(6, 0, 0, 0));
        form.raw(hostSaveHint);

        DocumentListener preview = onAnyEdit(this::refreshInvitePreview);
        hostPortField.getDocument().addDocumentListener(preview);
        hostPasswordField.getDocument().addDocumentListener(preview);
        hostSeedField.getDocument().addDocumentListener(preview);
        hostSeedField.getDocument().addDocumentListener(onAnyEdit(this::onSeedFieldEdited));
        publicAddressField.getDocument().addDocumentListener(preview);
        hostPortField.getDocument().addDocumentListener(onAnyEdit(this::connectionInputsChanged));
        publicAddressField.getDocument().addDocumentListener(onAnyEdit(this::connectionInputsChanged));
        sectorSizeBox.addActionListener(event -> onWorldBoxEdited());
        sectorAgeBox.addActionListener(event -> onWorldBoxEdited());
        return panel;
    }

    private JPanel buildGuestForm() {
        JPanel panel = CoopLauncherUi.panel();
        Form form = new Form(panel);
        guestInviteField = CoopTheme.textField("粘贴房主提供的 coop:// 邀请链接");
        JButton paste = CoopTheme.secondary("粘贴邀请链接");
        CoopIcons.apply(paste, CoopIcons.Symbol.PASTE);
        paste.addActionListener(event -> pasteInvite());
        guestInviteField.getDocument().addDocumentListener(onAnyEdit(this::onGuestInviteTyped));
        form.full("房主的邀请链接", CoopLauncherUi.beside(guestInviteField, paste));
        guestInviteNote = CoopLauncherUi.summary(2);
        guestInviteNote.setText("请粘贴邀请链接，或手动填写连接信息。");
        form.raw(guestInviteNote);
        JPanel manual = CoopLauncherUi.panel();
        Form manualForm = new Form(manual);
        guestHostField = CoopTheme.textField("主机名、IPv4 或 IPv6 地址");
        guestPortField = CoopTheme.textField(String.valueOf(DEFAULT_PORT));
        guestPortField.setText(String.valueOf(DEFAULT_PORT));
        manualForm.pair("房主地址", guestHostField, "端口", guestPortField);
        guestPasswordField = CoopTheme.passwordField("无密码");
        guestSeedField = CoopTheme.textField("从邀请链接或房主处获取");
        manualForm.pair("密码", guestPasswordField, "星区种子", guestSeedField);
        guestSectorSizeField = CoopTheme.textField("");
        guestSectorAgeField = CoopTheme.textField("");
        guestSectorSizeField.setText(sectorSizeLabel(DEFAULT_SECTOR_SIZE));
        guestSectorAgeField.setText(starAgeLabel(DEFAULT_STAR_AGE));
        guestSectorSizeField.setEditable(false);
        guestSectorAgeField.setEditable(false);
        manualForm.pair("星区大小（来自邀请）", guestSectorSizeField,
                "恒星年龄（来自邀请）", guestSectorAgeField);
        guestNetworkDialog = CoopLauncherUi.dialog(frame, "连接房主",
                CoopLauncherUi.scroll(manual), 630, 340, true, "更改将在启动游戏时生效。");

        Card summary = new Card("当前会话", true);
        JButton edit = CoopLauncherUi.iconButton("编辑连接", CoopIcons.Symbol.EDIT);
        edit.addActionListener(event -> showPanel(guestNetworkDialog));
        summary.trailing.add(edit);
        guestSummary = CoopLauncherUi.summary(2);
        new Form(summary.body).raw(guestSummary);
        form.raw(summary);
        guestSaveHint = CoopLauncherUi.summary(2);
        guestSaveHint.setBorder(BorderFactory.createEmptyBorder(6, 0, 0, 0));
        form.raw(guestSaveHint);
        DocumentListener gate = onAnyEdit(this::connectionInputsChanged);
        guestHostField.getDocument().addDocumentListener(gate);
        guestPortField.getDocument().addDocumentListener(gate);
        guestSeedField.getDocument().addDocumentListener(onAnyEdit(this::updateLaunchGate));
        return panel;
    }

    private JPanel buildConnectionCard() {
        JPanel card = CoopLauncherUi.panel();
        card.setName("connectionStatus");
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, CoopTheme.CARD_BORDER),
                BorderFactory.createEmptyBorder(15, 0, 0, 0)));
        connectionTitle = new JLabel("尚未检查连接");
        connectionTitle.setFont(connectionTitle.getFont().deriveFont(Font.BOLD));
        connectionDetailsButton = CoopLauncherUi.iconButton("连接详情", CoopIcons.Symbol.MINUS);
        connectionDetailsButton.setIcon(CoopIcons.of(CoopIcons.Symbol.MINUS, 32));
        connectionDetailsButton.addActionListener(event -> showPanel(connectionDialog));
        connectionButton = CoopTheme.secondary("检查连接");
        CoopLauncherUi.stableWidth(connectionButton, "检查连接", "重新检查", "检查中…");
        connectionButton.addActionListener(event -> {
            if (hostSegment.isSelected()) {
                checkMyConnection();
            } else {
                testConnection();
            }
        });
        connectionSummary = CoopTheme.paragraph("");
        connectionSummary.setFont(connectionSummary.getFont().deriveFont(
                connectionSummary.getFont().getSize() - 1f));
        JPanel text = CoopLauncherUi.statusBlock(connectionTitle, connectionSummary, 2);
        JPanel status = CoopLauncherUi.panel();
        status.add(CoopLauncherUi.centered(connectionDetailsButton), BorderLayout.WEST);
        status.add(text, BorderLayout.CENTER);
        card.add(status, BorderLayout.CENTER);
        card.add(CoopLauncherUi.centered(connectionButton), BorderLayout.EAST);
        chipRow = new JPanel(new CoopTheme.WrapLayout(6, 4));
        chipRow.setOpaque(false);
        connectionNote = CoopTheme.paragraph("");
        JPanel detail = CoopLauncherUi.panel();
        detail.add(chipRow, BorderLayout.NORTH);
        detail.add(connectionNote, BorderLayout.CENTER);
        connectionDialog = CoopLauncherUi.dialog(frame, "连接详情",
                CoopLauncherUi.scroll(detail), 640, 320, false, "");
        return card;
    }

    private void setConnectionStatus(String title, CoopIcons.Symbol symbol, java.awt.Color color) {
        connectionTitle.setText(title);
        connectionDetailsButton.setIcon(CoopIcons.of(symbol, 32));
        connectionDetailsButton.setForeground(color);
        connectionDetailsButton.getAccessibleContext().setAccessibleDescription(title);
    }

    private Card buildAdvancedCard() {
        Card card = new Card("设置");

        JPanel panel = new JPanel();
        panel.setOpaque(false);
        Form form = new Form(panel);

        portMappingBox = combo(CoopOptionsRegistry.require(CoopOptionsRegistry.PORT_MAPPING)
                .allowedValues(), registryDefault(CoopOptionsRegistry.PORT_MAPPING));
        portMappingBox.setToolTipText("自动通过 UPnP 请求路由器映射端口，仅房主"
                + " 使用。");
        portMappingBox.addActionListener(event -> connectionInputsChanged());
        hudCornerBox = combo(CoopOptionsRegistry.require(CoopOptionsRegistry.HUD_CORNER)
                .allowedValues(), registryDefault(CoopOptionsRegistry.HUD_CORNER));
        hudCornerBox.setToolTipText("选择屏幕上单行联机状态的显示位置。仅影响本机。");
        form.pair("端口映射", portMappingBox, "联机状态显示位置", hudCornerBox);

        markKeyField = CoopTheme.textField(CoopOptionsRegistry.require(CoopOptionsRegistry.MARK_KEY)
                .defaultValue());
        markKeyField.setToolTipText("按下后会在双方日志中写入一条 COOP-MARK 标记，"
                + "便于之后对照测试记录。可填写 F11"
                + " 或 F9；留空则使用 F11。");
        form.full("日志标记快捷键", markKeyField);

        reconnectGraceSpinner = spinner(CoopOptionsRegistry.RECONNECT_GRACE_SECONDS, 5);
        reconnectGraceSpinner.setToolTipText("连接中断后，联机会继续保持多久。"
                + " 由房主决定。");
        bridgeEnabledBox = flag("启用", "打开 127.0.0.1 本地端口，供开发工具使用。"
                + "普通游玩时请关闭。端口设为 0 时，"
                + "本机作为房主时使用 7801，作为加入者时使用 7802。");
        bridgeEnabledBox.addActionListener(event ->
                bridgePortSpinner.setEnabled(bridgeEnabledBox.isSelected()));
        bridgePortSpinner = spinner(CoopOptionsRegistry.LAUNCHER_BRIDGE_PORT, 1);
        bridgePortSpinner.setToolTipText("本地代理桥接端口。设为 0 表示使用"
                + "当前角色对应的端口：房主为 7801，加入者为 7802。");
        form.full("断线重连宽限时间（秒）", reconnectGraceSpinner);
        JPanel developer = CoopLauncherUi.panel();
        form = new Form(developer);
        form.pair("代理桥接", bridgeEnabledBox,
                "代理桥接端口（0 = 使用当前角色端口）", bridgePortSpinner);

        wiretapSampleSpinner = spinner(CoopOptionsRegistry.DEBUG_WIRETAP_SAMPLE, 1);
        wiretapSampleSpinner.setToolTipText("开启数据包观察时，按类型每隔 N 个数据包记录一次。"
                + " 开启时。");
        interactionDelaySpinner = spinner(CoopOptionsRegistry.DEBUG_INTERACTION_DELAY_MS, 100);
        interactionDelaySpinner.setToolTipText("测试选项：房主会将每次交互操作延迟"
                + " 指定的毫秒数。");
        form.pair("数据包采样频率（每 N 个）", wiretapSampleSpinner,
                "交互延迟（毫秒）", interactionDelaySpinner);

        JLabel flagsLabel = CoopTheme.fieldLabel("开发者选项");
        flagsLabel.setBorder(BorderFactory.createEmptyBorder(6, 2, 6, 0));
        form.raw(flagsLabel);

        combatSyncWorkersBox=flag("启用联机编解码多线程（默认关闭）","仅影响本机。使用有界工作线程处理不可变网络状态，原生游戏对象仍由游戏线程修改；可与关闭此项的玩家联机。低核心数设备最多使用一个新增线程。");
        form.full(null,combatSyncWorkersBox);
        diagnosticsBox = flag("诊断", "诊断功能总开关：轨道"
                + "信息、对话框状态、探测信息等。会生成大量日志。");
        wiretapBox = flag("数据报观察", "统计各类型数据包的大小，用于检查广域网带宽占用。");
        form.pair(null, diagnosticsBox, null, wiretapBox);
        frameProfileBox = flag("帧性能分析", "在日志中记录每帧网络处理器的性能信息。");
        fullFidelityBox = flag("完整同步加入者星系", "完整同步模式的关闭开关。"
                + "默认开启；关闭会降低同步精度。");
        form.pair(null, frameProfileBox, null, fullFidelityBox);
        ffDisableBox = flag("禁用共享快进", "强制关闭共享快进锁，"
                + "恢复到阶段 7b 之前的行为。");
        clockDisableBox = flag("禁用时钟校准", "关闭游戏日期偏差校正，"
                + "恢复到阶段 7c 之前的行为。");
        form.pair(null, ffDisableBox, null, clockDisableBox);
        allowGameVersionMismatchBox = flag("允许游戏版本不一致", "允许模组在非目标版本的"
                + "《远行星号》中运行，仅用于测试"
                + "引擎分支更新前的新候选版本。不受支持。");
        // The Game version install row reads this checkbox, so it has to be re-run when it changes:
        // ticking it turns that row from a Launch-blocking FAIL into a WARN, and a row that only
        // caught up on the next Refresh would leave the button dead with no visible reason.
        allowGameVersionMismatchBox.addActionListener(event -> refreshInstallRows());
        adoptCampaignBox = flag(ADOPT_CAMPAIGN_LABEL, "覆盖种子"
                + "种子锁定，并加入房主当前进行中的战役。会丢弃本加入者的联机"
                + "进度。每次启动后都不会保留此选择。");
        form.pair(null, allowGameVersionMismatchBox, null, adoptCampaignBox);

        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.gridy = 0;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("常规", CoopLauncherUi.scroll(panel));
        tabs.addTab("开发者", CoopLauncherUi.scroll(developer));
        tabs.setPreferredSize(new Dimension(560, 320));
        card.body.add(tabs, c);
        return card;
    }

    private Card buildInstallCard() {
        Card card = new Card("安装检查");
        installSummary = new CoopTheme.StatusLabel("正在检查安装", CoopTheme.INFO);
        JButton refresh = CoopTheme.ghost("刷新");
        refresh.addActionListener(event -> {
            LOG.info("玩家手动刷新了安装检查");
            refreshInstallRows();
        });
        JButton folder = CoopTheme.ghost("游戏目录");
        folder.setToolTipText("选择另一个《远行星号》安装目录。");
        folder.addActionListener(event -> chooseInstallFolder());
        JButton guide = CoopTheme.ghost("指南");
        guide.setToolTipText("打开安装指南（INSTALL.md）。");
        guide.addActionListener(event -> openInstallDoc());
        card.trailing.add(refresh);
        card.trailing.add(folder);
        card.trailing.add(guide);

        // A wrapping detail is only as tall as the width it is given, so the rows are measured
        // after they have one; a BoxLayout here caps every row at a single line.
        rowsPanel = CoopLauncherUi.wrappingStack();

        showAllButton = CoopTheme.ghost("显示全部检查项");
        showAllButton.addActionListener(event -> {
            showAllRows = !showAllRows;
            renderRows();
        });

        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.gridy = 0;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.anchor = GridBagConstraints.WEST;
        card.body.add(rowsPanel, c);
        c.gridy = 1;
        c.fill = GridBagConstraints.NONE;
        c.insets = new Insets(4, 0, 0, 0);
        card.body.add(showAllButton, c);
        return card;
    }


    private JComponent buildFooter() {
        JPanel footer = CoopLauncherUi.panel();
        footer.setOpaque(true);
        footer.setBackground(CoopTheme.CARD);
        footer.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, CoopTheme.CARD_BORDER),
                BorderFactory.createEmptyBorder(8, 22, 10, 22)));
        footer.setName("launchFooter");
        JPanel install = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        install.setOpaque(false);
        install.setName("installStatusRow");
        install.add(installSummary);
        JButton details = CoopTheme.inline("详情");
        details.setMargin(new Insets(2, 6, 2, 6));
        details.setFont(installSummary.getFont());
        details.addActionListener(event -> showPanel(installDialog));
        install.add(details);
        footerHint = CoopTheme.paragraph("");
        footerHint.setFont(footerHint.getFont().deriveFont(footerHint.getFont().getSize() - 1f));
        JPanel status = CoopLauncherUi.statusBlock(install, footerHint, 2);
        status.setName("launchStatus");
        launchButton = CoopTheme.primary("启动《远行星号》");
        CoopIcons.apply(launchButton, CoopIcons.Symbol.PLAY);
        CoopLauncherUi.stableWidth(launchButton, "启动《远行星号》", "游戏运行中");
        launchButton.addActionListener(event -> launch());
        footer.add(status, BorderLayout.CENTER);
        footer.add(CoopLauncherUi.centered(launchButton), BorderLayout.EAST);
        return footer;
    }

    private JPanel buildDrawer() {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBackground(CoopTheme.FIELD);
        panel.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, CoopTheme.CARD_BORDER));

        JPanel toolbar = new JPanel(new CoopTheme.WrapLayout(6, 6));
        toolbar.setOpaque(false);
        toolbar.setBorder(BorderFactory.createEmptyBorder(2, 14, 0, 14));
        bugReportButton = CoopTheme.secondary("保存问题报告");
        bugReportButton.addActionListener(event -> saveBugReport());
        includeSaveBox = new JCheckBox("附上我最新的存档", false);
        includeSaveBox.setOpaque(false);
        includeSaveBox.setForeground(CoopTheme.MUTED);
        JButton openLogFolder = CoopTheme.ghost("打开日志文件夹");
        openLogFolder.addActionListener(event -> {
            if (layout == null) {
                append("尚未选择游戏安装目录，无法打开日志文件夹。");
                return;
            }
            LOG.info("正在打开日志文件夹 " + layout.starsectorCore());
            openPath(layout.starsectorCore());
        });
        JButton clear = CoopTheme.ghost("清空");
        clear.addActionListener(event -> statusArea.setText(""));
        toolbar.add(bugReportButton);
        toolbar.add(includeSaveBox);
        toolbar.add(CoopTheme.hgap(8));
        toolbar.add(openLogFolder);
        toolbar.add(clear);

        statusArea = new JTextArea(9, 60);
        statusArea.setEditable(false);
        statusArea.setLineWrap(true);
        statusArea.setWrapStyleWord(true);
        statusArea.setFont(CoopTheme.logFont(12));
        ((javax.swing.text.DefaultCaret) statusArea.getCaret())
                .setUpdatePolicy(javax.swing.text.DefaultCaret.NEVER_UPDATE);
        statusArea.setForeground(CoopTheme.TEXT);
        statusArea.setBackground(CoopTheme.FIELD);
        statusArea.setBorder(BorderFactory.createEmptyBorder(6, 14, 10, 14));
        JScrollPane scroll = new JScrollPane(statusArea);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setPreferredSize(new Dimension(600, 190));

        panel.add(toolbar, BorderLayout.NORTH);
        panel.add(scroll, BorderLayout.CENTER);
        return panel;
    }


    private void setDrawerVisible(boolean visible) {
        if (visible) {
            showPanel(logDialog);
        } else {
            logDialog.setVisible(false);
        }
    }

    private void showPanel(JDialog dialog) {
        if (dialog == null) {
            return;
        }
        if (!Boolean.TRUE.equals(dialog.getRootPane().getClientProperty("positioned"))) {
            dialog.setLocationRelativeTo(frame);
            dialog.getRootPane().putClientProperty("positioned", true);
        }
        if (dialog.isVisible()) {
            dialog.toFront();
        } else {
            dialog.setVisible(true);
        }
    }

    // ---- state ----------------------------------------------------------------------------------

    private void adoptLayout(CoopInstallLayout newLayout) {
        this.layout = newLayout;
        CoopLauncherLogging.configure(newLayout.launcherLog());
        LOG.info("使用安装目录 " + newLayout);
        append("安装目录：" + newLayout.installRoot());
        if (System.getenv("COOP_LAUNCHER_PREVIEW") == null) {
            clearAdoptConsent(newLayout, "上次启动遗留的状态");
        }
        this.config = CoopLauncherConfig.read(newLayout.coopOptions());
        if (config.readError() != null) {
            LOG.warn("无法读取设置文件：" + config.readError());
        } else {
            LOG.info("设置文件 " + (config.fileExisted() ? "已读取，配置键：" + config.keys()
                    : "尚不存在"));
        }
        prefill();
        refreshInstallRows();
        refreshSaveIndex("已选择该安装目录");
    }

    private void prefill() {
        String hostPort = config.value(CoopLauncherConfig.HOST_PORT).trim();
        String connectHost = config.value(CoopLauncherConfig.CONNECT_HOST).trim();
        String connectPort = config.value(CoopLauncherConfig.CONNECT_PORT).trim();

        boolean host = !hostPort.isEmpty() || connectHost.isEmpty();
        hostSegment.setSelected(host);
        guestSegment.setSelected(!host);

        hostPortField.setText(hostPort.isEmpty() ? String.valueOf(DEFAULT_PORT) : hostPort);
        guestHostField.setText(connectHost);
        guestPortField.setText(connectPort.isEmpty() ? String.valueOf(DEFAULT_PORT) : connectPort);

        String password = config.value(CoopLauncherConfig.PASSWORD);
        // Prefilling is not the player clearing the field, so the watcher has to stay quiet here or
        // an install with no saved password would never get a generated one.
        writingHostPassword = true;
        try {
            hostPasswordField.setText(password);
        } finally {
            writingHostPassword = false;
        }
        guestPasswordField.setText(password);

        String seed = config.value(CoopLauncherConfig.NEW_GAME_SEED);
        draftSeed = seed.trim();
        invitedNexWorldgen=config.value(CoopLauncherConfig.NEX_WORLDGEN);
        invitedNexIdentity=config.value(CoopLauncherConfig.NEX_WORLDGEN_IDENTITY);
        hostSeedField.setText(seed);
        guestSeedField.setText(seed);

        select(portMappingBox, config.value(CoopLauncherConfig.PORT_MAPPING),
                registryDefault(CoopOptionsRegistry.PORT_MAPPING));
        select(hudCornerBox, config.value(CoopLauncherConfig.HUD_CORNER),
                registryDefault(CoopOptionsRegistry.HUD_CORNER));
        markKeyField.setText(orDefault(config.value(CoopLauncherConfig.MARK_KEY),
                registryDefault(CoopOptionsRegistry.MARK_KEY)));
        select(sectorSizeBox, config.value(CoopLauncherConfig.SECTOR_SIZE), DEFAULT_SECTOR_SIZE);
        select(sectorAgeBox, config.value(CoopLauncherConfig.SECTOR_AGE), DEFAULT_STAR_AGE);
        draftSectorSize = selected(sectorSizeBox);
        draftSectorAge = selected(sectorAgeBox);
        setGuestWorldSettings(config.value(CoopLauncherConfig.SECTOR_SIZE),
                config.value(CoopLauncherConfig.SECTOR_AGE));

        setSpinner(reconnectGraceSpinner, CoopLauncherConfig.RECONNECT_GRACE_SECONDS);
        setFlag(bridgeEnabledBox, CoopLauncherConfig.LAUNCHER_BRIDGE_ENABLED);
        setSpinner(bridgePortSpinner, CoopLauncherConfig.LAUNCHER_BRIDGE_PORT);
        bridgePortSpinner.setEnabled(bridgeEnabledBox.isSelected());
        setSpinner(wiretapSampleSpinner, CoopLauncherConfig.DEBUG_WIRETAP_SAMPLE);
        setSpinner(interactionDelaySpinner, CoopLauncherConfig.DEBUG_INTERACTION_DELAY_MS);
        setFlag(diagnosticsBox, CoopLauncherConfig.DEBUG_DIAGNOSTICS);
        setFlag(wiretapBox, CoopLauncherConfig.DEBUG_WIRETAP);
        setFlag(combatSyncWorkersBox,CoopLauncherConfig.COMBAT_SYNC_WORKERS);
        setFlag(frameProfileBox, CoopLauncherConfig.DEBUG_FRAME_PROFILE);
        setFlag(fullFidelityBox, CoopLauncherConfig.FULL_FIDELITY_GUEST_SYSTEM);
        setFlag(ffDisableBox, CoopLauncherConfig.FF_DISABLE);
        setFlag(clockDisableBox, CoopLauncherConfig.CLOCK_DISABLE);
        setFlag(allowGameVersionMismatchBox, CoopLauncherConfig.ALLOW_GAME_VERSION_MISMATCH);
        // One-shot consent: never prefilled, so a previous launch's choice cannot repeat itself.
        adoptCampaignBox.setSelected(false);
        refreshCampaignEntries();
        onRoleChanged();
    }


    private void onRoleChanged() {
        boolean host = hostSegment.isSelected();
        ((CardLayout) sessionBody.getLayout()).show(sessionBody, host ? "host" : "guest");
        updateMultiplayerGuideText();
        connectionInputsChanged();
        if (host) {
            maybeGenerateHostPassword();
            maybeGenerateHostSeed();
            refreshInvitePreview();
        }
        updateLaunchGate();
        sessionBody.revalidate();
        sessionBody.repaint();
    }

    /** An old result must never describe a different endpoint or a different role. */
    private void connectionInputsChanged() {
        if (connectionButton == null || updatingConnectionAddress) {
            return;
        }
        cancelConnectionCheck("连接设置已更改");
        closeListener("连接设置已更改");
        checkingConnection = false;
        connectionChecked = false;
        setChips(List.of());
        setConnectionStatus("尚未检查连接", CoopIcons.Symbol.MINUS, CoopTheme.MUTED);
        note(hostSegment.isSelected() ? "请在联机伙伴尝试加入前检查连接。"
                : "请在游戏启动前检查房主的启动器。");
        updateLaunchGate();
    }

    private void refreshGuestSummary() {
        if (guestSummary == null) {
            return;
        }
        String address = guestHostField.getText().trim();
        String seed = guestSeedField == null ? "" : guestSeedField.getText().trim();
        String worldCode = CoopWorldSetupCode.create(seed, guestSectorSizeValue, guestSectorAgeValue);
        guestSummary.setText(address.isEmpty() ? "房主的战役和连接信息将显示在这里。"
                : CoopLauncherUi.brief(address + ":" + guestPortField.getText().trim() + " · "
                        + sectorSizeLabel(guestSectorSizeValue) + "星区 · 恒星年龄："
                        + starAgeLabel(guestSectorAgeValue) + " · "
                        + (worldCode.isEmpty() ? "无设置校验码" : "校验码 " + worldCode), 180));
        guestSummary.setToolTipText("星区种子：" + seed + "\n世界设置校验码：" + worldCode
                + "\n此校验码只验证输入内容；游戏生成后仍会检查星区指纹。");
    }

    // ---- which save to load ---------------------------------------------------------------------

    /**
     * Re-reads {@code saves/common/coop_saves.json.data} and the save folders it names, then
     * redraws the picker and both hint lines.
     *
     * <p>Off the event dispatch thread even though it is one small file and a stat per row: this
     * runs whenever the window comes back to the front, and a save folder on a slow or sleeping
     * drive would freeze the window for as long as the disk took. Same generation-counter shape as
     * the connection check - an alt-tab can start a second read before the first has landed, and
     * the older answer must not win.
     */
    private void refreshSaveIndex(String reason) {
        if (layout == null) {
            return;
        }
        java.nio.file.Path savesRoot = layout.saves().toPath();
        int generation = ++saveIndexGeneration;
        try {
            background.submit(() -> {
                CoopSaveIndexReader.Index read = CoopSaveIndexReader.read(savesRoot);
                SwingUtilities.invokeLater(() -> {
                    if (generation != saveIndexGeneration) {
                        return;
                    }
                    saveIndex = read;
                    LOG.info("读取联机存档列表，原因：" + reason + ": " + read.status() + ", "
                            + read.saves().size() + " 个存档"
                            + (read.problem().isEmpty() ? "" : "; " + read.problem()));
                    if (read.status() == CoopSaveIndexReader.Status.UNREADABLE
                            || read.status() == CoopSaveIndexReader.Status.TOO_NEW) {
                        append("联机存档列表（" + CoopSaveIndexReader.INDEX_DISPLAY_PATH
                                + "）无法使用：" + read.problem() + "。其他功能不受影响，"
                                + "仍然可以启动游戏。");
                    }
                    refreshCampaignEntries();
                    refreshGuestSaveHint();
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException ex) {
            // The window is closing and the worker is gone. Nothing left to draw the answer on.
            LOG.info("启动器正在关闭，不再读取联机存档列表");
        }
    }

    /**
     * Rebuilds the campaign drop-down from the current seed and save list, keeping whatever the
     * player had picked. A campaign whose last save has just been pruned falls back to New rather
     * than leaving a dead entry selected.
     */
    private void refreshCampaignEntries() {
        if (campaignBox == null || hostSaveHint == null) {
            return;
        }
        String wanted = selectedCampaignId();
        // The draft, not the field: while a saved campaign is picked the field shows that
        // campaign's seed, and the New entry has to keep quoting the seed New would use.
        List<CoopCampaignPicker.Entry> entries = CoopCampaignPicker.entries(
                draftSeed, saveIndex, ZoneId.systemDefault());
        writingCampaignBox = true;
        try {
            campaignBox.removeAllItems();
            for (CoopCampaignPicker.Entry entry : entries) {
                campaignBox.addItem(entry);
            }
            campaignBox.setSelectedItem(CoopCampaignPicker.select(entries, wanted));
        } finally {
            writingCampaignBox = false;
        }
        onCampaignPicked();
    }

    /**
     * The picker changed: the seed and world settings only mean something for a new campaign, the
     * folder line names the save, and the invite has to carry the campaign id from now on.
     */
    private void onCampaignPicked() {
        CoopCampaignPicker.Entry entry = selectedCampaignEntry();
        applyPickedWorldSettings(entry);
        boolean newCampaign = CoopCampaignPicker.worldControlsEnabled(entry);
        hostSeedField.setEnabled(newCampaign);
        hostSeedGenerateButton.setEnabled(newCampaign);
        customizeButton.setText(newCampaign ? "自定义" : "详情");
        sectorSizeBox.setEnabled(newCampaign);
        sectorAgeBox.setEnabled(newCampaign);
        String folder = CoopCampaignPicker.folderLine(entry);
        campaignFolderLabel.setText(folder);
        campaignFolderLabel.setVisible(!folder.isEmpty());
        setHint(hostSaveHint, CoopCampaignPicker.hint(
                entry == null ? "" : entry.campaignId(), saveIndex, ZoneId.systemDefault()), true);
        hostSaveDetails.setText(hostSaveHint.getToolTipText());
        refreshInvitePreview();
    }

    /**
     * The seed box and the two world drop-downs follow the picker: a saved campaign puts its own
     * seed, sector size and star age there, New puts the drafts back. Only on an actual change of
     * pick - a redraw of the same pick must not fight the controls.
     *
     * <p>A campaign saved before the mod recorded a value has none, and that control is then left
     * where the host had it; the hint line under the picker says so.
     *
     * <p>The write is queued rather than done here because this method is reachable from the seed
     * field's own document listener (a keystroke rebuilds the picker), and Swing throws
     * "Attempt to mutate in notification" for a document changed inside its own notification.
     */
    private void applyPickedWorldSettings(CoopCampaignPicker.Entry entry) {
        String picked = entry == null ? CoopCampaignPicker.NEW_CAMPAIGN_ID : entry.campaignId();
        if (picked.equals(pickedCampaignId)) {
            return;
        }
        if (pickedCampaignId.isEmpty()) {
            // Leaving New: whatever is in the controls is the draft, even if it was never generated.
            draftSeed = hostSeedField.getText().trim();
            draftSectorSize = selected(sectorSizeBox);
            draftSectorAge = selected(sectorAgeBox);
        }
        pickedCampaignId = picked;
        String currentSeed = hostSeedField.getText().trim();
        String wantedSeed = CoopCampaignPicker.seedAfterPick(entry, draftSeed, currentSeed);
        String wantedSize = knownOption(sectorSizeBox, "星区大小",
                CoopCampaignPicker.sectorSizeAfterPick(entry, draftSectorSize,
                        selected(sectorSizeBox)));
        String wantedAge = knownOption(sectorAgeBox, "恒星年龄",
                CoopCampaignPicker.sectorAgeAfterPick(entry, draftSectorAge,
                        selected(sectorAgeBox)));
        boolean seedChanged = !wantedSeed.equals(currentSeed);
        boolean sizeChanged = !wantedSize.equalsIgnoreCase(selected(sectorSizeBox));
        boolean ageChanged = !wantedAge.equalsIgnoreCase(selected(sectorAgeBox));
        if (!seedChanged && !sizeChanged && !ageChanged) {
            return;
        }
        LOG.info("已选择战役（" + (picked.isEmpty() ? "new" : picked) + "）；种子=" + wantedSeed
                + " 星区大小=" + wantedSize + " 恒星年龄=" + wantedAge);
        SwingUtilities.invokeLater(() -> {
            writingSeedField = true;
            writingWorldBoxes = true;
            try {
                if (seedChanged) {
                    hostSeedField.setText(wantedSeed);
                }
                if (sizeChanged) {
                    select(sectorSizeBox, wantedSize, wantedSize);
                }
                if (ageChanged) {
                    select(sectorAgeBox, wantedAge, wantedAge);
                }
            } finally {
                writingSeedField = false;
                writingWorldBoxes = false;
            }
            refreshInvitePreview();
        });
    }

    /**
     * {@code wanted} when the drop-down has it, and whatever is selected now when it does not. A
     * value this launcher does not offer can only come from a save index written by another version
     * of the mod, and snapping the box to its first entry would put a sector size in the invite that
     * nobody chose.
     */
    private static String knownOption(JComboBox<String> box, String what, String wanted) {
        String trimmed = wanted == null ? "" : wanted.trim();
        for (int i = 0; i < box.getItemCount(); i++) {
            if (trimmed.equalsIgnoreCase(box.getItemAt(i))) {
                return trimmed;
            }
        }
        if (!trimmed.isEmpty()) {
            LOG.warn("存档索引记录的" + what + " \"" + trimmed + "\\”，但当前"
                    + "启动器没有该选项；下拉框保持当前选择");
        }
        return selected(box);
    }

    /**
     * A move of either world drop-down. While a new campaign is picked the boxes <em>are</em> the
     * draft, so the draft follows them; picking a saved campaign disables both, so nothing but our
     * own write can get here otherwise.
     */
    private void onWorldBoxEdited() {
        if (writingWorldBoxes) {
            // Our own write, made to match a pick that has already been applied everywhere.
            return;
        }
        if (CoopCampaignPicker.worldControlsEnabled(selectedCampaignEntry())) {
            draftSectorSize = selected(sectorSizeBox);
            draftSectorAge = selected(sectorAgeBox);
        }
        refreshInvitePreview();
    }

    /**
     * A keystroke in the seed box. While a new campaign is picked the box <em>is</em> the draft, so
     * the draft follows it; the picker redraws either way because the New entry quotes the seed.
     */
    private void onSeedFieldEdited() {
        if (writingSeedField) {
            // Our own write, made to match a pick that has already been applied everywhere.
            return;
        }
        if (CoopCampaignPicker.worldControlsEnabled(selectedCampaignEntry())) {
            draftSeed = hostSeedField.getText().trim();
        }
        refreshCampaignEntries();
    }

    private CoopCampaignPicker.Entry selectedCampaignEntry() {
        Object item = campaignBox == null ? null : campaignBox.getSelectedItem();
        return item instanceof CoopCampaignPicker.Entry entry ? entry : null;
    }

    /** The campaign the host picked, {@code ""} for a new one. */
    private String selectedCampaignId() {
        CoopCampaignPicker.Entry entry = selectedCampaignEntry();
        return entry == null ? "" : entry.campaignId();
    }

    /** The guest's line, which only says anything once an invite has parsed. */
    private void refreshGuestSaveHint() {
        if (guestSaveHint == null) {
            return;
        }
        if (!guestInviteAccepted) {
            guestSaveHint.setText("");
            guestSaveHint.setVisible(true);
            return;
        }
        setHint(guestSaveHint,
                CoopCampaignPicker.hint(invitedCampaignId, saveIndex, ZoneId.systemDefault()), true);
    }

    /**
     * Writes one hint line. A line that names a save is picked out in the accent colour, because it
     * is the one sentence on the card the player has to act on before pressing anything.
     */
    private void setHint(JTextArea target, String text, boolean visible) {
        text = text.replace("上方的种子", "共享种子");
        target.setText(CoopLauncherUi.brief(text, 165));
        target.setToolTipText(text);
        target.setForeground(text.startsWith("加载存档") ? CoopTheme.ACCENT : CoopTheme.MUTED);
        target.setVisible(true);
        if (target.getParent() != null) {
            target.getParent().revalidate();
        }
    }

    /** A host always has a seed: a new campaign without one cannot be matched by the guest. */
    private void maybeGenerateHostSeed() {
        if (!hostSeedField.getText().trim().isEmpty()) {
            return;
        }
        String seed = CoopSeeds.generate();
        draftSeed = seed;
        hostSeedField.setText(seed);
        LOG.info("已为房主生成种子：" + seed);
        append("已生成种子 " + seed + "。种子只对新战役生效；邀请链接会包含"
                + "它。");
    }

    /**
     * Enables LAUNCH only when the fields a launch needs are there, and says in the footer what is
     * missing otherwise. Install problems and a running game also hold it.
     */
    private void updateLaunchGate() {
        if (launchButton == null || footerHint == null) {
            return;
        }
        String reason = launchBlockedReason();
        launchButton.setEnabled(reason == null);
        connectionButton.setEnabled(!checkingConnection && !mappingCleanupPending && !gameRunning
                && (hostSegment.isSelected() ? validPort(hostPortField.getText())
                : !guestHostField.getText().trim().isEmpty() && validPort(guestPortField.getText())));
        connectionButton.setText(checkingConnection || mappingCleanupPending ? "检查中…"
                : connectionChecked ? "重新检查" : "检查连接");
        refreshGuestSummary();
        if (gameRunning) {
            footerHint.setText("请在《远行星号》启动器中点击“游玩”，然后新建或加载战役。");
            footerHint.setForeground(CoopTheme.MUTED);
        } else if (reason != null) {
            footerHint.setText(reason);
            footerHint.setForeground(CoopTheme.WARN);
        } else {
            footerHint.setText("打开《远行星号》启动器，然后点击“游玩”。");
            footerHint.setForeground(CoopTheme.MUTED);
        }
        launchButton.setToolTipText(reason);
    }

    private String launchBlockedReason() {
        if (gameRunning) {
            return "游戏已经由此启动器启动。";
        }
        if (layout == null) {
            return "请在“安装详情”中选择《远行星号》的安装目录。";
        }
        if (CoopInstallCheck.blocked(installRows)) {
            return "请先在“详情”中解决安装问题，再启动游戏。";
        }
        if (mappingCleanupPending || checkingConnection) {
            return "正在完成连接检查，请稍候再启动。";
        }
        if (hostSegment.isSelected()) {
            if (!validPort(hostPortField.getText())) {
                return "端口必须是 1 到 65535 之间的数字。";
            }
            if (CoopSeeds.validate(hostSeedField.getText().trim()) != null) {
                return "请在“战役设置”中填写有效的星区种子。";
            }
            return null;
        }
        if (guestHostField.getText().trim().isEmpty()) {
            return "请粘贴房主的邀请链接，或手动输入房主地址。";
        }
        if (!guestInviteField.getText().trim().isEmpty() && !guestInviteAccepted) {
            return "请修正邀请链接，或清空后手动填写连接信息。";
        }
        if (!validPort(guestPortField.getText())) {
            return "端口必须是 1 到 65535 之间的数字。";
        }
        return null;
    }

    private static boolean validPort(String text) {
        try {
            int port = Integer.parseInt(text == null ? "" : text.trim());
            return port >= 1 && port <= 65535;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    /** A document listener that runs the same action on every kind of edit. */
    private static DocumentListener onAnyEdit(Runnable action) {
        return new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent event) {
                action.run();
            }

            @Override
            public void removeUpdate(DocumentEvent event) {
                action.run();
            }

            @Override
            public void changedUpdate(DocumentEvent event) {
                action.run();
            }
        };
    }

    /**
     * Fills an empty host password field with a generated one. Does nothing once the player has
     * emptied the field themselves, and nothing when they have already typed something.
     */
    private void maybeGenerateHostPassword() {
        if (hostPasswordCleared || !password(hostPasswordField).isEmpty()) {
            return;
        }
        writingHostPassword = true;
        try {
            hostPasswordField.setText(CoopPasswords.generate());
        } finally {
            writingHostPassword = false;
        }
        // The value never reaches the log. The whole point of it is that only the two players see it.
        LOG.info("已生成房主密码，长度为 " + CoopPasswords.LENGTH + " 个字符；"
                + "密码内容不会写入日志");
        append("已为你生成密码，邀请链接会包含该密码。如不需要密码，请清空此字段"
                + "即可创建开放房间。");
    }

    /** Notices the player emptying the host password field, so nothing refills it afterwards. */
    private void noticeHostPasswordCleared() {
        if (writingHostPassword || hostPasswordCleared) {
            return;
        }
        if (password(hostPasswordField).isEmpty()) {
            hostPasswordCleared = true;
            LOG.info("房主清空了密码字段；本次启动将使用无密码模式");
        }
    }

    /** Keeps the read-only invite line in step with the host fields. */
    private void refreshInvitePreview() {
        if (invitePreviewField == null) {
            return;
        }
        String invite = buildInvite(false);
        invitePreviewField.setText(invite == null ? "" : invite);
        invitePreviewField.setCaretPosition(0);
        boolean validSeed = CoopSeeds.validate(hostSeedField.getText().trim()) == null;
        String worldCode = CoopWorldSetupCode.create(hostSeedField.getText().trim(),
                selected(sectorSizeBox), selected(sectorAgeBox));
        boolean missingAddress = publicAddressField.getText().trim().isEmpty();
        copyInviteButton.setEnabled(!addressLookupRunning && validSeed
                && validPort(hostPortField.getText()) && (invite != null || missingAddress));
        copyInviteButton.setText(addressLookupRunning ? "正在查询…"
                : invite != null && invite.equals(copiedInvite) ? "已复制" : "复制邀请链接");
        hostEndpoint.setText(missingAddress ? "未选择地址"
                : publicAddressField.getText().trim() + ":" + hostPortField.getText().trim()
                + (password(hostPasswordField).isEmpty() ? " · 开放房间" : " · 已设置密码"));
        hostEndpoint.setToolTipText(hostEndpoint.getText());
        worldSummary.setText(sectorSizeLabel(selected(sectorSizeBox)) + "星区 · 恒星年龄："
                + starAgeLabel(selected(sectorAgeBox))
                + " · " + (worldCode.isEmpty() ? "世界设置不完整 · " : "校验码 " + worldCode + " · ")
                + (!validSeed ? "种子需要检查"
                : selectedCampaignId().isEmpty() ? "已生成种子" : "已保存的战役"));
        worldSummary.setToolTipText("星区种子：" + hostSeedField.getText().trim()
                + "\n世界设置校验码：" + worldCode
                + "\n此校验码只确认种子、星区大小和恒星年龄；游戏仍会检查生成后的星区。");
        String feedback = addressLookupRunning ? "正在查询地址…"
                : !validSeed ? "请在“自定义”中设置有效种子。"
                : !validPort(hostPortField.getText()) ? "请在“编辑连接”中设置有效端口。"
                : missingAddress ? "请先复制邀请链接以查询地址，或手动编辑连接。"
                : invite == null ? "请在“编辑连接”中检查地址。"
                : invite.equals(copiedInvite) ? "邀请链接已复制 · 请发送给联机伙伴"
                : !copiedInvite.isEmpty() ? "设置已更改 · 请重新复制邀请链接" : "可以分享";
        inviteFeedback.setText(feedback);
        inviteFeedback.setForeground(invite == null ? CoopTheme.MUTED : CoopTheme.OK);
        updateLaunchGate();
    }

    /**
     * The invite for the current host fields, or {@code null} when a field is missing or wrong.
     * With {@code loud} the reason is shown; the live preview stays quiet.
     */
    private String buildInvite(boolean loud) {
        String address = publicAddressField.getText().trim();
        String portText = hostPortField.getText().trim();
        String seed = hostSeedField.getText().trim();
        if (address.isEmpty() || portText.isEmpty()) {
            return null;
        }
        int port;
        try {
            port = Integer.parseInt(portText);
        } catch (NumberFormatException ex) {
            if (loud) {
                fail("端口必须是 1 到 65535 之间的数字，当前输入为“" + portText + "\".");
            }
            return null;
        }
        if (port < 1 || port > 65535) {
            if (loud) {
                fail("端口必须在 1 到 65535 之间。");
            }
            return null;
        }
        String seedProblem = CoopSeeds.validate(seed);
        if (seedProblem != null) {
            if (loud) {
                fail("此种子无效：" + seedProblem + "。请点击“生成种子”重新生成。");
            }
            return null;
        }
        try {
            return CoopInvite.format(address, port, seed, password(hostPasswordField),
                    selected(sectorSizeBox), selected(sectorAgeBox), selectedCampaignId());
        } catch (IllegalArgumentException ex) {
            if (loud) {
                fail("无法生成邀请链接：" + ex.getMessage());
            }
            return null;
        }
    }

    private void refreshInstallRows() {
        if (layout == null) {
            return;
        }
        config = CoopLauncherConfig.read(layout.coopOptions());
        installRows = CoopInstallCheck.inspect(layout, config.readError(),
                allowGameVersionMismatchBox != null && allowGameVersionMismatchBox.isSelected());
        for (CoopInstallCheck.Row row : installRows) {
            LOG.info("安装检查 " + row);
        }
        renderRows();
        int fails = 0;
        int warns = 0;
        for (CoopInstallCheck.Row row : installRows) {
            if (row.status() == CoopInstallCheck.Status.FAIL) {
                fails++;
            } else if (row.status() == CoopInstallCheck.Status.WARN) {
                warns++;
            }
        }
        append("安装检查：" + fails + " 个问题，" + warns + " 条警告。");
        for (CoopInstallCheck.Row row : installRows) {
            if (row.status() != CoopInstallCheck.Status.OK) {
                append("  " + row);
            }
        }
    }

    /** Redraws the install card from {@link #installRows} plus the update row, if one has landed. */
    private void renderRows() {
        List<CoopInstallCheck.Row> all = new ArrayList<>(installRows);
        if (updateRow != null) {
            all.add(updateRow);
        }
        int fails = 0;
        int warns = 0;
        for (CoopInstallCheck.Row row : all) {
            if (row.status() == CoopInstallCheck.Status.FAIL) {
                fails++;
            } else if (row.status() == CoopInstallCheck.Status.WARN) {
                warns++;
            }
        }
        if (fails > 0) {
            installSummary.set(fails + (fails == 1 ? " 个问题" : " 个问题")
                    + (warns > 0 ? "；" + warns + " 条警告" : ""),
                    CoopTheme.FAIL);
        } else if (warns > 0) {
            installSummary.set(warns + " 条警告", CoopTheme.WARN);
        } else if (all.isEmpty()) {
            installSummary.set("未选择安装目录", CoopTheme.INFO);
        } else {
            installSummary.set("安装检查通过", CoopTheme.OK);
        }
        updateLaunchGate();

        rowsPanel.removeAll();
        int hidden = 0;
        for (CoopInstallCheck.Row row : all) {
            boolean interesting = row.status() != CoopInstallCheck.Status.OK;
            if (!interesting && !showAllRows) {
                hidden++;
                continue;
            }
            JButton trailing = null;
            if (row == updateRow && !updateUrl.isEmpty()) {
                trailing = CoopTheme.inline("打开版本发布页");
                trailing.addActionListener(event -> {
                    LOG.info("正在打开版本发布页 " + updateUrl);
                    openUrl(updateUrl);
                });
            } else if (row.fixable() != null) {
                CoopInstallFixer.Target target = row.fixable();
                String label = row.label();
                trailing = CoopTheme.inline("修复");
                trailing.setToolTipText("让启动器自动修改此文件。修改前会将 vmparams 备份到"
                        + "vmparams.backup。");
                trailing.addActionListener(event -> applyInstallFix(List.of(target), label));
            }
            rowsPanel.add(renderRow(row, trailing));
        }
        showAllButton.setText(showAllRows ? "隐藏已通过的检查项"
                : "显示全部检查项（" + hidden + " 项已通过）");
        showAllButton.setVisible(hidden > 0 || showAllRows);
        rowsPanel.revalidate();
        rowsPanel.repaint();
    }

    private JComponent renderRow(CoopInstallCheck.Row row, JComponent trailing) {
        Dot dot = new Dot(CoopTheme.statusColor(row.status()));

        JLabel label = new JLabel(row.label());
        label.setForeground(CoopTheme.TEXT);

        JTextArea detail = CoopTheme.paragraph(row.detail());
        detail.setToolTipText(row.detail());

        JLabel fix = null;
        if (!row.fix().isEmpty()) {
            fix = new JLabel("<html><body style='width: 460px'>" + escape(row.fix())
                    + "</body></html>");
            fix.setForeground(CoopTheme.MUTED);
            fix.setFont(fix.getFont().deriveFont(Font.ITALIC, (float) fix.getFont().getSize() - 1f));
        }

        JPanel panel = new JPanel(new InstallRowLayout(dot, label, detail, trailing, fix));
        panel.setOpaque(false);
        panel.setBorder(BorderFactory.createEmptyBorder(3, 0, 3, 0));
        panel.add(dot);
        panel.add(label);
        panel.add(detail);
        if (trailing != null) {
            panel.add(trailing);
        }
        if (fix != null) {
            panel.add(fix);
        }
        return panel;
    }

    /**
     * One install row: a status dot, the check's name, the wrapping detail, an optional button on
     * the same line, and the italic fix line under the name.
     *
     * <p>Laid out by hand because the detail's height is a function of the width the dialog hands
     * the row - a 200-character detail is one line in a wide window and four in a narrow one - and
     * every stock layout manager wants a preferred height before anything has a width. Measured
     * that way, a row is capped at one line and the rest of its text is drawn over the rows above
     * and below it.
     */
    private static final class InstallRowLayout implements LayoutManager {
        /** Cell padding from the GridBagLayout this replaced; unscaled, as it was there. */
        private static final int DOT_LEFT = 2;
        private static final int DOT_TOP = 5;
        private static final int DOT_GAP = 10;
        private static final int LABEL_GAP = 8;
        private static final int TRAILING_GAP = 8;
        private static final int FIX_GAP = 2;

        private final Component dot;
        private final Component label;
        private final Component detail;
        private final Component trailing;
        private final Component fix;

        InstallRowLayout(Component dot, Component label, Component detail, Component trailing,
                         Component fix) {
            this.dot = dot;
            this.label = label;
            this.detail = detail;
            this.trailing = trailing;
            this.fix = fix;
        }

        @Override
        public void addLayoutComponent(String name, Component child) {
        }

        @Override
        public void removeLayoutComponent(Component child) {
        }

        @Override
        public Dimension preferredLayoutSize(Container parent) {
            synchronized (parent.getTreeLock()) {
                Insets insets = parent.getInsets();
                int given = parent.getWidth() - insets.left - insets.right;
                // Before the first layout the row has no width. Measure against a plausible one
                // rather than an unwrapped line: too tall leaves a gap for one pass, too short
                // overlaps the neighbours.
                int width = given > 0 ? given : com.formdev.flatlaf.util.UIScale.scale(360);
                return new Dimension(width + insets.left + insets.right,
                        arrange(parent, width, false) + insets.top + insets.bottom);
            }
        }

        @Override
        public Dimension minimumLayoutSize(Container parent) {
            return preferredLayoutSize(parent);
        }

        @Override
        public void layoutContainer(Container parent) {
            synchronized (parent.getTreeLock()) {
                Insets insets = parent.getInsets();
                arrange(parent, Math.max(1, parent.getWidth() - insets.left - insets.right), true);
            }
        }

        /** Returns the height this row needs at {@code width}, placing its parts when asked to. */
        private int arrange(Container parent, int width, boolean place) {
            Insets insets = parent.getInsets();
            int left = insets.left;
            int top = insets.top;
            int right = left + width;

            Dimension dotSize = dot.getPreferredSize();
            Dimension labelSize = label.getPreferredSize();
            int labelX = left + DOT_LEFT + dotSize.width + DOT_GAP;
            int detailX = labelX + labelSize.width + LABEL_GAP;
            Dimension trailingSize = trailing == null ? new Dimension() : trailing.getPreferredSize();
            int detailRight = right - (trailing == null ? 0 : trailingSize.width + TRAILING_GAP);
            int detailWidth = Math.max(1, detailRight - detailX);
            // The wrapped height is only knowable once the text area has been told how wide it is.
            detail.setSize(detailWidth, Math.max(1, detail.getHeight()));
            int detailHeight = detail.getPreferredSize().height;

            int firstLine = Math.max(Math.max(DOT_TOP + dotSize.height, labelSize.height),
                    Math.max(detailHeight, trailingSize.height));
            if (place) {
                dot.setBounds(left + DOT_LEFT, top + DOT_TOP, dotSize.width, dotSize.height);
                label.setBounds(labelX, top, labelSize.width, labelSize.height);
                detail.setBounds(detailX, top, detailWidth, detailHeight);
                if (trailing != null) {
                    trailing.setBounds(detailRight + TRAILING_GAP, top,
                            trailingSize.width, trailingSize.height);
                }
            }
            int height = firstLine;
            if (fix != null) {
                // The fix line is html with its own wrap width, so it is drawn at the width it was
                // measured at; anything wider and it would re-wrap into fewer lines than measured.
                Dimension fixSize = fix.getPreferredSize();
                int fixWidth = Math.min(Math.max(1, right - labelX), fixSize.width);
                if (place) {
                    fix.setBounds(labelX, top + firstLine + FIX_GAP, fixWidth, fixSize.height);
                }
                height += FIX_GAP + fixSize.height;
            }
            return height;
        }
    }

    // ---- fixing the install ---------------------------------------------------------------------

    /**
     * Runs one or more install fixes off the event dispatch thread and re-checks the install when
     * they land. Every verdict, including "nothing to change", goes into the log drawer: a button
     * that changes a red row to green without saying what it did to a file the player did not know
     * they had is worse than no button.
     */
    private void applyInstallFix(List<CoopInstallFixer.Target> targets, String what) {
        if (layout == null) {
            append("请先选择《远行星号》的安装目录。");
            return;
        }
        LOG.info("收到安装修复请求：" + what + " " + targets);
        append("正在修复：" + what + ".");
        CoopInstallLayout install = layout;
        List<CoopInstallFixer.Target> wanted = List.copyOf(targets);
        background.submit(() -> {
            List<CoopInstallFixer.Result> results = new ArrayList<>();
            for (CoopInstallFixer.Target one : wanted) {
                try {
                    results.add(CoopInstallFixer.apply(install, one));
                } catch (Exception ex) {
                    LOG.error("安装修复操作：" + one + " 出现异常", ex);
                    results.add(new CoopInstallFixer.Result(false, false,
                            "修复操作 " + one + "失败：" + ex));
                }
            }
            SwingUtilities.invokeLater(() -> finishInstallFix(results));
        });
    }

    /** The event-dispatch-thread half of {@link #applyInstallFix}. */
    private void finishInstallFix(List<CoopInstallFixer.Result> results) {
        boolean denied = false;
        for (CoopInstallFixer.Result result : results) {
            LOG.info("安装修复：changed=" + result.changed() + " accessDenied="
                    + result.accessDenied() + " " + result.message());
            append(result.message());
            denied = denied || result.accessDenied();
        }
        refreshInstallRows();
        if (denied) {
            offerElevatedRelaunch();
        }
    }

    /**
     * The install is somewhere this launcher may not write - almost always {@code Program Files},
     * where Windows hands an unelevated process a read-only view of the folder. Offers to start the
     * same launcher again with administrator rights and let that copy make the edit.
     */
    private void offerElevatedRelaunch() {
        if (layout == null) {
            return;
        }
        if (alreadyElevated) {
            // This copy is the elevated one and the write still failed, so a second UAC prompt
            // would only produce a third launcher window with the same answer.
            LOG.warn("提升权限后的启动器仍无法写入；不再重复请求");
            append("即使使用管理员权限，Windows 仍然拒绝写入。可能有其他程序占用"
                    + "这些文件，例如杀毒软件、只读属性，或游戏安装目录"
                    + "属于其他用户账户。");
            appendManualFix();
            return;
        }
        int answer = JOptionPane.showConfirmDialog(frame,
                "Windows 不允许启动器写入《远行星号》目录。\n\n"
                        + "如果游戏安装在 Program Files 下，就可能发生此问题。启动器可以"
                        + "尝试以管理员权限重新启动，再进行"
                        + "修改。\n\n"
                        + "是否以管理员身份重新启动启动器？",
                WINDOW_TITLE, JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (answer != JOptionPane.YES_OPTION) {
            LOG.info("用户在对话框中取消了管理员权限重启");
            append("未修改任何文件。若要手动处理，请：");
            appendManualFix();
            return;
        }
        List<String> command = elevatedRelaunchCommand(System.getProperty("java.home"),
                System.getProperty("java.class.path"), System.getProperty("user.dir"));
        LOG.info("正在请求 Windows 管理员权限：" + command);
        append("正在请求 Windows 管理员权限。请批准系统提示，随后会打开另一个启动器窗口，"
                + "当前窗口将关闭。");
        background.submit(() -> {
            String failure = elevatedRelaunchFailure(command);
            SwingUtilities.invokeLater(() -> {
                if (failure == null) {
                    LOG.info("已启动提升权限的启动器，正在关闭当前窗口");
                    shutdown();
                    return;
                }
                LOG.warn("未能以管理员权限重新启动：" + failure);
                append("启动器未能以管理员权限重新启动：" + failure + ".");
                appendManualFix();
                fail("无法获取管理员权限，因此未进行修改。"
                        + "具体步骤见下方日志以及 docs/player/INSTALL.md"
                        + "第 3 节；点击“指南”可打开说明。");
            });
        });
    }

    /** Puts the manual instructions for every outstanding fixable row into the log drawer. */
    private void appendManualFix() {
        for (CoopInstallCheck.Row row : installRows) {
            if (row.fixable() != null && row.status() != CoopInstallCheck.Status.OK) {
                append("  " + row.label() + ": " + row.fix());
            }
        }
        append("两处修改的步骤写在 docs/player/INSTALL.md 第 3、4 节。点击“指南”"
                + "即可打开说明。");
    }

    /**
     * The command that starts this same launcher elevated. Reconstructed from the running JVM
     * rather than hardcoded, so it follows the install the player actually started from.
     *
     * <p><b>Why {@code [char]34} instead of a double quote.</b> The whole {@code -Command} value
     * travels as one argument through {@code ProcessBuilder}, which wraps an argument containing
     * spaces in double quotes of its own and does not escape the ones already inside it - the
     * classpath's quotes would be eaten and an install under {@code Program Files} would arrive as
     * two arguments. Building the quotes on the PowerShell side keeps every double quote out of the
     * Java argument. Single quotes are doubled, which is PowerShell's own escape.
     */
    static List<String> elevatedRelaunchCommand(String javaHome, String classPath,
                                                String workingDirectory) {
        String javaw = javaHome + File.separator + "bin" + File.separator + "javaw.exe";
        String arguments = "('-cp ' + [char]34 + " + psQuote(classPath) + " + [char]34 + ' "
                + CoopLauncherApp.class.getName() + " " + APPLY_FIX_FLAG + "')";
        String command = "Start-Process -FilePath " + psQuote(javaw)
                + " -ArgumentList " + arguments
                + " -WorkingDirectory " + psQuote(workingDirectory)
                + " -Verb RunAs -ErrorAction Stop";
        return List.of("powershell", "-NoProfile", "-Command", command);
    }

    /** A PowerShell single-quoted literal. The only escape inside one is a doubled quote. */
    private static String psQuote(String value) {
        return "'" + (value == null ? "" : value.replace("'", "''")) + "'";
    }

    /**
     * Runs the elevated relaunch and says why it did not happen, or {@code null} when it did.
     *
     * <p>Deliberately thin: none of this can be unit-tested, because the answer comes from a UAC
     * prompt. {@code -ErrorAction Stop} is what turns a declined prompt into a non-zero exit -
     * without it {@code Start-Process}'s failure is a non-terminating error and PowerShell still
     * exits 0.
     */
    private static String elevatedRelaunchFailure(List<String> command) {
        try {
            Process process = new ProcessBuilder(command)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            if (!process.waitFor(3, TimeUnit.MINUTES)) {
                process.destroy();
                return "没有回应 Windows 权限提示";
            }
            int exit = process.exitValue();
            if (exit == 0) {
                return null;
            }
            return "PowerShell 已退出（代码 " + exit + "），这通常表示权限请求被拒绝";
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return "等待过程被中断";
        } catch (Exception ex) {
            return String.valueOf(ex);
        }
    }

    private void setChips(List<Chip> chips) {
        chipRow.removeAll();
        for (Chip chip : chips) {
            chipRow.add(chip);
        }
        chipRow.revalidate();
        chipRow.repaint();
    }

    private void note(String text) {
        connectionNote.setText(text);
        connectionNote.setVisible(!text.isEmpty());
        connectionSummary.setText(CoopLauncherUi.brief(text, 135));
        connectionSummary.setToolTipText(text);
        connectionNote.getParent().revalidate();
    }

    // ---- actions --------------------------------------------------------------------------------

    private void copyInvite() {
        LOG.info("点击了“复制邀请链接”");
        String address = publicAddressField.getText().trim();
        if (address.isEmpty()) {
            append("正在先查询公网地址。");
            lookUpPublicAddress(this::finishCopyInvite, true);
            return;
        }
        finishCopyInvite();
    }

    private void finishCopyInvite() {
        String address = publicAddressField.getText().trim();
        if (address.isEmpty()) {
            fail("邀请链接中没有可用地址。请点击“查询”或手动输入地址，然后再次复制。");
            return;
        }
        String invite = buildInvite(true);
        if (invite == null) {
            return;
        }
        if (!setClipboard(invite)) {
            inviteFeedback.setText("剪贴板不可用 · 请到“编辑连接”中手动复制完整邀请链接。");
            inviteFeedback.setForeground(CoopTheme.WARN);
            return;
        }
        copiedInvite = invite;
        refreshInvitePreview();
        LOG.info("已复制邀请链接，地址：" + address + ":" + hostPortField.getText().trim() + " seed="
                + hostSeedField.getText().trim() + " password="
                + (password(hostPasswordField).isEmpty() ? "none" : "set"));
        append("邀请链接已复制。请发送给联机伙伴，然后检查连接。");
    }

    private void pasteInvite() {
        LOG.info("点击了“粘贴邀请链接”");
        String text = readClipboard().trim();
        if (text.isEmpty()) {
            guestInviteNote.setText("剪贴板为空。请先复制房主的邀请链接。");
            guestInviteNote.setForeground(CoopTheme.WARN);
            guestInviteField.requestFocusInWindow();
            return;
        }
        writingGuestInvite = true;
        try {
            guestInviteField.setText(text);
        } finally {
            writingGuestInvite = false;
        }
        applyInviteText(text, true);
        guestInviteField.setCaretPosition(0);
    }

    private void onGuestInviteTyped() {
        if (writingGuestInvite) {
            return;
        }
        String text = guestInviteField.getText().trim();
        if (text.isEmpty()) {
            guestInviteNote.setForeground(CoopTheme.MUTED);
            guestInviteNote.setText("请粘贴邀请链接，或手动填写连接信息。");
            guestInviteAccepted = false;
            invitedCampaignId = "";
            invitedNexWorldgen="";invitedNexIdentity="";
            refreshGuestSaveHint();
            updateLaunchGate();
            return;
        }
        applyInviteText(text, false);
    }

    static CoopInvite.Parsed parseDesktopInvite(String text) {
        CoopInvite.Parsed parsed = CoopInvite.parse(text);
        if (!parsed.ok() || parsed.invite().worldTicket().isEmpty()) {
            return parsed;
        }
        return new CoopInvite.Parsed(null, "此邀请需要等待房主确认开局配置。请在浏览器启动器中打开邀请。");
    }

    private void applyInviteText(String text, boolean loud) {
        CoopInvite.Parsed parsed = parseDesktopInvite(text);
        if (!parsed.ok()) {
            guestInviteNote.setForeground(CoopTheme.FAIL);
            guestInviteNote.setText(CoopLauncherUi.brief("邀请链接不可用：" + parsed.error(), 150));
            guestInviteNote.setToolTipText(parsed.error());
            guestInviteAccepted = false;
            invitedCampaignId = "";
            invitedNexWorldgen="";invitedNexIdentity="";
            refreshGuestSaveHint();
            updateLaunchGate();
            if (loud) {
                LOG.warn("无法使用邀请链接：" + parsed.error());
                guestInviteField.requestFocusInWindow();
            }
            return;
        }
        CoopInvite invite = parsed.invite();
        guestHostField.setText(invite.host());
        guestPortField.setText(String.valueOf(invite.port()));
        guestPasswordField.setText(invite.password());
        guestSeedField.setText(invite.seed());
        setGuestWorldSettings(invite.sectorSize(), invite.sectorAge());
        String summary = "已读取邀请链接。房主：" + invite.host() + ":" + invite.port()
                + (invite.seed().isEmpty() ? "，没有种子" : "，种子 " + invite.seed())
                + "，星区大小：" + sectorSizeLabel(guestSectorSizeValue)
                + "，恒星年龄：" + starAgeLabel(guestSectorAgeValue)
                + (invite.password().isEmpty() ? "，没有密码" : "，已设置密码") + "。";
        guestInviteNote.setForeground(CoopTheme.OK);
        guestInviteNote.setText("邀请已接受 · "
                + (invite.password().isEmpty() ? "开放房间" : "已包含密码"));
        guestInviteNote.setToolTipText(summary);
        invitedCampaignId = invite.campaignId();
        invitedNexWorldgen=invite.nexWorldgen();
        invitedNexIdentity=invitedNexWorldgen.isEmpty()?"":coop.config.CoopNexWorldgenData.identity(invite.seed(),guestSectorSizeValue,guestSectorAgeValue,invite.campaignId());
        guestInviteAccepted = true;
        refreshGuestSaveHint();
        refreshGuestSummary();
        updateLaunchGate();
        LOG.info("邀请链接已接受：" + invite);
        append(summary);
        append(guestSaveHint.getText());
    }

    private void lookUpPublicAddress(Runnable then) {
        lookUpPublicAddress(then, false);
    }

    /**
     * Looks the public address up on the worker, which takes up to ten seconds on a slow network.
     *
     * @param automatic true for a lookup the launcher started by itself; those give way to whatever
     *                  the player typed while the answer was in flight, where an explicit "查询"
     *                  press means "覆盖文本框中已有的内容"
     */
    private void lookUpPublicAddress(Runnable then, boolean automatic) {
        if (addressLookupRunning) {
            return;
        }
        addressLookupRunning = true;
        publicLookupButton.setEnabled(false);
        publicLookupButton.setText("正在查询…");
        refreshInvitePreview();
        LOG.info("开始查询公网地址");
        append("正在查询公网地址。");
        String textWhenStarted = publicAddressField.getText();
        background.submit(() -> {
            CoopPublicAddress.Lookup result = CoopPublicAddress.lookup();
            SwingUtilities.invokeLater(() -> {
                addressLookupRunning = false;
                publicLookupButton.setEnabled(true);
                publicLookupButton.setText("查询");
                refreshInvitePreview();
                if (result.ok()) {
                    if (!shouldApplyLookedUpAddress(automatic, textWhenStarted,
                            publicAddressField.getText())) {
                        LOG.info("公网地址查询结果：" + result.address()
                                + "；保留查询期间手动输入的地址");
                        append("你的公网地址为 " + result.address() + "，但你输入了 "
                                + publicAddressField.getText().trim()
                                + "，因此邀请链接将使用你输入的地址。");
                        if (then != null) {
                            then.run();
                        }
                        return;
                    }
                    publicAddressField.setText(result.address());
                    LOG.info("公网地址查询结果：" + result.address());
                    append("你的公网地址为 " + result.address()
                            + "。如果通过局域网或 VPN 连接，请使用对应地址覆盖。");
                } else {
                    LOG.warn("公网地址查询失败：" + result.error());
                    append(result.error());
                    inviteFeedback.setText("地址查询失败 · 请在“编辑连接”中输入地址。");
                    inviteFeedback.setForeground(CoopTheme.WARN);
                    inviteFeedback.setToolTipText(result.error());
                }
                if (then != null) {
                    then.run();
                }
            });
        });
    }

    private void checkMyConnection() {
        if (checkingConnection || mappingCleanupPending) {
            return;
        }
        // A successful public mapping is held while the guest tests this listener. A repeated check
        // must release the old mapping before starting a new one, or an asynchronous delete can race
        // the new add and erase the new mapping.
        if (connectionMapper != null) {
            CoopPortMapper previous = connectionMapper;
            connectionMapper = null;
            stopMappingRenewalTimer();
            checkGeneration++;
            closeListener("a new connection check started");
            releaseMapper(previous, this::checkMyConnection);
            return;
        }
        String blocked = connectionCheckBlockedReason(gameRunning);
        if (blocked != null) {
            LOG.warn("连接检查未执行：" + blocked);
            fail(blocked);
            return;
        }
        Integer port = parsePort(hostPortField.getText(), "port");
        if (port == null) {
            return;
        }
        LOG.info("请求检查端口 " + port);
        cancelConnectionCheck("a new connection check started");
        int generation = checkGeneration;
        checkingConnection = true;
        connectionChecked = false;
        setConnectionStatus("正在检查连接…", CoopIcons.Symbol.BUSY, CoopTheme.MUTED);
        updateLaunchGate();
        closeListener("a new connection check started");
        append("正在检查端口 " + port + "。这需要几秒钟。");
        Chip working = new Chip("正在联系路由器", CoopTheme.INFO);
        setChips(List.of(working));
        note("正在请求路由器开放端口 " + port + "，与游戏启动时的操作相同。");

        boolean mappingEnabled = !"off".equalsIgnoreCase(selected(portMappingBox));
        CoopPortMapper mapper = CoopPortMapper.start(port, mappingEnabled, System::currentTimeMillis);
        connectionMapper = mapper;
        long started = System.currentTimeMillis();
        AtomicInteger ticks = new AtomicInteger();
        checkTimer = new javax.swing.Timer(CHECK_TICK_MILLIS, null);
        checkTimer.addActionListener(event -> {
            long now = System.currentTimeMillis();
            mapper.tick(now);
            ticks.incrementAndGet();
            boolean timedOut = now - started > CHECK_TIMEOUT_MILLIS;
            if (!mapper.result().finished() && !timedOut) {
                return;
            }
            checkTimer.stop();
            checkTimer = null;
            CoopPortMapper.Result result = mapper.result();
            if (timedOut && !result.finished()) {
                append("路由器在 20 秒内没有响应，将显示目前已获取的信息。");
            }
            LOG.info("端口映射器运行 " + ticks.get() + " 个周期后结束：类型=" + result.tier()
                    + " 外部端点=" + result.externalEndpoint()
                    + " 失败原因=" + (result.failureText().isEmpty() ? "none" : result.failureText()));
            String report = CoopConnectionDoctor.hostReport(port, result,
                    !password(hostPasswordField).isEmpty(), 1);
            for (String line : report.split("\n", -1)) {
                append(line);
            }
            if (result.mapped() && !result.cgnat() && publicAddressField.getText().trim().isEmpty()) {
                updatingConnectionAddress = true;
                try {
                    publicAddressField.setText(result.externalAddress());
                } finally {
                    updatingConnectionAddress = false;
                }
            }
            boolean holdMappingForGuestProbe = shouldKeepMappingForGuestProbe(result);
            Runnable finishCheck = () -> finishHostConnectionCheck(
                    generation, port, result, mapper, holdMappingForGuestProbe);
            if (holdMappingForGuestProbe) {
                // The guest's preflight reaches this TCP+UDP probe listener through the router mapping.
                // Releasing it before the guest checked made public-network preflight fail. Keep it
                // alive and renew it while the launcher waits; release it just before game startup.
                connectionMapper = mapper;
                startMappingRenewalTimer(mapper);
                append("保留路由器的公网端口映射，供加入者测试邀请链接时使用。");
                finishCheck.run();
            } else {
                // No usable public endpoint was obtained; release partial or CGNAT mapping and let
                // the UI explain the LAN, VPN or manual-forwarding path instead.
                connectionMapper = null;
                releaseMapper(mapper, () -> {
                    append("已释放临时端口映射；未找到可用的公网端点。");
                    finishCheck.run();
                });
            }
        });
        checkTimer.start();
    }

    /** A usable public mapping must survive until the guest completes the launcher probe. */
    static boolean shouldKeepMappingForGuestProbe(CoopPortMapper.Result result) {
        return result != null && result.mapped() && !result.cgnat()
                && !result.externalEndpoint().isEmpty();
    }

    private void finishHostConnectionCheck(int generation, int port, CoopPortMapper.Result result,
                                          CoopPortMapper mapper, boolean mapperRetained) {
        if (!checkResultStillApplies(generation, checkGeneration, gameRunning,
                hostSegment.isSelected())) {
            LOG.info("连接检查 " + generation + "已过期，不再打开"
                    + "端口上的启动器监听服务：" + port);
            if (mapperRetained && connectionMapper == mapper) {
                connectionMapper = null;
                stopMappingRenewalTimer();
                releaseMapper(mapper, () -> { });
            }
            return;
        }
        boolean listening = openListener(port);
        checkingConnection = false;
        connectionChecked = true;
        showHostChips(port, result, listening);
        updateLaunchGate();
    }

    private void startMappingRenewalTimer(CoopPortMapper mapper) {
        stopMappingRenewalTimer();
        mappingRenewalTimer = new javax.swing.Timer(1000, event -> {
            if (connectionMapper != mapper || gameRunning) {
                stopMappingRenewalTimer();
                return;
            }
            mapper.tick(System.currentTimeMillis());
        });
        mappingRenewalTimer.setCoalesce(true);
        mappingRenewalTimer.start();
    }

    private void stopMappingRenewalTimer() {
        if (mappingRenewalTimer != null) {
            mappingRenewalTimer.stop();
            mappingRenewalTimer = null;
        }
    }

    private void showHostChips(int port, CoopPortMapper.Result result, boolean listening) {
        boolean ready = listening && result.mapped() && !result.cgnat()
                && !result.externalEndpoint().isEmpty();
        setConnectionStatus(!listening ? "连接需要处理"
                : ready ? "路由器已准备就绪"
                : "手动连接设置", ready ? CoopIcons.Symbol.CHECK : CoopIcons.Symbol.ALERT,
                ready ? CoopTheme.OK : CoopTheme.WARN);
        List<Chip> chips = new ArrayList<>();
        if (result.mapped()) {
            chips.add(new Chip(tierName(result.tier()) + " 已映射", CoopTheme.OK));
            // The router can map the port and still report no external address of its own (a
            // bridged box, a WAN link that is down), in which case there is no endpoint to show.
            chips.add(new Chip(result.externalEndpoint().isEmpty()
                    ? "未知外部地址"
                    : result.externalEndpoint(),
                    result.cgnat() || result.externalEndpoint().isEmpty() ? CoopTheme.WARN
                    : CoopTheme.OK));
            if (result.cgnat()) {
                chips.add(new Chip("运营商级 NAT", CoopTheme.WARN));
            }
        } else if (result.tier() == CoopPortMapper.Tier.NONE && result.failureText().isEmpty()) {
            chips.add(new Chip("已关闭端口映射", CoopTheme.INFO));
        } else {
            chips.add(new Chip("没有端口映射", CoopTheme.WARN));
        }
        if (listening) {
            chips.add(new Chip("正在监听端口 " + port, CoopTheme.OK));
        }
        setChips(chips);
        if (result.mapped() && result.externalEndpoint().isEmpty()) {
            note("路由器已映射端口 " + port + "，但路由器未报告自己的外部地址"
                    + "（WAN 连接可能未连通）。目前还没有可分享的地址，详情请查看日志。");
        } else if (result.mapped() && !result.cgnat()) {
            note("路由器已开放端口：" + result.externalEndpoint() + "。请复制邀请链接，并让联机伙伴"
                    + " 点击“检查连接”。完整诊断信息已写入日志。");
        } else if (result.cgnat()) {
            note("路由器有响应，但外部地址不是公网地址（运营商级 NAT）。"
                    + "可以改用 VPN 或 IPv6。详情请查看日志。");
        } else if (!result.failureText().isEmpty()) {
            note(result.failureText() + " 手动转发端口 " + port + "，或使用"
                    + " VPN。详情请查看日志。");
        } else {
            note("端口映射已关闭。请手动转发端口 " + port + "，或使用 VPN 或局域网"
                    + " 地址。");
        }
        if (!listening) {
            note("端口 " + port + "已被占用。请关闭其他监听程序或改用其他端口。");
        } else if (result.mapped() && !result.cgnat() && !result.externalEndpoint().isEmpty()) {
            connectionSummary.setText("请复制邀请链接，并让联机伙伴检查连接。");
        }
    }

    private boolean openListener(int port) {
        try {
            listener = CoopLauncherProbe.HostListener.open(port, launcherVersion);
            LOG.info("启动器已在端口 " + listener.port());
            append("正在端口 " + listener.port()
                    + "等待加入者测试连接。按下“启动游戏”后将停止。");
            return true;
        } catch (Exception ex) {
            LOG.warn("无法占用端口 " + port + "供加入者进行连接测试", ex);
            append("端口 " + port + " 已被占用，加入者无法通过此启动器进行连接测试。请确认游戏是否已经启动。");
            note("端口 " + port + " 已被占用，联机伙伴无法通过此启动器进行连接测试。请确认游戏是否已经启动。");
            return false;
        }
    }

    private void testConnection() {
        if (checkingConnection || mappingCleanupPending || gameRunning) {
            return;
        }
        String host = guestHostField.getText().trim();
        if (host.isEmpty()) {
            fail("请粘贴房主的邀请链接，或手动输入房主地址。");
            return;
        }
        Integer port = parsePort(guestPortField.getText(), "port");
        if (port == null) {
            return;
        }
        LOG.info("请求测试连接：" + host + ":" + port);
        cancelConnectionCheck("开始新的加入者连接测试");
        int generation = checkGeneration;
        checkingConnection = true;
        connectionChecked = false;
        setConnectionStatus("正在检查连接…", CoopIcons.Symbol.BUSY, CoopTheme.MUTED);
        updateLaunchGate();
        append("正在测试 " + host + ":" + port + ".");
        setChips(List.of(new Chip("正在连接 " + host + ":" + port, CoopTheme.INFO)));
        note("");
        background.submit(() -> {
            CoopLauncherProbe.Result result = CoopLauncherProbe.GuestProber.probe(host, port);
            SwingUtilities.invokeLater(() -> {
                if (generation != checkGeneration || hostSegment.isSelected() || gameRunning) {
                    return;
                }
                LOG.info("探测结果：tcp=" + result.tcpReachable()
                        + " launcher=" + result.launcherAnswered()
                        + " version=" + result.launcherVersion()
                        + " udp=" + result.udpEchoed()
                        + " rtt=" + result.rttMillis());
                append("  TCP 可连接       " + yesNo(result.tcpReachable()));
                append("  启动器已响应     " + yesNo(result.launcherAnswered())
                        + (result.launcherVersion().isEmpty() ? "" : "（版本 "
                        + result.launcherVersion() + ")"));
                append("  UDP 回应          " + yesNo(result.udpEchoed()));
                append("  往返时间          " + (result.rttMillis() < 0 ? "未测量"
                        : result.rttMillis() + " ms"));
                append(result.message());
                List<Chip> chips = new ArrayList<>();
                chips.add(new Chip(result.tcpReachable() ? "TCP 正常" : "TCP 失败",
                        result.tcpReachable() ? CoopTheme.OK : CoopTheme.FAIL));
                chips.add(new Chip(result.launcherAnswered()
                        ? "启动器版本 " + result.launcherVersion()
                        : result.tcpReachable() ? "对方不是联机启动器" : "未连接到联机启动器",
                        result.launcherAnswered() ? CoopTheme.OK
                                : result.tcpReachable() ? CoopTheme.WARN : CoopTheme.FAIL));
                chips.add(new Chip(result.udpEchoed() ? "UDP 正常"
                        : result.launcherAnswered() ? "UDP 失败" : "未测试 UDP", result.udpEchoed() ? CoopTheme.OK
                        : result.launcherAnswered() ? CoopTheme.FAIL : CoopTheme.INFO));
                chips.add(new Chip(result.rttMillis() < 0 ? "无往返时间数据"
                        : result.rttMillis() + " ms", result.rttMillis() < 0 ? CoopTheme.INFO
                        : CoopTheme.OK));
                setChips(chips);
                note(result.message());
                if (result.launcherAnswered() && result.udpEchoed()) {
                    connectionSummary.setText("TCP 正常 · UDP 正常 · " + result.rttMillis()
                            + " 毫秒。请等房主启动游戏后再启动。");
                }
                checkingConnection = false;
                connectionChecked = true;
                boolean ready = result.launcherAnswered() && result.udpEchoed();
                setConnectionStatus(ready ? "已连接到房主" : "连接需要处理",
                        ready ? CoopIcons.Symbol.CHECK : CoopIcons.Symbol.ALERT,
                        ready ? CoopTheme.OK : CoopTheme.WARN);
                updateLaunchGate();
            });
        });
    }

    private void saveBugReport() {
        if (layout == null) {
            append("请先选择《远行星号》的安装目录。");
            return;
        }
        boolean includeSave = includeSaveBox.isSelected();
        String role = hostSegment.isSelected() ? "host" : "guest";
        LOG.info("点击生成问题报告；角色=" + role + " includeSave=" + includeSave);
        bugReportButton.setEnabled(false);
        append("正在打包问题报告。游戏日志较大时需要一些时间。");
        CoopInstallLayout target = layout;
        background.submit(() -> {
            CoopBugReport.Result result = null;
            Exception failure = null;
            try {
                result = CoopBugReport.write(target, role, includeSave);
            } catch (Exception ex) {
                failure = ex;
            }
            CoopBugReport.Result finished = result;
            Exception thrown = failure;
            SwingUtilities.invokeLater(() -> {
                bugReportButton.setEnabled(true);
                if (thrown != null) {
                    LOG.error("无法生成问题报告", thrown);
                    fail("无法生成问题报告：" + thrown.getMessage());
                    return;
                }
                LOG.info("问题报告已保存至 " + finished.zip() + "，包含 "
                        + finished.entries().size() + " 个条目；缺失 " + finished.missing()
                        + "；备注 " + finished.notes());
                for (String line : bugReportStatusLines(finished)) {
                    append(line);
                }
                openPath(finished.zip().getParentFile());
            });
        });
    }

    /**
     * Asks GitHub whether there is a newer release, on its own thread so a slow answer cannot hold
     * up the worker the buttons use. Every failure lands on a neutral row and nothing else changes.
     */
    private void startUpdateCheck() {
        String version = launcherVersion;
        Thread thread = new Thread(() -> {
            CoopUpdateCheck.Outcome outcome = CoopUpdateCheck.check(version);
            SwingUtilities.invokeLater(() -> {
                updateRow = CoopUpdateCheck.row(outcome);
                boolean available = outcome.kind() == CoopUpdateCheck.Kind.UPDATE_AVAILABLE;
                updateUrl = available ? outcome.url() : "";
                LOG.info("版本检查 " + updateRow);
                renderRows();
                updateChip.setText("发现新版本");
                updateChip.setToolTipText("双方必须安装相同版本。点击打开"
                        + "版本发布页。");
                updateChip.setVisible(available);
                if (available) {
                    append("版本 " + outcome.version() + " 已发布。双方必须使用"
                            + "相同版本：" + outcome.url());
                }
            });
        }, "coop-launcher-update-check");
        thread.setDaemon(true);
        thread.start();
    }

    private record LaunchConnectionFields(String portKey, JTextField port, JPasswordField password,
                                          JTextField seed, String seedProblemPrefix) { }

    private static final java.util.Set<String> LOGGED_LAUNCH_OPTIONS = java.util.Set.of(
            CoopLauncherConfig.FF_DISABLE, CoopLauncherConfig.CLOCK_DISABLE,
            CoopLauncherConfig.FULL_FIDELITY_GUEST_SYSTEM,
            CoopLauncherConfig.ALLOW_GAME_VERSION_MISMATCH, CoopLauncherConfig.ADOPT_CAMPAIGN_ID);

    private void launch() {
        LOG.info("点击启动游戏");
        if (!checkLaunchInstallation()) return;
        boolean host = hostSegment.isSelected();
        Map<String, String> owned = new LinkedHashMap<>();
        if (!collectLaunchConnection(host, owned)) return;
        if (!prepareLaunchCampaign(host, owned)) return;
        collectLaunchOptions(host, owned);
        if (!saveLaunchSettings(host, owned)) return;
        handoffConnectionToGame();
    }

    private boolean checkLaunchInstallation() {
        if (layout == null) {
            fail("请先选择《远行星号》的安装目录。");
            return false;
        }
        refreshInstallRows();
        List<String> problems = new ArrayList<>();
        for (CoopInstallCheck.Row row : installRows) {
            if (row.status() == CoopInstallCheck.Status.FAIL) {
                problems.add(row.label() + " - " + row.detail());
            }
        }
        if (problems.isEmpty()) return true;
        LOG.warn("启动被阻止，尚未解决的问题：" + problems);
        fail("安装仍存在 " + problems.size() + " 个会导致联机失败的问题，"
                + "无法开始联机：\n\n" + String.join("\n", problems)
                + "\n\n请先修复这些问题，然后点击“刷新”。");
        return false;
    }

    private boolean collectLaunchConnection(boolean host, Map<String, String> owned) {
        String address = "";
        if (!host) {
            address = guestHostField.getText().trim();
            if (address.isEmpty()) {
                fail("请粘贴房主的邀请链接，或手动输入房主地址。");
                return false;
            }
        }
        LaunchConnectionFields fields = host
                ? new LaunchConnectionFields(CoopLauncherConfig.HOST_PORT, hostPortField, hostPasswordField, hostSeedField, "此种子无效：")
                : new LaunchConnectionFields(CoopLauncherConfig.CONNECT_PORT, guestPortField, guestPasswordField, guestSeedField, "邀请链接中的种子无效：");
        Integer port = parsePort(fields.port().getText(), "port");
        if (port == null) return false;
        if (!host) owned.put(CoopLauncherConfig.CONNECT_HOST, address);
        owned.put(fields.portKey(), String.valueOf(port));
        owned.put(CoopLauncherConfig.PASSWORD, password(fields.password()));
        String seed = fields.seed().getText().trim();
        String seedProblem = CoopSeeds.validate(seed);
        if (seedProblem != null) {
            fail(fields.seedProblemPrefix() + seedProblem);
            return false;
        }
        owned.put(CoopLauncherConfig.NEW_GAME_SEED, seed);
        return true;
    }

    private boolean prepareLaunchCampaign(boolean host, Map<String, String> owned) {
        // Which campaign this launch is for, so the mod can say so in-game when the save the player
        // loads belongs to a different one. Blank for a new campaign, and blank for a guest whose
        // host is on a release that did not put a campaign id in the invite; a blank value takes
        // the key back out of the file, which is what "无需额外处理" has to look like.
        String expectedCampaign = host ? selectedCampaignId() : invitedCampaignId;
        owned.put(CoopLauncherConfig.EXPECTED_CAMPAIGN_ID, expectedCampaign);
        if(!host&&!invitedNexWorldgen.isEmpty()){
            String identity=coop.config.CoopNexWorldgenData.identity(guestSeedField.getText().trim(),guestSectorSizeValue,guestSectorAgeValue,expectedCampaign);
            if(!identity.equals(invitedNexIdentity)){fail("世界设置已改变，请重新解析房主邀请。");return false;}
        }
        owned.put(CoopLauncherConfig.NEX_WORLDGEN,host?"":invitedNexWorldgen);
        owned.put(CoopLauncherConfig.NEX_WORLDGEN_IDENTITY,host?"":invitedNexIdentity);
        if (expectedCampaign.isEmpty()) {
            String seedForWorld = host ? hostSeedField.getText().trim() : guestSeedField.getText().trim();
            String sizeForWorld = host ? selected(sectorSizeBox) : guestSectorSizeValue;
            String ageForWorld = host ? selected(sectorAgeBox) : guestSectorAgeValue;
            String worldCode = CoopWorldSetupCode.create(seedForWorld, sizeForWorld, ageForWorld);
            String prompt = (host ? "你正在创建联机战役。"
                    : "你正在加入房主创建的新联机战役。")
                    + "\n\n共享世界设置校验码：" + (worldCode.isEmpty() ? "<不可用>" : worldCode)
                    + "\n种子：" + seedForWorld
                    + "\n星区大小：" + sectorSizeLabel(sizeForWorld)
                    + "\n恒星年龄：" + starAgeLabel(ageForWorld)
                    + "\n\n《远行星号》启动器打开后，点击“游玩”并选择“新游戏”。"
                    + " 联机角色已在此预先配置，游戏内不会再出现单独的加入弹窗。"
                    + " 请勿手动更改新游戏设置。\n\n是否继续？";
            int answer = JOptionPane.showConfirmDialog(frame, prompt, "确认联机战役设置",
                    JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
            if (answer != JOptionPane.YES_OPTION) {
                append("在写入设置前取消了联机启动。");
                return false;
            }
            append("正在启动联机战役，设置校验码：" + worldCode
                    + "。双方必须使用同一邀请链接并点击“新游戏”。");
        } else {
            String advice = CoopCampaignPicker.hint(expectedCampaign, saveIndex,
                    ZoneId.systemDefault());
            LOG.info("即将启动的战役：" + expectedCampaign + "; " + advice);
            append(advice);
        }
        return true;
    }

    private void collectLaunchOptions(boolean host, Map<String, String> owned) {
        owned.put(CoopLauncherConfig.PORT_MAPPING, selected(portMappingBox));
        owned.put(CoopLauncherConfig.RECONNECT_GRACE_SECONDS,
                String.valueOf(reconnectGraceSpinner.getValue()));
        owned.put(CoopLauncherConfig.HUD_CORNER, selected(hudCornerBox));
        owned.put(CoopLauncherConfig.MARK_KEY, markKeyField.getText().trim());
        if (host) {
            owned.put(CoopLauncherConfig.SECTOR_SIZE, selected(sectorSizeBox));
            owned.put(CoopLauncherConfig.SECTOR_AGE, selected(sectorAgeBox));
        } else {
            owned.put(CoopLauncherConfig.SECTOR_SIZE, guestSectorSizeValue);
            owned.put(CoopLauncherConfig.SECTOR_AGE, guestSectorAgeValue);
        }
        // Flags are written only when they differ from the registry default, so the file stays
        // readable and a default never masquerades as a deliberate choice.
        // The checkbox and the port field are remembered as themselves, and coop.debug.bridge - the
        // only one of the three the game reads - is what they add up to for this role. Remembering
        // the field separately is what lets the box be unticked without losing a typed port.
        owned.put(CoopLauncherConfig.LAUNCHER_BRIDGE_ENABLED,
                nonDefault(bridgeEnabledBox, CoopLauncherConfig.LAUNCHER_BRIDGE_ENABLED));
        owned.put(CoopLauncherConfig.LAUNCHER_BRIDGE_PORT,
                nonDefault(bridgePortSpinner, CoopLauncherConfig.LAUNCHER_BRIDGE_PORT));
        int bridgePort = CoopLauncherConfig.bridgePortFor(bridgeEnabledBox.isSelected(),
                ((Number) bridgePortSpinner.getValue()).intValue(), host);
        owned.put(CoopLauncherConfig.DEBUG_BRIDGE,
                bridgePort == 0 ? "" : String.valueOf(bridgePort));
        owned.put(CoopLauncherConfig.DEBUG_WIRETAP_SAMPLE,
                nonDefault(wiretapSampleSpinner, CoopLauncherConfig.DEBUG_WIRETAP_SAMPLE));
        owned.put(CoopLauncherConfig.DEBUG_INTERACTION_DELAY_MS,
                nonDefault(interactionDelaySpinner, CoopLauncherConfig.DEBUG_INTERACTION_DELAY_MS));
        owned.put(CoopLauncherConfig.DEBUG_DIAGNOSTICS, nonDefault(diagnosticsBox, CoopLauncherConfig.DEBUG_DIAGNOSTICS));
        owned.put(CoopLauncherConfig.DEBUG_WIRETAP, nonDefault(wiretapBox, CoopLauncherConfig.DEBUG_WIRETAP));
        owned.put(CoopLauncherConfig.COMBAT_SYNC_WORKERS,nonDefault(combatSyncWorkersBox,CoopLauncherConfig.COMBAT_SYNC_WORKERS));
        owned.put(CoopLauncherConfig.DEBUG_FRAME_PROFILE, nonDefault(frameProfileBox, CoopLauncherConfig.DEBUG_FRAME_PROFILE));
        owned.put(CoopLauncherConfig.FULL_FIDELITY_GUEST_SYSTEM,
                nonDefault(fullFidelityBox, CoopLauncherConfig.FULL_FIDELITY_GUEST_SYSTEM));
        owned.put(CoopLauncherConfig.FF_DISABLE, nonDefault(ffDisableBox, CoopLauncherConfig.FF_DISABLE));
        owned.put(CoopLauncherConfig.CLOCK_DISABLE, nonDefault(clockDisableBox, CoopLauncherConfig.CLOCK_DISABLE));
        owned.put(CoopLauncherConfig.ALLOW_GAME_VERSION_MISMATCH,
                nonDefault(allowGameVersionMismatchBox, CoopLauncherConfig.ALLOW_GAME_VERSION_MISMATCH));
        owned.put(CoopLauncherConfig.ADOPT_CAMPAIGN_ID, nonDefault(adoptCampaignBox, CoopLauncherConfig.ADOPT_CAMPAIGN_ID));
        List<String> flagsOn = new ArrayList<>();
        for (Map.Entry<String, String> entry : owned.entrySet()) {
            if ((entry.getKey().startsWith("coop.debug.")
                    || LOGGED_LAUNCH_OPTIONS.contains(entry.getKey())) && !entry.getValue().isBlank()) {
                flagsOn.add(entry.getKey() + "=" + entry.getValue());
            }
        }
        if (!flagsOn.isEmpty()) {
            LOG.info("本次启动的开发者选项：" + flagsOn);
            append("开发者选项：" + String.join(" ", flagsOn));
        }
    }

    private boolean saveLaunchSettings(boolean host, Map<String, String> owned) {
        try {
            config.write(layout.coopOptions(), host, owned);
        } catch (Exception ex) {
            LOG.error("无法写入 " + layout.coopOptions(), ex);
            fail("无法将设置保存至 " + layout.coopOptions() + ":\n\n"
                    + ex.getMessage());
            return false;
        }
        LOG.info("已写入 " + layout.coopOptions() + " as " + (host ? "HOST" : "GUEST")
                + "；配置键：" + owned.keySet());
        append("设置已保存至 " + layout.coopOptions() + ".");

        return true;
    }

    private void handoffConnectionToGame() {
        // Invalidate queued probe completions, stop lease renewal and close the temporary listener
        // before the game acquires the co-op port. Never race an asynchronous router delete against
        // starsector.exe starting and trying to create its own mapping.
        checkGeneration++;
        if (checkTimer != null) {
            checkTimer.stop();
            checkTimer = null;
        }
        stopMappingRenewalTimer();
        closeListener("游戏即将启动");
        CoopPortMapper mappingToRelease = connectionMapper;
        connectionMapper = null;
        if (mappingToRelease != null) {
            launchButton.setText("正在准备网络…");
            launchButton.setEnabled(false);
            append("启动游戏前正在释放启动器临时占用的路由器端口映射。");
            releaseMapper(mappingToRelease, this::startGameProcess);
            return;
        }
        startGameProcess();
    }

    private void startGameProcess() {
        try {
            gameProcess = CoopGameProcess.launch(layout);
        } catch (Exception ex) {
            LOG.error("无法启动 starsector.exe", ex);
            // The tick was consumed by the settings file this launch just wrote, and nothing is
            // going to exit to clear it: without this, a launch that never started leaves the
            // one-shot consent in coop_options.json.data for the next plain start of the game.
            clearAdoptConsent(layout, "启动进程失败");
            fail("无法启动游戏：\n\n" + ex.getMessage());
            return;
        }
        long pid = gameProcess.pid();
        LOG.info("已启动 starsector.exe，进程 ID：" + pid);
        append("《远行星号》已启动（进程 ID " + pid + "）。此窗口会继续显示游戏日志中的联机相关信息："
                + "游戏日志。");
        launchButton.setText("游戏运行中");
        gameRunning = true;
        updateLaunchGate();
        CoopInstallLayout launched = layout;
        gameProcess.onExit().thenAccept(process -> {
            // Off the event dispatch thread, and before the UI catches up: the tick meant "this
            // launch", so the consent goes as soon as the launch that consumed it is over.
            clearAdoptConsent(launched, "使用该设置的启动流程已结束");
            SwingUtilities.invokeLater(() -> {
                LOG.info("starsector.exe 退出，代码：" + process.exitValue());
                append("《远行星号》已退出（代码 " + process.exitValue() + "）。");
                launchButton.setText("启动《远行星号》");
                gameRunning = false;
                updateLaunchGate();
                // The session just wrote saves. The picker and both hints are about to be read by
                // somebody deciding what to load next time, so they must not still show what was
                // on disk before this run.
                refreshSaveIndex("游戏已退出");
            });
        });
        startLogTail();
    }

    private void startLogTail() {
        if (logTail != null) {
            logTail.close();
            logTail = null;
        }
        File log = layout.starsectorLog();
        logTail = CoopLogTail.start(log, line -> SwingUtilities.invokeLater(() -> append(line)));
        LOG.info("Tailing " + log);
        append("正在读取日志：" + log);
    }

    private void chooseInstallFolder() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("选择《远行星号》游戏目录（其中应包含 starsector.exe）");
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (layout != null) {
            chooser.setCurrentDirectory(layout.installRoot());
        }
        if (chooser.showOpenDialog(frame) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File chosen = chooser.getSelectedFile();
        LOG.info("玩家选择的安装目录：" + chosen);
        if (!CoopInstallLayout.looksLikeInstall(chosen)) {
            fail(chosen + " 中缺少 starsector.exe、vmparams 或 starsector-core，因此不是"
                    + "有效的《远行星号》安装目录。");
            return;
        }
        adoptLayout(CoopInstallLayout.ofInstallRoot(chosen));
    }

    private void openInstallDoc() {
        if (layout == null) {
            append("请先选择《远行星号》的安装目录。");
            return;
        }
        File doc = layout.installDoc();
        LOG.info("正在打开 " + doc);
        if (!doc.isFile()) {
            append("当前模组文件夹中没有 INSTALL.md。它位于下载包的"
                    + "docs/player/INSTALL.md。");
            setDrawerVisible(true);
            return;
        }
        openPath(doc);
    }

    private void shutdown() {
        LOG.info("启动器窗口正在关闭");
        cancelConnectionCheck("启动器正在关闭");
        closeListener("启动器正在关闭");
        if (logTail != null) {
            logTail.close();
            logTail = null;
        }
        background.shutdownNow();
        // The game, if one was started, keeps running on purpose.
        if(tray!=null)tray.close();
        if(startupAnimation!=null)startupAnimation.close();
        frame.dispose();
    }

    // ---- helpers --------------------------------------------------------------------------------

    /**
     * Takes the one-shot "重新开始并加入房主的战役" consent back out of the settings
     * file. The checkbox is never prefilled, but the key it writes is read by the game at every
     * application load, so a launch that consumed it has to clear it again - otherwise the next
     * start, including one made by double-clicking starsector.exe, adopts the host's campaign with
     * nobody consenting to it.
     */
    private void clearAdoptConsent(CoopInstallLayout target, String reason) {
        if (target == null) {
            return;
        }
        clearAdoptConsent(target.coopOptions(), reason);
    }

    /**
     * The file half of it, static so the three moments that have to clear the tick - a launcher
     * start that found one left behind, a game that exited, and a launch that threw before the game
     * ever started - all go through one tested piece of code. Never throws: a settings file that
     * cannot be rewritten is a warning in the log, not a dialog on top of whatever just went wrong.
     *
     * @return true when the file was rewritten
     */
    static boolean clearAdoptConsent(File options, String reason) {
        if (options == null) {
            return false;
        }
        try {
            if (CoopLauncherConfig.clearAdoptCampaignConsent(options)) {
                LOG.info("已清除 " + CoopLauncherConfig.ADOPT_CAMPAIGN_ID + " from " + options
                        + "，原因：" + reason);
                return true;
            }
            return false;
        } catch (Exception ex) {
            LOG.warn("无法清除 " + CoopLauncherConfig.ADOPT_CAMPAIGN_ID + " from " + options,
                    ex);
            return false;
        }
    }

    /**
     * Stops a connection check in flight and makes sure a result already on its way back cannot
     * open the listener. Everything that takes the co-op port away from a check calls this: LAUNCH,
     * a role switch, a newer check, the window closing.
     */
    private void cancelConnectionCheck(String reason) {
        checkGeneration++;
        if (checkTimer != null) {
            LOG.info("停止连接检查，原因：" + reason);
            checkTimer.stop();
            checkTimer = null;
        }
        stopMappingRenewalTimer();
        if (connectionMapper != null) {
            CoopPortMapper mapper = connectionMapper;
            connectionMapper = null;
            releaseMapper(mapper, () -> { });
        }
    }

    /** Cleanup is bounded and independent of slow lookups or report writing on the worker. */
    private void releaseMapper(CoopPortMapper mapper, Runnable then) {
        mappingCleanupPending = true;
        Thread release = new Thread(() -> {
            try {
                mapper.shutdown();
            } finally {
                SwingUtilities.invokeLater(() -> {
                    mappingCleanupPending = false;
                    then.run();
                    updateLaunchGate();
                });
            }
        }, "coop-launcher-port-release");
        // Finish releasing the temporary mapping even when the last window is closed.
        release.setDaemon(false);
        release.start();
    }

    /**
     * What the status pane says about a finished bug report, in order.
     *
     * <p>The notes are the point. Every one of them is about what did or did not get taken out of
     * the archive - a settings file that would not parse is left out of it entirely, because the
     * password in it could not be blanked - and until now they only went into {@code report.txt}
     * inside the zip, which is the wrong side of the door: the player is about to post that zip on
     * a public forum, so the news that a file they expected is missing has to reach them before
     * they do, not after somebody asks for it.
     */
    static List<String> bugReportStatusLines(CoopBugReport.Result result) {
        List<String> lines = new ArrayList<>();
        lines.add("已保存 " + result.zip() + "。报告包含诊断信息中的公网地址"
                + "以及最近两份游戏日志；请将双方的压缩报告都附到问题反馈中。");
        for (String note : result.notes()) {
            lines.add(localizeBugReportNote(note));
        }
        if (result.saveInFlight()) {
            lines.add("最新存档仍在写入中，请稍后再次生成报告。");
        }
        return List.copyOf(lines);
    }

    private static String localizeBugReportNote(String note) {
        if (note == null || note.isEmpty()) {
            return "";
        }
        String text = note;
        String suffix = " does not parse as JSON, so it was packed exactly as it is.";
        if (text.endsWith(suffix)) {
            return text.substring(0, text.length() - suffix.length())
                    + " 无法解析为 JSON，因此按原样打包。";
        }
        return text;
    }

    /**
     * True when a finished connection check may still open the launcher's listener on the co-op
     * port. Even with controls gated during a check, a queued completion can belong to an old
     * role or endpoint. By the time it arrives the port can belong to the game - and a listener bound then
     * either fails the game's own bind or answers the guest with a launcher banner.
     */
    static boolean checkResultStillApplies(int generation, int currentGeneration,
                                           boolean gameRunning, boolean hostSelected) {
        return generation == currentGeneration && !gameRunning && hostSelected;
    }

    /**
     * Why a host connection check must not start, or {@code null} when it may. While a session is
     * running, the game owns both the co-op listener and its router mapping; a launcher probe must
     * not try to take that port or delete the mapping carrying live traffic.
     */
    static String connectionCheckBlockedReason(boolean gameRunning) {
        return gameRunning
                ? "《远行星号》正在运行并占用该端口。此时检查连接会删除当前会话正在使用的路由器映射。请先关闭游戏。"
                : null;
    }

    /**
     * True when a finished public-address lookup may write its answer into the field. An automatic
     * lookup takes up to ten seconds, and the player types a LAN or VPN address into that field
     * while it runs; overwriting it changed the invite under a host who had already copied one.
     */
    static boolean shouldApplyLookedUpAddress(boolean automatic, String textWhenStarted,
                                              String textNow) {
        if (!automatic) {
            return true;
        }
        String now = textNow == null ? "" : textNow.trim();
        String before = textWhenStarted == null ? "" : textWhenStarted.trim();
        return now.isEmpty() || now.equals(before);
    }

    private void closeListener(String reason) {
        if (listener == null) {
            return;
        }
        LOG.info("关闭启动器监听服务，原因：" + reason);
        listener.close();
        listener = null;
    }

    private void append(String line) {
        if (statusArea == null) {
            return;
        }
        String stamped = LocalTime.now().format(CLOCK) + "  " + line;
        JScrollPane scroll = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, statusArea);
        javax.swing.JScrollBar bar = scroll == null ? null : scroll.getVerticalScrollBar();
        boolean following = bar == null || bar.getValue() + bar.getVisibleAmount() >= bar.getMaximum() - 4;
        statusArea.append(stamped + "\n");
        if (following) {
            statusArea.setCaretPosition(statusArea.getDocument().getLength());
        }
    }

    private void fail(String message) {
        append(message.replace("\n\n", " ").replace("\n", " "));
        JOptionPane.showMessageDialog(frame, message, WINDOW_TITLE, JOptionPane.WARNING_MESSAGE);
    }

    private Integer parsePort(String text, String what) {
        String trimmed = text == null ? "" : text.trim();
        int port;
        try {
            port = Integer.parseInt(trimmed);
        } catch (NumberFormatException ex) {
            fail(what + "必须是 1 到 65535 之间的数字，当前输入为“" + trimmed + "”。");
            return null;
        }
        if (port < 1 || port > 65535) {
            fail(what + "必须在 1 到 65535 之间。");
            return null;
        }
        return port;
    }

    private static String password(JPasswordField field) {
        char[] value = field.getPassword();
        return value == null ? "" : new String(value);
    }

    private static String yesNo(boolean value) {
        return value ? "是" : "否";
    }

    private static String tierName(CoopPortMapper.Tier tier) {
        return switch (tier) {
            case UPNP -> "UPnP";
            case NAT_PMP -> "NAT-PMP";
            case PCP -> "PCP";
            case NONE -> "no";
        };
    }

    /** Stores canonical values for protocol/config use while showing localized text in the UI. */
    private void setGuestWorldSettings(String size, String age) {
        guestSectorSizeValue = orDefault(size, DEFAULT_SECTOR_SIZE);
        guestSectorAgeValue = orDefault(age, DEFAULT_STAR_AGE);
        if (guestSectorSizeField != null) {
            guestSectorSizeField.setText(sectorSizeLabel(guestSectorSizeValue));
        }
        if (guestSectorAgeField != null) {
            guestSectorAgeField.setText(starAgeLabel(guestSectorAgeValue));
        }
    }

    private static String sectorSizeLabel(String value) {
        return switch (value == null ? "" : value.trim().toLowerCase(Locale.ROOT)) {
            case "small" -> "小型";
            case "normal" -> "标准";
            default -> "未知";
        };
    }

    private static String starAgeLabel(String value) {
        return switch (value == null ? "" : value.trim().toLowerCase(Locale.ROOT)) {
            case "young" -> "年轻";
            case "average" -> "普通";
            case "old" -> "古老";
            case "mixed" -> "混合";
            default -> "未知";
        };
    }

    private static Object optionLabel(Object value) {
        if (value == null) {
            return "";
        }
        return switch (String.valueOf(value).toLowerCase(Locale.ROOT)) {
            case "small" -> "小型";
            case "normal" -> "标准";
            case "young" -> "年轻";
            case "average" -> "普通";
            case "old" -> "古老";
            case "mixed" -> "混合";
            case "auto" -> "自动";
            case "off" -> "关闭";
            case "tr" -> "右上";
            case "tl" -> "左上";
            case "br" -> "右下";
            case "bl" -> "左下";
            default -> value;
        };
    }

    private static JComboBox<String> combo(List<String> allowed, String defaultValue) {
        JComboBox<String> box = new JComboBox<>(allowed.toArray(new String[0]));
        // Keep the underlying values unchanged for invite/protocol compatibility. Only the renderer
        // changes what the player sees.
        box.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(javax.swing.JList<?> list, Object value,
                                                           int index, boolean selected, boolean focus) {
                Object label = optionLabel(value);
                return super.getListCellRendererComponent(list, label, index, selected, focus);
            }
        });
        select(box, defaultValue, defaultValue);
        CoopTheme.inputHeight(box);
        return box;
    }

    /** Selects {@code value} when it is one of the entries, else {@code fallback}. */
    private static void select(JComboBox<String> box, String value, String fallback) {
        String trimmed = value == null ? "" : value.trim();
        for (int i = 0; i < box.getItemCount(); i++) {
            if (!trimmed.isEmpty() && trimmed.equalsIgnoreCase(box.getItemAt(i))) {
                box.setSelectedIndex(i);
                return;
            }
        }
        for (int i = 0; i < box.getItemCount(); i++) {
            if (fallback.equalsIgnoreCase(box.getItemAt(i))) {
                box.setSelectedIndex(i);
                return;
            }
        }
        if (box.getItemCount() > 0) {
            box.setSelectedIndex(0);
        }
    }

    private static String selected(JComboBox<String> box) {
        Object value = box.getSelectedItem();
        return value == null ? "" : String.valueOf(value);
    }

    private static String registryDefault(String key) {
        return CoopOptionsRegistry.require(key).defaultValue();
    }

    private static String orDefault(String value, String fallback) {
        String trimmed = value == null ? "" : value.trim();
        return trimmed.isEmpty() ? fallback : trimmed;
    }

    /** An integer spinner over a registry key's range, starting at its default. */
    private static JSpinner spinner(String key, int step) {
        int min = spinnerMin(key);
        int max = spinnerMax(key);
        int start = Integer.parseInt(CoopOptionsRegistry.require(key).defaultValue());
        return new JSpinner(new SpinnerNumberModel(start, Math.min(min, start), Math.max(max, start), step));
    }

    /** The registry's lower bound for an INT key, floored at 0 for a key that declares none. */
    static int spinnerMin(String key) {
        int min = CoopOptionsRegistry.require(key).min();
        return min == Integer.MIN_VALUE ? 0 : min;
    }

    /**
     * The registry's upper bound for an INT key. The registry is the one source: a key that names a
     * real bound (a port, a delay the game clamps anyway) gets exactly that number here, so the
     * spinner cannot offer a value the game would silently reduce.
     *
     * <p>{@code 65535} is only the fallback for a key that is still deliberately unbounded, because
     * a {@link SpinnerNumberModel} needs some maximum and {@link Integer#MAX_VALUE} makes a spinner
     * a player cannot drag anywhere useful. Give the key a real registry bound rather than tuning
     * this number.
     */
    static int spinnerMax(String key) {
        int max = CoopOptionsRegistry.require(key).max();
        return max == Integer.MAX_VALUE ? 65535 : max;
    }

    private static JCheckBox flag(String text, String tooltip) {
        JCheckBox box = new JCheckBox(text);
        box.setOpaque(false);
        box.setForeground(CoopTheme.TEXT);
        box.setToolTipText(tooltip);
        return box;
    }

    private void setSpinner(JSpinner spinner, String key) {
        String value = config.value(key).trim();
        if (value.isEmpty()) {
            spinner.setValue(Integer.parseInt(registryDefault(key)));
            return;
        }
        try {
            SpinnerNumberModel model = (SpinnerNumberModel) spinner.getModel();
            int parsed = Integer.parseInt(value);
            int min = ((Number) model.getMinimum()).intValue();
            int max = ((Number) model.getMaximum()).intValue();
            spinner.setValue(Math.max(min, Math.min(max, parsed)));
        } catch (NumberFormatException ex) {
            LOG.warn("Ignoring an unreadable " + key + " in the settings file: " + value);
            spinner.setValue(Integer.parseInt(registryDefault(key)));
        }
    }

    private void setFlag(JCheckBox box, String key) {
        String value = config.value(key).trim();
        box.setSelected(value.isEmpty() ? Boolean.parseBoolean(registryDefault(key))
                : Boolean.parseBoolean(value));
    }

    /** The spinner's value as text, or blank when it equals the registry default. */
    private static String nonDefault(JSpinner spinner, String key) {
        return nonDefault(String.valueOf(spinner.getValue()), key);
    }

    /** The checkbox as {@code true}/{@code false}, or blank when it equals the registry default. */
    private static String nonDefault(JCheckBox box, String key) {
        return nonDefault(String.valueOf(box.isSelected()), key);
    }

    private static String nonDefault(String value, String key) {
        return value.equals(registryDefault(key)) ? "" : value;
    }

    private boolean setClipboard(String text) {
        try {
            Clipboard clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
            clipboard.setContents(new StringSelection(text), null);
            return true;
        } catch (Exception ex) {
            LOG.warn("无法写入剪贴板", ex);
            append("无法写入剪贴板，请手动复制上方内容。");
            return false;
        }
    }

    private String readClipboard() {
        try {
            Clipboard clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
            Object data = clipboard.getData(DataFlavor.stringFlavor);
            return data == null ? "" : String.valueOf(data);
        } catch (Exception ex) {
            LOG.warn("无法读取剪贴板", ex);
            return "";
        }
    }

    private void openPath(File path) {
        try {
            if (Desktop.isDesktopSupported()) {
                Desktop desktop = Desktop.getDesktop();
                if (desktop.isSupported(Desktop.Action.OPEN)) {
                    desktop.open(path);
                    return;
                }
                if (desktop.isSupported(Desktop.Action.BROWSE)) {
                    desktop.browse(path.toURI());
                    return;
                }
            }
            append("系统无法自动打开 " + path + "，请手动打开。");
        } catch (Exception ex) {
            LOG.warn("Could not open " + path, ex);
            append("无法打开 " + path + "：" + ex.getMessage());
        }
    }

    private void openUrl(String url) {
        try {
            if (Desktop.isDesktopSupported()
                    && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(java.net.URI.create(url));
                return;
            }
            setClipboard(url);
            append("系统无法自动打开浏览器，地址已复制到剪贴板："
                    + url);
        } catch (Exception ex) {
            LOG.warn("Could not open " + url, ex);
            append("无法打开 " + url + "：" + ex.getMessage());
        }
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
