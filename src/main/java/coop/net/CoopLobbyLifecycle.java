package coop.net;

/** One lobby's lifecycle and UI safety valve; host/guest protocol details remain injected actions. */
final class CoopLobbyLifecycle implements AutoCloseable {
    interface Port {
        boolean released();
        boolean hasRoster();
        boolean gameplayActive();
        boolean campaignUiAvailable();
        boolean releaseWithoutUi();
        void closeUi();
        void resetState();
        void opened(CoopConnectionRole role, long now);
        void releasedWithoutUi(int consecutiveFrames);
        void hostTick(long now);
        void guestTick(long now);
        void tickDialogs();
    }
    private final int noUiReleaseFrames;
    private final Port port;
    private long openedAtMillis;
    private boolean opened;
    private int noUiFrames;
    // The original warning was per pump, including across lobby resets.
    private boolean noUiReleaseLogged;
    private boolean closed;

    CoopLobbyLifecycle(int noUiReleaseFrames, Port port) {
        this.noUiReleaseFrames = noUiReleaseFrames;
        this.port = port;
    }

    void tick(CoopConnectionRole role, long now) {
        if (closed) return;
        if (role == CoopConnectionRole.NONE) { port.closeUi(); port.resetState(); return; }
        if (port.released()) {
            if (opened || port.hasRoster()) { port.closeUi(); port.resetState(); }
            return;
        }
        if (!opened) { opened = true; openedAtMillis = now; port.opened(role, now); }
        if (port.gameplayActive() && !port.campaignUiAvailable()) {
            noUiFrames++;
            if (noUiFrames >= noUiReleaseFrames && port.releaseWithoutUi() && !noUiReleaseLogged) {
                noUiReleaseLogged = true;
                port.releasedWithoutUi(noUiFrames);
            }
            port.closeUi();
            return;
        }
        noUiFrames = 0;
        if (role == CoopConnectionRole.HOST) port.hostTick(now); else port.guestTick(now);
        port.tickDialogs();
    }

    long openedAtMillis() { return openedAtMillis; }
    boolean closed() { return closed; }
    void reset() { opened = false; noUiFrames = 0; }
    @Override public void close() { if (closed) return; closed = true; reset(); port.closeUi(); }
}
