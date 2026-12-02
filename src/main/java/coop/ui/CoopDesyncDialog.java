package coop.ui;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import coop.net.CoopConnectionRole;
import coop.save.CoopCampaignGuard;
import coop.save.CoopSaveIndex;
import coop.save.CoopSaveIndexSchema;
import coop.util.CoopLog;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The Phase 21 desync dialogs: one per detectable cause, never one dialog with a swappable reason
 * string.
 *
 * <p><b>Why three classes and not a message table.</b> The spec's cautionary tale is Age of Empires 2,
 * whose single cause-less "out of sync" box outlived the game by a decade in support threads. A dialog
 * that only names the failure leaves the player with nothing to do; each of these names the cause and
 * the fix for that cause, in that order, and the only way to keep that honest is for each cause to own
 * its own text.
 *
 * <p><b>Why an interaction dialog and not {@code showConfirmDialog}.</b> Coop dialogs are exclusive:
 * the integration rule is that every one of them opens through the retry-until-{@code
 * showInteractionDialog} loop, which needs a plugin and gives a success signal that
 * {@code showConfirmDialog} does not. It also buys multiple paragraphs, which a fingerprint pair and a
 * capped mod list need.
 *
 * <p><b>Reading order is problem, cause, remedy, then detail.</b> Fabric Loader's solution-above-"more
 * details" ordering: the fingerprints and the raw reject text are last because they are for the log
 * reader, not the player. There is no "OK" button, no "error"/"failed"/"invalid" wording and no
 * exclamation marks anywhere in these strings - the session did not do anything wrong, it stopped.
 *
 * <p><b>Localized display.</b> Player-facing prose uses Simplified Chinese. Protocol codes, seeds,
 * fingerprints, version identifiers and the log filename remain unchanged so they can be searched.
 *
 * <p><b>Total.</b> Every engine call is wrapped, exactly as {@link CoopReconnectDialogPlugin} does it:
 * a dialog that cannot render must never take down the frame that is trying to end the session
 * cleanly. The feed line and the {@code [COOP-DOCTOR]} marker survive a dialog that never appears.
 */
public abstract class CoopDesyncDialog implements InteractionDialogPlugin, CoopDismissableDialog {

    /** Where "Open support thread" goes. */
    public static final String SUPPORT_URL = "https://github.com/AyoKeito/starsector-coop/issues";

    /** The log file the player is told to search; stated by name because nothing can copy it there. */
    public static final String LOG_FILE = "starsector.log";

    /**
     * The launcher checkbox that sets the adopt-campaign override, quoted verbatim.
     *
     * <p>The dialog used to say "relaunch with launch-guest.ps1 -AdoptCampaign", which is a script
     * almost nobody runs: the shipped way in is the launcher. Naming a control the player can find
     * only works if the string here is the string on the control, so
     * {@code CoopLauncherAppTest} pins the two together - the launcher cannot use this constant
     * directly, because its source set is compiled without the game API this class extends.
     */
    public static final String ADOPT_CAMPAIGN_CHECKBOX = "重新开始并加入房主当前战役（加入者）";

    /** Where {@link #ADOPT_CAMPAIGN_CHECKBOX} lives, so the player knows where to look for it. */
    public static final String ADOPT_CAMPAIGN_LOCATION = "启动器“设置”窗口的“开发者”选项卡";

    static final String OPTION_CLOSE_TEXT = "关闭";
    static final String OPTION_RETRY_TEXT = "重试";
    static final String OPTION_SUPPORT_TEXT = "打开支持页面";

    private static final Object OPTION_CLOSE = new Object();
    private static final Object OPTION_RETRY = new Object();
    private static final Object OPTION_SUPPORT = new Object();

    /**
     * How the support option opens a browser. LWJGL's {@code Sys.openURL} is a static native call with
     * no seam of its own, so the indirection lives here; tests swap it out rather than launching a
     * browser on the machine running the suite.
     */
    static Consumer<String> urlOpener = url -> org.lwjgl.Sys.openURL(url);

    /**
     * How the campaign-mismatch dialog finds the save it should name. A seam for the same reason
     * {@link #urlOpener} is one: the real read goes to the engine's common folder, and these dialogs
     * are tested without a running game.
     *
     * <p>Returns {@code null} when the index was not there to read at all - see
     * {@link CoopSaveIndex#readRowsOrNull()}. That is a third case, not an empty list.
     */
    static Supplier<List<CoopSaveIndexSchema.Row>> saveIndexReader = CoopSaveIndex::readRowsOrNull;

    final CoopDesyncReason reason;
    final CoopConnectionRole role;

    private final Runnable onClose;
    private final Runnable onRetry;

    private InteractionDialogAPI dialog;

    CoopDesyncDialog(CoopDesyncReason reason, CoopConnectionRole role, Runnable onClose, Runnable onRetry) {
        this.reason = reason == null
                ? CoopDesyncReason.classify(null, CoopDesyncReason.Source.OTHER)
                : reason;
        this.role = role == null ? CoopConnectionRole.NONE : role;
        this.onClose = onClose == null ? () -> { } : onClose;
        this.onRetry = onRetry;
    }

    /**
     * The dialog for one classified reason. This is the seam the pump calls; it never returns null, so
     * an unrecognised reason still produces a dialog rather than a session that ends in silence.
     *
     * @param reason  the classified reason
     * @param role    this machine's role, which decides whether "you" means the host or the guest
     * @param onClose what the closing option runs before the dialog dismisses - the pump decides what
     *                closing means (teardown, return to lobby, nothing)
     * @param onRetry what the "Try again" option runs; may be null, and is only ever offered when
     *                {@link CoopDesyncReason#retryable()} is true
     */
    public static CoopDesyncDialog forReason(CoopDesyncReason reason, CoopConnectionRole role,
                                             Runnable onClose, Runnable onRetry) {
        CoopDesyncReason value = reason == null
                ? CoopDesyncReason.classify(null, CoopDesyncReason.Source.OTHER)
                : reason;
        return switch (value.kind()) {
            case SEED -> new Seed(value, role, onClose, onRetry);
            case MODS -> new Mods(value, role, onClose, onRetry);
            case GAME -> new Game(value, role, onClose, onRetry);
            case SESSION -> new Session(value, role, onClose, onRetry);
            case UNMAPPED -> new Unmapped(value, role, onClose, onRetry);
        };
    }

    /**
     * The campaign-feed line that goes with the dialog. The feed is the channel that survives dialog
     * teardown, so it always names the code: a player who dismissed the dialog before reading it can
     * still find out which one it was.
     */
    public static String feedLine(CoopDesyncReason reason) {
        CoopDesyncReason value = reason == null
                ? CoopDesyncReason.classify(null, CoopDesyncReason.Source.OTHER)
                : reason;
        return "联机状态：" + shortCause(value) + "（" + value.code() + "），请查看提示框";
    }

    /**
     * Three or four words naming the cause, with no code and no punctuation, for surfaces that have
     * no room for a sentence — the feed line above and the pump's HUD status line, which reads
     * "rejected: COOP-SEED, seed mismatch". Extracted so the two say the same thing: a HUD that
     * named the cause differently from the feed banner beside it would read as two different
     * failures.
     */
    public static String shortCause(CoopDesyncReason reason) {
        CoopDesyncReason value = reason == null
                ? CoopDesyncReason.classify(null, CoopDesyncReason.Source.OTHER)
                : reason;
        return switch (value.kind()) {
            case SEED -> value.campaignIdMismatch() ? "战役 ID 不一致" : "种子或星区不一致";
            case MODS -> "模组配置不一致";
            case GAME -> "游戏版本不兼容";
            // 0.1.1: the one session ending that is not a failure to resume anything, and the feed
            // banner beside the dialog must not call a deliberate quit one.
            case SESSION -> value.sessionCause() == CoopDesyncReason.SessionCause.PARTNER_LEFT
                    ? "联机伙伴已退出游戏" : "联机会话未能恢复";
            case UNMAPPED -> "联机会话已结束";
        };
    }

    // ------------------------------------------------------------ dialog body

    /** First paragraph: what happened, in the player's terms. */
    abstract String title();

    /** The bridge's {@code screen} verb reads the same first paragraph the player is looking at. */
    @Override
    public String bridgeTitle() {
        try {
            String title = title();
            return title == null || title.isEmpty() ? getClass().getSimpleName() : title;
        } catch (RuntimeException | LinkageError ex) {
            return getClass().getSimpleName();
        }
    }

    /** Cause then remedy, in that order and in likelihood order within the remedy. */
    abstract List<String> bodyParagraphs();

    /** The detail a log reader wants and a player does not; always last, before the support line. */
    List<String> technicalParagraphs() {
        return List.of();
    }

    /** Label of the closing option; a verb, never "OK". */
    String closeOptionText() {
        return OPTION_CLOSE_TEXT;
    }

    String closeOptionTooltip() {
        return "关闭此提示框。联机会话已停止，你自己的战役仍保持加载。";
    }

    // ------------------------------------------------------- plugin lifecycle

    @Override
    public void init(InteractionDialogAPI dialog) {
        this.dialog = dialog;
        try {
            dialog.hideVisualPanel();
        } catch (Throwable ignored) {
            // Cosmetic only: a visual panel that will not hide beats no dialog at all.
        }
        renderBody();
        renderOptions();
        // Deliberately no setOptionOnEscape: ESC must not dismiss a dialog that is the only place the
        // support code is written down. The options are the way out.
    }

    @Override
    public void advance(float amount) {
        // Nothing moves in these dialogs: every fact in them was fixed the moment the session ended.
    }

    @Override
    public void optionSelected(String optionText, Object optionData) {
        if (optionData == OPTION_SUPPORT) {
            openSupportThread();
            // Stays open on purpose: the browser opens behind the game, and the code the player is
            // about to quote is on this screen. Re-assert the options for the same reason the
            // reconnect dialog does - a modal with an empty option panel is the trapped-player bug.
            renderOptions();
            return;
        }
        if (optionData == OPTION_RETRY) {
            run(onRetry, "retry");
            close();
            return;
        }
        if (optionData != OPTION_CLOSE) {
            return;
        }
        // The caller's teardown runs first, then the dismiss: closing before it would leave the
        // pump's own close path racing this handler.
        run(onClose, "close");
        close();
    }

    @Override
    public void optionMousedOver(String optionText, Object optionData) {
    }

    @Override
    public void backFromEngagement(EngagementResultAPI battleResult) {
    }

    @Override
    public Object getContext() {
        return null;
    }

    @Override
    public Map<String, MemoryAPI> getMemoryMap() {
        return Map.of();
    }

    @Override
    public void close() {
        InteractionDialogAPI open = dialog;
        dialog = null;
        if (open == null) {
            return;
        }
        try {
            open.dismiss();
        } catch (Throwable ex) {
            CoopLog.warn(getClass(), "Coop desync dialog could not be dismissed", ex);
        }
    }

    /** True when this dialog offers a retry; only the transient session causes do. */
    final boolean offersRetry() {
        return reason.retryable() && onRetry != null;
    }

    private void renderBody() {
        try {
            TextPanelAPI text = dialog == null ? null : dialog.getTextPanel();
            if (text == null) {
                return;
            }
            text.addPara(title());
            for (String paragraph : bodyParagraphs()) {
                if (paragraph != null && !paragraph.isEmpty()) {
                    text.addPara(paragraph);
                }
            }
            for (String paragraph : technicalParagraphs()) {
                if (paragraph != null && !paragraph.isEmpty()) {
                    text.addPara(paragraph);
                }
            }
            text.addPara(supportParagraph());
        } catch (Throwable ex) {
            CoopLog.warn(getClass(), "Coop desync dialog could not render its text", ex);
        }
    }

    private void renderOptions() {
        try {
            OptionPanelAPI options = dialog == null ? null : dialog.getOptionPanel();
            if (options == null) {
                return;
            }
            options.clearOptions();
            if (offersRetry()) {
                options.addOption(OPTION_RETRY_TEXT, OPTION_RETRY, retryOptionTooltip());
            }
            options.addOption(OPTION_SUPPORT_TEXT, OPTION_SUPPORT,
                    "在浏览器中打开联机模组的问题反馈页面；游戏会继续在后台运行。");
            options.addOption(closeOptionText(), OPTION_CLOSE, closeOptionTooltip());
        } catch (Throwable ex) {
            CoopLog.warn(getClass(), "Coop desync dialog could not render its options", ex);
        }
    }

    String retryOptionTooltip() {
        return "再次向房主请求加入会话。即使再次被拒绝，也不会丢失进度。";
    }

    /**
     * The support line every dialog ends with: the code, the file, and the exact search string. That
     * is the whole support affordance - there is no clipboard write in this engine, so a player has to
     * be able to retype what they are looking for.
     */
    final String supportParagraph() {
        return "支持代码：" + reason.code() + "。完整详情位于 " + LOG_FILE
                + "，请搜索：" + CoopDoctorMarker.searchString(reason);
    }

    private void openSupportThread() {
        try {
            urlOpener.accept(SUPPORT_URL);
        } catch (Throwable ex) {
            CoopLog.warn(getClass(), "Coop desync dialog could not open " + SUPPORT_URL, ex);
        }
    }

    private void run(Runnable action, String what) {
        if (action == null) {
            return;
        }
        try {
            action.run();
        } catch (Throwable ex) {
            CoopLog.warn(getClass(), "Coop desync dialog " + what + " action failed", ex);
        }
    }

    /** "you" / "the host" / "the guest", from the reading side. */
    final String partner() {
        return role == CoopConnectionRole.HOST ? "加入者" : "房主";
    }

    private String localOf(String hostValue, String guestValue) {
        return role == CoopConnectionRole.HOST ? hostValue : guestValue;
    }

    private String remoteOf(String hostValue, String guestValue) {
        return role == CoopConnectionRole.HOST ? guestValue : hostValue;
    }

    /** "yours X, the host's Y", with either side omitted when the diff did not carry it. */
    final String sideBySide(String label, String hostValue, String guestValue) {
        String local = orUnknown(localOf(hostValue, guestValue));
        String remote = orUnknown(remoteOf(hostValue, guestValue));
        return label + "（本机：" + local + "；" + partner() + "：" + remote + "）。";
    }

    private static String orUnknown(String value) {
        return value == null || value.trim().isEmpty() ? "未报告" : value.trim();
    }

    /** The index behind {@link #saveToLoadParagraph}; null when it could not be read. Never throws. */
    static List<CoopSaveIndexSchema.Row> readSaveIndex() {
        try {
            return saveIndexReader.get();
        } catch (Throwable ex) {
            CoopLog.warn(CoopDesyncDialog.class,
                    "Coop could not read the save index to name the save for the host's campaign", ex);
            return null;
        }
    }

    /**
     * The guest's "which save" sentence for a campaign-id reject.
     *
     * <p>The reject already knows the host's campaign id, and this machine's save index knows which
     * local save carries it, so the dialog can name the save instead of leaving the player to guess
     * which of several characters was the co-op one - the guess the index was built to end.
     *
     * <p>Three cases, three different next steps:
     * <ul>
     *   <li>a row for that campaign exists - name it, in {@link CoopCampaignGuard#describe} 's
     *   wording, so this reads the same as the launcher-written notice for the same mistake;</li>
     *   <li>the index was read and holds nothing for that campaign - there is no save to load, so the
     *   way in is a fresh campaign on the host's seed;</li>
     *   <li>the index could not be read at all ({@code index == null}) - say so rather than claim
     *   there is no save, which would send the player to start a game they may already have.</li>
     * </ul>
     *
     * <p>Pure: rows in, one sentence out, so every branch is testable with no game running.
     */
    static String saveToLoadParagraph(String hostCampaignId, List<CoopSaveIndexSchema.Row> index) {
        if (index == null) {
            return "无法读取本机的联机存档列表，因此无法确定应加载哪个存档。"
                    + "请加载你上次与房主联机时使用的存档。";
        }
        CoopSaveIndexSchema.Row row = CoopSaveIndex.newestForCampaign(index, hostCampaignId);
        if (row == null) {
            return "本机没有属于房主当前战役的存档。请使用房主的种子新建战役，"
                    + "并在启动器中勾选下方的“" + ADOPT_CAMPAIGN_CHECKBOX + "”选项后启动。";
        }
        return "建议加载此存档：" + CoopCampaignGuard.describe(row) + "。";
    }

    // ------------------------------------------------------------ the three

    /**
     * COOP-SEED: the two players are not in the same sector, or not in the same campaign. A hard block
     * with no "join anyway" - there is no version of joining that produces a shared world here, and an
     * override option would only move the failure to somewhere less legible.
     */
    static final class Seed extends CoopDesyncDialog {

        Seed(CoopDesyncReason reason, CoopConnectionRole role, Runnable onClose, Runnable onRetry) {
            super(reason, role, onClose, onRetry);
        }

        @Override
        String title() {
            if (reason.campaignIdMismatch()) {
                return role == CoopConnectionRole.HOST
                        ? "加入者加载的存档不属于当前联机战役。"
                        : "当前存档不属于房主的联机战役。";
            }
            return "你所在的星区与" + partner() + "所在的星区不一致。";
        }

        @Override
        List<String> bodyParagraphs() {
            List<String> body = new ArrayList<>();
            if (reason.campaignIdMismatch()) {
                if (role == CoopConnectionRole.HOST) {
                    body.add("联机模组会在某个战役首次进入联机时写入唯一战役 ID。"
                            + "加入者加载的存档使用了不同的 ID 或没有该 ID，因此它属于另一个战役，"
                            + "即使种子相同也是如此。");
                    body.add("建议加入者加载本战役的联机存档，也就是双方曾一起联机时保存的那份存档。"
                            + "你的联机大厅已经在等待。");
                    body.add("如果加入者确实想加入你的当前战役，请在" + ADOPT_CAMPAIGN_LOCATION
                            + "勾选“" + ADOPT_CAMPAIGN_CHECKBOX + "”并重新启动。"
                            + "这会在加入者一侧创建新的联机进度，不会带入其旧存档中的进度。");
                    return body;
                }
                body.add("联机模组会在某个战役首次进入联机时写入唯一战役 ID。"
                        + "当前存档的 ID 与房主不同，因此它属于另一个战役，即使种子相同也是如此。");
                body.add(saveToLoadParagraph(reason.hostCampaignId(), readSaveIndex()));
                body.add("如果你想加入房主当前战役，请在" + ADOPT_CAMPAIGN_LOCATION
                        + "勾选“" + ADOPT_CAMPAIGN_CHECKBOX + "”并重新启动。"
                        + "这会在本机开始新的联机进度，不会保留当前存档中的进度。");
                return body;
            }
            body.add("联机会话要求双方使用相同种子生成星区。当前双方的星区生成结果不同，"
                    + "因此同一个地点在两张地图上的位置可能不同，双方无法保持同步。");
            String hostSeed = reason.hostSeed();
            if (role == CoopConnectionRole.HOST) {
                body.add("建议" + partner() + "使用你的种子新建战役。请把种子告诉对方："
                        + (reason.hostSeed().isEmpty() ? "可在你的联机日志中找到" : reason.hostSeed()));
            } else if (!hostSeed.isEmpty()) {
                body.add("建议在本机新建战役，并在新游戏界面的种子字段中输入房主的种子：" + hostSeed);
            } else {
                body.add("建议向房主索取种子，然后在本机新建战役，并在新游戏界面的种子字段中输入该种子。");
            }
            body.add("另一个办法是双方加载此前联机时保存的存档。这些存档已经共享同一星区。");
            return body;
        }

        @Override
        List<String> technicalParagraphs() {
            List<String> detail = new ArrayList<>();
            if (reason.campaignIdMismatch()) {
                detail.add(sideBySide("战役 ID", reason.hostCampaignId(),
                        reason.guestCampaignId().isEmpty() ? "未记录" : reason.guestCampaignId()));
                return detail;
            }
            if (!reason.hostSeed().isEmpty() || !reason.guestSeed().isEmpty()) {
                detail.add(sideBySide("种子", reason.hostSeed(), reason.guestSeed()));
            }
            String hostShort = CoopDesyncReason.shortFingerprint(reason.hostFingerprint());
            String guestShort = CoopDesyncReason.shortFingerprint(reason.guestFingerprint());
            if (!hostShort.isEmpty() || !guestShort.isEmpty()) {
                detail.add(sideBySide("星区指纹", hostShort, guestShort)
                        + "以上是指纹的前 8 个字符，请双方互相核对，以确认差异所在。");
            }
            return detail;
        }
    }

    /**
     * COOP-MODS: the two installs differ. Every row carries its own remedy verb, and blame goes to
     * whichever side is actually behind - being told to update a mod that is already newer is how a
     * player learns to stop reading these.
     */
    static final class Mods extends CoopDesyncDialog {

        Mods(CoopDesyncReason reason, CoopConnectionRole role, Runnable onClose, Runnable onRetry) {
            super(reason, role, onClose, onRetry);
        }

        @Override
        String title() {
            if(creationSettingsOnly())return "双方的势力争霸开局设置不一致。";
            return "双方安装的模组列表不一致。";
        }

        private boolean creationSettingsOnly(){
            return !reason.modRows().isEmpty()&&reason.modRows().stream().allMatch(
                    row->row.verdict()==CoopDesyncReason.ModVerdict.CREATION_SETTINGS_DIFFER)
                    &&reason.hiddenModRows()==0&&!reason.gameVersionMismatch()&&!reason.coopBuildMismatch()
                    &&reason.ironModeSide().isEmpty()&&!reason.manifestUnreadable();
        }

        @Override
        List<String> bodyParagraphs() {
            List<String> body = new ArrayList<>();
            if(creationSettingsOnly()){
                body.add("双方存档记录的势力争霸共享开局选项存在差异。请核对下方列出的选项，并使用房主对应战役的邀请导入设置。");
            }else{
                body.add("联机模组会在建立会话前比较双方所有已启用的模组。只要有一处差异，"
                        + "就可能改变双方共享的世界，因此联机会在此处停止，避免之后发生状态分叉。");
            }
            if (!reason.ironModeSide().isEmpty()) {
                body.add(ironSideText() + "启用了铁人模式。联机需要按需保存，因此必须在关闭铁人模式的情况下开始战役。");
            }
            if (reason.gameVersionMismatch()) {
                body.add(sideBySide("Starsector 版本", reason.hostGameVersion(),
                        reason.guestGameVersion())
                        + "双方必须先使用相同的游戏版本。");
            }
            if (reason.coopBuildMismatch()) {
                body.add(sideBySide("联机模组构建版本", reason.hostCoopBuild(), reason.guestCoopBuild())
                        + "请在两台电脑上安装完全相同的版本。");
            }
            for (CoopDesyncReason.ModRow row : reason.modRows()) {
                body.add("- " + row.displayName() + "：" + row.verdictText(role)
                        + "；" + row.remedyText(role));
            }
            if (reason.hiddenModRows() > 0) {
                body.add("另外还有 " + reason.hiddenModRows() + " 项差异。完整列表见 " + LOG_FILE + "。");
            }
            if (reason.modRows().isEmpty() && reason.manifestUnreadable()) {
                body.add("无法读取对方的模组清单，因此不能在此逐项显示差异。原始信息见 " + LOG_FILE + "。");
            }
            if (reason.hasSameVersionDifferentContents()) {
                body.add("上方有一个模组虽然版本号相同，但文件内容不同。这是真实差异，并非显示问题；"
                        + "下载不完整或手动编辑文件都可能造成这种情况。请使用与另一名玩家相同的安装包重新安装该模组。");
            }
            if(creationSettingsOnly())body.add("请核对共享开局选项后重新建立联机。旧档缺失的剧情开局历史无法从当前菜单还原。");
            else body.add("联机模组不会自动替你下载模组。请在需要修正的一方启动器中调整模组列表，然后重新建立联机。");
            return body;
        }

        private String ironSideText() {
            boolean localIsHost = role == CoopConnectionRole.HOST;
            boolean ironIsHost = "host".equals(reason.ironModeSide());
            return ironIsHost == localIsHost ? "当前战役" : partner() + "的战役";
        }
    }

    /**
     * COOP-GAME: this install's Starsector is not the one the mod was built for.
     *
     * <p>The only dialog here with no partner in it. It is raised before a socket is opened, from a
     * check that ran at application load, so there is no "you" and "the host" to phrase against and
     * no side to assign blame to - both players are told the same thing, and the fix is the same
     * sentence on both machines.
     *
     * <p>The remedy names the developer flag last and by its launcher label, not by its property
     * name. A tester who wants it will find it; a player who does not know what it is will not be
     * invited to type a {@code -D} into {@code vmparams} to make a refusal go away.
     */
    static final class Game extends CoopDesyncDialog {

        Game(CoopDesyncReason reason, CoopConnectionRole role, Runnable onClose, Runnable onRetry) {
            super(reason, role, onClose, onRetry);
        }

        @Override
        String title() {
            return "当前 Starsector 版本与联机模组不兼容。";
        }

        @Override
        List<String> bodyParagraphs() {
            String mod = orUnknownVersion(reason.modGameVersion());
            String game = orUnknownVersion(reason.installedGameVersion());
            List<String> body = new ArrayList<>();
            body.add("此联机模组是为 Starsector " + mod + " 构建的，而当前游戏版本为 " + game
                    + "。模组中的部分功能依赖游戏自身代码，因此不同版本可能产生未经过测试的行为。");
            body.add("请在两台电脑上安装 Starsector " + mod + "，或等待针对当前游戏版本 "
                    + game + " 发布的联机模组版本。");
            body.add("测试人员可以在启动器“设置”的“开发者”选项卡中启用“允许游戏版本不匹配”。"
                    + "此选项会强行允许在当前版本运行联机模组，但不受支持。");
            body.add("本次没有启动联机：未打开端口，也没有建立连接。你的战役未受影响，仍可作为单人战役继续游玩。");
            return body;
        }

        @Override
        List<String> technicalParagraphs() {
            return List.of("模组目标游戏版本：" + orUnknownVersion(reason.modGameVersion())
                    + "；当前游戏版本：" + orUnknownVersion(reason.installedGameVersion()) + "。");
        }

        private static String orUnknownVersion(String value) {
            return value == null || value.trim().isEmpty() ? "未知版本" : value.trim();
        }
    }

    /**
     * COOP-SESSION: the session itself could not be picked back up. One body per detectable cause, and
     * the grace window stated as a number - "the window closed" without the length is a fact the
     * player cannot act on.
     */
    static final class Session extends CoopDesyncDialog {

        Session(CoopDesyncReason reason, CoopConnectionRole role, Runnable onClose, Runnable onRetry) {
            super(reason, role, onClose, onRetry);
        }

        private CoopDesyncReason.SessionCause cause() {
            return reason.sessionCause() == null
                    ? CoopDesyncReason.SessionCause.OTHER
                    : reason.sessionCause();
        }

        @Override
        String title() {
            return switch (cause()) {
                case GRACE_EXPIRED -> "联机会话未能恢复：重连等待窗口已关闭，连接未能及时恢复。";
                case DIFFERENT_CAMPAIGN -> partner() + "当前运行的会话与本次尝试恢复的会话不同。";
                case SLOT_TAKEN -> "该会话名额已被另一名玩家占用。";
                case HOST_IN_GRACE -> partner() + "仍在为断线玩家保留会话。";
                case ENDED_BY_PLAYER -> "联机会话已被手动结束。";
                case PARTNER_LEFT -> partner() + "已退出游戏。";
                case OTHER -> "联机会话已结束。";
            };
        }

        @Override
        List<String> bodyParagraphs() {
            List<String> body = new ArrayList<>();
            switch (cause()) {
                case GRACE_EXPIRED -> {
                    body.add(reason.graceSeconds() >= 0
                            ? "联机暂停了共享世界 " + reason.graceSeconds() + " 秒，等待连接恢复。等待时间内连接未恢复，因此已释放该会话。"
                            : "联机一直暂停共享世界并等待连接恢复，但等待窗口已耗尽，连接仍未恢复，因此已释放该会话。");
                    body.add("请重新建立联机：断线的一方加载联机存档并重新连接，另一方的大厅已经在等待。"
                            + "双方存档属于同一个战役，因此上次联机存档之前的进度仍然保留。");
                }
                case DIFFERENT_CAMPAIGN -> {
                    body.add("这通常意味着" + partner() + "重新启动了游戏，或在本机离开期间加载了另一份存档。");
                    body.add("请加载与" + partner() + "当前运行战役对应的联机存档，然后重新连接。");
                }
                case SLOT_TAKEN -> {
                    body.add(partner() + "为另一个玩家 ID 保留了该名额，而不是当前玩家的 ID。"
                            + "这通常表示游戏被打开了第二个实例，或使用了不同的启动会话。");
                    body.add("请关闭另一个游戏实例后重新连接，或与对方重新建立会话。");
                }
                case HOST_IN_GRACE -> {
                    body.add("当前仍在等待另一位玩家，且重连保留窗口尚未关闭。窗口耗尽后会自动关闭"
                            + (reason.graceSeconds() >= 0
                            ? "，最多还需 " + reason.graceSeconds() + " 秒。" : "。"));
                    body.add("请稍等片刻后重试。");
                }
                case ENDED_BY_PLAYER -> {
                    body.add("有人在重连对话框中选择了结束联机，而不是继续等待。");
                    body.add("双方准备就绪后，房主可以加载联机存档并随时重新建立会话。");
                }
                case PARTNER_LEFT -> {
                    body.add("收到对方游戏离开会话的通知，本次联机已结束。");
                    body.add("双方准备就绪后，可以各自加载最近的联机存档并重新连接。");
                }
                case OTHER -> {
                    body.add("连接已断开，联机会话已释放。");
                    body.add("请重新建立联机：断线的一方加载联机存档并重新连接，另一方的大厅已经在等待。");
                }
            }
            return body;
        }

        @Override
        List<String> technicalParagraphs() {
            return List.of("报告的原因：" + firstLine(reason.rawReason()));
        }
    }

    /**
     * The fallback. It exists so that a reason nobody anticipated still puts a dialog on screen with
     * the raw text in it: a session that ends in silence is the failure mode this whole set is here to
     * prevent, and an empty message box is only marginally better.
     */
    static final class Unmapped extends CoopDesyncDialog {

        private static final int TITLE_LIMIT = 90;

        Unmapped(CoopDesyncReason reason, CoopConnectionRole role, Runnable onClose, Runnable onRetry) {
            super(reason, role, onClose, onRetry);
        }

        @Override
        String title() {
            return "联机会话已结束（" + shorten(firstLine(reason.rawReason())) + "）";
        }

        @Override
        List<String> bodyParagraphs() {
            return List.of(
                    "联机模组尚无针对该情况的专用说明；上方括号中的内容是系统收到的原始原因。",
                    "请重新建立联机：断线的一方加载联机存档并重新连接，另一方的大厅已经在等待。");
        }

        @Override
        List<String> technicalParagraphs() {
            String raw = reason.rawReason();
            String first = firstLine(raw);
            if (first.equals(raw) && first.length() <= TITLE_LIMIT) {
                // Already fully visible in the title; repeating it verbatim adds nothing.
                return List.of();
            }
            return List.of("报告的原因：" + raw.replace('\n', ' '));
        }

        private static String shorten(String value) {
            return value.length() <= TITLE_LIMIT ? value : value.substring(0, TITLE_LIMIT - 3) + "...";
        }
    }

    static String firstLine(String value) {
        if (value == null) {
            return "";
        }
        int newline = value.indexOf('\n');
        return newline < 0 ? value.trim() : value.substring(0, newline).trim();
    }
}
