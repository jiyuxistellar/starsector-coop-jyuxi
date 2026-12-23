package coop.ui;

import java.util.function.IntSupplier;
import java.util.function.BooleanSupplier;

/**
 * The host's face of the Phase 20.2 grace window: the guest's link died, the world is held, and here
 * is how long the host will wait before calling it.
 *
 * <p>Two options, both about the clock the host is watching. Ending is for a partner the host knows
 * is not coming back — a guest who said in voice chat that their router died and they are done for
 * the night — without sitting through the full window. Waiting more is the Phase 20 live-QA answer to
 * the opposite case (finding F1): a 60 s window against a 95 s outage expired with the guest four
 * seconds from being back, and the dialog offered nothing but the destructive option.
 */
public final class CoopReconnectHostDialog extends CoopReconnectDialogPlugin {

    private final String guestName;
    private final Runnable saveWindow;
    @Override Runnable saveWindowAction() { return saveWindow; }

    /**
     * @param guestName        the disconnected guest's display name; blank falls back to "The guest"
     * @param remainingSeconds live countdown from the reconnect coordinator
     * @param onWaitMore       what the "Wait 5 more minutes" option runs
     * @param onEndSession     what the "End session now" option runs
     */
    public CoopReconnectHostDialog(String guestName, IntSupplier remainingSeconds,
                                   Runnable onWaitMore, Runnable onEndSession) {
        this(guestName, remainingSeconds, onWaitMore, onEndSession, () -> true);
    }

    /** Lifecycle gate supplied by an owner; the original constructor remains always enabled. */
    public CoopReconnectHostDialog(String guestName, IntSupplier remainingSeconds,
                                   Runnable onWaitMore, Runnable onEndSession, BooleanSupplier callbackAllowed) {
        this(guestName, remainingSeconds, onWaitMore, onEndSession, callbackAllowed, null);
    }

    public CoopReconnectHostDialog(String guestName, IntSupplier remainingSeconds,
                                   Runnable onWaitMore, Runnable onEndSession, BooleanSupplier callbackAllowed,
                                   Runnable saveWindow) {
        super(remainingSeconds, onWaitMore, onEndSession, callbackAllowed);
        this.saveWindow = saveWindow;
        this.guestName = guestName == null || guestName.trim().isEmpty() ? "加入者" : guestName.trim();
    }

    @Override
    String headline() {
        return guestName + " 已断开连接。正在等待其重连；重连期间游戏会暂停，星区内不会有任何变化。";
    }

    @Override
    String countdownText(int seconds) {
        return seconds <= 0
                ? "等待时间已结束，正在结束联机。"
                : "还将等待 " + seconds + " 秒……";
    }

    @Override
    String waitMoreOptionTooltip() {
        return "再等待五分钟。等待期间星区会保持冻结，因此不会因等待而丢失进度；最长等待时间为三十分钟，超过上限的操作不会生效。";
    }

    @Override
    String endOptionText() {
        return "立即结束联机";
    }

    @Override
    String endOptionTooltip() {
        return "立即停止等待并结束联机。你的战役会继续加载；加入者之后必须重新创建会话才能加入。";
    }

}
