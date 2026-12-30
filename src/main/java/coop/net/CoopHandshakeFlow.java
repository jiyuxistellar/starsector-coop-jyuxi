package coop.net;

import com.fs.starfarer.api.Global;
import coop.config.CoopOptionsRegistry;
import coop.handshake.CoopChecksum;
import coop.handshake.CoopHandshakeDiff;
import coop.handshake.CoopHandshakeManifest;
import coop.save.CoopOfflineFleetArchive;
import coop.seed.CoopSectorFingerprint;
import coop.seed.CoopSeedSync;
import coop.session.CoopJoinPhase;
import coop.session.CoopLobbyState;
import coop.session.CoopPeerReconnectGraceRegistry;
import coop.session.CoopSessionState;
import coop.util.CoopLog;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** One join round's manifest/seed agreement and campaign-birth lifecycle. */
final class CoopHandshakeFlow {
    interface Port {
        long dispatchGeneration();
        String admittedPlayerId(long generation);
        String registeredHostPeerId(CoopMessages.Message message);
        void replyToInboundConnection(CoopMessages.Message inbound, CoopMessages.Message reply);
        void log(String direction, CoopMessages.Message message);
        String desyncCorrelationId();
        void noteDesync(String reason, coop.ui.CoopDesyncReason.Source source, String correlationId);
        void resetCheckpointHistory();
        void removeLobbyPeer(String peerId);
        void postWarning(String key, long now, String message);
        Optional<CoopPeerReconnectGraceRegistry.Window> completeResumeWithRotatedLease(
                String peerId, String sessionId, String oldLease, String newLease, long acceptedAt);
    }

    record Inputs(Supplier<CoopHandshakeManifest> manifestSupplier,
                  BooleanSupplier ironModeSupplier,
                  Supplier<CoopSeedSync.SeedData> hostSeedSupplier,
                  Supplier<String> sectorFingerprintSupplier,
                  Supplier<CoopSectorFingerprint.Snapshot> sectorFingerprintSnapshotSupplier,
                  Supplier<String> sectorSeedStringSupplier,
                  Supplier<String> storedCampaignIdSupplier,
                  Consumer<String> campaignIdStore,
                  BooleanSupplier adoptCampaignIdSupplier,
                  Runnable adoptCampaignIdConsumer,
                  Supplier<String> canonicalFingerprintSupplier,
                  BooleanSupplier priorCoopSessionSupplier) {
        /** Capture live engine values when the handshake runs, including one atomic fingerprint snapshot. */
        static Inputs forLoadedCampaign(Supplier<CoopHandshakeManifest> manifest, BooleanSupplier ironMode) {
            return new Inputs(manifest, ironMode, CoopSeedSync::seedForLoadedSector,
                    CoopSeedSync::currentSectorFingerprint, CoopSeedSync::currentSectorFingerprintSnapshot,
                    CoopSeedSync::currentSectorSeedString, CoopSeedSync::currentCampaignId,
                    CoopSeedSync::storeCampaignId,
                    () -> Boolean.parseBoolean(System.getProperty(ADOPT_CAMPAIGN_ID_PROPERTY)),
                    () -> System.clearProperty(ADOPT_CAMPAIGN_ID_PROPERTY),
                    CoopSeedSync::currentSectorFingerprintCanonical, CoopSeedSync::hasStoredSeedData);
        }

        Inputs {
            Objects.requireNonNull(manifestSupplier, "manifestSupplier");
            Objects.requireNonNull(ironModeSupplier, "ironModeSupplier");
            Objects.requireNonNull(hostSeedSupplier, "hostSeedSupplier");
            Objects.requireNonNull(sectorFingerprintSupplier, "sectorFingerprintSupplier");
            Objects.requireNonNull(sectorSeedStringSupplier, "sectorSeedStringSupplier");
            Objects.requireNonNull(storedCampaignIdSupplier, "storedCampaignIdSupplier");
            Objects.requireNonNull(campaignIdStore, "campaignIdStore");
            Objects.requireNonNull(adoptCampaignIdSupplier, "adoptCampaignIdSupplier");
            Objects.requireNonNull(adoptCampaignIdConsumer, "adoptCampaignIdConsumer");
            Objects.requireNonNull(canonicalFingerprintSupplier, "canonicalFingerprintSupplier");
            Objects.requireNonNull(priorCoopSessionSupplier, "priorCoopSessionSupplier");
        }
    }
    private static final String ADOPT_CAMPAIGN_ID_PROPERTY = CoopOptionsRegistry.ADOPT_CAMPAIGN_ID;
    private final CoopNetService service;
    private final CoopSessionState sessionState;
    private final LongSupplier clockMillis;
    private final Inputs inputs;
    private final Class<?> logOwner;
    private final Port port;
    private final BooleanSupplier openingFlightPending;
    private record DeferredSeedOffer(CoopMessages.Message message, long connectionGeneration) { }
    private DeferredSeedOffer deferredSeedOffer;
    // The opt-in uses the existing mandatory protocol field. Older clients fail closed instead of
    // silently ignoring an unknown optional flag. Each guest challenge is consumed by its own reply.
    private static final String PREPARE_PREFIX = CoopMessages.ROOM_PROTOCOL_MAJOR + ".remote1.";
    private static final String CONTROL_PREFIX = CoopMessages.ROOM_PROTOCOL_MAJOR + ".control2.";
    private String remotePrefix() {
        return sessionState.remoteControlEnabled() ? CONTROL_PREFIX : PREPARE_PREFIX;
    }

    private String offeredProtocol;
    private long offerGeneration;
    private boolean handshakeManifestSent;
    private boolean seedLockRequestSent;
    private boolean guestSeedLockAcked;
    private String mintedCampaignId;
    private String birthLobbyCampaignId, birthLobbySessionId;

    CoopHandshakeFlow(CoopNetService service, CoopSessionState sessionState, LongSupplier clockMillis,
                      Inputs inputs, Class<?> logOwner, Port port, BooleanSupplier openingFlightPending) {
        this.service = service; this.sessionState = sessionState; this.clockMillis = clockMillis;
        this.inputs = inputs; this.logOwner = logOwner; this.port = port;
        this.openingFlightPending = openingFlightPending;
    }
    void resetOutgoingRound() {
        offeredProtocol = null;
        handshakeManifestSent = false;
        seedLockRequestSent = false;
        deferredSeedOffer = null;
    }
    void clearGuestSeedAck() { guestSeedLockAcked = false; }
    boolean guestPassedSeedLock(CoopJoinPhase primaryPhase) {
        return guestSeedLockAcked || primaryPhase != null && primaryPhase.atLeast(CoopJoinPhase.SEED_LOCKED)
                || sessionState.lobbyReleased();
    }
    void maybeSendHandshakeManifest() {
        if (handshakeManifestSent
                || service.role() != CoopConnectionRole.GUEST
                || !service.isConnected()
                || sessionState.connectionState() != CoopLobbyState.GUEST_CONNECTED
                || sessionState.handshakeValidated()) {
            return;
        }

        try {
            boolean prepare = sessionState.requiresRemoteBattleProof();
            if (sessionState.conflictingRemoteModes()) {
                sessionState.rejectHandshake("不可同时开启两种远端战场实验。", true);
                return;
            }
            offeredProtocol = prepare ? remotePrefix() + UUID.randomUUID() : CoopMessages.ROOM_PROTOCOL_MAJOR;
            if (prepare) offerGeneration = service.connectionGeneration();
            CoopMessages.Message handshake = CoopMessages.handshakeManifest(
                    service.nextSeq(),
                    clockMillis.getAsLong(),
                    inputs.manifestSupplier().get(),
                    inputs.ironModeSupplier().getAsBoolean(), offeredProtocol);
            service.send(handshake);
            handshakeManifestSent = true;
            port.log("outbound", handshake);
        } catch (RuntimeException ex) {
            // The id first: rejectHandshake is what moves the session record, and the marker has to
            // carry the id the two logs are lined up on.
            String correlationId = port.desyncCorrelationId();
            String reason = "Failed to capture handshake manifest: " + ex.getMessage();
            // Terminal: retrying cannot make an unreadable mod list readable, and a guest that keeps
            // dialling buries its own dialog under a fresh reject every five seconds.
            sessionState.rejectHandshake(reason, true);
            CoopLog.warn(logOwner, "Failed to capture coop handshake manifest", ex);
            // Routed like every other handshake reject: marker, feed line, dialog, and terminal on
            // the guest. Without it this was a silent 5 s retry loop against a local failure that
            // retrying cannot fix.
            port.noteDesync(reason, coop.ui.CoopDesyncReason.Source.HANDSHAKE, correlationId);
        }
    }

    // Once the former primary expires, a fresh applicant may become the compatibility
    // peer. Its handshake failure must not erase the host's surviving committed battle.
    private boolean isolatedHost() {
        return sessionState.remoteControlEnabled() && sessionState.independentGuestRecovery();
    }

    void handleHandshakeManifest(CoopMessages.Message message) {
        if (service.role() != CoopConnectionRole.HOST) {
            return;
        }
        // Explicit out-of-order guard: a manifest arriving before the lobby completes would make
        // hostAcceptHandshake() throw. Handle it deliberately rather than via the dispatch catch-all.
        if (sessionState.connectionState() != CoopLobbyState.HOST_CONNECTED) {
            CoopLog.warn(logOwner, "Coop ignoring HANDSHAKE_MANIFEST in state "
                    + sessionState.connectionState() + " (expected HOST_CONNECTED)");
            return;
        }

        String peerId = port.registeredHostPeerId(message);
        if (peerId == null) {
            CoopLog.warn(logOwner, "Coop ignoring HANDSHAKE_MANIFEST from an unregistered or"
                    + " disconnected peer (senderId=" + message.senderId() + ")");
            return;
        }
        if (!peerId.equals(port.admittedPlayerId(port.dispatchGeneration()))
                && !service.isPeerConnectionProven(port.dispatchGeneration(), peerId)) {
            CoopLog.warn(logOwner, "Coop ignoring HANDSHAKE_MANIFEST without this socket's accepted HELLO");
            return;
        }
        if (sessionState.requiresRemoteBattleProof() && (!peerId.equals(message.senderId())
                || sessionState.peerRegistry().peerSessionId(peerId) != null
                && service.isPeerConnectionProven(port.dispatchGeneration(), peerId))) {
            // Already authenticated. A replay must not rotate a lease or tear down a live room.
            return;
        }
        boolean primaryPeer = !isolatedHost() && peerId.equals(sessionState.remotePlayerId());
        String diff = handshakeDiffFor(message);
        if (!diff.isEmpty()) {
            // A failed join by a secondary peer must not tear down the already-running shared campaign.
            // The v1 admission cap is still one, but keeping this branch peer-scoped is required before
            // the capacity can be raised. The first/only v1 peer retains the established reject path.
            String correlationId = port.desyncCorrelationId();
            CoopMessages.Message reject = CoopMessages.handshakeResultReject(
                    service.nextSeq(),
                    clockMillis.getAsLong(),
                    diff);
            port.replyToInboundConnection(message, reject);
            port.log("outbound", reject);
            if (primaryPeer || !sessionState.handshakeValidated()) {
                sessionState.rejectHandshake(diff);
                port.noteDesync(diff, coop.ui.CoopDesyncReason.Source.HANDSHAKE, correlationId);
            } else {
                sessionState.removePeer(peerId);
                CoopLog.warn(logOwner, "Coop rejected only secondary peer " + peerId
                        + " for handshake mismatch; existing campaign remains active");
            }
            CoopLog.warn(logOwner, "Coop handshake rejected for player " + peerId + ":\n" + diff);
            return;
        }

        // Capture the old per-peer lease before hostAcceptHandshakeForPeer rotates it. If this is
        // a returning secondary guest, that old lease must match the grace record before we consume
        // the record; a fresh token does not retroactively validate a stale or unrelated window.
        coop.session.CoopPeerSessionRegistry.PeerSnapshot previousPeer =
                sessionState.peerRegistry().find(peerId).orElse(null);
        String previousPeerLease = previousPeer == null ? null : previousPeer.peerSessionId();
        String previousPeerSession = previousPeer == null ? null : previousPeer.sessionId();

        String sessionId = sessionState.hostAcceptHandshakeForPeer(peerId);
        // The transport drops every datagram until it knows what this session's token looks like, so
        // it has to learn it at the same instant the session id exists — not a frame later. A late
        // guest joining the same campaign reuses the canonical token; this does not create a second
        // campaign/session id.
        service.setExpectedSessionToken(CoopMessages.wireToken(sessionId));
        if (!service.markPeerProven(port.dispatchGeneration(), peerId)) {
            // The pump must never turn a session-wide token into proof for whichever socket happens
            // to occupy a reused slot. If the accepted peer no longer owns a live slot, abort this
            // send path rather than leaving an authenticated row attached to an unproven stranger.
            CoopLog.warn(logOwner, "Coop could not mark the accepted handshake socket as proven"
                    + " for playerId=" + peerId + "; refusing to continue that handshake");
            sessionState.removePeer(peerId);
            return;
        }
        String peerSessionId = sessionState.peerRegistry().peerSessionId(peerId);
        if (peerSessionId == null || peerSessionId.isBlank()) {
            CoopLog.warn(logOwner, "Coop could not create a peer-scoped combat lease for " + peerId);
            sessionState.removePeer(peerId);
            return;
        }
        long acceptedAtMillis = clockMillis.getAsLong();
        CoopMessages.Message accept = CoopMessages.handshakeResultAccept(
                service.nextSeq(), acceptedAtMillis, sessionId, peerSessionId,
                CoopMessages.requiredPayloadString(message, "protocolMajor"));
        port.replyToInboundConnection(message, accept);
        port.log("outbound", accept);
        if (previousPeerLease != null && Objects.equals(previousPeerSession, sessionId)) {
            port.completeResumeWithRotatedLease(peerId, sessionId, previousPeerLease,
                    peerSessionId, acceptedAtMillis).ifPresent(window -> CoopLog.info(logOwner,
                    "Coop consumed reconnect grace only for returning peer " + peerId
                            + " after lease rotation; oldAttachGeneration=" + window.attachGeneration()));
        }
        CoopLog.info(logOwner, "Coop handshake accepted playerId=" + peerId
                + " sessionId=" + sessionId);

        // If the campaign already has a canonical seed lock, a newly admitted peer needs its own
        // offer and ACK. The one-shot v1 seedLockRequestSent latch only serves the initial guest.
        if (!primaryPeer && sessionState.seedLong() != null) {
            sendExistingSeedLockOfferToPeer(peerId);
        }
    }

    /** Sends the already-agreed campaign seed to a peer that completed its own handshake later. */
    private void sendExistingSeedLockOfferToPeer(String playerId) {
        Long seedLong = sessionState.seedLong();
        String seedString = sessionState.seedString();
        String fingerprint = sessionState.sectorFingerprint();
        String sessionId = sessionState.sessionId();
        if (seedLong == null || seedString == null || fingerprint == null || sessionId == null) {
            CoopLog.warn(logOwner, "Coop cannot seed-lock secondary peer " + playerId
                    + ": canonical campaign seed is incomplete");
            sessionState.removePeer(playerId);
            return;
        }
        try {
            CampaignIdResolution campaignId = resolveHostCampaignId();
            sessionState.recordHostSeedLockOfferForPeer(playerId, seedLong, seedString, fingerprint);
            CoopMessages.Message request = CoopMessages.seedLockRequest(
                    sessionId, service.nextSeq(), clockMillis.getAsLong(), seedLong, seedString,
                    fingerprint, campaignId.id(), campaignId.minted());
            boolean sent = service.sendToPeerIfConnected(playerId, request);
            if (sent) {
                port.log("outbound", request);
                CoopLog.info(logOwner, "Coop sent per-peer seed-lock offer playerId=" + playerId
                        + " seedLong=" + seedLong + " sectorFingerprint=" + fingerprint);
            } else {
                sessionState.removePeer(playerId);
                CoopLog.warn(logOwner, "Coop removed peer " + playerId
                        + " because its seed-lock offer could not be routed to its connection");
            }
        } catch (RuntimeException ex) {
            sessionState.removePeer(playerId);
            CoopLog.warn(logOwner, "Coop failed to prepare a seed-lock offer for peer "
                    + playerId, ex);
        }
    }

    void maybeSendSeedLockRequest() {
        // A host can admit peers during flight, before its native Galatia mission is ready.
        if (openingFlightPending.getAsBoolean()) return;
        // Several manifests can complete in one drain before the first canonical offer is created.
        // Their handshake handlers could not send an existing seed yet; finish those offers here.
        if (service.role() == CoopConnectionRole.HOST && sessionState.seedLong() != null) {
            for (var peer : sessionState.peerRegistry().snapshot()) {
                if (peer.status() == coop.session.CoopPeerSessionRegistry.Status.CONNECTED
                        && peer.handshakeValidated() && !peer.hasSeedLockOffer()
                        && service.isPeerConnected(peer.playerId())) {
                    sendExistingSeedLockOfferToPeer(peer.playerId());
                }
            }
        }
        if (seedLockRequestSent
                || service.role() != CoopConnectionRole.HOST
                || !service.isConnected()
                || !sessionState.handshakeValidated()
                || sessionState.seedLong() != null) {
            return;
        }

        // HELLO order chooses the compatibility peer. Manifest completion can
        // race that order. The first offer must belong to a proven live seat.
        var peers = sessionState.peerRegistry().snapshot();
        boolean multiple = peers.size() > 1;
        String first = peers.stream()
                .filter(peer -> peer.status() == coop.session.CoopPeerSessionRegistry.Status.CONNECTED
                        && peer.handshakeValidated()
                        && Objects.equals(sessionState.sessionId(), peer.sessionId())
                        && (!multiple || service.isPeerConnected(peer.playerId())))
                .map(peer -> peer.playerId()).findFirst().orElse(null);
        if (first == null) return;

        try {
            CoopSeedSync.SeedData seed = inputs.hostSeedSupplier().get();
            String fingerprint = seed.sectorFingerprint().isEmpty()
                    ? inputs.sectorFingerprintSupplier().get()
                    : seed.sectorFingerprint();
            CoopSeedSync.SeedData lockedSeed = seed.withFingerprint(fingerprint);
            CampaignIdResolution campaignId = resolveHostCampaignId();
            coop.compat.CoopNexOpeningGrants.publishHostGateAccess(Global.getSector());
            sessionState.recordHostSeedLockOfferForPeer(first,
                    lockedSeed.seedLong(), lockedSeed.seedString(), lockedSeed.sectorFingerprint());
            CoopSeedSync.storeCurrentSectorPersistentData(lockedSeed);

            CoopMessages.Message request = CoopMessages.seedLockRequest(
                    sessionState.sessionId(),
                    service.nextSeq(),
                    clockMillis.getAsLong(),
                    lockedSeed.seedLong(),
                    lockedSeed.seedString(),
                    lockedSeed.sectorFingerprint(),
                    campaignId.id(),
                    campaignId.minted());
            if (multiple) {
                if (!service.sendToPeerIfConnected(first, request)) {
                    sessionState.removePeer(first);
                    CoopLog.warn(logOwner, "Coop first seed recipient disconnected player=" + first);
                    return;
                }
            } else {
                service.sendTo(first, request);
            }
            seedLockRequestSent = true;
            port.log("outbound", request);
            CoopLog.info(logOwner,
                    "Coop seed lock requested seedLong=" + lockedSeed.seedLong()
                            + " seedString=" + lockedSeed.seedString()
                            + " sectorFingerprint=" + lockedSeed.sectorFingerprint()
                            + " campaignId=" + campaignId.id()
                            + " minted=" + campaignId.minted() + " player=" + first);
        } catch (RuntimeException ex) {
            String reason = "seedLock: " + ex.getMessage();
            String correlationId = port.desyncCorrelationId();
            // Read before the reject clears the canonical session out from under it.
            String rejectedSessionId = sessionState.sessionId();
            sessionState.rejectHandshake(reason);
            CoopLog.warn(logOwner, "Failed to create coop seed lock request", ex);
            // Tell the guest and close the socket. Every other reject site does; this one used to
            // reject locally and go quiet, and because hostAcceptHandshake had already set the
            // expected session token the handshake deadline no longer applied - the guest sat
            // waiting for a SEED_LOCK_REQUEST that would never come, on a connection nothing would
            // ever drop, while the host's lobby stayed REJECTED and admitted nobody else.
            CoopMessages.Message reject = CoopMessages.seedLockReject(
                    rejectedSessionId,
                    service.nextSeq(),
                    clockMillis.getAsLong(),
                    reason);
            service.send(reject);
            port.log("outbound", reject);
            service.flushOutbound();
            service.setExpectedSessionToken(null);
            service.dropActiveConnection(reason);
            port.noteDesync(reason, coop.ui.CoopDesyncReason.Source.SEED_LOCK, correlationId);
        }
    }

    /**
     * The campaign's identity for the seed lock (Phase 6b): the stored id when the campaign has one,
     * otherwise minted once and stored. The same id then rides every {@code SEED_LOCK_REQUEST} for
     * the life of the campaign, across sessions and saves — it is what distinguishes "this campaign,
     * resumed" from "a fresh re-roll of the same seed", which the seed string and structural
     * fingerprint cannot (both are pure functions of the seed).
     *
     * <p><b>Minted here, written to the save only when a guest acks it.</b> Storing at request time
     * made a failed birth lock permanent: the guest that mistyped its seed was rejected, the id it
     * never accepted stayed in the host's persistent data, and every later request carried
     * {@code minted=false} — so the corrected fresh guest was turned away as joining a campaign
     * "already in flight" that had never run one, recoverable only with {@code -AdoptCampaign}. The
     * id is held in this field meanwhile, so retries inside the same process reuse it and still
     * present as the birth lock.
     */
    private CampaignIdResolution resolveHostCampaignId() {
        String stored = inputs.storedCampaignIdSupplier().get();
        if (stored != null && !stored.trim().isEmpty()) {
            // The first ACK persists the ID, but does not end a fresh multi-player lobby.
            boolean birth = stored.trim().equals(birthLobbyCampaignId)
                    && Objects.equals(sessionState.sessionId(), birthLobbySessionId)
                    && !sessionState.lobbyReleased();
            return new CampaignIdResolution(stored.trim(), birth);
        }
        if (mintedCampaignId == null) {
            mintedCampaignId = UUID.randomUUID().toString();
            birthLobbyCampaignId = mintedCampaignId;
            birthLobbySessionId = sessionState.sessionId();
            CoopLog.info(logOwner, "Coop campaign id minted campaignId=" + mintedCampaignId);
        }
        return new CampaignIdResolution(mintedCampaignId, true);
    }

    /** Persists a minted campaign id once the guest has accepted the lock it rode on. */
    private void commitMintedCampaignId() {
        String minted = mintedCampaignId;
        if (minted == null) {
            return;
        }
        mintedCampaignId = null;
        inputs.campaignIdStore().accept(minted);
        CoopLog.info(logOwner, "Coop campaign id confirmed by the guest campaignId=" + minted);
    }

    /**
     * Logs the full canonical fingerprint text (one line per entry) plus its own SHA-256 digest and,
     * where known, whether it still matches the value used in comparison. The production guest path
     * supplies the canonical text paired with its compared digest from one sector traversal; other
     * failure paths re-read the live sector and the equality field exposes mutation between reads.
     * Deliberately unconditional — a failed
     * session start is rare and this is the only diagnosable artifact it leaves (Phase 6b; no diff
     * protocol on purpose: the framed transport has a fixed buffer and the canonical is ~11 KB).
     */
    private void dumpCanonicalFingerprint(String context) {
        dumpCanonicalFingerprint(context, "", null);
    }

    private void dumpCanonicalFingerprint(String context, String comparedFingerprint,
                                           String canonicalFromComparedSnapshot) {
        try {
            String canonical = canonicalFromComparedSnapshot == null
                    ? inputs.canonicalFingerprintSupplier().get() : canonicalFromComparedSnapshot;
            if (canonical == null || canonical.trim().isEmpty()) {
                CoopLog.warn(logOwner, "Coop fingerprint canonical unavailable (" + context + ")");
                return;
            }
            String canonicalDigest = CoopChecksum.sha256Text(canonical);
            String expected = comparedFingerprint == null ? "" : comparedFingerprint.trim();
            String comparison = expected.isEmpty() ? "not-supplied"
                    : Boolean.toString(expected.equals(canonicalDigest));
            int entries = canonical.split("\n").length;
            CoopLog.info(logOwner,
                    "Coop fingerprint canonical diagnostic (" + context + ", " + entries
                            + " entries, canonicalSha256=" + canonicalDigest
                            + ", comparedFingerprint=" + (expected.isEmpty() ? "<not-supplied>" : expected)
                            + ", canonicalMatchesComparedFingerprint=" + comparison + "):\n" + canonical);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logOwner, "Failed to dump coop canonical fingerprint", ex);
        }
    }

    private CoopSectorFingerprint.Snapshot currentFingerprintSnapshotOrNull() {
        if (inputs.sectorFingerprintSnapshotSupplier() == null) {
            return null;
        }
        try {
            return inputs.sectorFingerprintSnapshotSupplier().get();
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logOwner, "Unable to read atomic coop fingerprint snapshot", ex);
            return null;
        }
    }

    private String protocolDiff(CoopMessages.Payload payload) {
        String remote=payload.optionalString("protocolMajor","");
        if (sessionState.requiresRemoteBattleProof()) {
            String prefix = remotePrefix();
            if (sessionState.conflictingRemoteModes() || !remote.startsWith(prefix) || remote.length() != prefix.length() + 36
                    || !remote.substring(prefix.length()).matches("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}"))
                return "远端战场准备能力不兼容。请使用同一构建和相同开关。";
            return "";
        }
        if (CoopMessages.ROOM_PROTOCOL_MAJOR.equals(remote)) return "";
        if (!remote.matches("[0-9]{1,6}")) remote="缺失或无效";
        return "房间主协议不兼容，本端 "+CoopMessages.ROOM_PROTOCOL_MAJOR+"，对端 "+remote+"。请使用同一构建。";
    }

    private String handshakeDiffFor(CoopMessages.Message message) {
        try {
            boolean hostIronMode = inputs.ironModeSupplier().getAsBoolean();
            CoopMessages.Payload payload = CoopMessages.payload(message);
            String protocol=protocolDiff(payload);
            if (!protocol.isEmpty()) return protocol;
            boolean guestIronMode = Boolean.parseBoolean(payload.requiredString("ironMode"));
            if (hostIronMode) {
                return "ironMode: host=true";
            }
            if (guestIronMode) {
                return "ironMode: guest=true";
            }

            CoopHandshakeManifest hostManifest = inputs.manifestSupplier().get();
            CoopHandshakeManifest guestManifest = CoopHandshakeManifest.fromJson(
                    payload.requiredString("manifestJson"));
            return CoopHandshakeDiff.compare(hostManifest, guestManifest).toDisplayString();
        } catch (RuntimeException ex) {
            // toString(), not getMessage(): the latter is null for exceptions thrown without one
            // (e.g. NullPointerException), which would render the diff as "handshakeManifest: null".
            return "handshakeManifest: " + ex.toString();
        }
    }

    void handleHandshakeResult(CoopMessages.Message message) {
        if (service.role() != CoopConnectionRole.GUEST) {
            return;
        }

        CoopMessages.Payload payload = CoopMessages.payload(message);
        boolean accepted = Boolean.parseBoolean(payload.requiredString("accepted"));
        boolean prepare = sessionState.requiresRemoteBattleProof();
        if (prepare && (sessionState.handshakeValidated() || !handshakeManifestSent || offeredProtocol == null
                || !service.isConnected() || offerGeneration != service.connectionGeneration()
                || port.dispatchGeneration() != offerGeneration
                || message.senderId() == null || !message.senderId().equals(sessionState.remotePlayerId()))) return;
        String protocol=accepted?protocolDiff(payload):"";
        if (accepted && protocol.isEmpty()) {
            String sessionId = payload.requiredString("sessionId");
            String peerSessionId = payload.requiredString("peerSessionId");
            if (prepare && (!offeredProtocol.equals(payload.requiredString("protocolMajor"))
                    || !sessionId.equals(message.sessionId()) || sessionId.equals(peerSessionId))) return;
            sessionState.guestAcceptHandshake(sessionId, peerSessionId);
            if (prepare) {
                offeredProtocol = null;
                if (!sessionState.confirmRemoteBattleCapability(message.senderId(), sessionId, peerSessionId)) {
                    sessionState.rejectHandshake("远端战场握手租约不匹配。", true);
                    return;
                }
            }
            service.setExpectedSessionToken(CoopMessages.wireToken(sessionId));
            CoopLog.info(logOwner, "Coop handshake accepted sessionId=" + sessionId);
            return;
        }

        String diff = accepted?protocol:payload.requiredString("diff");
        String correlationId = port.desyncCorrelationId();
        // Terminal on the guest: a mod list is fixed by relaunching, so retrying every 5 s can only
        // earn the identical reject and bury the dialog that explains it.
        sessionState.rejectHandshake(diff, true);
        CoopLog.warn(logOwner, "Coop handshake rejected:\n" + diff);
        port.noteDesync(diff, coop.ui.CoopDesyncReason.Source.HANDSHAKE, correlationId);
    }

    void handleSeedLockRequest(CoopMessages.Message message) {
        if (service.role() != CoopConnectionRole.GUEST || !sessionState.handshakeValidated()) {
            return;
        }
        // In control rooms the seat's ability lives on one offer and one socket.
        // A late duplicate cannot reset save history or reseed an active battle.
        if (sessionState.remoteControlEnabled() && !isLiveSeedOffer(message, port.dispatchGeneration())) return;
        if (openingFlightPending.getAsBoolean()) {
            long generation = port.dispatchGeneration();
            if (isLiveSeedOffer(message, generation)) deferredSeedOffer = new DeferredSeedOffer(message, generation);
            return;
        }
        deferredSeedOffer = null;
        applySeedOffer(message);
    }

    void applyDeferredSeedOffer() {
        if (deferredSeedOffer == null) return;
        var offer = deferredSeedOffer;
        if (!isLiveSeedOffer(offer.message(), offer.connectionGeneration())) {
            deferredSeedOffer = null;
        } else if (!openingFlightPending.getAsBoolean()) {
            deferredSeedOffer = null;
            applySeedOffer(offer.message());
        }
    }

    private boolean isLiveSeedOffer(CoopMessages.Message message, long generation) {
        return service.isConnected() && service.role() == CoopConnectionRole.GUEST
                && generation == service.connectionGeneration()
                && sessionState.handshakeValidated() && sessionState.seedLong() == null
                && message.sessionId() != null && message.sessionId().equals(sessionState.sessionId())
                && message.senderId() != null && message.senderId().equals(sessionState.remotePlayerId());
    }

    private void applySeedOffer(CoopMessages.Message message) {
        if (sessionState.requiresRemoteBattleProof() && (!sessionState.hasRemoteBattleAgreement(
                message.senderId(), sessionState.peerSessionId()) || !sessionState.sessionId().equals(message.sessionId()))) return;
        var sector = Global.getSector();
        if (sector != null) {
            String restoredHost = CoopOfflineFleetArchive.recoveredHost(sector.getPersistentData(), sessionState.localPlayerId());
            if (!restoredHost.isEmpty() && !restoredHost.equals(message.senderId())) {
                String reason = "campaignId: restored fleet belongs to a different host";
                String correlationId = rejectGuestSeedOffer(message, reason);
                port.noteDesync(reason, coop.ui.CoopDesyncReason.Source.SEED_LOCK, correlationId);
                return;
            }
        }
        CoopMessages.Payload payload = CoopMessages.payload(message);
        long seedLong = payload.requiredLong("seedLong");
        String seedString = payload.requiredString("seedString");
        String hostFingerprint = payload.requiredString("sectorFingerprint");
        String hostCampaignId = payload.requiredString("campaignId");
        boolean hostCampaignIdMinted = Boolean.parseBoolean(
                payload.requiredString("campaignIdMinted"));
        String guestSeedString = inputs.sectorSeedStringSupplier().get();
        CoopSectorFingerprint.Snapshot guestFingerprintSnapshot = currentFingerprintSnapshotOrNull();
        String guestFingerprint = guestFingerprintSnapshot == null
                ? inputs.sectorFingerprintSupplier().get() : guestFingerprintSnapshot.fingerprint();
        CoopLog.info(logOwner,
                "Coop seed lock comparing hostSeedString=" + seedString
                        + " guestSeedString=" + guestSeedString
                        + " hostFingerprint=" + hostFingerprint
                        + " guestFingerprint=" + guestFingerprint
                        + " hostCampaignId=" + hostCampaignId);

        // Identity first (Phase 6b check order: campaignId -> seedString -> fingerprint), so a
        // wrong save produces the clear "not this campaign" message instead of a confusing state
        // diff. The id distinguishes this campaign from a fresh re-roll of the same seed, which
        // passes both downstream checks identically.
        if (!checkOrAdoptCampaignId(message, hostCampaignId, hostCampaignIdMinted)) {
            return;
        }

        String seedMismatch = CoopSeedSync.seedStringMismatch(seedString, guestSeedString);
        if (!seedMismatch.isEmpty()) {
            // The correlation id first, and it is the session id here: the handshake has already
            // validated by the time a seed lock runs, so both machines hold the same minted id.
            String correlationId = rejectGuestSeedOffer(message, seedMismatch);
            port.noteDesync(seedMismatch, coop.ui.CoopDesyncReason.Source.SEED_LOCK, correlationId);
            return;
        }

        String mismatch = CoopSeedSync.fingerprintMismatch(hostFingerprint, guestFingerprint);
        if (!mismatch.isEmpty()) {
            String correlationId = rejectGuestSeedOffer(message, mismatch);
            dumpCanonicalFingerprint("guest fingerprint comparison failed", guestFingerprint,
                    guestFingerprintSnapshot == null ? null : guestFingerprintSnapshot.canonical());
            port.noteDesync(mismatch, coop.ui.CoopDesyncReason.Source.SEED_LOCK, correlationId);
            return;
        }

        sessionState.recordSeedLock(seedLong, seedString, hostFingerprint);
        // A new session on the same guest process gets a clean checkpoint history. The host's
        // CoopSaveCheckpoint is rebuilt with every game load and numbers from 1 again, while this
        // guest's lives for the life of the pump: if the last id it handled in the previous session
        // was 1, the new session's first SAVE_CHECKPOINT read as "already handled" and the guest
        // silently skipped the coordinated autosave that keeps the two saves in step.
        port.resetCheckpointHistory();
        CoopSeedSync.storeCurrentSectorPersistentData(new CoopSeedSync.SeedData(seedLong, seedString, hostFingerprint));
        CoopMessages.Message ack = CoopMessages.seedLockAck(
                message.sessionId(),
                service.nextSeq(),
                clockMillis.getAsLong(),
                guestFingerprint);
        if (sessionState.requiresRemoteBattleProof()) {
            ack = CoopMessages.withRemoteBattleLease(ack, sessionState.peerSessionId(), sessionState.remoteControlEnabled());
        }
        service.sendTo(message.senderId(), ack);
        port.log("outbound", ack);
        CoopLog.info(logOwner,
                "Coop seed lock accepted seedLong=" + seedLong
                        + " seedString=" + seedString
                        + " sectorFingerprint=" + hostFingerprint);
    }

    /**
     * Guest half of the campaign-identity check. Returns true when the seed-lock flow may continue.
     *
     * <ul>
     *   <li>Stored id matches the host's: continue.</li>
     *   <li>No stored id and the host <em>minted the id at this seed lock</em>: the campaign is
     *   being born — adopt and continue.</li>
     *   <li>No stored id, host id pre-existing, but this save carries pre-6b coop seed markers:
     *   a save from before campaign ids existed — adopt as migration and continue.</li>
     *   <li>No stored id, host id pre-existing, no markers: a fresh same-seed campaign trying to
     *   join a campaign already in flight — the replay hole this phase closes. Reject unless the
     *   explicit-consent override is set. (This is also the deliberate save-less-guest rejoin
     *   path: launch-guest.ps1 -AdoptCampaign sets the override.)</li>
     *   <li>Stored id differs: the save belongs to a different campaign — reject unless the
     *   override is set. Never adopt silently.</li>
     * </ul>
     */
    private boolean checkOrAdoptCampaignId(CoopMessages.Message message, String hostCampaignId,
                                           boolean hostCampaignIdMinted) {
        String stored = inputs.storedCampaignIdSupplier().get();
        stored = stored == null ? "" : stored.trim();
        if (stored.equals(hostCampaignId)) {
            return true;
        }
        if (stored.isEmpty()) {
            if (hostCampaignIdMinted) {
                inputs.campaignIdStore().accept(hostCampaignId);
                CoopLog.info(logOwner,
                        "Coop campaign id adopted at campaign birth campaignId=" + hostCampaignId);
                return true;
            }
            if (inputs.priorCoopSessionSupplier().getAsBoolean()) {
                inputs.campaignIdStore().accept(hostCampaignId);
                CoopLog.info(logOwner, "Coop campaign id adopted by pre-6b save migration"
                        + " campaignId=" + hostCampaignId);
                return true;
            }
            if (inputs.adoptCampaignIdSupplier().getAsBoolean()) {
                inputs.campaignIdStore().accept(hostCampaignId);
                consumeAdoptCampaignIdConsent();
                CoopLog.warn(logOwner, "Coop campaign id adopted by explicit override ("
                        + ADOPT_CAMPAIGN_ID_PROPERTY + "=true): fresh guest campaign joins in-flight"
                        + " campaignId=" + hostCampaignId + "; fresh-start divergence knowingly accepted");
                return true;
            }
            return rejectCampaignId(message,
                    "campaignId: host=" + hostCampaignId + " guest=<none>"
                            + "; this campaign is already in flight and this guest campaign is brand new"
                            + " (a fresh same-seed roll cannot silently rejoin it). To join anyway with"
                            + " a fresh start, tick \"" + coop.ui.CoopDesyncDialog.ADOPT_CAMPAIGN_CHECKBOX
                            + "\" in " + coop.ui.CoopDesyncDialog.ADOPT_CAMPAIGN_LOCATION
                            + " (-D" + ADOPT_CAMPAIGN_ID_PROPERTY + "=true for script launches)");
        }
        if (inputs.adoptCampaignIdSupplier().getAsBoolean()) {
            inputs.campaignIdStore().accept(hostCampaignId);
            consumeAdoptCampaignIdConsent();
            CoopLog.warn(logOwner, "Coop campaign id adopted by explicit override ("
                    + ADOPT_CAMPAIGN_ID_PROPERTY + "=true): host=" + hostCampaignId
                    + " replaced stored=" + stored + "; state divergence is knowingly accepted");
            return true;
        }
        return rejectCampaignId(message,
                "campaignId: host=" + hostCampaignId + " guest=" + stored
                        + "; guest save is not from this coop campaign. To adopt the host campaign"
                        + " anyway, tick \"" + coop.ui.CoopDesyncDialog.ADOPT_CAMPAIGN_CHECKBOX
                        + "\" in " + coop.ui.CoopDesyncDialog.ADOPT_CAMPAIGN_LOCATION
                        + " (-D" + ADOPT_CAMPAIGN_ID_PROPERTY + "=true for script launches)");
    }

    /**
     * Burns the one-shot adopt consent, at the point it was actually acted on and nowhere else
     * (net-fix-10). A lock that was rejected, or aborted before the adoption branch, must leave the
     * gesture intact - the player asked for one adoption, not for a process-lifetime licence.
     */
    private void consumeAdoptCampaignIdConsent() {
        try {
            inputs.adoptCampaignIdConsumer().run();
            CoopLog.info(logOwner, "Coop consumed the -D" + ADOPT_CAMPAIGN_ID_PROPERTY
                    + " consent; a further save loaded in this process will not adopt silently");
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logOwner, "Coop could not consume the -D"
                    + ADOPT_CAMPAIGN_ID_PROPERTY + " consent", ex);
        }
    }

    private boolean rejectCampaignId(CoopMessages.Message message, String reason) {
        String correlationId = rejectGuestSeedOffer(message, reason);
        port.noteDesync(reason, coop.ui.CoopDesyncReason.Source.SEED_LOCK, correlationId);
        return false;
    }

    void handleSeedLockAck(CoopMessages.Message message) {
        if (service.role() != CoopConnectionRole.HOST) {
            return;
        }
        String peerId = port.registeredHostPeerId(message);
        if (peerId == null) {
            CoopLog.warn(logOwner, "Coop ignoring SEED_LOCK_ACK from an unknown peer senderId="
                    + message.senderId());
            return;
        }
        coop.session.CoopPeerSessionRegistry.PeerSnapshot peer =
                sessionState.peerRegistry().find(peerId).orElse(null);
        String canonicalSessionId = sessionState.sessionId();
        if (peer == null || !peer.handshakeValidated() || canonicalSessionId == null
                || !canonicalSessionId.equals(peer.sessionId())) {
            CoopLog.warn(logOwner, "Coop ignoring SEED_LOCK_ACK before this peer's handshake"
                    + " completed (playerId=" + peerId + ")");
            return;
        }
        if (message.sessionId() != null && !message.sessionId().equals(peer.sessionId())) {
            CoopLog.warn(logOwner, "Coop ignoring SEED_LOCK_ACK with mismatched session id from "
                    + peerId);
            return;
        }

        if (sessionState.requiresRemoteBattleProof() && (!canonicalSessionId.equals(message.sessionId())
                || !peerId.equals(message.senderId()) || !service.isPeerConnectionProven(port.dispatchGeneration(), peerId)
                || !CoopMessages.confirmsRemoteLease(message, peer.peerSessionId(), sessionState.remoteControlEnabled()))) {
            CoopLog.warn(logOwner, "Ignoring seed receipt without this remote preparation lease");
            return;
        }
        if (sessionState.remoteControlEnabled() && (peer.seedLocked() || !peer.hasSeedLockOffer())) return;
        String guestFingerprint = CoopMessages.requiredPayloadString(message, "sectorFingerprint");
        String mismatch = CoopSeedSync.fingerprintMismatch(sessionState.sectorFingerprint(), guestFingerprint);
        if (!mismatch.isEmpty()) {
            String correlationId = port.desyncCorrelationId();
            CoopMessages.Message reject = CoopMessages.seedLockReject(
                    message.sessionId(), service.nextSeq(), clockMillis.getAsLong(), mismatch);
            service.sendTo(message.senderId(), reject);
            port.log("outbound", reject);
            if (!isolatedHost() && peerId.equals(sessionState.remotePlayerId())) {
                // Preserve the V1 failure path for the primary guest. A future secondary peer must not
                // clear the canonical session or evict the other players when its own seed diverges.
                sessionState.rejectHandshake(mismatch);
                port.noteDesync(mismatch, coop.ui.CoopDesyncReason.Source.SEED_LOCK, correlationId);
            } else {
                sessionState.removePeer(peerId);
                CoopLog.warn(logOwner, "Coop rejected seed lock for only peer " + peerId
                        + "; existing campaign remains active");
            }
            CoopLog.warn(logOwner, "Coop seed lock rejected for player " + peerId + ": " + mismatch);
            dumpCanonicalFingerprint("host rejecting after guest ack", sessionState.sectorFingerprint(), null);
            return;
        }

        if (!sessionState.confirmPeerSeedLock(peerId)) {
            CoopLog.warn(logOwner, "Coop ignoring SEED_LOCK_ACK without a pending offer from "
                    + peerId);
            return;
        }
        if (sessionState.requiresRemoteBattleProof()
                && !sessionState.confirmRemoteBattleCapability(peerId, canonicalSessionId, peer.peerSessionId())) return;
        // Reconnect eligibility remains the primary peer's state for the current V1 lifecycle. The
        // per-peer confirmation above is the authoritative readiness gate used by fleet relays.
        if (peerId.equals(sessionState.remotePlayerId())) {
            guestSeedLockAcked = true;
        }
        commitMintedCampaignId();
        CoopLog.info(logOwner, "Coop seed lock accepted playerId=" + peerId
                + " sectorFingerprint=" + guestFingerprint);
    }

    void handleSeedLockReject(CoopMessages.Message message) {
        // A host handles a peer-specific rejection before touching canonical session state. This keeps
        // one late/secondary peer's bad seed from terminating the other players' campaign.
        if (service.role() == CoopConnectionRole.HOST) {
            String peerId = port.registeredHostPeerId(message);
            if (peerId == null) {
                CoopLog.warn(logOwner, "Coop ignoring SEED_LOCK_REJECT from an unknown peer");
                return;
            }
            if (sessionState.remoteControlEnabled()) {
                var peer = sessionState.peerRegistry().find(peerId).orElse(null);
                if (peer == null || !peer.hasSeedLockOffer() || peer.seedLocked() || !peerId.equals(message.senderId())
                        || !Objects.equals(peer.sessionId(), message.sessionId())
                        || !CoopMessages.confirmsRemoteLease(message, peer.peerSessionId(), true)) return;
            }
            String reason = CoopMessages.requiredPayloadString(message, "reason");
            if (isolatedHost() || !peerId.equals(sessionState.remotePlayerId())) {
                port.removeLobbyPeer(peerId);
                sessionState.removePeer(peerId);
                port.postWarning("joinRejected:"+peerId,clockMillis.getAsLong(),"联机：加入者战役校验未通过。首次加入当前战役需在启动器设置中确认；该玩家未完成同步。");
                CoopLog.warn(logOwner, "Coop removed only peer " + peerId
                        + " after its seed-lock rejection: " + reason);
                return;
            }
        }
        if (service.role() == CoopConnectionRole.GUEST && sessionState.remoteControlEnabled()
                && (sessionState.lobbyReleased() || !Objects.equals(message.senderId(), sessionState.remotePlayerId())
                    || !Objects.equals(message.sessionId(), sessionState.sessionId())
                    || port.dispatchGeneration() != offerGeneration)) return;
        // Same state gate the request and ack handlers carry. Without this, an unproven connection
        // could change the session state before it had completed a handshake.
        if (!sessionState.handshakeValidated()) {
            CoopLog.warn(logOwner, "Coop ignoring a SEED_LOCK_REJECT that arrived before a"
                    + " validated handshake");
            return;
        }
        String reason = CoopMessages.requiredPayloadString(message, "reason");
        String correlationId = port.desyncCorrelationId();
        // Reached by both roles (the guest rejects the host's request, the host rejects the guest's
        // ack), and terminal only on the guest — same asymmetry as every other seed site.
        sessionState.rejectHandshake(reason, service.role() == CoopConnectionRole.GUEST);
        CoopLog.warn(logOwner, "Coop seed lock rejected: " + reason);
        // Both sides dump on a fingerprint reject so the two logs can be diffed entry-for-entry.
        if (reason.contains("sectorFingerprint")) {
            dumpCanonicalFingerprint("received seed-lock reject");
        }
        port.noteDesync(reason, coop.ui.CoopDesyncReason.Source.SEED_LOCK, correlationId);
    }

    /** Reject before optional canonical diagnostics, then let the caller publish its notice. */
    private String rejectGuestSeedOffer(CoopMessages.Message message, String reason) {
        String correlationId = port.desyncCorrelationId();
        CoopMessages.Message reject = CoopMessages.seedLockReject(
                message.sessionId(), service.nextSeq(), clockMillis.getAsLong(), reason);
        if (sessionState.remoteControlEnabled())
            reject = CoopMessages.withRemoteBattleLease(reject, sessionState.peerSessionId(), true);
        sessionState.rejectHandshake(reason, true);
        service.sendTo(message.senderId(), reject);
        port.log("outbound", reject);
        CoopLog.warn(logOwner, "Coop seed lock rejected: " + reason);
        return correlationId;
    }

    private record CampaignIdResolution(String id, boolean minted) { }
}
