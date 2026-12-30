package coop.net;

import coop.combat.CoopBattleBridge;
import coop.session.CoopSessionState;
import coop.session.CoopPlayerInfo;
import coop.session.CoopLobbyState;
import coop.session.CoopPeerReconnectGraceRegistry;
import coop.time.CoopSharedPauseCoordinator;
import coop.time.CoopClockReconciler;
import coop.ui.CoopDialogController;
import coop.ui.CoopDesyncReason;
import coop.ui.CoopSessionIntelFeed;
import coop.util.CoopLog;
import java.awt.Color;
import java.util.Objects;
import java.util.function.LongSupplier;

/** One primary link's recovery protocol, held traffic and reconnect UI lifecycle.
 * Transport/session collaborators are live capabilities, never eager context snapshots.
 * Cross-domain ports perform native clock, replication and join-owner operations at the
 * original call sites; no concrete coordinator is referenced by this module.
 */
final class CoopPrimaryRecoveryFlow implements AutoCloseable,CoopReconnectCoordinator.Listener {
    record Services(CoopNetService transport, CoopSessionState session, LongSupplier clock,
                    CoopPeerReconnectGraceRegistry peers, Runnable clearReliableReceipts,
                    CoopSharedPauseCoordinator pause, CoopLinkQuality quality,
                    CoopClockReconciler clockReconciler, CoopBattleBridge battle,
                    CoopSessionIntelFeed intel, CoopDialogController desyncDialogs) { }
    record Colors(Color warning, Color bad, Color good) { }
    interface Port {
        boolean gameplaySessionActive();
        boolean guestPassedSeedLock();
        String remoteDisplayName();
        void drainTerminalRejectsBeforeDrop();
        void resetJoinRoundAfterDrop();
        void resetOutgoingJoinRound();
        void resetConnectionMeasurements();
        void resetInteractionState();
        void clearAdmittedLobbyConnections();
        void clearGuestSeedAck();
        void clearLatestTimeSnapshot();
        void processPeerDisconnectEvents(long now);
        long dispatchGeneration();
        boolean checkResumePassword(CoopMessages.Message message);
        void warnIfResumePasswordEmpty();
        String resumePasswordProof(String nonce);
        void replyToInboundConnection(CoopMessages.Message request, CoopMessages.Message response);
        void log(String direction, CoopMessages.Message message);
        String desyncCorrelationId();
        void noteDesyncMarkerOnly(String reason, CoopDesyncReason.Source source, String correlation);
        void noteDesync(String reason, CoopDesyncReason.Source source, String correlation);
        void postFeed(String kind, long now, String text, Color color);
        void closeLobbyUi();
        void claimOwnedPauseForReconnect();
        void holdGuestClockForReconnect();
        void resetRosterStreamsForResume();
        void clearGuestTimeSnapshots();
        void forceFullRebroadcast(String returningPlayer);
        boolean forgetDepartedGuestLobbyRows(String keepPlayerId, String reason);
        void prependDeferred(CoopMessages.Message message, long generation);
    }
    private final CoopNetService service;
    private final CoopSessionState sessionState;
    private final LongSupplier clockMillis;
    private final CoopPeerReconnectGraceRegistry peerGrace;
    private final Runnable clearReliableReceipts;
    private final CoopSharedPauseCoordinator pauseCoordinator;
    private final CoopLinkQuality linkQuality;
    private final CoopClockReconciler clockReconciler;
    private final CoopBattleBridge battleBridge;
    private final CoopSessionIntelFeed intelFeed;
    private final CoopDialogController desyncDialogs;
    private final Class<?> logOwner;
    private final Port port;
    private final Color FEED_WARN_COLOR, FEED_BAD_COLOR, FEED_GOOD_COLOR;
    private static final String FEED_RECONNECT_WAIT="reconnectWait", FEED_RECONNECT_RESUMED="reconnectResumed",
            FEED_RECONNECT_ENDED="reconnectEnded", FEED_RECONNECT_EXTENDED="reconnectExtended",
            FEED_RECONNECT_RELAUNCHED="reconnectRelaunched", FEED_RELIABLE_LOST="reliableLost",
            FEED_LOBBY_LEFT="lobbyLeft";
    static final int MAX_GRACE_BUFFERED_INBOUND = 256;
    private static final long NO_CONNECTION_GENERATION=Long.MIN_VALUE;
    private final CoopReconnectCoordinator reconnect;
    private final CoopDialogController reconnectDialogs;
    private boolean channelWasConnected;
    private boolean peerDroppedAfterLiveSession;
    private boolean partnerLeftDeliberately;
    private long lastConnectionGeneration;
    private boolean connectionGenerationInitialized;
    private long replacedConnectionGeneration=NO_CONNECTION_GENERATION;
    private long preDropConnectionGeneration=NO_CONNECTION_GENERATION;
    private String trackedPrimaryPlayerId;
    private long preDropMessagesApplied, preDropMessagesDiscarded;
    private boolean graceTrafficDropWarned;
    private final java.util.ArrayDeque<Held> graceBufferedInbound=new java.util.ArrayDeque<>();
    private long graceBufferedReleased,graceBufferedDiscarded;
    private boolean closed;
    private record Held(CoopMessages.Message message,long connectionGeneration) { }
    private record ResumeReceipt(String session,String player,long generation,String original,String activeLease,
                         String next,String ticket,String receiptId,long deadline,boolean independent) {
        boolean matches(String sid,long gen,String lease) {
            return session.equals(sid) && generation==gen && original.equals(lease);
        }
    }
    private record Installed(String session,String host,String player,long generation,
                             String original,String next,String ticket,String receiptId) {}
    private Installed installed;
    private final java.util.Map<String,ResumeReceipt> staged=new java.util.HashMap<>();
    private final java.util.Map<String,ResumeReceipt> completed=new java.util.HashMap<>();

    boolean pendingConfirmation() {
        if (reconnect.guestReconnecting()) return true;
        String sid=sessionState.sessionId();
        long now=clockMillis.getAsLong();
        return staged.values().stream().anyMatch(g->g.session.equals(sid) && now<g.deadline
                && sessionState.peerRegistry().find(g.player).filter(p->g.activeLease.equals(p.peerSessionId())).isPresent()
                && (g.independent?peerGrace.active(g.player,now):reconnect.hostWaiting()));
    }

    private void clearGrants(){staged.clear();completed.clear();installed=null;}

    CoopPrimaryRecoveryFlow(long graceMillis,Services services,Port port,Class<?> logOwner,Colors colors) {
        this.service=services.transport();this.sessionState=services.session();this.clockMillis=services.clock();
        this.peerGrace=services.peers();this.clearReliableReceipts=services.clearReliableReceipts();this.pauseCoordinator=services.pause();
        this.linkQuality=services.quality();this.clockReconciler=services.clockReconciler();this.battleBridge=services.battle();
        this.intelFeed=services.intel();this.desyncDialogs=services.desyncDialogs();this.port=port;this.logOwner=logOwner;
        FEED_WARN_COLOR=colors.warning();FEED_BAD_COLOR=colors.bad();FEED_GOOD_COLOR=colors.good();
        reconnectDialogs=new CoopDialogController("reconnect",clockMillis);
        reconnect=new CoopReconnectCoordinator(graceMillis,this);
    }
    CoopReconnectCoordinator coordinator(){return reconnect;}
    CoopDialogController dialogs(){return reconnectDialogs;}
    boolean peerDroppedAfterLiveSession(){return peerDroppedAfterLiveSession;}
    long preDropMessagesApplied(){return preDropMessagesApplied;}
    long preDropMessagesDiscarded(){return preDropMessagesDiscarded;}
    long graceBufferedReleased(){return graceBufferedReleased;}
    long graceBufferedDiscarded(){return graceBufferedDiscarded;}
    int graceBufferedPending(){return graceBufferedInbound.size();}
    void discardUnprovenAfterDrain(){if(!graceBufferedInbound.isEmpty()&&!reconnect.active())discardGraceBufferedInbound("the reconnect window closed without a resume");}
    void noteDeliberateLeave(){partnerLeftDeliberately=true;}
    void clearDroppedFlag(){peerDroppedAfterLiveSession=false;}
    void endWaitFromUi(){if(!closed)reconnect.end(CoopReconnectCoordinator.REASON_ENDED_BY_PLAYER);}
    @Override public void close(){closed=true;clearGrants();}
    void detectPeerDisconnect() {
        if (sessionState.independentGuestRecovery() && !reconnect.active()) {
            // Every proved host connection now emits its own stamped drop edge, including seat one.
            // Neither the aggregate connected bit nor a replacement of the first seat ends the room.
            preDropConnectionGeneration = NO_CONNECTION_GENERATION;
            channelWasConnected = false;
            return;
        }
        boolean connected = service.isConnected();
        if (service.role() == CoopConnectionRole.HOST && service.peerCapacity() > 1
                && sessionState.remotePlayerId() != null) {
            connected = service.isPeerConnected(sessionState.remotePlayerId());
        }
        // Unconditionally, every frame: the generation has to be tracked even across frames where
        // there is no link, or the first attach after a quiet stretch reads as a replacement.
        boolean replaced = consumeConnectionReplaced();
        if (channelWasConnected && (!connected || replaced)
                && service.role() != CoopConnectionRole.NONE) {
            handlePrimaryDrop(connected,replaced);
        }
        if (connected && !channelWasConnected) {
            noteChannelConnected();
        }
        channelWasConnected = connected;
        if (!connected) {
            // Each new socket owes a fresh resume request; while there is no socket, none is pending.
            reconnect.noteChannelDown();
        }
    }

    private void handlePrimaryDrop(boolean connected,boolean replaced){
        if (replaced && connected) {
            CoopLog.warn(logOwner, "Coop TCP link was replaced without a visible"
                    + " disconnect (connection generation " + lastConnectionGeneration
                    + "); treating it as a drop edge");
        }
        // net-fix-5: name the connection that just died, BEFORE anything drains the queue. That
        // generation is the only thing that distinguishes the departing partner's last campaign
        // deltas from the opening frames of whatever socket took the slot - which on the
        // half-open replacement path is a peer that has authenticated nothing, and whose frames
        // land in the same drain as the dead connection's tail.
        //
        // A drop that happens while a grace window is ALREADY open names nothing: the socket that
        // just died never resumed the session (a resume closes the window), so it was never the
        // proven one and its tail earns no exemption. Red-team B1 already treats that case as
        // hygiene only.
        preDropConnectionGeneration = reconnect.active()
                ? NO_CONNECTION_GENERATION
                : (replaced ? replacedConnectionGeneration : lastConnectionGeneration);
        // The peer's reason before the drop's consequences; see drainTerminalRejectsBeforeDrop.
        // A reject dispatched here has already ended the session by the time the flags below are
        // read, which is exactly what makes them read it as a refused join rather than a blip.
        port.drainTerminalRejectsBeforeDrop();
        // Read BEFORE anything rewinds: once the lobby is back at HOST_WAITING/GUEST_CONNECTING
        // nothing distinguishes "never had a partner" from "lost the one we had". The HUD
        // needs that distinction to say "guest disconnected, holding" rather than "waiting for
        // guest". Assignment, not OR: a drop during handshake really is not a lost session.
        //
        // Phase 21 live smoke: "mid-session" has to mean the GUEST reached a session, not that
        // this host recorded its own seed when it sent the request. port.gameplaySessionActive()
        // goes true on the host at SEED_LOCK_REQUEST time, several round trips before the guest
        // has accepted anything - so a guest that rejected the seed, or vanished during the
        // handshake, used to buy a 60 s grace, a reconnect dialog and then a COOP-SESSION expiry
        // dialog for a session that never existed. SEED_LOCKED is the threshold: below it there
        // is nothing a resume could restore.
        boolean guestReachedSeedLock = service.role() != CoopConnectionRole.HOST
                || port.guestPassedSeedLock();
        peerDroppedAfterLiveSession = port.gameplaySessionActive() && guestReachedSeedLock;
        boolean droppedDuringJoin = port.gameplaySessionActive() && !guestReachedSeedLock;
        // Read before the teardown takes the name away.
        String departingName = port.remoteDisplayName();
        // The session id died with the connection: keep accepting datagrams stamped with its token
        // and a reconnecting peer's stale in-flight traffic would apply to the next session. It
        // stays cleared for the whole grace window and is re-set only on an accepted resume.
        if (peerDroppedAfterLiveSession || reconnect.active()) service.suspendForResume();
        else service.setExpectedSessionToken(null);
        port.resetJoinRoundAfterDrop();
        // The link measurements belonged to the dead connection; carrying them into the next one
        // would let a pre-drop RTT sample or UDP silence decide the new link's transport.
        port.resetConnectionMeasurements();
        // The claims the dead connection was holding go with it. syncInteractionGate() resets on
        // a frame that reads !isConnected(), and on the half-open replacement path there is no
        // such frame: the stale socket is closed and the returning peer accepted inside one
        // pollNetworkLocked, so connected reads true before and after and the peer's claim from
        // drop time survived into the resumed session - a permanent "Remote player is
        // interacting: X" that disallowed every local interaction until the peer happened to
        // re-open and close X. The drop edge is the one place that sees every case.
        port.resetInteractionState();
        // Phase 20.2: a live session gets a grace window instead of a teardown. Everything above
        // is transport hygiene that applies either way; the session record itself survives only
        // on the grace path.
        //
        // Red-team B1: a SECOND drop while a window is already open is hygiene and nothing else.
        // beginReconnectGrace() answers false for an already-active window, which the old code
        // read as "declined, tear down" - so a guest that reconnected and dropped again inside
        // the same window had its session ended underneath a coordinator that kept holding the
        // ids. The next resume request then matched the coordinator's cached ids and was
        // ACCEPTED while sessionState.sessionId() was null: two machines, one believing it had
        // resumed, the other with no session at all.
        if (reconnect.active()) {
            CoopLog.info(logOwner, "Coop link dropped again inside the reconnect grace"
                    + " window; the held session stands and the window keeps running");
        } else if (!beginReconnectGrace()) {
            // Red-team B7: nothing else clears this, and the HUD reads it forever after.
            peerDroppedAfterLiveSession = false;
            if (droppedDuringJoin) {
                CoopLog.warn(logOwner, "Coop guest left during the join handshake before"
                        + " it accepted the seed lock; no reconnect grace is owed and the lobby"
                        + " goes back to waiting for a guest");
                // Same feed key as the roster's own departure line, so the two collapse into one
                // notice rather than telling the player the same thing twice.
                port.postFeed(FEED_LOBBY_LEFT, clockMillis.getAsLong(), "联机：" + departingName + " 在加入握手完成前离开。", FEED_WARN_COLOR);
            }
            endSessionAfterDrop();
        }
        // 0.1.1: consumed here whichever branch ran. It describes the departure that produced
        // THIS edge; leaving it set would let a later session's ordinary link blip inherit
        // "no grace is owed" and end a session the players could still have saved.
        partnerLeftDeliberately = false;
    
    }

    void noteChannelConnected() {
        if (service.role() != CoopConnectionRole.GUEST || reconnect.guestReconnecting()) {
            return;
        }
        if (!sessionState.guestRearmLobby()) {
            return;
        }
        port.resetOutgoingJoinRound();
        CoopLog.info(logOwner, "Coop guest reconnected after a lobby reject; starting a fresh"
                + " lobby round on the new connection");
    }

    boolean consumeConnectionReplaced() {
        long generation = service.connectionGeneration();
        if (service.role() == CoopConnectionRole.HOST && service.peerCapacity() > 1) {
            String primary = sessionState.remotePlayerId();
            if (primary != null) {
                long primaryGeneration = service.peerConnectionGeneration(primary);
                if (!java.util.Objects.equals(primary, trackedPrimaryPlayerId)) {
                    trackedPrimaryPlayerId = primary;
                    lastConnectionGeneration = primaryGeneration;
                    connectionGenerationInitialized = true;
                }
                generation = primaryGeneration == 0L ? lastConnectionGeneration : primaryGeneration;
            } else {
                trackedPrimaryPlayerId = null;
                if (connectionGenerationInitialized) {
                    generation = lastConnectionGeneration;
                }
            }
        }
        replacedConnectionGeneration = NO_CONNECTION_GENERATION;
        if (!connectionGenerationInitialized) {
            connectionGenerationInitialized = true;
            lastConnectionGeneration = generation;
            return false;
        }
        if (generation == lastConnectionGeneration) {
            return false;
        }
        replacedConnectionGeneration = lastConnectionGeneration;
        lastConnectionGeneration = generation;
        return true;
    }

    boolean isPreDropProven(long generation) {
        return preDropConnectionGeneration != NO_CONNECTION_GENERATION
                && generation == preDropConnectionGeneration;
    }

    void endSessionAfterDrop() {
        port.clearAdmittedLobbyConnections();
        boolean changed = sessionState.onChannelDisconnected();
        // The primary session is gone; no secondary reconnect entitlement may cross this boundary.
        peerGrace.clear();
        port.clearLatestTimeSnapshot();
        // Credit red-team P1-1: past this edge peerProvenForOutbound() goes true again and
        // expectedSessionToken is already null, so both gates that were holding a queued CREDITS_GRANT
        // for the reconnect are down. The next socket to attach would be written a grant belonging to
        // a session that no longer exists. Drop them here instead; each one is refunded to the sender.
        int refundedGrants = service.discardOutboundCreditsGrants();
        // 0.1.1: and the same edge for reliable messages that DID reach a socket but were never
        // acknowledged. There is no session left to replay them into, so the grants among them are
        // refunded through the same listener (which writes its own line and feed entry per refund)
        // and the rest - returned here - is written off loudly, because a MARKET_TXN that never
        // landed is a divergence the two saves now carry.
        java.util.Map<CoopMessages.Type, Integer> lost =
                service.drainUnackedReliable("session-end");
        if (refundedGrants > 0) {
            CoopLog.warn(logOwner, "Coop dropped " + refundedGrants
                    + " undelivered credit grant(s) with the session; they were returned to the sender");
        }
        int lostActions = CoopNetService.totalOf(lost);
        if (lostActions > 0) {
            String types = CoopNetService.describeTypeCounts(lost);
            CoopLog.warn(logOwner, "Coop session ended with " + lostActions
                    + " unconfirmed reliable message(s) written to the socket (" + types
                    + "). Remote application is unknown. Reconcile both ledgers before retrying.");
            port.postFeed(FEED_RELIABLE_LOST, clockMillis.getAsLong(), "联机：会话结束前，有 " + lostActions + " 项操作未能获得 " + port.remoteDisplayName()
                    + " 的确认（" + types + "）。请检查双方存档是否存在差异。", FEED_WARN_COLOR);
        }
        // The slot is free, so the next guest owes its own seed-lock ack before it counts as one.
        port.clearGuestSeedAck();
        // 0.1.1: and the receiver's dedup ids go with the session that minted them. They are seqs
        // from ONE session's envelope counter, which the next session starts over, so carrying them
        // across would let a new session's first MARKET_TXN read as a duplicate of the old one's.
        //
        // This edge rather than the link-supervision edge, which looks like a session edge and is
        // not: detectPeerDisconnect disarms supervision on every drop, so re-arming happens on the
        // frame a link dies - in the middle of the window the dedup ids exist to survive. Session
        // end is the only edge a resume does not cross.
        clearGrants();
        clearReliableReceipts.run();
        // S4-I: the session the held messages belonged to is over, so no resume can release them.
        // The discard logs what is being lost first; the counters are session-scoped like the dedup
        // ids above and start over with the next session.
        discardGraceBufferedInbound("the session ended before the connection proved itself");
        graceBufferedReleased = 0L;
        graceBufferedDiscarded = 0L;
        // Phase 20.6: drop every live reading but keep the event log, so the page still explains what
        // happened after the session it described is gone.
        intelFeed.endSession();
        if (changed) {
            CoopLog.warn(logOwner, "Coop peer disconnected; session reset as " + service.role());
        }
    }

    boolean beginReconnectGrace() {
        if (partnerLeftDeliberately) {
            CoopLog.info(logOwner, "Coop opening no reconnect grace window as "
                    + service.role() + ": the partner said it was leaving the game");
            return false;
        }
        if (!peerDroppedAfterLiveSession || reconnect.graceMillis() <= 0L || reconnect.active()) {
            return false;
        }
        String sessionId = sessionState.sessionId();
        long now = clockMillis.getAsLong();
        if (service.role() == CoopConnectionRole.HOST) {
            String player = sessionState.remotePlayerId();
            reconnect.beginHostWait(sessionId, player, now);
            if (reconnect.active()) battleBridge.observeDelegatedDrop(sessionId, player,
                    sessionState.peerRegistry().peerSessionId(player), now + reconnect.remainingMillis(now));
        } else if (service.role() == CoopConnectionRole.GUEST) {
            // The guest matches on its OWN id: that is what the host remembers about the peer it lost.
            reconnect.beginGuestReconnect(sessionId, sessionState.localPlayerId(), now);
        }
        return reconnect.active();
    }

    // The native interaction modal consumes F5. Yield only that UI slot. Keep the
    // original grace clock, input fence, paused world and ordinary save pipeline.
    private String heldPrimaryLease;

    // The live registry keeps CONNECTED and the old lease for validating the
    // primary return. For a save, require a separate, exact, *offline* witness.
    boolean reservedAtCut(coop.session.CoopPeerSessionRegistry.PeerSnapshot peer, long now) {
        if (!reconnect.hostWaiting() || !peer.playerId().equals(sessionState.remotePlayerId())) return false;
        String room = sessionState.sessionId();
        if (!readyPeer(peer) || heldPrimaryLease == null || heldPrimaryLease.isBlank()
                || !heldPrimaryLease.equals(peer.peerSessionId())
                || !reconnect.holdsHostSeat(room, peer.playerId(), now)
                || !room.equals(peer.sessionId()) || service.role() != CoopConnectionRole.HOST
                || service.isPeerConnected(peer.playerId()) || service.isConnected())
            throw new IllegalStateException("重连保留席与保存切点不一致，请等该席完成核对后再保存");
        return true;
    }

    private long hostPromptResumeAt = Long.MIN_VALUE;
    private Object hostPrompt;

    private void showHostWaitDialog() {
        hostPromptResumeAt = Long.MIN_VALUE;
        Object token = new Object();
        hostPrompt = token;
        var sector = com.fs.starfarer.api.Global.getSector();
        boolean campaign = sector != null && sector.getPlayerFleet() != null;
        reconnectDialogs.request(new coop.ui.CoopReconnectHostDialog(
                sessionState.remoteName(), () -> reconnect.remainingSeconds(clockMillis.getAsLong()),
                this::extendReconnectWait, this::endWaitFromUi,
                () -> !closed && token == hostPrompt && reconnect.hostWaiting(),
                campaign ? () -> yieldHostDialog(token) : null));
    }

    private void yieldHostDialog(Object token) {
        if (closed || token != hostPrompt || !reconnect.hostWaiting()
                || service.role() != CoopConnectionRole.HOST || sessionState.sessionId() == null) return;
        long now = clockMillis.getAsLong();
        if (reconnect.remainingMillis(now) <= 0L) return;
        hostPrompt = null;
        hostPromptResumeAt = now + 12000L;
        reconnectDialogs.close();
        port.postFeed(FEED_RECONNECT_WAIT, now,
                "联机：重连等待及暂停继续。可按 F5 尝试保存，离线席位未写入。", FEED_WARN_COLOR);
    }

    void tickReconnect() {
        if (reconnect.active() && service.role() == CoopConnectionRole.NONE) {
            // The transport was torn down under us (game unload, explicit shutdown): there is no
            // session left to hold and no teardown left to run.
            reconnect.abandon();
            releaseReconnectHold();
            return;
        }
        long now = clockMillis.getAsLong();
        reconnect.tick(now);
        if (!closed && hostPromptResumeAt != Long.MIN_VALUE && now >= hostPromptResumeAt
                && reconnect.hostWaiting() && service.role() == CoopConnectionRole.HOST)
            showHostWaitDialog();
        reconnectDialogs.tick();
    }

    void maybeSendSessionResumeRequest() {
        long now = clockMillis.getAsLong();
        if (!reconnect.resumeRequestDue(now)
                || service.role() != CoopConnectionRole.GUEST
                || !service.isConnected()) {
            return;
        }
        String sessionId = sessionState.sessionId();
        String playerId = sessionState.localPlayerId();
        if (sessionId == null || playerId == null) {
            // Nothing to ask for: fall back to the ordinary lobby round.
            reconnect.end("local session identity was lost");
            return;
        }
        CoopMessages.Message request = CoopMessages.sessionResumeRequest(
                sessionId, service.nextSeq(), now, playerId);
        request=withResumeLease(request);
        service.send(request);
        reconnect.markResumeRequestSent(now);
        service.diagnosticReconnect(sessionState.remotePlayerId(), coop.util.CoopNetworkDiagnostics.Event.RESUME_REQUEST_SENT);
        port.log("outbound", request);
    }

    CoopMessages.Message withResumeLease(CoopMessages.Message message){
        String lease=sessionState.peerSessionId();
        if(lease==null||lease.isBlank())return message;
        var request = CoopMessages.withResumePeerLease(message,lease);
        if (installed!=null && installed.session.equals(sessionState.sessionId())
                && installed.host.equals(sessionState.remotePlayerId())
                && installed.player.equals(sessionState.localPlayerId()) && installed.original.equals(lease)) {
            String phase=installed.generation==service.connectionGeneration()?"APPLIED":"RETRY";
            request=CoopMessages.resumeStep(request,phase,
                    "RETRY".equals(phase)?installed.receiptId:installed.ticket,installed.next);
        }
        return sessionState.hasRemoteBattleAgreement(sessionState.remotePlayerId(), lease)
                ? CoopMessages.withRemoteBattleLease(request, lease, sessionState.remoteControlEnabled()) : request;
    }

    void handleSessionResumeRequest(CoopMessages.Message message) {
        if (service.role() != CoopConnectionRole.HOST) {
            return;
        }
        if (reconnect.hostWaiting()) reconnect.tick(clockMillis.getAsLong());
        // Red-team B1: with no session id there is nothing a resume could restore. The coordinator
        // may still be holding cached ids from a window that was torn down underneath it, and
        // matching a request against those alone would hand the session back to a peer while this
        // side has none - the exact divergence the second-drop bug produced.
        if (sessionState.sessionId() == null) {
            CoopMessages.Message reject = CoopMessages.sessionResumeReject(
                    null, service.nextSeq(), clockMillis.getAsLong(), "no session to resume");
            port.replyToInboundConnection(message, reject);
            port.log("outbound", reject);
            CoopLog.warn(logOwner, "Coop rejected SESSION_RESUME_REQUEST: this side holds"
                    + " no session id, so there is nothing to give back");
            port.noteDesyncMarkerOnly("no session to resume",
                    coop.ui.CoopDesyncReason.Source.SESSION_RESUME, port.desyncCorrelationId());
            return;
        }
        String requestSession = CoopMessages.parseResumeSessionId(message);
        String requestPlayer = CoopMessages.parseResumePlayerId(message);
        // The primary peer must meet the same socket/payload identity rule as a secondary peer.
        // This runs before password proof consumption or any reply/peer-removal side effect.
        if (!requestPlayer.equals(message.senderId())) {
            service.diagnosticReconnect(message.senderId(), coop.util.CoopNetworkDiagnostics.Event.SENDER_MISMATCH);
            return;
        }
        // A previous room's control frame cannot promote a replacement connection, rotate this
        // seat's lease, or send a rejection which would terminate its live reconnect window.
        if (sessionState.requiresRemoteBattleProof() && (!requestSession.equals(message.sessionId())
                || !requestSession.equals(sessionState.sessionId()))) {
            CoopLog.warn(logOwner, "Ignoring foreign remote preparation resume request");
            return;
        }
        var resumePeer = sessionState.peerRegistry().find(requestPlayer).orElse(null);
        String resumeLease = CoopMessages.payload(message).optionalString("peerSessionId", "");
        if (sessionState.requiresRemoteBattleProof() && (resumeLease.isBlank()
                || !CoopMessages.confirmsRemoteLease(message, resumeLease, sessionState.remoteControlEnabled()))) {
            port.replyToInboundConnection(message, CoopMessages.sessionResumeReject(sessionState.sessionId(),
                    service.nextSeq(), clockMillis.getAsLong(), "remote preparation agreement missing"));
            return;
        }
        var fields=CoopMessages.payload(message);
        if (!"1".equals(fields.optionalString("resumeConfirm","")) || !requestSession.equals(message.sessionId())
                || !requestSession.equals(sessionState.sessionId())) {
            reject(message,"resume confirmation capability mismatch");
            return;
        }
        String phase=fields.optionalString("resumeStep","REQUEST");
        String ticket=fields.optionalString("grantId","");
        String candidate=fields.optionalString("installed","");
        long gen=port.dispatchGeneration();
        var receipt=completed.get(requestPlayer);
        boolean ownsResult=receipt!=null && receipt.session.equals(requestSession)
                && receipt.original.equals(resumeLease) && receipt.next.equals(candidate)
                && readyPeer(resumePeer) && receipt.next.equals(resumePeer.peerSessionId())
                && (!sessionState.requiresRemoteBattleProof()
                    || sessionState.hasRemoteBattleAgreement(requestPlayer,receipt.next));
        if ("APPLIED".equals(phase)) {
            if (ownsResult && receipt.ticket.equals(ticket) && receipt.generation==gen
                    && service.isPeerConnectionProven(gen,requestPlayer)) {
                port.replyToInboundConnection(message,reply(receipt,"COMPLETE"));
                // Retry only still-unacknowledged envelopes under their original sequence.
                resendUnackedReliable(requestPlayer);
                return;
            }
            var g=staged.get(requestPlayer);
            if (g!=null && g.matches(requestSession,gen,resumeLease) && g.ticket.equals(ticket)
                    && g.next.equals(candidate)) complete(message,g);
            return;
        }
        if (!"REQUEST".equals(phase) && !"RETRY".equals(phase)) return;
        if ("RETRY".equals(phase) && (candidate.isEmpty() || ticket.isEmpty())) return;
        // A request queued before COMPLETE is not a second admission on this socket.
        if (receipt!=null && receipt.matches(requestSession,gen,resumeLease)
                && service.isPeerConnectionProven(gen,requestPlayer)) return;
        if (ownsResult && "RETRY".equals(phase) && receipt.receiptId.equals(ticket)) {
            // The installed credential, not the superseded lease, proves this retry.
            resumeLease=receipt.next;
        }
        if (!port.checkResumePassword(message)) {
            return;
        }
        boolean entitled = Objects.equals(requestSession, sessionState.sessionId()) && readyPeer(resumePeer)
                && Objects.equals(requestSession, resumePeer.sessionId()) && !resumeLease.isBlank()
                && Objects.equals(resumeLease, resumePeer.peerSessionId())
                && (!sessionState.requiresRemoteBattleProof()
                    || sessionState.hasRemoteBattleAgreement(requestPlayer, resumeLease));
        if (!entitled) {
            port.replyToInboundConnection(message, CoopMessages.sessionResumeReject(sessionState.sessionId(),
                    service.nextSeq(), clockMillis.getAsLong(), "resume connection lease mismatch"));
            return;
        }
        if (service.hasOtherPeerConnection(port.dispatchGeneration(), requestPlayer)) {
            if (!service.promoteResumeConnection(port.dispatchGeneration(), requestPlayer, requestSession)) {
                port.replyToInboundConnection(message, CoopMessages.sessionResumeReject(sessionState.sessionId(),
                        service.nextSeq(), clockMillis.getAsLong(), "resume connection lease or leave mismatch"));
                return;
            }
            // A validated replacement exposes the drop edge hidden by the half-open old socket.
            detectPeerDisconnect();
            port.processPeerDisconnectEvents(clockMillis.getAsLong());
        }
        boolean secondary=sessionState.independentGuestRecovery() || !requestPlayer.equals(sessionState.remotePlayerId());
        long now=clockMillis.getAsLong();
        long deadline=deadline(requestPlayer,requestSession,resumeLease,secondary,now);
        if (deadline<=now) { reject(message,"reconnect grace mismatch");return; }
        String original=fields.requiredString("peerSessionId");
        var old=staged.get(requestPlayer);
        boolean recovering=!original.equals(resumeLease);
        String newTicket=java.util.UUID.randomUUID().toString();
        ResumeReceipt grant=old!=null && old.matches(requestSession,gen,original) && old.deadline==deadline
                && old.activeLease.equals(resumeLease) ? old :
                new ResumeReceipt(requestSession,requestPlayer,gen,original,resumeLease,
                        recovering?resumeLease:java.util.UUID.randomUUID().toString(),
                        newTicket,recovering?receipt.receiptId:newTicket,deadline,secondary);
        service.admitResume(gen,requestPlayer,requestSession,()->{
            if (clockMillis.getAsLong()>=grant.deadline) return false;
            staged.put(requestPlayer,grant);
            var proposed=reply(grant,"PROPOSE");
            return service.writeResumePermit(gen,requestPlayer,proposed,
                    ()->port.replyToInboundConnection(message,proposed));
        });
    }

    private void reject(CoopMessages.Message message,String reason) {
        port.replyToInboundConnection(message,CoopMessages.sessionResumeReject(
                sessionState.sessionId(),service.nextSeq(),clockMillis.getAsLong(),reason));
    }

    private long deadline(String id,String sid,String lease,boolean secondary,long now) {
        if (secondary) {
            if (peerGrace.evaluate(id,sid,lease,now)!=CoopPeerReconnectGraceRegistry.ResumeDecision.ACCEPT)
                return Long.MIN_VALUE;
            return peerGrace.find(id).orElseThrow().expiresAtMillis();
        }
        return reconnect.evaluateResumeRequest(sid,id).accepted()?reconnect.admissionDeadline():Long.MIN_VALUE;
    }

    private CoopMessages.Message reply(ResumeReceipt g,String phase) {
        var response=CoopMessages.withResumePeerLease(CoopMessages.sessionResumeAccept(
                g.session,service.nextSeq(),clockMillis.getAsLong()),g.next);
        if (sessionState.requiresRemoteBattleProof())
            response=CoopMessages.withRemoteBattleLease(response,g.original,sessionState.remoteControlEnabled());
        return CoopMessages.resumeStep(response,phase,g.ticket,g.next);
    }

    private void complete(CoopMessages.Message message,ResumeReceipt g) {
        String id=g.player;
        boolean done=service.admitResume(g.generation,id,g.session,()->{
            var response=reply(g,"COMPLETE");
            long now=clockMillis.getAsLong();
            var peer=sessionState.peerRegistry().find(id).orElse(null);
            if (staged.get(id)!=g || now>=g.deadline || !readyPeer(peer)
                    || !g.session.equals(peer.sessionId()) || !g.activeLease.equals(peer.peerSessionId())
                    || deadline(id,g.session,g.activeLease,g.independent,now)!=g.deadline
                    || sessionState.requiresRemoteBattleProof()
                       && !sessionState.hasRemoteBattleAgreement(id,g.activeLease)) return false;
            if (!sessionState.commitAppliedPermit(id,g.session,g.activeLease,g.next,
                    n->service.markPeerProven(g.generation,id)))
                return false;
            completed.put(id,g);
            staged.remove(id);
            if (g.activeLease.equals(g.next)) peerGrace.resume(id,g.session,g.activeLease,now);
            else peerGrace.completeResumeWithRotatedLease(id,g.session,g.activeLease,g.next,now);
            service.restoreResumeDelivery(g.generation,id,g.session);
            service.writeResumePermit(g.generation,id,response,()->port.replyToInboundConnection(message,response));
            return true;
        });
        if (!done) return;
        if (!g.independent) resumeAcceptedConnection(message);
        else {
            resendUnackedReliable(id);
            service.setExpectedSessionToken(CoopMessages.wireToken(g.session));
            battleBridge.replayConfirmedReturn(id);
            port.forceFullRebroadcast(id);
        }
    }

    void handleSessionResumeAccept(CoopMessages.Message message) {
        if (!expectsGuestResume()) {
            return;
        }
        // net-fix-2: an accept can reach this handler with no socket under it - it arrived on the
        // pre-drop connection, was parked by drainTerminalRejectsBeforeDrop, and is dispatched after
        // the drop edge that killed the link. Resuming on it unpauses the guest against a host that
        // cannot hear it, for as long as it takes the host's handshake deadline to force a fresh
        // drop edge. The window stays open instead, and resumeRequestDue() re-asks on the next
        // socket - which is the one exchange that can prove the link is really back.
        if (!service.isConnected()) {
            CoopLog.info(logOwner, "Coop ignoring SESSION_RESUME_ACCEPT for session "
                    + sessionState.sessionId() + ": there is no live connection to resume on;"
                    + " the reconnect window keeps running and the request goes out again");
            return;
        }
        String accepted = CoopMessages.parseResumeSessionId(message);
        boolean prepare = sessionState.requiresRemoteBattleProof();
        if (prepare && (!accepted.equals(message.sessionId()) || !accepted.equals(sessionState.sessionId()))) {
            CoopLog.warn(logOwner, "Ignoring foreign remote preparation resume receipt");
            return;
        }
        if (!accepted.equals(sessionState.sessionId())) {
            CoopLog.warn(logOwner, "Coop SESSION_RESUME_ACCEPT named session " + accepted
                    + " but this guest holds " + sessionState.sessionId() + "; ending the session");
            reconnect.end("resume accept named a different session");
            return;
        }
        String lease=CoopMessages.payload(message).optionalString("peerSessionId","");
        if (prepare) {
            String old = sessionState.peerSessionId();
            if (lease.isBlank() || lease.equals(old) || lease.equals(accepted)
                    || !sessionState.hasRemoteBattleAgreement(message.senderId(), old)
                    || !CoopMessages.confirmsRemoteLease(message, old, sessionState.remoteControlEnabled())
                    || service.connectionGeneration() != port.dispatchGeneration()) return;
        }
        var fields=CoopMessages.payload(message);
        var host=sessionState.remotePlayerId();
        long generation=port.dispatchGeneration();
        String ticket=fields.optionalString("grantId","");
        String old=sessionState.peerSessionId();
        if (!"1".equals(fields.optionalString("resumeConfirm","")) || ticket.isBlank()
                || !accepted.equals(message.sessionId()) || !Objects.equals(host,message.senderId())
                || generation!=service.connectionGeneration() || lease.isBlank() || lease.equals(accepted)
                || lease.equals(old) || !lease.equals(fields.optionalString("installed",""))) return;
        String phase=fields.optionalString("resumeStep","");
        // An interrupted re-delivery can span several sockets. Keep the first applied
        // receipt for this credential, but require a fresh per-socket ticket for APPLIED.
        String receiptId=installed!=null && installed.session.equals(accepted)
                && installed.original.equals(old) && installed.next.equals(lease)
                ?installed.receiptId:ticket;
        if ("PROPOSE".equals(phase)) {
            if (clockMillis.getAsLong()>=reconnect.admissionDeadline()) return;
            Installed next=new Installed(accepted,host,sessionState.localPlayerId(),generation,old,lease,ticket,receiptId);
            if (installed!=null && installed.generation==generation && !installed.equals(next)) return;
            installed=next;
            long now=clockMillis.getAsLong();
            service.send(withResumeLease(CoopMessages.sessionResumeRequest(accepted,service.nextSeq(),now,next.player)));
            reconnect.markResumeRequestSent(now);
            return;
        }
        if (!"COMPLETE".equals(phase) || !new Installed(accepted,host,sessionState.localPlayerId(),
                generation,old,lease,ticket,receiptId).equals(installed)) return;
        installed=null;
        if(!lease.isBlank())sessionState.guestAcceptHandshake(accepted,lease);
        if (prepare && !sessionState.confirmRemoteBattleCapability(message.senderId(), accepted, lease)) {
            reconnect.end("remote preparation agreement lost");
            return;
        }
        resumeAcceptedConnection(message);
    }

    void handleSessionResumeReject(CoopMessages.Message message) {
        if (!expectsGuestResume()) {
            return;
        }
        String reason = CoopMessages.parseResumeRejectReason(message);
        service.diagnosticReconnect(message.senderId(), coop.util.CoopNetworkDiagnostics.Event.RESUME_REJECTED);
        reconnect.end(CoopReconnectCoordinator.REASON_HOST_REJECTED
                + (reason.isEmpty() ? "" : ": " + reason));
    }

    static boolean allowedDuringReconnectGrace(CoopMessages.Type type) {
        return type == CoopMessages.Type.SESSION_RESUME_REQUEST
                || type == CoopMessages.Type.SESSION_RESUME_ACCEPT
                || type == CoopMessages.Type.SESSION_RESUME_REJECT
                || type == CoopMessages.Type.LOBBY_HELLO
                // The answer to the hello above, when the host runs a password gate. Without it a
                // guest that reconnects on a password-protected host would be told to prove itself
                // and then have its own proof round silently dropped.
                || type == CoopMessages.Type.LOBBY_CHALLENGE
                || type == CoopMessages.Type.PING
                || type == CoopMessages.Type.PONG;
    }

    static boolean survivesTheDropEdge(CoopMessages.Type type) {
        return switch (type) {
            // Campaign deltas and events: the world moved, and it stays moved.
            case WORLD_DELTA, MARKET_OPEN, MARKET_SNAPSHOT, MARKET_TXN,
                 RAID_RESULT, SHIP_LOST,
                 COLONY_FOUNDED, COLONY_ABANDONED, COLONY_MGMT, COLONY_INCOME, EXPEDITION_WARNING, COLONY_GOVERNANCE,
                 MISSION_POOL_SNAPSHOT, MISSION_CLAIM_REQUEST, MISSION_CLAIM_ACCEPT,
                 MISSION_CLAIM_REJECT,
                 REP_DELTA, GUEST_REP_DELTA, PLAYER_REP_SNAPSHOT, NEX_DIPLOMACY_SNAPSHOT,
                 NEX_OPERATION_INTEL_SNAPSHOT, NEX_GROUND_BATTLE_SNAPSHOT, NEX_COVERT_ACTION_SNAPSHOT, FACTION_REL_DELTA,
                 ABILITY_ACTIVATE,
                 BATTLE_BEGIN, BATTLE_STATUS, BATTLE_END, BATTLE_RESULT, ENGAGE_GUEST,
                 SAVE_CHECKPOINT, SAVE_CHECKPOINT_RESULT, SAVE_CUT_REQUEST, SAVE_CUT_REPLY, RESPAWN_PLAYER, STALL_NOTICE,
                 // 0.1.1, and the second member of isConnectionScopedControl that survives. The two
                 // questions are opposites: "may a leftover copy be written to the NEXT socket" is
                 // no, and "does a copy the partner wrote to the LAST one still mean something" is
                 // emphatically yes. A leave written a frame before the socket died, read after the
                 // grace window opened, is precisely the case this feature exists for - it turns a
                 // sixty second hold into an immediate, explained ending.
                 SESSION_LEAVE,
                 // The sender already debited itself; dropping this on the drop edge would burn the
                 // money. The receiver's grant ledger absorbs the duplicate if it also arrives again.
                 CREDITS_GRANT,
                 // Snapshots. Superseded by the resume's forced rebroadcast when one comes, and the
                 // best available picture of the world when it does not.
                 ORBIT_SNAPSHOT, NPC_FLEET_SET, NPC_FLEET_MOTION, BASE_SET, FLEET_SNAPSHOT,
                 PLAYER_FLEET_RELAY, FLEET_ROSTER, GUEST_SNAPSHOT, SESSION_STATS, STATE_DATAGRAM,
                 TIME_SNAPSHOT, PAUSE_INTENT,
                 OPTIONS_SNAPSHOT, OPTIONS_APPLIED,
                 // A marker records a moment that has already happened; the drop edge does not
                 // undo it, and a marker the partner pressed a frame before its router died is
                 // exactly the one a tester will go looking for afterwards.
                 MARK,
                 // Phase 33. Both halves describe a battle on the other engine that the drop edge
                 // does not un-fight. The result is reliable, so it has to survive by the
                 // cross-table rule anyway; the join is here for the same reason a battle banner is,
                 // and the owner would rather learn a frame late why its campaign stopped.
                 ALLY_BATTLE_JOIN, ALLY_BATTLE_RESULT,
                 // 0.1.1, and the one member of isConnectionScopedControl that survives: a pre-drop
                 // ack is the partner saying it applied those seqs, which stays true after the drop.
                 // Honouring it is what stops the resume replaying messages that already landed.
                 RELIABLE_ACK -> true;
            // Scoped to the connection the drop edge just tore down, or to state it just reset.
            case CAREER, NEX_COMMAND, INTERACTION_CLAIM, INTERACTION_ACCEPT, INTERACTION_REJECT, INTERACTION_RELEASE,
                 DIALOG_BEGIN, BATTLE_TRANSITION, BATTLE_ENTRY, REMOTE_CONTROL, STATION_STATE, ENCOUNTER_CONTINUATION, DELEGATED_BATTLE, REWARD_POOL,
                 // D8 tactical inputs/snapshots are tied to one live battle and are never replayed on a replacement socket.
                 COMBAT_INPUT, COMBAT_AUTHORITY_FRAME,
                 FLEET_COMMAND_REQUEST, FLEET_COMMAND_RESULT, BATTLE_INVITE_REQUEST, BATTLE_INVITE_DECLINE, COMBAT_ENTITY_ACK, COMBAT_ENTITY_REQUEST, COMBAT_SYNC, DEPLOYMENT_POOL, COMBAT_PAUSE, COMBAT_VIDEO_CONTROL, COMBAT_VIDEO_FRAME,
                 LOBBY_HELLO, LOBBY_CHALLENGE, LOBBY_ACCEPT, LOBBY_REJECT, LOBBY_STATUS,
                 HANDSHAKE_MANIFEST, HANDSHAKE_RESULT,
                 SEED_LOCK_REQUEST, SEED_LOCK_ACK, SEED_LOCK_REJECT,
                 SESSION_RESUME_REQUEST, SESSION_RESUME_ACCEPT, SESSION_RESUME_REJECT,
                 READY_STATE, FLEET_ROSTER_REQUEST, LINK_STATUS,
                 PING, PONG, UDP_PROBE, PATH_PROBE, HYPERSPACE_WEATHER -> false;
        };
    }

    void extendReconnectWait() {
        if(closed || installed!=null || pendingConfirmation() && !reconnect.guestReconnecting())return;
        try {
            long now = clockMillis.getAsLong();
            if (!reconnect.extend(CoopReconnectCoordinator.WAIT_MORE_MILLIS, now)) {
                return;
            }
            CoopLog.info(logOwner, "Coop reconnect wait extended by "
                    + (CoopReconnectCoordinator.WAIT_MORE_MILLIS / 1000L) + " s as " + service.role()
                    + "; " + reconnect.remainingSeconds(now) + " s left on session "
                    + sessionState.sessionId());
            port.postFeed(FEED_RECONNECT_EXTENDED, now, "联机：继续等待 " + (CoopReconnectCoordinator.WAIT_MORE_MILLIS / 60_000L)
                    + " 分钟，等待时间已延长。", FEED_WARN_COLOR);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logOwner, "Coop could not extend the reconnect wait", ex);
        }
    }

    void releaseReconnectHold() {
        hostPrompt = null;
        hostPromptResumeAt = Long.MIN_VALUE;
        heldPrimaryLease = null;
        pauseCoordinator.setReconnectHold(false);
        reconnectDialogs.close();
    }

    void resendUnackedReliable(String senderId) {
        java.util.Map<CoopMessages.Type, Integer> replayed;
        try {
            replayed = service.requeueUnackedReliable(senderId);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logOwner, "Coop could not replay unacknowledged reliable messages"
                    + " after the resume", ex);
            return;
        }
        int total = CoopNetService.totalOf(replayed);
        if (total <= 0) {
            return;
        }
        CoopLog.info(logOwner, "Coop resending " + total
                + " unacknowledged reliable message(s) after the resume: "
                + CoopNetService.describeTypeCounts(replayed));
    }

    void bufferDuringGrace(CoopMessages.Message message, long connectionGeneration) {
        if (graceBufferedInbound.size() >= MAX_GRACE_BUFFERED_INBOUND) {
            graceBufferedDiscarded++;
            CoopLog.warn(logOwner, "Coop refusing to hold type=" + message.type() + " seq="
                    + message.seq() + " during the reconnect grace window: " + MAX_GRACE_BUFFERED_INBOUND
                    + " messages are already held from a connection that has not proved itself."
                    + " If this peer is the partner, the sender replays what it is owed on the next"
                    + " resume; if it is not, this is a flood.");
            return;
        }
        graceBufferedInbound.add(new Held(message, connectionGeneration));
        CoopLog.info(logOwner, "Coop holding type=" + message.type() + " seq="
                + message.seq() + " until the connection that sent it completes the resume ("
                + graceBufferedInbound.size() + " held)");
    }

    void releaseGraceBufferedInbound(long provenGeneration) {
        if (graceBufferedInbound.isEmpty()) {
            return;
        }
        java.util.List<Held> released = new java.util.ArrayList<>();
        java.util.List<Held> foreign = new java.util.ArrayList<>();
        for (Held entry : graceBufferedInbound) {
            if (entry.connectionGeneration() == provenGeneration) {
                released.add(entry);
            } else {
                foreign.add(entry);
            }
        }
        graceBufferedInbound.clear();
        for (int at = released.size() - 1; at >= 0; at--) {
            port.prependDeferred(released.get(at).message(),released.get(at).connectionGeneration());
        }
        if (!released.isEmpty()) {
            graceBufferedReleased += released.size();
            CoopLog.info(logOwner, "Coop releasing " + released.size()
                    + " message(s) held at the reconnect gate now that the connection resumed: "
                    + describeHeld(released));
        }
        if (!foreign.isEmpty()) {
            graceBufferedDiscarded += foreign.size();
            CoopLog.warn(logOwner, "Coop discarding " + foreign.size()
                    + " message(s) held at the reconnect gate from a connection that never proved"
                    + " itself: " + describeHeld(foreign));
        }
    }

    void discardGraceBufferedInbound(String reason) {
        java.util.List<Held> dropped = new java.util.ArrayList<>(graceBufferedInbound);
        graceBufferedInbound.clear();
        if (dropped.isEmpty()) {
            return;
        }
        graceBufferedDiscarded += dropped.size();
        CoopLog.warn(logOwner, "Coop discarding " + dropped.size()
                + " message(s) held at the reconnect gate: " + reason + " (" + describeHeld(dropped)
                + "). If the peer that sent them is the partner, it still owes them and replays them"
                + " on the next resume.");
    }

    static String describeHeld(java.util.List<Held> entries) {
        java.util.Map<CoopMessages.Type, Integer> counts = new java.util.LinkedHashMap<>();
        for (Held entry : entries) {
            counts.merge(entry.message().type(), 1, Integer::sum);
        }
        return CoopNetService.describeTypeCounts(counts);
    }

    void endHostWaitForReturningPartner() {
        long now = clockMillis.getAsLong();
        int secondsLeft = reconnect.remainingSeconds(now);
        String heldSession = sessionState.sessionId();
        CoopLog.info(logOwner, "Coop reconnect wait ended: "
                + CoopReconnectCoordinator.REASON_PARTNER_RELAUNCHED + "; opening the lobby ("
                + secondsLeft + " s were left on session " + heldSession + ")");
        port.postFeed(FEED_RECONNECT_RELAUNCHED, now, "联机：" + port.remoteDisplayName() + " 重新启动后已返回，正在重新建立大厅。", FEED_GOOD_COLOR);
        reconnect.end(CoopReconnectCoordinator.REASON_PARTNER_RELAUNCHED);
    }

    void answerResumeChallenge(String nonce) {
        String sessionId = sessionState.sessionId();
        String playerId = sessionState.localPlayerId();
        if (sessionId == null || playerId == null) {
            reconnect.end("local session identity was lost");
            return;
        }
        port.warnIfResumePasswordEmpty();
        long now = clockMillis.getAsLong();
        CoopMessages.Message request = CoopMessages.sessionResumeRequest(
                sessionId, service.nextSeq(), now, playerId,
                port.resumePasswordProof(nonce));
        request=withResumeLease(request);
        service.send(request);
        reconnect.markResumeRequestSent(now);
        port.log("outbound", request);
    }

    private static final java.util.Map<String,String> RECONNECT_REASON_TEXT=java.util.Map.of(
            CoopReconnectCoordinator.REASON_GRACE_EXPIRED,"重连等待时间已耗尽",
            CoopReconnectCoordinator.REASON_ENDED_BY_PLAYER,"玩家主动结束联机",
            CoopReconnectCoordinator.REASON_HOST_REJECTED,"房主拒绝恢复会话",
            CoopReconnectCoordinator.REASON_PARTNER_RELAUNCHED,"联机伙伴重新启动游戏后返回",
            CoopReconnectCoordinator.REASON_PARTNER_LEFT,"联机伙伴已退出游戏",
            CoopReconnectCoordinator.LOBBY_REJECT_IN_GRACE,"房主正在等待加入者重连");
    private static final java.util.Map<String,String> RECONNECT_REASON_ALIASES=java.util.Map.of(
            "the grace ran out","重连等待时间已耗尽","the grace ran out.","重连等待时间已耗尽",
            "grace expired","重连等待时间已耗尽","connection lost","连接已断开","session ended","联机会话已结束");
    static String displayReconnectReason(String reason){
        if(reason==null||reason.isBlank())return "未知原因";
        String text=RECONNECT_REASON_TEXT.get(reason);
        if(text!=null)return text;
        text=RECONNECT_REASON_ALIASES.get(reason.toLowerCase(java.util.Locale.ROOT));
        return text==null?reason:text;
    }


    @Override
    public void onGraceStarted(CoopReconnectCoordinator.State state, long graceMillis) {
        if(closed)return;
        service.diagnosticReconnect(sessionState.remotePlayerId(), coop.util.CoopNetworkDiagnostics.Event.GRACE_STARTED);
        long now = clockMillis.getAsLong();
        long seconds = graceMillis / 1000L;
        // RECONNECT is the top of the precedence order and the arbiter is only consulted by the
        // lower-ranked requesters, so the lower-ranked dialogs are closed here rather than left
        // to lose a race for the exclusive slot on some later frame.
        port.closeLobbyUi();
        desyncDialogs.close();
        pauseCoordinator.setReconnectHold(true);
        // Before the hold reaches the clock: from here the pause on screen is coop's, and it has
        // to still be coop's after an expiry hands the clock to the no-session hold (F2).
        port.claimOwnedPauseForReconnect();
        // One warning per window, not one per session: a second blip deserves its own line.
        graceTrafficDropWarned = false;
        if (state == CoopReconnectCoordinator.State.HOST_WAIT) {
            CoopLog.warn(logOwner, "Coop guest link died mid-session; holding the world"
                    + " for " + seconds + " s awaiting a resume of session " + sessionState.sessionId());
            port.postFeed(FEED_RECONNECT_WAIT, now, "联机：" + port.remoteDisplayName() + " 已断开连接，战役暂停并等待重连；剩余 " + seconds + " 秒。", FEED_WARN_COLOR);
            heldPrimaryLease = sessionState.peerRegistry().peerSessionId(sessionState.remotePlayerId());
            showHostWaitDialog();
        } else {
            port.holdGuestClockForReconnect();
            CoopLog.warn(logOwner, "Coop host link died mid-session; reconnecting for "
                    + seconds + " s to resume session " + sessionState.sessionId());
            port.postFeed(FEED_RECONNECT_WAIT, now, "联机：与房主的连接已断开，正在尝试重连；剩余 " + seconds + " 秒。", FEED_WARN_COLOR);
            reconnectDialogs.request(new coop.ui.CoopReconnectGuestDialog(
                    sessionState.remoteName(),
                    () -> reconnect.remainingSeconds(clockMillis.getAsLong()),
                    this::extendReconnectWait,
                    this::endWaitFromUi, () -> !closed));
        }
    }

    @Override
    public void onResumed(CoopReconnectCoordinator.State previous) {
        if(closed)return;
        service.diagnosticReconnect(sessionState.remotePlayerId(), coop.util.CoopNetworkDiagnostics.Event.RESUME_ACCEPTED);
        long now = clockMillis.getAsLong();
        releaseReconnectHold();
        // Same session, same token: the datagram watermark is session-scoped by that token, so
        // epochs continue where they left off and M1's re-attach has already invalidated the
        // validated UDP address for the challenge to re-earn.
        String sessionId = sessionState.sessionId();
        if (sessionId != null) {
            service.setExpectedSessionToken(CoopMessages.wireToken(sessionId));
            if (service.role() == CoopConnectionRole.HOST) {
                String resumedPeerId = sessionState.remotePlayerId();
                if (resumedPeerId != null && !service.markPeerProven(port.dispatchGeneration(), resumedPeerId)) {
                    CoopLog.warn(logOwner, "Coop could not mark the resumed primary peer's"
                            + " current socket as proven (playerId=" + resumedPeerId + ")");
                }
            }
        }
        // Silence timers only: the RTT history is the same two machines on the same path.
        linkQuality.resetSilence(now);
        // Phase 20 M6: the guest may be a fresh process counting PAUSE_INTENT seqs from zero
        // again, and a stale high-water mark would eat its first several pause presses. Nothing
        // older can still be in flight -- the connection that carried them is gone.
        if (service.role() == CoopConnectionRole.HOST) {
            String resumedGuestId = sessionState.remotePlayerId();
            if (resumedGuestId != null && !resumedGuestId.trim().isEmpty()) {
                pauseCoordinator.resetGuestIntentWatermark(resumedGuestId);
            }
        }
        // Every clock sample spans a stalled link, so none of them says anything about drift.
        clockReconciler.clearSamples();
        // Phase 20 M4: both roles owe the peer a roster on a resume, and neither may trust the
        // one it cached across the outage. The host's forceFullRebroadcast below repeats this;
        // it is here so the guest branch gets it too.
        port.resetRosterStreamsForResume();
        if (previous == CoopReconnectCoordinator.State.HOST_WAIT) {
            port.forceFullRebroadcast(null);
        } else {
            // Drop the synthesized hold snapshot; the host's next real one is the truth.
            port.clearGuestTimeSnapshots();
        }
        if(service.role()==CoopConnectionRole.HOST)battleBridge.replayConfirmedReturn(sessionState.remotePlayerId());
        else if (service.role()==CoopConnectionRole.GUEST) battleBridge.resumePursuitEntry();
        CoopLog.info(logOwner, "Coop session " + sessionId + " resumed after a link drop as "
                + service.role() + "; forcing a full rebroadcast");
        port.postFeed(FEED_RECONNECT_RESUMED, now, "联机：连接已恢复，会话已继续。",
                FEED_GOOD_COLOR);
    }

    @Override
    public void onEnded(CoopReconnectCoordinator.State previous, String reason) {
        if(closed)return;
        service.diagnosticReconnect(sessionState.remotePlayerId(),
                CoopReconnectCoordinator.REASON_GRACE_EXPIRED.equals(reason)
                ? coop.util.CoopNetworkDiagnostics.Event.GRACE_EXPIRED : coop.util.CoopNetworkDiagnostics.Event.GRACE_ENDED);
        long now = clockMillis.getAsLong();
        // Before endSessionAfterDrop, which runs onChannelDisconnected and with it the clear that
        // takes the session id away.
        String correlationId = port.desyncCorrelationId();
        if(previous==CoopReconnectCoordinator.State.HOST_WAIT
                && CoopReconnectCoordinator.REASON_GRACE_EXPIRED.equals(reason)) {
            try {battleBridge.beforeHostGraceExpires(sessionState.sessionId(),sessionState.remotePlayerId(),now);}
            catch(RuntimeException|LinkageError failure){
                CoopLog.warn(logOwner,"Unverified native return at grace expiry; retain battle and original receipts",failure);
            }
        }
        if (previous == CoopReconnectCoordinator.State.GUEST_RECONNECTING) battleBridge.expireGuestPursuit();
        releaseReconnectHold();
        service.setExpectedSessionToken(null);
        // Red-team B7: the flag that told the HUD "we lost a partner, we are holding" is only
        // ever set. Once the window has closed there is nothing left to hold, and leaving it set
        // makes every later pre-session state render as a reconnect hold for the rest of the
        // process - including the fresh lobby the player opens next.
        peerDroppedAfterLiveSession = false;
        endSessionAfterDrop();
        if (previous == CoopReconnectCoordinator.State.HOST_WAIT) {
            // In onEnded rather than at any one of the three exits (relaunch, expiry, the
            // player's give-up), so they cannot diverge: whichever way the wait ended, the held
            // session is gone and the row standing in for its guest goes with it.
            port.forgetDepartedGuestLobbyRows(null, "the reconnect wait ended (" + reason + ")");
        }
        // Phase 21 live smoke: the partner knocking on the lobby takes the whole teardown above
        // and none of the failure furniture below. endHostWaitForReturningPartner already wrote
        // the one line this deserves, on the frame it still knew the numbers, and the lobby it
        // is opening is the explanation - not a WARN, not a "session ended" banner, and not a
        // [COOP-DOCTOR] marker, because nothing here is a desync.
        if (CoopReconnectCoordinator.REASON_PARTNER_RELAUNCHED.equals(reason)) {
            CoopLog.info(logOwner, "Coop held session cleared as " + service.role()
                    + "; the returning partner runs an ordinary lobby round on this connection");
            return;
        }
        CoopLog.warn(logOwner, "Coop reconnect grace closed without a resume as "
                + service.role() + " (" + reason + "); the session is over");
        // 0.1.1: handleSessionLeave has already posted "<name> left the game", which is the same
        // event said better. A second banner reading "session ended - the partner left the game"
        // is the shape of a mod that tells you everything twice.
        if (!CoopReconnectCoordinator.REASON_PARTNER_LEFT.equals(reason)) {
            port.postFeed(FEED_RECONNECT_ENDED, now, "联机：会话已结束。原因：" + displayReconnectReason(reason) + "。",
                    FEED_BAD_COLOR);
        }
        // Phase 21: the two terminal ends a player did not choose get a dialog. "Ended by player"
        // does not — that one is somebody pressing the reconnect dialog's own give-up option, and
        // answering a button press with a second modal explaining what the button did is the
        // shape of an inescapable dialog loop, not an explanation.
        if (!CoopReconnectCoordinator.REASON_ENDED_BY_PLAYER.equals(reason)) {
            port.noteDesync(reason, coop.ui.CoopDesyncReason.Source.SESSION_RESUME, correlationId);
        }
    }


    private boolean expectsGuestResume(){return service.role()==CoopConnectionRole.GUEST&&reconnect.guestReconnecting();}
    private static boolean readyPeer(coop.session.CoopPeerSessionRegistry.PeerSnapshot peer){
        return peer!=null&&peer.handshakeValidated()&&peer.seedLocked();
    }
    boolean admitDuringGrace(CoopMessages.Message message,boolean preDropProven,long generation){
        var decision=CoopInboundAdmissionPolicy.duringGrace(reconnect.active(),allowedDuringReconnectGrace(message.type()),
                preDropProven,survivesTheDropEdge(message.type()),CoopMessages.isReliableOneShot(message.type()));
        switch(decision){
            case APPLY_PROVEN_TAIL -> {preDropMessagesApplied++;CoopLog.info(logOwner,"Coop applying pre-drop type="+message.type()+" seq="+message.seq()+" after the reconnect window opened");}
            case DISCARD_PROVEN_TAIL -> {preDropMessagesDiscarded++;CoopLog.info(logOwner,"Coop discarding pre-drop type="+message.type()+" seq="+message.seq()+": the drop edge already reset what it would have applied to");return false;}
            case BUFFER_RELIABLE -> {bufferDuringGrace(message,generation);return false;}
            case DROP_UNPROVEN -> {if(!graceTrafficDropWarned){graceTrafficDropWarned=true;CoopLog.warn(logOwner,"Coop ignoring type="+message.type()+" from an unproven peer during the reconnect grace window");}return false;}
            case DISPATCH -> { }
        }
        return true;
    }

    /** Accept is already queued/validated. Preserve resume callbacks before fresh generation lookup,
     * then release the received FIFO before asking transport to replay its old sequence numbers. */
    private void resumeAcceptedConnection(CoopMessages.Message message){
        reconnect.resume();
        releaseGraceBufferedInbound(port.dispatchGeneration());
        resendUnackedReliable(message.senderId());
    }
}
