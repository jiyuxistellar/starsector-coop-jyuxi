package coop.session;

import coop.net.CoopConnectionRole;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

import static coop.util.CoopText.requireText;

public class CoopSessionState {
    private long lifecycleEpoch;
    public synchronized long lifecycleEpoch(){return lifecycleEpoch;}
    private final Supplier<String> idSupplier;
    /**
     * Per-peer lifecycle table used by the V1 multi-guest runtime. Legacy single-remote getters remain
     * as compatibility shortcuts for older call sites; dispatch, mirrors and pause arbitration must
     * use the authenticated per-player rows whenever more than one guest is connected.
     */
    private final CoopPeerSessionRegistry peerRegistry = new CoopPeerSessionRegistry();

    // Isolated experiment. Never update the choice in a live room or persist it in a campaign.
    private final boolean remotePreparation = Boolean.getBoolean("coop.remoteBattlePrepare");
    private final boolean remoteControl = Boolean.getBoolean("coop.remoteBattleControl");
    private record RemoteAgreement(String session, String local, String lease) {}
    private final java.util.Map<String, RemoteAgreement> remoteAgreements = new java.util.HashMap<>();

    public boolean reversibleRemoteBattleEnabled() { return remotePreparation && !remoteControl; }
    public boolean remoteControlEnabled() { return remoteControl && !remotePreparation; }
    public boolean requiresRemoteBattleProof() { return remoteControl || remotePreparation; }
    public boolean conflictingRemoteModes() { return remoteControl && remotePreparation; }

    // Distinct mandatory handshake vocabularies. An admission on one cannot release the other.
    public boolean reversibleRemoteBattleAgreed(String peerId) {
        return reversibleRemoteBattleEnabled() && liveRemoteAgreement(peerId);
    }

    public boolean remoteControlAgreed(String peerId) {
        return remoteControlEnabled() && liveRemoteAgreement(peerId);
    }

    /** Only the live connection can start a new operation. This is not readiness or combat authority. */
    private synchronized boolean liveRemoteAgreement(String peerId) {
        if (peerId == null || sessionId == null) return false;
        var peer = peerRegistry.find(peerId).orElse(null);
        return peer != null && peer.status() == CoopPeerSessionRegistry.Status.CONNECTED && peer.seedLocked()
                && hasRemoteBattleAgreement(peerId, role == CoopConnectionRole.GUEST ? peerSessionId : peer.peerSessionId());
    }

    /** Grace renewal verifies the original agreement even while the peer is disconnected. */
    public synchronized boolean hasRemoteBattleAgreement(String id, String lease) {
        return validRemotePeer(id, lease)
                && new RemoteAgreement(sessionId, localPlayerId, lease).equals(remoteAgreements.get(id));
    }

    /** Called after an echoed offer/seed receipt or a proved resume on the same agreement. */
    public synchronized boolean confirmRemoteBattleCapability(String id, String sid, String lease) {
        if (!validRemotePeer(id, lease) || !sessionId.equals(sid)) return false;
        remoteAgreements.put(id, new RemoteAgreement(sessionId, localPlayerId, lease));
        return true;
    }

    private boolean validRemotePeer(String id, String lease) {
        if (!requiresRemoteBattleProof() || conflictingRemoteModes() || !handshakeValidated
                || sessionId == null || id == null || remoteControl && peerRegistry.size() > 2
                || lease == null || lease.isBlank() || lease.equals(sessionId)) return false;
        var peer = peerRegistry.find(id).orElse(null);
        return peer != null && peer.handshakeValidated() && sessionId.equals(peer.sessionId())
                && (role == CoopConnectionRole.GUEST
                        ? id.equals(remotePlayerId) && lease.equals(peerSessionId)
                        : role == CoopConnectionRole.HOST && lease.equals(peer.peerSessionId()));
    }

    private String sessionId;
    /** Host-issued token scoped to this guest connection, separate from the shared campaign session. */
    private String peerSessionId;
    private String provisionalLobbyId;
    private String localPlayerId;
    private String remotePlayerId;
    private String localName;
    private String remoteName;
    private CoopConnectionRole role = CoopConnectionRole.NONE;
    private CoopLobbyState connectionState = CoopLobbyState.NONE;
    private boolean handshakeValidated;
    private Long seedLong;
    private String seedString;
    private String sectorFingerprint;
    /** Why the last lobby reject happened; the HUD says it out loud. Null when nothing was rejected. */
    private String rejectReason;
    /** True when that reject can never be retried in this launch (wrong lobby password). */
    private boolean rejectTerminal;
    /**
     * Phase 21 lobby gate. False means "a session exists but the players have not agreed to start
     * it yet", which is what {@code CoopNetPump.isSessionPlayable()} holds the campaign clock on.
     * Cleared by {@link #clearCanonicalSession()} and {@link #reset()}, so any loss of the canonical
     * session closes the gate again and the next handshake reopens the lobby.
     *
     * <p>A reconnect-grace <em>resume</em> deliberately does not pass through either of those: the
     * grace window never touches this record (see {@code CoopNetPump.handleSessionResumeAccept}), so
     * a partner who drops and comes back inside the window lands straight back in the running
     * session. The reconnect dialog is that surface; re-running the lobby there would be a second
     * ready-up for a session both players already started.
     */
    private boolean lobbyReleased;
    private boolean independentGuestRecovery;
    /**
     * Why the last handshake was rejected (the {@code CoopHandshakeDiff} text, a seed mismatch, a
     * campaign-id mismatch). Kept rather than discarded because the desync dialogs have nothing to
     * show a player otherwise — before this field the reason reached a log line and was dropped.
     */
    private String handshakeRejectReason;

    public CoopSessionState() {
        this(() -> UUID.randomUUID().toString());
    }

    public CoopSessionState(Supplier<String> idSupplier) {
        this.idSupplier = Objects.requireNonNull(idSupplier, "idSupplier");
    }

    public synchronized void startHost(String name) {
        reset();
        role = CoopConnectionRole.HOST;
        connectionState = CoopLobbyState.HOST_WAITING;
        provisionalLobbyId = nextId("provisionalLobbyId");
        localPlayerId = nextId("localPlayerId");
        localName = normalizeName(name, "Host");
    }

    public synchronized void startGuest(String name) {
        reset();
        role = CoopConnectionRole.GUEST;
        connectionState = CoopLobbyState.GUEST_CONNECTING;
        localPlayerId = nextId("localPlayerId");
        localName = normalizeName(name, "Guest");
    }

    /**
     * Replaces the freshly minted local player id with one that survives a reload.
     *
     * <p>{@link #startHost(String)} / {@link #startGuest(String)} mint a {@code UUID} per process,
     * which makes the same human a different player on every launch. Anything keyed by player id and
     * carried in the save — the Phase 21 session-stats columns above all — then gains a duplicate
     * column per reload while the previous one keeps its counters. The pump hands in the id stored in
     * the campaign's persistent data instead, so a seat keeps its identity across reloads and rejoins.
     *
     * <p>Call it immediately after {@code startHost}/{@code startGuest} and before the id is handed to
     * the transport as the sender id; the {@link IllegalStateException} enforces that ordering rather
     * than letting a live session change identity underneath the peer.
     */
    public synchronized void adoptLocalPlayerId(String playerId) {
        String id = playerId == null ? "" : playerId.trim();
        if (id.isEmpty() || id.equals(localPlayerId)) {
            return;
        }
        if (role == CoopConnectionRole.NONE || remotePlayerId != null || sessionId != null
                || !peerRegistry.snapshot().isEmpty()) {
            throw new IllegalStateException("Local player id can only be adopted before a peer joins");
        }
        localPlayerId = id;
    }

    /**
     * Legacy no-argument admission guard. It intentionally answers only whether an empty
     * single-guest lobby can accept its first peer; multi-guest callers must use the
     * capacity-aware overload below.
     */
    public synchronized boolean canAcceptGuest() {
        return canAcceptGuest(null, 1);
    }

    /**
     * Capacity-aware admission check for the host lobby. A host can accept a first peer while waiting
     * and additional peers while already connected, up to the explicitly provisioned transport
     * capacity (V1: at most three guests). Existing IDs can reclaim their reserved slot only if their
     * row is not currently connected. Callers must pass the actual
     * {@link coop.net.CoopNetService#peerCapacity()}.
     */
    public synchronized boolean canAcceptGuest(String playerId, int maximumGuests) {
        if (role != CoopConnectionRole.HOST
                || (connectionState != CoopLobbyState.HOST_WAITING
                && connectionState != CoopLobbyState.HOST_CONNECTED)) {
            return false;
        }
        int effectiveCapacity = lobbyGuestLimit(maximumGuests);
        if (effectiveCapacity < 1) {
            return false;
        }
        if (playerId == null || playerId.trim().isEmpty()) {
            // The no-argument compatibility check is allowed only for an empty, single-peer lobby.
            return maximumGuests == 1 && remotePlayerId == null && peerRegistry.size() == 0
                    && connectionState == CoopLobbyState.HOST_WAITING;
        }
        String id = playerId.trim();
        if (id.equals(localPlayerId)) {
            return false;
        }
        CoopPeerSessionRegistry.PeerSnapshot existing = peerRegistry.find(id).orElse(null);
        if (existing != null) {
            return existing.status() != CoopPeerSessionRegistry.Status.CONNECTED;
        }
        return peerRegistry.size() < effectiveCapacity;
    }

    /** A lobby hello has no proof of the old lease. Only authenticated recovery may reclaim a reservation. */
    public synchronized boolean canAcceptLobbyHello(String playerId, int maximumGuests) {
        if (playerId == null || playerId.isBlank() || !canAcceptGuest(playerId, maximumGuests)) return false;
        return peerRegistry.find(playerId.trim())
                .map(peer -> peer.status() != CoopPeerSessionRegistry.Status.RECONNECTING)
                .orElse(true);
    }

    // Count reservations too. A replacement socket must recover its original lease via resume.
    private int lobbyGuestLimit(int maximumGuests) {
        if (conflictingRemoteModes()) return 0;
        return Math.min(maximumGuests, remoteControl ? 2 : peerRegistry.capacity());
    }

    /** Legacy single-guest admission API. */
    public synchronized void hostAcceptGuest(CoopPlayerInfo guest) {
        hostAcceptGuest(guest, 1);
    }

    /**
     * Accepts a guest within the transport's actual peer capacity. The first guest establishes the
     * compatibility {@code remotePlayerId}; later guests are recorded by full player ID and must not
     * clear the canonical campaign session or reset the first guest's compatibility state.
     */
    public synchronized void hostAcceptGuest(CoopPlayerInfo guest, int maximumGuests) {
        Objects.requireNonNull(guest, "guest");
        if (!canAcceptGuest(guest.playerId(), maximumGuests)) {
            throw new IllegalStateException(rejectReasonForGuest(guest, maximumGuests));
        }
        boolean firstPeer = peerRegistry.size() == 0;
        if (!peerRegistry.register(guest)) {
            throw new IllegalStateException("Remote peer registry is full");
        }
        remoteAgreements.remove(guest.playerId());
        if (remotePlayerId == null) {
            remotePlayerId = guest.playerId();
            remoteName = guest.name();
        }
        connectionState = CoopLobbyState.HOST_CONNECTED;
        if (firstPeer && !independentGuestRecovery) {
            clearCanonicalSession();
        }
    }

    public synchronized String rejectReasonForGuest(CoopPlayerInfo guest) {
        return rejectReasonForGuest(guest, 1);
    }

    public static final String HOST_ID_CONFLICT = "Host cannot join its own lobby as a guest";

    /** Human-readable reason from the same rules used by the capacity-aware admission check. */
    public synchronized String rejectReasonForGuest(CoopPlayerInfo guest, int maximumGuests) {
        Objects.requireNonNull(guest, "guest");
        if (role != CoopConnectionRole.HOST) {
            return "Host lobby is not active";
        }
        if (connectionState != CoopLobbyState.HOST_WAITING
                && connectionState != CoopLobbyState.HOST_CONNECTED) {
            return "Host lobby is not accepting guests";
        }
        if (conflictingRemoteModes()) return "Conflicting remote battle modes";
        if (guest.playerId().equals(localPlayerId)) {
            return HOST_ID_CONFLICT;
        }
        CoopPeerSessionRegistry.PeerSnapshot existing = peerRegistry.find(guest.playerId()).orElse(null);
        if (existing != null && existing.status() == CoopPeerSessionRegistry.Status.RECONNECTING) {
            return "Player seat reserved for authenticated session resume";
        }
        if (existing != null && existing.status() == CoopPeerSessionRegistry.Status.CONNECTED) {
            return maximumGuests <= 1 ? "Lobby already has a guest"
                    : "Player is already connected to this lobby";
        }
        int effectiveCapacity = lobbyGuestLimit(maximumGuests);
        if (effectiveCapacity < 1 || peerRegistry.size() >= effectiveCapacity && existing == null) {
            return effectiveCapacity <= 1 && remotePlayerId != null
                    ? "Lobby already has a guest"
                    : "Lobby is full (maximum " + Math.max(0, effectiveCapacity) + " guests)";
        }
        return "Host lobby is not accepting guests";
    }

    public synchronized void guestAcceptLobby(String acceptedProvisionalLobbyId, CoopPlayerInfo host) {
        Objects.requireNonNull(host, "host");
        if (role != CoopConnectionRole.GUEST || connectionState != CoopLobbyState.GUEST_CONNECTING) {
            throw new IllegalStateException("Guest lobby is not waiting for accept");
        }
        provisionalLobbyId = requireText(acceptedProvisionalLobbyId, "provisionalLobbyId");
        if (!peerRegistry.register(host)) {
            throw new IllegalStateException("Remote peer registry is full");
        }
        remotePlayerId = host.playerId();
        remoteName = host.name();
        connectionState = CoopLobbyState.GUEST_CONNECTED;
        // An accepted round can never carry the previous round's refusal: rejectReason is what
        // CoopNetPump.guestJoinFailure() reads to decide the join failed, so a leftover one keeps the
        // "host refused" screen up over a lobby that is actually open.
        rejectReason = null;
        rejectTerminal = false;
        handshakeRejectReason = null;
        clearCanonicalSession();
    }

    /** A retryable reject: the guest reconnects and runs a fresh lobby round. */
    public synchronized void guestRejectLobby(String reason) {
        guestRejectLobby(reason, false);
    }

    /**
     * The host answered {@code LOBBY_REJECT}. The reason is kept ({@link #rejectReason()}) so the HUD
     * can say <em>which</em> reject this was instead of a bare "connection rejected".
     *
     * @param terminal true when this launch can never be accepted no matter how often it retries —
     *                 today only a wrong lobby password, which is a launch-time JVM property. A
     *                 terminal reject sticks: {@link #onChannelDisconnected()} stops rewinding out of
     *                 {@link CoopLobbyState#REJECTED}, so the state (and the HUD line explaining it)
     *                 survives the drop the host sends right behind the reject.
     */
    public synchronized void guestRejectLobby(String reason, boolean terminal) {
        if (role != CoopConnectionRole.GUEST) {
            throw new IllegalStateException("Only a guest lobby can be rejected");
        }
        connectionState = CoopLobbyState.REJECTED;
        rejectReason = normalizeReason(reason);
        rejectTerminal = terminal;
        clearCanonicalSession();
    }

    /**
     * Connect edge (F5): a guest that reconnected while still holding a retryable
     * {@link CoopLobbyState#REJECTED} rearms for a fresh lobby round.
     *
     * <p>Needed because the reject and the drop that follows it race, and the drop usually wins: the
     * host writes {@code LOBBY_REJECT} and closes, so the guest's transport reports the close on the
     * same frame it queues the message, {@link #onChannelDisconnected()} runs <em>before</em> the
     * inbound drain, and REJECTED is entered a few microseconds after the only edge that clears it.
     * The guest then reconnected in that dead state and sent nothing at all, holding the host's one
     * lobby slot until the 15 s handshake deadline killed it. Rearming at the connect edge closes
     * that hole from the other side: every new connection either sends a hello or is terminal.
     *
     * @return true when the state actually moved back to {@link CoopLobbyState#GUEST_CONNECTING}
     */
    public synchronized boolean guestRearmLobby() {
        if (role != CoopConnectionRole.GUEST
                || connectionState != CoopLobbyState.REJECTED
                || rejectTerminal) {
            return false;
        }
        connectionState = CoopLobbyState.GUEST_CONNECTING;
        rejectReason = null;
        handshakeRejectReason = null;
        remotePlayerId = null;
        remoteName = null;
        provisionalLobbyId = null;
        peerRegistry.clear();
        clearCanonicalSession();
        return true;
    }

    /** The last reject's reason text, or null when nothing was rejected. */
    public synchronized String rejectReason() {
        return rejectReason;
    }

    /** Whether the last reject was terminal for this launch; see {@link #guestRejectLobby(String, boolean)}. */
    public synchronized boolean rejectTerminal() {
        return rejectTerminal;
    }

    /**
     * The transport channel to the peer died (peer quit, network drop). Frees the peer slot and
     * rewinds to this role's pre-lobby state so a reconnecting peer runs the full
     * lobby/handshake/seed-lock sequence again on the new connection. The 12b reconnect drill found
     * the host answering every rejoin with "Lobby already has a guest" forever, because nothing ever
     * released the slot. Local identity survives (stable player id across reconnects); the canonical
     * session and seed lock are dropped because they belonged to the dead connection. Also recovers
     * from {@link CoopLobbyState#REJECTED}: the rejected peer is gone, and staying dead would block
     * a corrected peer (e.g. fixed mod list) from ever retrying. Returns true when any state was
     * actually dropped.
     *
     * <p>Exception: a <em>terminal</em> reject (wrong lobby password) is left standing. There is
     * nothing to recover to — the guest is not reconnecting — and clearing it would wipe the only
     * on-screen explanation of why the session never came up.
     */
    public synchronized boolean onChannelDisconnected() {
        if (role == CoopConnectionRole.NONE || rejectTerminal) {
            return false;
        }
        CoopLobbyState target = role == CoopConnectionRole.HOST
                ? CoopLobbyState.HOST_WAITING
                : CoopLobbyState.GUEST_CONNECTING;
        boolean changed = !peerRegistry.snapshot().isEmpty() || remotePlayerId != null || sessionId != null
                || handshakeValidated || seedLong != null || connectionState != target;
        remotePlayerId = null;
        remoteName = null;
        peerRegistry.clear();
        handshakeRejectReason = null;
        // The retryable reject died with the connection that carried it. Leaving it set is what made
        // a reject-then-drop ordering stick: the rewind out of REJECTED means guestRearmLobby() (the
        // only other place that clears it) never runs again, so the next accepted lobby round still
        // read as HOST_REFUSED and the guest never got past the connecting screen. The terminal case
        // returned above, so nothing readable is lost here.
        rejectReason = null;
        if (role == CoopConnectionRole.GUEST) {
            // Host-minted; the next lobby accept supplies a fresh one.
            provisionalLobbyId = null;
        }
        connectionState = target;
        clearCanonicalSession();
        return changed;
    }

    public synchronized String hostAcceptHandshake() {
        if (remotePlayerId == null) {
            throw new IllegalStateException("Host has no registered guest for handshake acceptance");
        }
        return hostAcceptHandshakeForPeer(remotePlayerId);
    }

    /**
     * Accepts a handshake for one registered peer. The canonical session id belongs to the shared
     * campaign: the first peer creates it, while a later peer joining an existing campaign reuses it.
     * Per-peer handshake status is recorded independently in {@link #peerRegistry()}.
     *
     * A provisional lobby admission never transfers a previous occupant's connection credentials.
     */
    public synchronized String hostAcceptHandshakeForPeer(String playerId) {
        if (role != CoopConnectionRole.HOST || connectionState != CoopLobbyState.HOST_CONNECTED) {
            throw new IllegalStateException("Host lobby is not ready for handshake acceptance");
        }
        String id = requireText(playerId, "playerId");
        CoopPeerSessionRegistry.PeerSnapshot peer = peerRegistry.find(id)
                .orElseThrow(() -> new IllegalArgumentException("Handshake peer is not registered: " + id));
        if (peer.status() != CoopPeerSessionRegistry.Status.CONNECTED) {
            throw new IllegalStateException("Handshake peer is not connected: " + id);
        }
        if (sessionId == null) {
            sessionId = nextId("sessionId");
        }
        handshakeValidated = true;
        peerRegistry.markHandshakeValidated(id, sessionId);
        remoteAgreements.remove(id);
        return sessionId;
    }

    /** Commit the fresh host lease only after its permit has been written locally. */
    public synchronized boolean renewPeerAfterPermit(String id, String sid, String current,
                                                       java.util.function.Predicate<String> write) {
        return commitAppliedPermit(id,sid,current,java.util.UUID.randomUUID().toString(),write);
    }

    public synchronized boolean commitAppliedPermit(String id,String sid,String current,String next,
                                                     java.util.function.Predicate<String> write) {
        if (next==null || next.isBlank() || next.equals(sid)) return false;
        var peer=peerRegistry.find(id).orElse(null);
        if (role!=CoopConnectionRole.HOST || connectionState!=CoopLobbyState.HOST_CONNECTED
                || peer==null || !handshakeValidated || !java.util.Objects.equals(sessionId,sid)
                || !java.util.Objects.equals(current,peer.peerSessionId())
                || requiresRemoteBattleProof() && !validRemotePeer(id,current)) return false;
        if (!write.test(next)) return false;
        peerRegistry.markHandshakeValidated(id,sid,next);
        remoteAgreements.remove(id);
        if (requiresRemoteBattleProof()) remoteAgreements.put(id,new RemoteAgreement(sid,localPlayerId,next));
        return true;
    }

    /** Records a host's outgoing seed-lock offer without marking the recipient ready before its ACK. */
    public synchronized void recordHostSeedLockOfferForPeer(String playerId, long offeredSeedLong,
                                                             String offeredSeedString,
                                                             String offeredSectorFingerprint) {
        if (role != CoopConnectionRole.HOST || !handshakeValidated || sessionId == null) {
            throw new IllegalStateException("Seed-lock offer requires a host session");
        }
        String id = requireText(playerId, "playerId");
        CoopPeerSessionRegistry.PeerSnapshot peer = peerRegistry.find(id)
                .orElseThrow(() -> new IllegalArgumentException("Seed-lock peer is not registered: " + id));
        if (!peer.handshakeValidated() || !sessionId.equals(peer.sessionId())) {
            throw new IllegalStateException("Seed-lock offer requires this peer's accepted handshake");
        }
        String checkedSeed = requireText(offeredSeedString, "seedString");
        String checkedFingerprint = requireText(offeredSectorFingerprint, "sectorFingerprint");
        if (seedLong != null && (seedLong != offeredSeedLong
                || !Objects.equals(seedString, checkedSeed)
                || !Objects.equals(sectorFingerprint, checkedFingerprint))) {
            throw new IllegalStateException("Peer seed-lock offer differs from the canonical campaign seed");
        }
        seedLong = offeredSeedLong;
        seedString = checkedSeed;
        sectorFingerprint = checkedFingerprint;
        peerRegistry.recordSeedLockOffer(id, offeredSeedLong, checkedSeed, checkedFingerprint);
    }

    /** Confirms one peer's seed-lock ACK without changing any other peer's readiness. */
    public synchronized boolean confirmPeerSeedLock(String playerId) {
        CoopPeerSessionRegistry.PeerSnapshot peer = peerRegistry.find(playerId).orElse(null);
        if (peer == null || sessionId == null || !sessionId.equals(peer.sessionId())) {
            return false;
        }
        boolean confirmed = peerRegistry.confirmSeedLock(playerId);
        if (confirmed) updateGuestRecoveryMode();
        return confirmed;
    }

    /** Removes one rejected/expired peer without clearing the canonical shared campaign. */
    public synchronized boolean removePeer(String playerId) {
        if (!peerRegistry.remove(playerId)) return false;
        remoteAgreements.remove(playerId);
        if (independentGuestRecovery && Objects.equals(remotePlayerId, playerId)) {
            var remaining = peerRegistry.snapshot();
            var next = remaining.stream().filter(peer -> peer.status() == CoopPeerSessionRegistry.Status.CONNECTED
                    && peer.seedLocked()).findFirst().orElse(remaining.isEmpty() ? null : remaining.get(0));
            remotePlayerId = next == null ? null : next.playerId();
            remoteName = next == null ? null : next.name();
        }
        return true;
    }

    public synchronized void guestAcceptHandshake(String acceptedSessionId) {
        // Compatibility seam used by headless unit fixtures. The actual network handshake calls the
        // overload with the fresh peer-session lease sent by the host.
        guestAcceptHandshake(acceptedSessionId, acceptedSessionId);
    }

    public synchronized void guestAcceptHandshake(String acceptedSessionId, String acceptedPeerSessionId) {
        if (role != CoopConnectionRole.GUEST || connectionState != CoopLobbyState.GUEST_CONNECTED) {
            throw new IllegalStateException("Guest lobby is not ready for handshake acceptance");
        }
        sessionId = requireText(acceptedSessionId, "sessionId");
        peerSessionId = requireText(acceptedPeerSessionId, "peerSessionId");
        remoteAgreements.clear();
        handshakeValidated = true;
        if (remotePlayerId != null) {
            peerRegistry.markHandshakeValidated(remotePlayerId, sessionId);
        }
    }

    /**
     * Records a rejected handshake and, since Phase 21, <em>keeps the reason</em>
     * ({@link #handshakeRejectReason()}) so the desync dialogs can name the cause instead of showing
     * a bare "co-op session ended".
     */
    public synchronized void rejectHandshake(String reason) {
        rejectHandshake(reason, false);
    }

    /**
     * As {@link #rejectHandshake(String)}, but able to mark the reject <em>terminal</em> for this
     * launch.
     *
     * <p>Phase 21 wiring wave. A mod mismatch and a seed/campaign mismatch are both deterministic:
     * nothing either side can do without relaunching will change the answer, so a guest that keeps
     * its retry loop running reconnects every 5 s, gets the identical reject, and buries its own
     * dialog under a stream of fresh ones. Terminal is the same brake the wrong-password path
     * already uses — {@link #guestRearmLobby()} refuses to rearm and {@link #onChannelDisconnected()}
     * stops rewinding out of {@link CoopLobbyState#REJECTED}, so the state and the reason survive the
     * drop the host sends right behind the reject and the HUD keeps saying why.
     *
     * <p>Only the guest ever passes true. On the host a terminal reject would freeze the lobby for
     * the rest of the process, and the host's correct behaviour is the pre-Phase-21 one: rewind to
     * {@link CoopLobbyState#HOST_WAITING} and keep waiting for a corrected guest.
     *
     * @param terminal true when this launch can never be accepted no matter how often it retries
     */
    public synchronized void rejectHandshake(String reason, boolean terminal) {
        if (role == CoopConnectionRole.NONE) {
            throw new IllegalStateException("No active lobby can reject a handshake");
        }
        connectionState = CoopLobbyState.REJECTED;
        handshakeRejectReason = normalizeReason(reason);
        if (terminal) {
            rejectTerminal = true;
        }
        clearCanonicalSession();
    }

    /** The last handshake reject's reason text, or null when no handshake was rejected. */
    public synchronized String handshakeRejectReason() {
        return handshakeRejectReason;
    }

    /**
     * Opens the gate: the players agreed to start, so the campaign clock may run. Idempotent.
     *
     * @return true when this call is the one that opened it
     */
    public synchronized boolean releaseLobby() {
        if (lobbyReleased) {
            return false;
        }
        lobbyReleased = true;
        updateGuestRecoveryMode();
        return true;
    }

    /**
     * Called at H's remote-control admission boundary, before a guest can own any live command.
     * Reuse per-seat drops even in a two-player battle. Otherwise the primary-grace expiry
     * clears H's entire campaign session. Never switch back underneath an outstanding receipt.
     */
    public synchronized boolean armRemoteControlRecovery() {
        if (!remoteControlEnabled() || role != CoopConnectionRole.HOST || !lobbyReleased
                || sessionId == null || seedLong == null) return false;
        var peers = peerRegistry.snapshot();
        if (peers.isEmpty() || peers.size() > 2
                || !peers.stream().allMatch(p -> remoteControlAgreed(p.playerId()))) return false;
        independentGuestRecovery = true;
        return true;
    }

    /** A released campaign with two seed-confirmed guests keeps its clock and leases independently. */
    private void updateGuestRecoveryMode() {
        if (independentGuestRecovery || role != CoopConnectionRole.HOST || !lobbyReleased
                || sessionId == null || peerRegistry.size() < 2) return;
        independentGuestRecovery = peerRegistry.snapshot().stream().filter(peer ->
                peer.status() == CoopPeerSessionRegistry.Status.CONNECTED && peer.handshakeValidated()
                && peer.seedLocked() && sessionId.equals(peer.sessionId())).limit(2).count() == 2;
    }

    public synchronized boolean independentGuestRecovery() {
        return independentGuestRecovery;
    }

    /** Whether the lobby has been released and normal play may proceed. */
    public synchronized boolean lobbyReleased() {
        return lobbyReleased;
    }

    public synchronized void recordSeedLock(long acceptedSeedLong, String acceptedSeedString,
                                            String acceptedSectorFingerprint) {
        if (!handshakeValidated || sessionId == null) {
            throw new IllegalStateException("Seed lock requires an accepted handshake");
        }
        seedLong = acceptedSeedLong;
        seedString = requireText(acceptedSeedString, "seedString");
        sectorFingerprint = requireText(acceptedSectorFingerprint, "sectorFingerprint");
        if (remotePlayerId != null && peerRegistry.find(remotePlayerId).isPresent()) {
            peerRegistry.recordSeedLock(remotePlayerId, acceptedSeedLong, seedString, sectorFingerprint);
            updateGuestRecoveryMode();
        }
    }

    public synchronized CoopPlayerInfo localPlayerInfo() {
        if (localPlayerId == null || localName == null) {
            throw new IllegalStateException("Local player info is not initialized");
        }
        return new CoopPlayerInfo(localPlayerId, localName);
    }

    /**
     * Per-peer records for the current remote participants. V1 still connects one peer; multi-guest
     * migration code should use this registry rather than adding more singleton remote fields.
     */
    public CoopPeerSessionRegistry peerRegistry() {
        return peerRegistry;
    }

    public synchronized String sessionId() {
        return sessionId;
    }

    /** Host-issued connection lease for this local guest; changes after a new accepted handshake. */
    public synchronized String peerSessionId() {
        return peerSessionId;
    }

    public synchronized String provisionalLobbyId() {
        return provisionalLobbyId;
    }

    public synchronized String localPlayerId() {
        return localPlayerId;
    }

    public synchronized String remotePlayerId() {
        return remotePlayerId;
    }

    public synchronized String localName() {
        return localName;
    }

    public synchronized String remoteName() {
        return remoteName;
    }

    public synchronized CoopConnectionRole role() {
        return role;
    }

    public synchronized CoopLobbyState connectionState() {
        return connectionState;
    }

    public synchronized boolean handshakeValidated() {
        return handshakeValidated;
    }

    public synchronized Long seedLong() {
        return seedLong;
    }

    public synchronized String seedString() {
        return seedString;
    }

    public synchronized String sectorFingerprint() {
        return sectorFingerprint;
    }

    public synchronized void reset() {
        remoteAgreements.clear();
        lifecycleEpoch++;
        sessionId = null;
        peerSessionId = null;
        provisionalLobbyId = null;
        peerRegistry.clear();
        localPlayerId = null;
        remotePlayerId = null;
        localName = null;
        remoteName = null;
        role = CoopConnectionRole.NONE;
        connectionState = CoopLobbyState.NONE;
        handshakeValidated = false;
        seedLong = null;
        seedString = null;
        sectorFingerprint = null;
        rejectReason = null;
        rejectTerminal = false;
        lobbyReleased = false;
        independentGuestRecovery = false;
        handshakeRejectReason = null;
    }

    private static String normalizeReason(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private void clearCanonicalSession() {
        remoteAgreements.clear();
        sessionId = null;
        peerSessionId = null;
        handshakeValidated = false;
        seedLong = null;
        seedString = null;
        sectorFingerprint = null;
        // Phase 21: the gate closes with the session it belonged to, so a fresh handshake always
        // reopens the lobby rather than dropping a newly admitted partner into a running world.
        lobbyReleased = false;
        independentGuestRecovery = false;
    }

    private String nextId(String fieldName) {
        return requireText(idSupplier.get(), fieldName);
    }

    private static String normalizeName(String value, String fallback) {
        if (value == null || value.trim().isEmpty()) {
            return fallback;
        }
        return value.trim();
    }

}
