package coop.ui;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import coop.session.CoopJoinPhase;
import coop.util.CoopLog;

import java.util.Map;
import java.util.function.Supplier;

/**
 * What the guest looks at between "the socket connected" and "the world arrived": the same five named
 * phases the host's roster shows, with the current one marked, an elapsed counter that ticks every
 * second, and a Cancel that is always live.
 *
 * <p><b>The counter is a label, not a paragraph.</b> The view carries a raw millisecond counter, so
 * it differs on every frame and the dialog used to clear and rebuild its text panel four times a
 * second. Players reported exactly that as a flash on the reconnect dialog, which did far less. The
 * phase list is now rebuilt only when a phase or a failure actually changes, and the elapsed line is
 * a {@link CoopLiveDialogLine} label updated with {@code setText}.
 *
 * <p><b>Why the counter matters.</b> The lobby research rule is "never a static frame longer than ten
 * seconds": a screen that does not move is indistinguishable from a hung one, and a join stall with
 * no visible progress is the single most reported multiplayer support case in the corpus. The step
 * counter plus the elapsed clock is the cheapest honest answer.
 *
 * <p><b>Why the failures are named individually.</b> Elden Ring Seamless Co-op's undifferentiated
 * "no sessions found" is the cautionary tale; every distinguishable cause gets its own sentence and
 * its own remedy. The three this dialog can name on its own are a version/mod mismatch, an explicit
 * refusal from the host (with the host's own reason text), and a timeout with no {@code LOBBY_ACCEPT}
 * inside {@link #CONNECT_TIMEOUT_MILLIS}.
 *
 * <p><b>Seam for the desync dialogs.</b> Seed-lock rejects, mod-mismatch diffs and resume rejects get
 * their own dedicated dialogs (built separately). When one of those takes over, the pump closes this
 * controller and this dialog simply steps aside rather than showing a second, weaker version of the
 * same message.
 */
public final class CoopConnectingDialog implements InteractionDialogPlugin, CoopDismissableDialog {

    /** No {@code LOBBY_ACCEPT} within this long is reported as a timeout rather than left spinning. */
    public static final long CONNECT_TIMEOUT_MILLIS = 30_000L;

    private static final Object OPTION_CANCEL = new Object();
    private static final Object OPTION_GUEST_COPY = new Object();

    static final String TEXT_CANCEL = "取消";

    /** Cap on re-renders; the phase list changes rarely and the counter only once a second. */
    static final long MIN_RENDER_INTERVAL_MILLIS = 250L;

    /** The distinguishable ways a join can fail before the lobby is reached. */
    public enum Failure {
        /** The handshake compared the two installs and they differ. */
        VERSION_MISMATCH,
        /** The host answered {@code LOBBY_REJECT} — wrong password, slot taken, grace window. */
        HOST_REFUSED,
        /** Connected, but no {@code LOBBY_ACCEPT} inside {@link #CONNECT_TIMEOUT_MILLIS}. */
        TIMED_OUT,
        /** No live TCP connection to the selected target within the dial window. */
        TARGET_UNREACHABLE,
        LINK_INTERRUPTED,
        COPIED_HOST_ID;

        public boolean showsTarget() {
            return this == TARGET_UNREACHABLE || this == LINK_INTERRUPTED || this == TIMED_OUT;
        }
    }

    /**
     * One frame of the connecting screen.
     *
     * @param phase   how far the join has got; null before the host has accepted the lobby at all
     * @param elapsedMillis time since the connect attempt started
     * @param failure the named cause, or null while the join is still running
     * @param detail  the host's own words for {@link Failure#HOST_REFUSED} / the handshake diff for a
     *                mismatch; "" when there is nothing more to say
     * @param retrying whether the connect loop is still running behind this screen. Only the wrong
     *                 password stops it; every other refusal ("lobby already has a guest", the grace
     *                 window, the transport's extra-connection reject) backs off five seconds and
     *                 dials again, and the remedy line used to tell all of them that nothing retries
     *                 on its own — which is the sentence that makes a player press Cancel or relaunch
     *                 five seconds before they would have been let in.
     */
    public record View(CoopJoinPhase phase, long elapsedMillis, Failure failure, String detail,
                       boolean retrying) {
        public View {
            detail = detail == null ? "" : detail;
        }

        /** The common case: the join is still being retried. */
        public View(CoopJoinPhase phase, long elapsedMillis, Failure failure, String detail) {
            this(phase, elapsedMillis, failure, detail, true);
        }
    }

    private final Supplier<View> viewSupplier;
    private final Supplier<Long> clock;
    private final Runnable onCancel;
    private final java.util.function.BooleanSupplier onGuestCopy;

    private InteractionDialogAPI dialog;
    /** The half of the view a rebuild is needed for; null until one has succeeded. */
    private Key renderedKey;
    /** The elapsed counter, as a label in the visual panel. */
    private final CoopLiveDialogLine liveLine = new CoopLiveDialogLine();
    private long lastRenderAtMillis = Long.MIN_VALUE;
    private boolean renderFailed;

    /** Everything in a {@link View} except the clock: what the phase list is drawn from. */
    private record Key(CoopJoinPhase phase, Failure failure, String detail, boolean retrying) {
        static Key of(View view) {
            return new Key(view.phase(), view.failure(), view.detail(), view.retrying());
        }
    }

    /**
     * @param viewSupplier polled every frame; re-renders only when the value changes
     * @param clock        wall clock in millis, for the render rate limit
     * @param onCancel     stops the reconnect loop and leaves the guest sitting paused. Always live
     *                     and always safe: a cancelled join must not disturb the host beyond the
     *                     ordinary disconnect it would see anyway.
     */
    public CoopConnectingDialog(Supplier<View> viewSupplier, Supplier<Long> clock, Runnable onCancel) {
        this(viewSupplier, clock, onCancel, null);
    }

    public CoopConnectingDialog(Supplier<View> viewSupplier, Supplier<Long> clock, Runnable onCancel,
                                java.util.function.BooleanSupplier onGuestCopy) {
        this.onGuestCopy = onGuestCopy;
        this.viewSupplier = viewSupplier == null ? () -> null : viewSupplier;
        this.clock = clock == null ? () -> 0L : clock;
        this.onCancel = onCancel == null ? () -> { } : onCancel;
    }

    @Override
    public void init(InteractionDialogAPI dialog) {
        this.dialog = dialog;
        // Never setOptionOnEscape: Cancel is the only exit, and it is explicit.
        View view = currentView();
        if (!liveLine.install(dialog, view == null ? "" : elapsedLine(view))) {
            try {
                dialog.hideVisualPanel();
            } catch (Throwable ignored) {
                // Cosmetic only.
            }
        }
        render(view);
    }

    @Override
    public void advance(float amount) {
        View view = currentView();
        if (view == null) {
            return;
        }
        if (Key.of(view).equals(renderedKey)) {
            // Only the clock moved. One setText, no panel touched.
            liveLine.update(elapsedLine(view));
            return;
        }
        long now = clock.get();
        if (lastRenderAtMillis != Long.MIN_VALUE && now - lastRenderAtMillis < MIN_RENDER_INTERVAL_MILLIS) {
            return;
        }
        render(view);
    }

    private View currentView() {
        try {
            return viewSupplier.get();
        } catch (Throwable ex) {
            CoopLog.warn(getClass(), "Coop connecting dialog could not read its view", ex);
            return null;
        }
    }

    private void render(View view) {
        if (view == null) {
            return;
        }
        renderText(view);
        liveLine.update(elapsedLine(view));
        if (!renderOptions(view)) {
            // The panel was cleared and then nothing went into it. Leaving the view unrecorded is
            // what makes the next frame retry instead of settling on an empty, inescapable dialog.
            return;
        }
        renderedKey = Key.of(view);
        lastRenderAtMillis = clock.get();
    }

    private void renderText(View view) {
        if (renderFailed) {
            return;
        }
        try {
            TextPanelAPI text = dialog == null ? null : dialog.getTextPanel();
            if (text == null) {
                return;
            }
            text.clear();
            if (view.failure() != null) {
                text.addPara(failureHeadline(view.failure()));
                text.addPara(failureRemedy(view.failure(), view.retrying()));
                if (!view.detail().isEmpty()) {
                    text.addPara(view.failure().showsTarget() ? view.detail() : displayFailureDetail(view.detail()));
                }
                if (!liveLine.showing()) {
                    text.addPara(elapsedLine(view));
                }
                return;
            }
            text.addPara("正在加入联机会话……");
            for (CoopJoinPhase phase : CoopJoinPhase.values()) {
                text.addPara(phaseLine(phase, view.phase()));
            }
            if (!liveLine.showing()) {
                // No label to put it in: the counter freezes at the last phase change rather than
                // disappearing, which still reads better than a screen with no clock on it.
                text.addPara(elapsedLine(view));
            }
        } catch (Throwable ex) {
            renderFailed = true;
            CoopLog.warn(getClass(), "Coop connecting dialog could not render its text", ex);
        }
    }

    /** Translate known protocol rejection phrases at the display edge; logs retain raw tokens. */
    static String displayFailureDetail(String detail) {
        if (detail == null || detail.isBlank()) return "";
        String raw = detail.trim();
        return switch (raw) {
            case "Host lobby is not active" -> "房主尚未启动联机大厅。";
            case "Host lobby is not accepting guests" -> "房主当前不接受新的加入请求。";
            case "Host cannot join its own lobby as a guest" -> "房主不能以加入者身份加入自己的大厅。";
            case "Lobby already has a guest" -> "联机大厅已有一名加入者。";
            case "Player is already connected to this lobby" -> "该玩家已经连接到此联机大厅。";
            case "Session in reconnect grace", "session in reconnect grace" -> "房主正在等待原加入者重连，请稍后再试。";
            case "Wrong lobby password", "wrong lobby password", "Password required", "password required" -> "大厅密码不正确或未提供密码。请检查密码后重新连接。";
            default -> displayCompoundFailureDetail(raw);
        };
    }

    private static String displayCompoundFailureDetail(String raw) {
        String lower = raw.toLowerCase(java.util.Locale.ROOT);
        if (lower.startsWith("lobby is full (maximum ") && lower.endsWith(" guests)")) {
            String count = raw.substring("Lobby is full (maximum ".length(), raw.length() - " guests)".length());
            return "联机大厅已满，最多允许 " + count + " 名加入者。";
        }
        if (lower.contains("password")) {
            return "大厅密码验证失败。请确认房主与加入者使用相同密码后重试。";
        }
        // Handshake diagnostics may contain a mod id, version or protocol code. Keep unknown
        // technical detail visible so localization never erases evidence needed for diagnosis.
        return raw;
    }

    /** The one line that moves on its own. */
    static String elapsedLine(View view) {
        return "等待中：" + coop.session.CoopLobbyRoster.formatClock(view.elapsedMillis()) + "。";
    }

    /** The phase list line: done, current, or still ahead. */
    static String phaseLine(CoopJoinPhase phase, CoopJoinPhase current) {
        String counter = " (" + phase.stepIndex() + "/" + CoopJoinPhase.STEP_COUNT + ")";
        if (current == null) {
            return "  " + phase.displayWord() + counter;
        }
        if (current.atLeast(phase) && current != phase) {
            return "  已完成：" + phase.displayWord() + counter;
        }
        if (current == phase) {
            return "> " + phase.displayWord() + counter;
        }
        return "  " + phase.displayWord() + counter;
    }

    static String failureHeadline(Failure failure) {
        return switch (failure) {
            case VERSION_MISMATCH -> "本机与房主的模组安装不一致，无法开始联机。";
            case HOST_REFUSED -> "房主拒绝了本次连接。";
            case TIMED_OUT -> "已建立 TCP 连接，仍在等待房主的大厅确认。";
            case LINK_INTERRUPTED -> "TCP 连接曾经建立，在进入联机大厅前中断了。";
            case COPIED_HOST_ID -> "这份存档的玩家身份与房主相同。";
            case TARGET_UNREACHABLE -> "尚未与所选目标建立 TCP 连接。";
        };
    }

    static String failureRemedy(Failure failure, boolean retrying) {
        return switch (failure) {
            case VERSION_MISMATCH -> "请确认双方游戏版本和已启用模组列表一致，然后重新连接。";
            case HOST_REFUSED -> retrying
                    ? "房主返回的信息如下。系统每隔 5 秒自动重试；点击“取消”可停止。"
                    : "房主返回的信息如下。此处不会自动重试；请修复问题后重新加入。";
            case LINK_INTERRUPTED -> "请确认房主的大厅和转发入口仍在运行。系统会继续重试当前地址。";
            case COPIED_HOST_ID -> "当前载入了房主的身份与资产。请读本人档，或选择下方独立客机说明。";
            case TARGET_UNREACHABLE -> "请核对房主发给你的邀请地址和端口，并确认所选联机渠道已连接。系统会继续重试当前地址。";
            case TIMED_OUT -> "在 " + (CONNECT_TIMEOUT_MILLIS / 1000L)
                    + " 秒内未收到联机大厅确认。请确认房主仍停留在联机大厅，然后重试。";
        };
    }

    /** @return true when the option panel now holds a usable set of options */
    private boolean renderOptions(View view) {
        try {
            OptionPanelAPI options = dialog == null ? null : dialog.getOptionPanel();
            if (options == null) {
                return false;
            }
            options.clearOptions();
            if (view.failure() == Failure.COPIED_HOST_ID && onGuestCopy != null) {
                options.addOption("核验独立客机身份与加入条件", OPTION_GUEST_COPY,
                        "仅有设备别名不能转移房主资产。已恢复本人归档时可重试。");
            }
            options.addOption(TEXT_CANCEL, OPTION_CANCEL,
                    "停止尝试加入。你的战役仍保持加载和暂停；房主只会看到一次普通断开连接，"
                            + "不会产生其他影响。");
            return true;
        } catch (Throwable ex) {
            CoopLog.warn(getClass(), "Coop connecting dialog could not render its options", ex);
            return false;
        }
    }

    @Override
    public void optionSelected(String optionText, Object optionData) {
        if (optionData == OPTION_GUEST_COPY && onGuestCopy != null) {
            View current = currentView();
            if (current == null || current.failure() != Failure.COPIED_HOST_ID) return;
            if (onGuestCopy.getAsBoolean()) close();
            else if (dialog != null) dialog.getTextPanel().addPara("请取消连接，保留原档。换设备请在同种子空白战役从情报页导入本人的房主导出归档，保存后重连。首次加入请用独立同种子开局，加入已有战役时在"+CoopDesyncDialog.ADOPT_CAMPAIGN_LOCATION+"勾选“"+CoopDesyncDialog.ADOPT_CAMPAIGN_CHECKBOX+"”。");
            return;
        }
        if (optionData != OPTION_CANCEL) {
            return;
        }
        try {
            onCancel.run();
        } catch (Throwable ex) {
            CoopLog.warn(getClass(), "Coop connecting dialog cancel action failed", ex);
        }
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
        liveLine.clear();
        if (open == null) {
            return;
        }
        try {
            open.dismiss();
        } catch (Throwable ex) {
            CoopLog.warn(getClass(), "Coop connecting dialog could not be dismissed", ex);
        }
    }
}
