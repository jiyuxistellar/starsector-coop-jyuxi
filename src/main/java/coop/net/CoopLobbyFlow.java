package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.session.CoopJoinPhase;
import coop.session.CoopLobbyState;
import coop.session.CoopPeerSessionRegistry;
import coop.session.CoopSessionState;
import coop.util.CoopLog;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;

/** Owns one lobby's roster/progress, UI, countdown, status traffic and recovery cleanup. */
final class CoopLobbyFlow implements AutoCloseable {
    interface Port {
        CoopNetService network();
        CoopSessionState session();
        boolean gameplayActive();
        boolean peerProvenForOutbound();
        long inboundGeneration();
        String registeredHostPeerId(CoopMessages.Message message);
        boolean hostWaiting();
        boolean reconnectActive();
        long remainingMillis(long now);
        long peerRemainingMillis(String id,long now);
        boolean reconnectDialogRequested();
        boolean desyncDialogRequested();
        boolean snapshotReceived();
        boolean desyncOwnsReason(String reason);
        void postFeed(String kind,long now,String text,java.awt.Color color);
        void outbound(CoopMessages.Message message);
        void updateCreditRoster(List<CoopMessages.LobbyPlayer> players);
        void updateInteractionNames(List<CoopMessages.LobbyPlayer> players);
        void statsAfterRelease(long now);
        void endSessionAdmission();
        boolean retryGuestCopy();
    }
    private final Class<?> logOwner;
    private final Port port;
    private final LongSupplier clockMillis;
    private final java.awt.Color FEED_GOOD_COLOR;
    private final java.awt.Color FEED_WARN_COLOR;
    private static final long LOBBY_STATUS_INTERVAL_MILLIS=1_000L;
    private static final int LOBBY_NO_UI_RELEASE_FRAMES=60;
    private final coop.session.CoopLobbyRoster lobbyRoster=new coop.session.CoopLobbyRoster();
    private final coop.ui.CoopDialogController lobbyDialogs=new coop.ui.CoopDialogController("lobby",this::nowMillis);
    private final coop.ui.CoopDialogController connectingDialogs=new coop.ui.CoopDialogController("connecting",this::nowMillis);
    private coop.ui.CoopLobbyDialog lobbyDialog;
    private coop.ui.CoopConnectingDialog connectingDialog;
    private final CoopLobbyLifecycle lobbyLifecycle=new CoopLobbyLifecycle(LOBBY_NO_UI_RELEASE_FRAMES,new LobbyLifecyclePort());
    private boolean lobbyStartAnyway;
    private String lastLobbyStatusKey;
    private long nextLobbyStatusAtMillis;
    private final coop.session.CoopLobbyPeerProgressRegistry guestLobbyProgress=new coop.session.CoopLobbyPeerProgressRegistry();
    private boolean guestReadyRequested;
    private String reportedRoom,reportedLease;
    private coop.session.CoopJoinPhase lastSentJoinPhase;
    private Boolean lastSentReady;
    private long guestConnectStartedAtMillis;
    private boolean guestTcpConnected;
    private boolean guestTcpWasConnected;
    private boolean guestJoinCancelled;
    private java.util.function.Predicate<String> desyncOwnsFailure=this::desyncOwnsReason;
    private long browserGuestRosterAtNanos;
    private int browserGuestRosterCount=-1;
    private String browserGuestRosterSessionId;
    CoopLobbyFlow(Class<?> logOwner,Port port,LongSupplier clockMillis,java.awt.Color good,java.awt.Color warn) {
        this.logOwner=logOwner;this.port=port;this.clockMillis=clockMillis;
        this.FEED_GOOD_COLOR=good;this.FEED_WARN_COLOR=warn;
    }
    private static final String FEED_LOBBY_JOINED = "lobbyJoined";
    private static final String FEED_LOBBY_LEFT = "lobbyLeft";
    private static final String FEED_LOBBY_READY = "lobbyReady";
    private static final String FEED_LOBBY_UNREADY = "lobbyUnready";
    private static final String FEED_LOBBY_RESET = "lobbyReset";
    private static final String FEED_LOBBY_COUNTDOWN = "lobbyCountdown";
    private static final String FEED_LOBBY_CANCELLED = "lobbyCancelled";
    private static final String FEED_LOBBY_STARTED = "lobbyStarted";
    private static final String FEED_LOBBY_CANCELLED_JOIN = "lobbyCancelledJoin";

    /**
     * Frame entry for the lobby. Runs after the inbound drain and before the pause hold, so a release
     * decided on this frame is applied by this frame's {@code syncHostSharedPause}.
     */
    void tickLobby() {
        lobbyLifecycle.tick(network().role(), clockMillis.getAsLong());
    }


    /** True when there is a campaign UI to put a dialog on. */
    static boolean campaignUiAvailable() {
        try {
            SectorAPI sector = Global.getSector();
            return sector != null && sector.getCampaignUI() != null;
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }


    void resetLobbyState() {
        port.endSessionAdmission();
        browserGuestRosterAtNanos = 0;
        browserGuestRosterCount = -1;
        browserGuestRosterSessionId = null;
        lobbyRoster.clear();
        lobbyLifecycle.reset();
        lobbyStartAnyway = false;
        lastLobbyStatusKey = null;
        nextLobbyStatusAtMillis = 0L;
        guestLobbyProgress.clear();
        reportedRoom=reportedLease=null;
        guestReadyRequested = false;
        lastSentJoinPhase = null;
        lastSentReady = null;
        guestConnectStartedAtMillis = 0L;
        guestTcpConnected = guestTcpWasConnected = false;
        guestJoinCancelled = false;
    }


    void closeLobbyUi() {
        lobbyDialogs.close();
        connectingDialogs.close();
        lobbyDialog = null;
        connectingDialog = null;
    }


    void tickHostLobby(long now) {
        String hostId = session().localPlayerId();
        if (hostId == null) {
            return;
        }
        lobbyRoster.setHost(hostId, session().localName(), now);

        java.util.List<coop.session.CoopPeerSessionRegistry.PeerSnapshot> peers =
                session().peerRegistry().snapshot();
        if (peers.isEmpty()) {
            dropDepartedGuestRows(now);
        } else {
            for (coop.session.CoopPeerSessionRegistry.PeerSnapshot peer : peers) {
                String guestId = peer.playerId();
                boolean primaryPeer = guestId.equals(session().remotePlayerId());
                boolean fresh = lobbyRoster.row(guestId) == null;
                boolean admitted = lobbyRoster.admit(guestId, peer.name(), now);
                if (admitted && fresh) {
                    port.postFeed(FEED_LOBBY_JOINED, now,
                            "联机：" + peer.name() + " 已进入大厅。", FEED_GOOD_COLOR);
                }
                if (!admitted) {
                    // Another player may still be in the pre-snapshot phase. Keep this peer's
                    // READY_STATE pending in the per-peer registry and apply it once its row exists.
                    continue;
                }

                applyDerivedGuestPhase(peer, now);
                if (peer.status() != coop.session.CoopPeerSessionRegistry.Status.CONNECTED
                        || (primaryPeer && port.hostWaiting())) {
                    if (primaryPeer && port.hostWaiting()) {
                        // The v1 reconnect coordinator still owns only the primary link. Do not let
                        // that global timer mark every other player's row as reconnecting.
                        if (lobbyRoster.cancelCountdown()) {
                            CoopLog.info(logOwner, "Coop lobby countdown cancelled: "
                                    + peer.name() + " dropped mid-countdown");
                            port.postFeed(FEED_LOBBY_CANCELLED, now, "联机：" + peer.name()
                                    + " 断开连接，开始倒计时已取消。", FEED_WARN_COLOR);
                        }
                        lobbyStartAnyway = false;
                        lobbyRoster.markReconnecting(guestId, now, port.remainingMillis(now));
                    } else if (peer.status() == coop.session.CoopPeerSessionRegistry.Status.RECONNECTING) {
                        // The primary retains the legacy global coordinator; every secondary peer
                        // reads its own independent remaining deadline.
                        long remaining = port.peerRemainingMillis(guestId, now);
                        lobbyRoster.markReconnecting(guestId, now, remaining);
                    }
                    continue;
                }

                lobbyRoster.markReconnected(guestId, now);
                applyReportedGuestReady(guestId, peer.name(), now);
            }
        }

        // Never while the primary grace window is open: the returning primary cannot be told about
        // a release it is not connected to hear. Secondary peers' lifecycle is not coupled to it.
        if (!port.reconnectActive() && lobbyRoster.countdownElapsed(now)) {
            releaseLobbyNow(now, lobbyStartAnyway);
            return;
        }

        maybeSendLobbyStatus(now, false);
        requestLobbyDialog();
    }


    /**
     * The phase the host can work out on its own (link, handshake, seed lock), merged with whatever
     * the guest reported. A guest on an older build that never sends {@code READY_STATE} still shows
     * real progress up to {@link coop.session.CoopJoinPhase#SEED_LOCKED} this way.
     *
     * <p>Only ever moves forward: a derived floor must never demote a row that has already readied.
     */
    void applyDerivedGuestPhase(
            coop.session.CoopPeerSessionRegistry.PeerSnapshot peer, long now) {
        String guestId = peer.playerId();
        coop.session.CoopJoinPhase derived = coop.session.CoopJoinPhase.LINK_ESTABLISHED;
        if (peer.handshakeValidated()) {
            derived = coop.session.CoopJoinPhase.VERSIONS_MATCHED;
        }
        if (peer.seedLocked()) {
            derived = coop.session.CoopJoinPhase.SEED_LOCKED;
        }
        coop.session.CoopLobbyPeerProgressRegistry.ProgressSnapshot report =
                guestLobbyProgress.find(guestId);
        coop.session.CoopJoinPhase target = coop.session.CoopJoinPhase.max(
                derived, report == null ? null : report.reportedPhase());
        if (target == coop.session.CoopJoinPhase.READY) {
            // READY remains a player action, not a phase floor; snapshot completion is the floor
            // before the ready toggle can be applied below.
            target = coop.session.CoopJoinPhase.SNAPSHOT_APPLIED;
        }
        coop.session.CoopLobbyRoster.Row row = lobbyRoster.row(guestId);
        if (row == null || row.phase().atLeast(target)) {
            return;
        }
        lobbyRoster.setPhase(guestId, target, now);
    }


    /**
     * Applies exactly the latest deferred READY_STATE for one peer. Its revision token means an
     * asynchronous/newer report cannot be consumed by an older deferred application.
     */
    void applyReportedGuestReady(String guestId, String guestName, long now) {
        coop.session.CoopLobbyPeerProgressRegistry.ProgressSnapshot report =
                guestLobbyProgress.find(guestId);
        if (report == null || !report.pending()) {
            return;
        }
        coop.session.CoopLobbyRoster.Row row = lobbyRoster.row(guestId);
        if (row == null || !row.phase().atLeast(coop.session.CoopJoinPhase.SNAPSHOT_APPLIED)) {
            return;
        }
        if (!guestLobbyProgress.markApplied(guestId, report.revision())) {
            return;
        }
        boolean changed = lobbyRoster.setReady(guestId, report.reportedReady(), now);
        String name = guestName == null || guestName.isBlank() ? guestId : guestName;
        if (!report.reportedReady() && lobbyRoster.cancelCountdown()) {
            lobbyStartAnyway = false;
            CoopLog.info(logOwner, "Coop lobby countdown cancelled by " + name);
            port.postFeed(FEED_LOBBY_CANCELLED, now, "联机：" + name + " 取消就绪，开始倒计时已取消。",
                    FEED_WARN_COLOR);
        }
        if (!changed) {
            return;
        }
        if (report.reportedReady()) {
            port.postFeed(FEED_LOBBY_READY, now, "联机：" + name + " 已准备就绪。", FEED_GOOD_COLOR);
        } else {
            port.postFeed(FEED_LOBBY_UNREADY, now, "联机：" + name + " 已取消准备。",
                    FEED_WARN_COLOR);
        }
    }


    /**
     * The guest is gone from the session record. A join that never reached
     * {@link coop.session.CoopJoinPhase#SNAPSHOT_APPLIED} leaves no partial state and no stuck row;
     * anything later has already had its chance at the reconnect grace by the time we get here.
     */
    void dropDepartedGuestRows(long now) {
        for (coop.session.CoopLobbyRoster.Row row : lobbyRoster.rows()) {
            if (row.host()) {
                continue;
            }
            boolean partial = !row.phase().atLeast(coop.session.CoopJoinPhase.SNAPSHOT_APPLIED);
            String name = row.name();
            if (lobbyRoster.dropPartial(row.playerId()) || lobbyRoster.remove(row.playerId())) {
                guestLobbyProgress.remove(row.playerId());
                lobbyRoster.cancelCountdown();
                port.postFeed(FEED_LOBBY_LEFT, now, "联机：" + name
                        + (partial ? " 在握手完成前断开连接。" : " 已离开大厅。"),
                        FEED_WARN_COLOR);
            }
        }
    }


    /**
     * Clears out what a departed partner left in the lobby (Phase 21 live smoke, second finding).
     *
     * <p><b>The bug.</b> The countdown-cancel path keeps the lobby open with the dropped player's row
     * in its reconnecting state, which is right while the wait is running and wrong the moment it
     * stops. Nothing removed that row when the wait ended, and {@link #dropDepartedGuestRows} could
     * not: it only runs while the session record has no guest at all, and a relaunch rejoin fills
     * that slot on the same frame the wait ends. The host lobby then showed three rows - the host,
     * the ghost of the old connection still counting, and the real returning guest - so
     * {@code allReady()} was false and the host was offered "Start anyway" for a partner who was
     * ready.
     *
     * <p>Also drops the phase and ready the departed guest last reported. Those describe a player who
     * is gone; carried into the next round they show the newcomer further along than it is, and a
     * still-pending ready would apply to it the moment its row reached SNAPSHOT_APPLIED.
     *
     * @param keepPlayerId the peer being admitted into a fresh lobby round, or null when the prior
     *                     reconnect session has ended and every old guest row must be removed. This
     *                     cleanup is only for a new/ended session; it must not run when adding a
     *                     subsequent guest to an already active multi-guest room.
     * @return true when anything was dropped
     */
    boolean forgetDepartedGuestLobbyRows(String keepPlayerId, String why) {
        boolean dropped = false;
        for (coop.session.CoopLobbyRoster.Row row : lobbyRoster.rows()) {
            if (row.host() || (keepPlayerId != null && keepPlayerId.equals(row.playerId()))) {
                continue;
            }
            String name = row.name();
            String id = row.playerId();
            if (lobbyRoster.remove(id)) {
                dropped = true;
                guestLobbyProgress.remove(id);
                CoopLog.info(logOwner, "Coop lobby row dropped for " + name
                        + " (playerId=" + id + "): " + why);
            }
        }
        if (!dropped) {
            return false;
        }
        // The countdown belonged to a roster that no longer exists, and so did the override the host
        // may have armed against it.
        lobbyRoster.cancelCountdown();
        lobbyStartAnyway = false;
        return true;
    }


    /** Host: the roster on the wire, in the fixed order the lobby renders it. */
    java.util.List<CoopMessages.LobbyPlayer> lobbyWirePlayers(long now) {
        java.util.List<CoopMessages.LobbyPlayer> players = new java.util.ArrayList<>();
        for (coop.session.CoopLobbyRoster.Row row : lobbyRoster.rows()) {
            // Remaining grace, not elapsed-since-drop: the guest renders the same countdown the
            // host does, off the same coordinator, without either side trusting the other's clock.
            long reconnecting = row.reconnectingUntilMillis() == null
                    ? -1L
                    : Math.max(0L, row.reconnectingUntilMillis() - now);
            players.add(new CoopMessages.LobbyPlayer(row.playerId(), row.name(), row.phase().name(),
                    row.ready(), reconnecting, row.reason()));
        }
        return players;
    }


    /**
     * Host: broadcasts the roster on every change and at least once a second while the lobby is open.
     * The countdown's remaining milliseconds are deliberately left out of the coalescing key - they
     * change every frame, and including them would turn a three-second countdown into a per-frame
     * broadcast for no extra information.
     */
    void maybeSendLobbyStatus(long now, boolean released) {
        if (!port.gameplayActive() || !network().isConnected() || !port.peerProvenForOutbound()
                || session().peerRegistry().snapshot().isEmpty() || session().sessionId() == null) {
            return;
        }
        java.util.List<CoopMessages.LobbyPlayer> players = lobbyWirePlayers(now);
        port.updateCreditRoster(players);
        String resetReason = lobbyRoster.lastResetReason();
        String key = CoopMessages.encodeLobbyPlayers(players) + "|" + lobbyRoster.countdownActive()
                + "|" + released + "|" + resetReason;
        if (!released && key.equals(lastLobbyStatusKey) && now < nextLobbyStatusAtMillis) {
            return;
        }
        lastLobbyStatusKey = key;
        nextLobbyStatusAtMillis = now + LOBBY_STATUS_INTERVAL_MILLIS;
        CoopMessages.Message message = CoopMessages.lobbyStatus(
                session().sessionId(), network().nextSeq(), now, players,
                lobbyRoster.countdownRemainingMillis(now), released, resetReason,
                lobbyRoster.elapsedMillis(now));
        network().send(message);
        port.outbound(message);
        lobbyRoster.clearResetReason();
    }


    /** Host: the countdown ran out, so the session starts. */
    void releaseLobbyNow(long now, boolean startAnyway) {
        long seconds = Math.max(0L, now - lobbyLifecycle.openedAtMillis()) / 1000L;
        lobbyRoster.cancelCountdown();
        session().releaseLobby();
        CoopLog.info(logOwner, "Coop lobby released (start anyway=" + startAnyway
                + ") after " + seconds + " s");
        port.postFeed(FEED_LOBBY_STARTED, now, startAnyway
                        ? "联机：并非所有玩家都已准备就绪，战役已开始。"
                        : "联机：所有玩家已准备就绪，战役已开始。",
                FEED_GOOD_COLOR);
        // Told to the guest before the roster is dropped; the release flag is what closes its lobby.
        maybeSendLobbyStatus(now, true);
        // Phase 21: one stats broadcast right behind the release, so the page is populated from the
        // first minute rather than from the first 30-second boundary after it.
        port.statsAfterRelease(now);
        closeLobbyUi();
        resetLobbyState();
    }


    void requestLobbyDialog() {
        if (!coop.ui.CoopDialogArbiter.mayRequest(coop.ui.CoopDialogArbiter.LOBBY,
                port.reconnectDialogRequested() ? coop.ui.CoopDialogArbiter.RECONNECT : null,
                port.desyncDialogRequested() ? coop.ui.CoopDialogArbiter.DESYNC : null)) {
            // Precedence lives in CoopDialogArbiter: reconnect and desync both outrank the lobby. The
            // host case is the one this exists for — a rejected guest leaves the host in its lobby, so
            // without this the lobby would immediately take the slot back off the desync dialog that
            // is the only thing telling the host why the guest never arrived.
            lobbyDialogs.close();
            lobbyDialog = null;
            return;
        }
        connectingDialogs.close();
        connectingDialog = null;
        if (lobbyDialog == null || !lobbyDialogs.isRequested()) {
            lobbyDialog = new coop.ui.CoopLobbyDialog(this::lobbyView, clockMillis::getAsLong,
                    () -> receiveUiAction(this::onLobbyStartPressed),
                    () -> receiveUiAction(this::onLobbyCancelCountdown),
                    () -> receiveUiAction(this::onLobbyStartAnyway),
                    ready -> receiveUiAction(() -> onLobbyReadyToggled(ready)));
            lobbyDialogs.request(lobbyDialog);
        }
    }

    /** Native UI may deliver an option callback after this pump has been disposed. */
    private void receiveUiAction(Runnable action) {
        if (!lobbyLifecycle.closed()) action.run();
    }

    void onLobbyStartPressed() {
        long now = clockMillis.getAsLong();
        if (!lobbyRoster.allReady() || !lobbyRoster.startCountdown(now)) {
            return;
        }
        lobbyStartAnyway = false;
        CoopLog.info(logOwner, "Coop lobby countdown started by " + session().localName());
        port.postFeed(FEED_LOBBY_COUNTDOWN, now, "联机：将在 "
                + (coop.session.CoopLobbyRoster.COUNTDOWN_MILLIS / 1000L) + " 秒后开始。", FEED_GOOD_COLOR);
    }


    void onLobbyStartAnyway() {
        long now = clockMillis.getAsLong();
        if (!lobbyRoster.startCountdown(now)) {
            return;
        }
        lobbyStartAnyway = true;
        CoopLog.info(logOwner, "Coop lobby countdown started by " + session().localName()
                + " (start anyway)");
        port.postFeed(FEED_LOBBY_COUNTDOWN, now, "联机：并非所有玩家都已准备就绪，倒计时结束后仍将开始。",
                FEED_WARN_COLOR);
    }


    void onLobbyCancelCountdown() {
        long now = clockMillis.getAsLong();
        if (network().role() == CoopConnectionRole.GUEST) {
            // The guest cancels by taking its ready back; the host treats that as both.
            guestReadyRequested = false;
            lobbyRoster.cancelCountdown();
            // A "start anyway" countdown runs over a guest that is already not ready, so taking a
            // ready back changes nothing maybeSendReadyState would notice and the press reached the
            // host as silence: the local mirror flipped for one status interval and the next
            // LOBBY_STATUS put the countdown straight back. Clearing the change-detection state is
            // what turns the press into a READY_STATE the host's cancel path actually runs on.
            lastSentJoinPhase = null;
            lastSentReady = null;
            return;
        }
        if (!lobbyRoster.cancelCountdown()) {
            return;
        }
        lobbyStartAnyway = false;
        CoopLog.info(logOwner, "Coop lobby countdown cancelled by " + session().localName());
        port.postFeed(FEED_LOBBY_CANCELLED, now, "联机：开始倒计时已取消。", FEED_WARN_COLOR);
    }


    void onLobbyReadyToggled(Boolean ready) {
        guestReadyRequested = Boolean.TRUE.equals(ready);
        if (!guestReadyRequested) {
            lobbyRoster.cancelCountdown();
        }
    }


    void tickGuestLobby(long now) {
        boolean connected = network().isConnected();
        if (guestConnectStartedAtMillis == 0L) guestConnectStartedAtMillis = now;
        guestTcpConnected = connected;
        guestTcpWasConnected |= connected;
        if (!connected) {
            lastSentJoinPhase = null;
            lastSentReady = null;
            var failure = guestJoinFailure(now);
            if (failure != null && !guestJoinCancelled) {
                requestConnectingDialog(failure);
            } else {
                closeLobbyUi();
            }
            return;
        }
        // SESSION_RESUME can be rejected after a READY is already in flight.
        // Never let a cached flag suppress the first report for a new authority.
        if(session().handshakeValidated() && session().sessionId()!=null) {
            String current=session().sessionId(),lease=session().peerSessionId();
            if(!Objects.equals(current,reportedRoom)||!Objects.equals(lease,reportedLease)){
                if(reportedRoom!=null && !reportedRoom.equals(current)){
                    guestReadyRequested=false;
                    lobbyRoster.cancelCountdown();
                }
                lastSentJoinPhase=null;lastSentReady=null;
                reportedRoom=current;reportedLease=lease;
            }
        }
        coop.session.CoopJoinPhase phase = guestJoinPhase();
        maybeSendReadyState(now, phase);

        if (guestJoinCancelled) {
            closeLobbyUi();
            return;
        }
        coop.ui.CoopConnectingDialog.Failure failure = guestJoinFailure(now);
        if (failure == null && phase != null
                && phase.atLeast(coop.session.CoopJoinPhase.SNAPSHOT_APPLIED)) {
            requestLobbyDialog();
            return;
        }
        requestConnectingDialog(failure);
    }


    /**
     * How far this guest has got. {@code SNAPSHOT_APPLIED} is "the host's world clock has arrived":
     * see {@link coop.session.CoopJoinPhase} for why that message and not {@code BASE_SET}.
     */
    coop.session.CoopJoinPhase guestJoinPhase() {
        if (session().connectionState() != CoopLobbyState.GUEST_CONNECTED) {
            return null;
        }
        coop.session.CoopJoinPhase phase = coop.session.CoopJoinPhase.LINK_ESTABLISHED;
        if (session().handshakeValidated()) {
            phase = coop.session.CoopJoinPhase.VERSIONS_MATCHED;
        }
        if (session().seedLong() != null) {
            phase = coop.session.CoopJoinPhase.SEED_LOCKED;
        }
        if (session().handshakeValidated() && session().seedLong()!=null && port.snapshotReceived()) {
            phase = coop.session.CoopJoinPhase.SNAPSHOT_APPLIED;
        }
        if (guestReadyRequested && phase == coop.session.CoopJoinPhase.SNAPSHOT_APPLIED) {
            phase = coop.session.CoopJoinPhase.READY;
        }
        return phase;
    }


    /** Guest: one {@code READY_STATE} per phase/ready change, and one on every reconnect. */
    void maybeSendReadyState(long now, coop.session.CoopJoinPhase phase) {
        if (phase == null || session().sessionId() == null) {
            return;
        }
        boolean ready = phase == coop.session.CoopJoinPhase.READY;
        if (phase == lastSentJoinPhase && lastSentReady != null && lastSentReady == ready) {
            return;
        }
        lastSentJoinPhase = phase;
        lastSentReady = ready;
        CoopMessages.Message message = CoopMessages.readyState(
                session().sessionId(), network().nextSeq(), now, phase.name(), ready);
        network().send(message);
        port.outbound(message);
    }


    /** The named cause of a failed join, or null while it is still running. */
    coop.ui.CoopConnectingDialog.Failure guestJoinFailure(long now) {
        String handshakeReason = session().handshakeRejectReason();
        if (handshakeReason != null) {
            return desyncOwnsFailure.test(handshakeReason)
                    ? null
                    : coop.ui.CoopConnectingDialog.Failure.VERSION_MISMATCH;
        }
        String rejectReason = session().rejectReason();
        if (rejectReason != null) {
            if (session().rejectTerminal() && CoopSessionState.HOST_ID_CONFLICT.equals(rejectReason)) {
                return coop.ui.CoopConnectingDialog.Failure.COPIED_HOST_ID;
            }
            return desyncOwnsFailure.test(rejectReason)
                    ? null
                    : coop.ui.CoopConnectingDialog.Failure.HOST_REFUSED;
        }
        if (session().connectionState() != CoopLobbyState.GUEST_CONNECTED
                && guestConnectStartedAtMillis > 0L
                && now - guestConnectStartedAtMillis >= coop.ui.CoopConnectingDialog.CONNECT_TIMEOUT_MILLIS) {
            if (guestTcpConnected) return coop.ui.CoopConnectingDialog.Failure.TIMED_OUT;
            return guestTcpWasConnected ? coop.ui.CoopConnectingDialog.Failure.LINK_INTERRUPTED
                    : coop.ui.CoopConnectingDialog.Failure.TARGET_UNREACHABLE;
        }
        return null;
    }


    void requestConnectingDialog(coop.ui.CoopConnectingDialog.Failure failure) {
        // The lobby is not consulted here: the caller has already decided which of the two belongs on
        // screen (they are mutually exclusive join states), so this side of the precedence is only
        // about the reconnect dialog, which outranks both.
        boolean blocked = port.reconnectActive() || !coop.ui.CoopDialogArbiter.mayRequest(
                coop.ui.CoopDialogArbiter.CONNECTING,
                port.reconnectDialogRequested() ? coop.ui.CoopDialogArbiter.RECONNECT : null,
                port.desyncDialogRequested() ? coop.ui.CoopDialogArbiter.DESYNC : null);
        if (blocked) {
            connectingDialogs.close();
            connectingDialog = null;
            return;
        }
        lobbyDialogs.close();
        lobbyDialog = null;
        if (connectingDialog == null || !connectingDialogs.isRequested()) {
            connectingDialog = new coop.ui.CoopConnectingDialog(
                    this::connectingView, clockMillis::getAsLong,
                    () -> receiveUiAction(this::onConnectingCancelled),
                    () -> !lobbyLifecycle.closed() && port.retryGuestCopy());
            connectingDialogs.request(connectingDialog);
        }
    }


    coop.ui.CoopConnectingDialog.View connectingView() {
        long now = clockMillis.getAsLong();
        coop.ui.CoopConnectingDialog.Failure failure = guestJoinFailure(now);
        String detail = "";
        if (failure == coop.ui.CoopConnectingDialog.Failure.VERSION_MISMATCH) {
            detail = String.valueOf(session().handshakeRejectReason());
        } else if (failure == coop.ui.CoopConnectingDialog.Failure.HOST_REFUSED) {
            detail = String.valueOf(session().rejectReason());
        } else if (failure != null && failure.showsTarget()) {
            var target = network().guestTarget();
            if (target != null) detail = "当前连接目标 " + target.display();
        }
        long elapsed = guestConnectStartedAtMillis == 0L ? 0L : Math.max(0L, now - guestConnectStartedAtMillis);
        // Only a terminal reject (the wrong lobby password) stops the connect loop; everything else
        // is back off five seconds and dial again, and the remedy line has to say so.
        boolean retrying = !session().rejectTerminal();
        return new coop.ui.CoopConnectingDialog.View(guestJoinPhase(), elapsed, failure, detail, retrying);
    }


    /**
     * Guest: Cancel on the connecting dialog. Stops the retry loop and leaves the guest sitting on a
     * paused campaign; the host sees the ordinary disconnect it would have seen anyway, and nothing
     * about the cancel reaches further than that.
     */
    void onConnectingCancelled() {
        guestJoinCancelled = true;
        long now = clockMillis.getAsLong();
        try {
            network().stopReconnecting("join cancelled by the player");
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logOwner, "Coop could not stop the connect loop after a cancel", ex);
        }
        CoopLog.info(logOwner, "Coop join cancelled by the player");
        port.postFeed(FEED_LOBBY_CANCELLED_JOIN, now,
                "联机：已取消加入。你的战役仍保持暂停。", FEED_WARN_COLOR);
    }


    coop.ui.CoopLobbyView lobbyView() {
        long now = clockMillis.getAsLong();
        String localId = session().localPlayerId();
        java.util.List<coop.ui.CoopLobbyView.Row> rows = new java.util.ArrayList<>();
        for (coop.session.CoopLobbyRoster.Row row : lobbyRoster.rows()) {
            rows.add(new coop.ui.CoopLobbyView.Row(row.name(), lobbyRoster.stateWord(row, now),
                    row.playerId().equals(localId)));
        }
        coop.session.CoopJoinPhase phase = guestJoinPhase();
        boolean canReady = network().role() == CoopConnectionRole.GUEST
                && phase != null && phase.atLeast(coop.session.CoopJoinPhase.SNAPSHOT_APPLIED);
        // Quantised to whole seconds because the dialog's "did anything change?" guard is
        // record equality: a raw millisecond counter differs on every frame, which turned the guard
        // off entirely and rebuilt the option panel underneath the host's own confirm press.
        long elapsedSeconds = (lobbyRoster.elapsedMillis(now) / 1000L) * 1000L;
        return new coop.ui.CoopLobbyView(network().role(), rows, lobbyVerdictLines(),
                lobbyRoster.countdownRemainingMillis(now), elapsedSeconds,
                lobbyRoster.afkHint(now), lobbyRoster.allReady(), lobbyRoster.startLabel(),
                guestReadyRequested, canReady, session().lobbyReleased());
    }


    /** The Phase 20 connection-doctor verdict as dialog text rather than log lines. */
    java.util.List<String> lobbyVerdictLines() {
        java.util.List<String> lines = new java.util.ArrayList<>();
        coop.ui.CoopSessionIntelModel model = coop.ui.CoopSessionIntelFeed.currentModel();
        coop.ui.CoopSessionIntelModel.Reachability reach = model.reachability();
        if (reach != null && !reach.tierText().isEmpty()) {
            lines.add("连接方式：" + reach.tierText());
        }
        if (reach != null && !reach.externalEndpoint().isEmpty()) {
            lines.add("连接端点：" + reach.externalEndpoint());
        }
        coop.ui.CoopSessionIntelModel.LinkSample link = model.localLink();
        if (link != null) {
            lines.add("链路：" + coop.ui.CoopSessionIntelModel.formatRtt(link.rttMillis())
                    + " · " + coop.ui.CoopSessionIntelModel.describeTransport(link.transport()));
        }
        return lines;
    }


    /** Host: the guest's own view of its progress and its ready toggle. */
    void handleReadyState(CoopMessages.Message message) {
        if (network().role() != CoopConnectionRole.HOST || !port.gameplayActive()) {
            return;
        }
        String guestId = port.registeredHostPeerId(message);
        if (guestId == null) {
            CoopLog.warn(logOwner, "Coop ignoring READY_STATE from an unregistered peer senderId="
                    + message.senderId());
            return;
        }
        coop.session.CoopPeerSessionRegistry.PeerSnapshot peer =
                session().peerRegistry().find(guestId).orElse(null);
        if (peer == null || !peer.handshakeValidated() || peer.sessionId() == null
                || !peer.sessionId().equals(session().sessionId())) {
            CoopLog.warn(logOwner, "Coop ignoring READY_STATE before this peer's accepted handshake"
                    + " playerId=" + guestId);
            return;
        }
        CoopMessages.ReadyState state = CoopMessages.parseReadyState(message);
        coop.session.CoopJoinPhase phase = coop.session.CoopJoinPhase.parse(
                state.phase(), coop.session.CoopJoinPhase.LINK_ESTABLISHED);
        coop.session.CoopLobbyPeerProgressRegistry.ProgressSnapshot report =
                guestLobbyProgress.report(guestId, phase, state.ready());
        CoopLog.info(logOwner, "Coop lobby ready-state player=" + guestId
                + " ready=" + state.ready() + " phase=" + phase
                + " reportRevision=" + report.revision());
        if (session().lobbyReleased() && peer.seedLocked() && state.ready()
                && phase == CoopJoinPhase.READY && session().sessionId().equals(message.sessionId())) {
            sendRunningLobbyTo(guestId);
        }
    }

    /** A newly loaded guest has its own lobby. The host's initial countdown may have ended long ago. */
    private void sendRunningLobbyTo(String guestId) {
        long generation = port.inboundGeneration();
        if (!network().isPeerConnectionProven(generation, guestId)) return;
        long now = clockMillis.getAsLong();
        var players = new ArrayList<CoopMessages.LobbyPlayer>();
        players.add(new CoopMessages.LobbyPlayer(session().localPlayerId(), session().localName(),
                CoopJoinPhase.READY.name(), true, -1L, ""));
        for (var peer : session().peerRegistry().snapshot()) {
            if (peer.status() != CoopPeerSessionRegistry.Status.CONNECTED || !peer.seedLocked()
                    || !session().sessionId().equals(peer.sessionId())) continue;
            var progress = guestLobbyProgress.find(peer.playerId());
            boolean ready = progress != null && progress.reportedReady()
                    && progress.reportedPhase() == CoopJoinPhase.READY;
            var phase = ready ? CoopJoinPhase.READY : CoopJoinPhase.SEED_LOCKED;
            players.add(new CoopMessages.LobbyPlayer(peer.playerId(), peer.name(), phase.name(), ready, -1L, ""));
        }
        var status = CoopMessages.lobbyStatus(session().sessionId(), network().nextSeq(), now,
                players, -1L, true, "", 0L);
        if (network().sendToConnection(generation, guestId, status)) {
            port.outbound(status);
            port.updateCreditRoster(players);
            CoopLog.info(logOwner, "Coop running campaign released to ready player=" + guestId);
        }
    }


    /** Guest: the host's authoritative roster. Full replacement; the host owns this list. */
    void handleLobbyStatus(CoopMessages.Message message) {
        if (network().role() != CoopConnectionRole.GUEST || !port.gameplayActive()) {
            return;
        }
        CoopMessages.LobbyStatus status = CoopMessages.parseLobbyStatus(message);
        if (coop.presence.CoopBrowserStatusFile.enabled()) {
            int connected = 0;
            boolean knownPhases = true;
            for (var player : status.players()) {
                var phase = coop.session.CoopJoinPhase.parse(player.phase(),null);
                if (phase == null) knownPhases = false;
                if (player.reconnectingMillis() < 0L && phase != null
                        && phase.atLeast(coop.session.CoopJoinPhase.SEED_LOCKED)) connected++;
            }
            browserGuestRosterCount = knownPhases && connected >= 1 && connected <= 4 ? connected : -1;
            browserGuestRosterAtNanos = System.nanoTime();
            browserGuestRosterSessionId = session().sessionId();
        }
        port.updateCreditRoster(status.players());
        // The lobby UI is cleared when released. Keep these authenticated display names for
        // campaign notices without registering other guests as direct transport peers.
        port.updateInteractionNames(status.players());
        long now = clockMillis.getAsLong();
        java.util.List<coop.session.CoopLobbyRoster.Row> rows = new java.util.ArrayList<>();
        boolean first = true;
        for (CoopMessages.LobbyPlayer player : status.players()) {
            rows.add(coop.session.CoopLobbyRoster.mirroredRow(player.playerId(), player.name(), first,
                    coop.session.CoopJoinPhase.parse(player.phase(),
                            coop.session.CoopJoinPhase.LINK_ESTABLISHED),
                    player.ready(),
                    player.reconnectingMillis() < 0L ? null : now + player.reconnectingMillis(),
                    player.reason(), now));
            first = false;
        }
        lobbyRoster.replaceAll(rows, now);
        lobbyRoster.applyElapsed(status.elapsedMillis(), now);
        lobbyRoster.applyCountdownRemaining(status.countdownRemainingMillis(), now);
        if (!status.resetReason().isEmpty()) {
            guestReadyRequested = false;
            port.postFeed(FEED_LOBBY_RESET, now, "联机：就绪状态已重置。原因：" + displayReadyResetReason(status.resetReason()) + "。",
                    FEED_WARN_COLOR);
        }
        if (status.released()) {
            if (session().releaseLobby()) {
                long seconds = Math.max(0L, now - lobbyLifecycle.openedAtMillis()) / 1000L;
                // No start-anyway flag: LOBBY_STATUS does not carry one, and printing a constant
                // false was a wrong answer dressed as a real reading. Only the host knows.
                CoopLog.info(logOwner, "Coop lobby released after " + seconds + " s");
                port.postFeed(FEED_LOBBY_STARTED, now, "联机：战役已开始。", FEED_GOOD_COLOR);
            }
            closeLobbyUi();
            resetLobbyState();
        }
    }

    private final class LobbyLifecyclePort implements CoopLobbyLifecycle.Port {
        public boolean released() { return session().lobbyReleased(); }
        public boolean hasRoster() { return lobbyRoster.size() > 0; }
        public boolean gameplayActive() { return port.gameplayActive(); }
        public boolean campaignUiAvailable() { return CoopLobbyFlow.campaignUiAvailable(); }
        public boolean releaseWithoutUi() { return session().releaseLobby(); }
        public void closeUi() { closeLobbyUi(); }
        public void resetState() { resetLobbyState(); }
        public void opened(CoopConnectionRole role, long now) {
            lobbyRoster.open(now);
            CoopLog.info(logOwner, "Coop lobby opened as " + role);
        }
        public void releasedWithoutUi(int frames) {
            CoopLog.warn(logOwner, "Coop lobby released without opening: no campaign UI"
                    + " to show it on for " + frames + " consecutive frames");
        }
        public void hostTick(long now) { tickHostLobby(now); }
        public void guestTick(long now) { tickGuestLobby(now); }
        public void tickDialogs() { lobbyDialogs.tick(); connectingDialogs.tick(); }
    }


    private CoopNetService network() { return port.network(); }
    private CoopSessionState session() { return port.session(); }
    private long nowMillis() { return clockMillis.getAsLong(); }
    private boolean desyncOwnsReason(String reason) { return port.desyncOwnsReason(reason); }
    coop.session.CoopLobbyRoster rosterForTest() { return lobbyRoster; }
    coop.ui.CoopDialogController lobbyDialogController() { return lobbyDialogs; }
    coop.ui.CoopDialogController connectingDialogController() { return connectingDialogs; }
    coop.session.CoopLobbyRoster.Row row(String id) { return lobbyRoster.row(id); }
    coop.session.CoopJoinPhase reportedPhase(String id) { return guestLobbyProgress.reportedPhase(id); }
    void removeReportedProgress(String id) { guestLobbyProgress.remove(id); }
    void removeRejectedPeer(String id) { guestLobbyProgress.remove(id); lobbyRoster.remove(id); }
    void markReconnecting(String id,long now,long remaining) { lobbyRoster.markReconnecting(id,now,remaining); }
    static String displayReadyResetReason(String reason) {
        if ("a participant's reconnect grace expired".equals(reason)) return "有玩家超过了重连等待时间";
        String departure = " left; remaining players must ready up again";
        if (reason != null && reason.endsWith(departure))
            return reason.substring(0, reason.length() - departure.length()) + " 已离开，请其余玩家重新准备";
        return reason;
    }
    boolean expirePeer(String id,long now) {
        boolean changed=lobbyRoster.remove(id);
        if(changed&&!session().lobbyReleased())lobbyRoster.resetReady("a participant's reconnect grace expired",now);
        return changed;
    }
    boolean removeDepartedPeer(String peerId,String displayName,long now) {
        boolean rosterChanged=lobbyRoster.remove(peerId);
        if(rosterChanged&&!session().lobbyReleased()) {
            List<String> readiesRevoked=lobbyRoster.resetReady(displayName+" left; remaining players must ready up again",now);
            if(!readiesRevoked.isEmpty())CoopLog.info(logOwner,"Coop cancelled lobby readiness after "+peerId
                    +" left; readiness cleared for "+readiesRevoked);
        }
        return rosterChanged;
    }
    /** Preserve the original close/clear interleave while a higher-priority desync takes over. */
    void yieldToDesync() {
        lobbyDialogs.close();lobbyDialog=null;
        connectingDialogs.close();connectingDialog=null;
    }
    int observedGuestPlayers(long now) {
        if(browserGuestRosterAtNanos!=0 && now-browserGuestRosterAtNanos>=0
                && now-browserGuestRosterAtNanos<=5_000_000_000L
                && Objects.equals(browserGuestRosterSessionId,session().sessionId()))return browserGuestRosterCount;
        return -1;
    }
    @Override public void close() { lobbyLifecycle.close(); }
}
