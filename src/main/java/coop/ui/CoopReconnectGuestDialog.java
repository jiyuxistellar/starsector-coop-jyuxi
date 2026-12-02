package coop.ui;

import java.util.function.IntSupplier;
import java.util.function.BooleanSupplier;

/**
 * The guest's face of the Phase 20.2 grace window. The transport is already retrying the socket every
 * 500 ms underneath; this is what tells the player that, rather than leaving them staring at a frozen
 * partner mirror wondering whether the game has hung.
 *
 * <p>Giving up runs the ordinary session teardown immediately instead of waiting out the window;
 * waiting more buys another five minutes of retrying (Phase 20 live QA, finding F1). The two sides
 * extend independently — a guest whose host already gave up simply finds the socket refused and falls
 * back to the ordinary lobby rejoin, which is the supported path anyway.
 */
public final class CoopReconnectGuestDialog extends CoopReconnectDialogPlugin {

    private final String hostName;

    /**
     * @param hostName         the host's display name; blank falls back to "the host"
     * @param remainingSeconds live countdown from the reconnect coordinator
     * @param onWaitMore       what the "Wait 5 more minutes" option runs
     * @param onGiveUp         what the "Give up" option runs
     */
    public CoopReconnectGuestDialog(String hostName, IntSupplier remainingSeconds,
                                    Runnable onWaitMore, Runnable onGiveUp) {
        this(hostName, remainingSeconds, onWaitMore, onGiveUp, () -> true);
    }

    /** Lifecycle gate supplied by an owner; the original constructor remains always enabled. */
    public CoopReconnectGuestDialog(String hostName, IntSupplier remainingSeconds,
                                   Runnable onWaitMore, Runnable onGiveUp, BooleanSupplier callbackAllowed) {
        super(remainingSeconds, onWaitMore, onGiveUp, callbackAllowed);
        this.hostName = hostName == null || hostName.trim().isEmpty() ? "房主" : hostName.trim();
    }

    @Override
    String headline() {
        return "与" + hostName + "的连接已断开。正在重连；战役会保持暂停，直到"
                + "连接恢复后，联机会从中断的位置继续。";
    }

    @Override
    String countdownText(int seconds) {
        return seconds <= 0
                ? "等待时间已结束，正在结束联机。"
                : "还将重试 " + seconds + " 秒……";
    }

    @Override
    String waitMoreOptionTooltip() {
        return "再重试五分钟。等待期间战役会保持暂停，因此双方进度不会分叉；最长暂停时间为三十分钟，超过上限的操作不会生效。";
    }

    @Override
    String endOptionText() {
        return "放弃重连";
    }

    @Override
    String endOptionTooltip() {
        return "停止重试并立即结束联机。战役仍会保持加载，之后必须重新创建联机才能加入。";
    }
}
