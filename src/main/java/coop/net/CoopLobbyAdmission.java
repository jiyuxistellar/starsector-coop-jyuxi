package coop.net;

import coop.session.CoopLobbyState;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.util.CoopLog;
import java.util.Objects;
import java.util.function.LongSupplier;

/** Owns socket-scoped lobby admission, challenges, configured credential and admission cleanup. */
final class CoopLobbyAdmission {
    interface Port {
        CoopNetService network();
        CoopSessionState session();
        long dispatchGeneration();
        boolean guestReconnecting();
        boolean hostWaiting();
        void endHostWaitForReturningPartner();
        void answerResumeChallenge(String nonce);
        boolean forgetDepartedGuestLobbyRows(String keep,String why);
        void replyToInboundConnection(CoopMessages.Message inbound,CoopMessages.Message reply);
        void outbound(CoopMessages.Message message);
        void noteResumePasswordFailure();
        void noteEvent(String event);
    }
    private final Class<?> logOwner;
    private final Port port;
    private final LongSupplier clockMillis;
    private final java.awt.Color FEED_WARN_COLOR;
    static final String LOBBY_REJECT_PASSWORD="password rejected";
    static final String LOBBY_REJECT_PASSWORD_HELP=LOBBY_REJECT_PASSWORD+", relaunch with the host's password";
    private boolean lobbyHelloSent;
    private String lobbyPassword;
    private String pendingLobbyNonce;
    private final java.util.LinkedHashMap<Long,String> peerLobbyNonces=new java.util.LinkedHashMap<>();
    private final java.util.LinkedHashMap<Long,String> admittedLobbyConnections=new java.util.LinkedHashMap<>();
    private boolean lobbyChallengeSeen;
    private boolean lobbyPasswordUnusedWarned;
    private final java.security.SecureRandom lobbyNonceSource;
    CoopLobbyAdmission(Class<?> logOwner,Port port,LongSupplier clockMillis,java.awt.Color warn) {
        this.logOwner=logOwner;this.port=port;this.clockMillis=clockMillis;this.FEED_WARN_COLOR=warn;
        this.lobbyPassword=readLobbyPassword();
        this.lobbyNonceSource=new java.security.SecureRandom();
    }

    void maybeSendLobbyHello() {
        // Phase 20.2: while the grace window is open the guest asks for its session back instead of
        // starting a fresh lobby round; see maybeSendSessionResumeRequest.
        if (port.guestReconnecting()) {
            return;
        }
        if (lobbyHelloSent
                || network().role() != CoopConnectionRole.GUEST
                || !network().isConnected()
                || session().connectionState() != CoopLobbyState.GUEST_CONNECTING) {
            return;
        }

        CoopMessages.Message hello = CoopMessages.lobbyHello(
                network().nextSeq(),
                clockMillis.getAsLong(),
                session().localPlayerInfo());
        network().send(hello);
        lobbyHelloSent = true;
        port.outbound(hello);
    }


    void handleLobbyHello(CoopMessages.Message message) {
        if (network().role() != CoopConnectionRole.HOST) {
            return;
        }

        long socket=port.dispatchGeneration();
        String sender=message.senderId();
        // A read queue can contain HELLOs from several retired sockets after
        // one long frame. Do not reserve a seat (or a challenge) for a dead one.
        if (socket>0 && sender!=null && !sender.isBlank()
                && !network().isCurrentInboundConnection(socket,sender)) {
            CoopLog.info(logOwner,"Coop ignored retired lobby socket generation="+socket+" seq="+message.seq());
            return;
        }

        // Phase 20.4: the password gate runs before anything touches the session record, so a wrong
        // guess never takes the guest slot and never has to be rolled back out of it. It also runs
        // before the reconnect-grace branch below, which is the whole reason that branch can trust
        // a hello at all: an unproven stranger is challenged or rejected here and never reaches it.
        if (!checkLobbyPassword(message)) {
            return;
        }

        if (network().hasOtherPeerConnection(port.dispatchGeneration(), message.senderId())
                && !network().isPeerConnectionProven(port.dispatchGeneration(), message.senderId())
                && !Objects.equals(message.senderId(), admittedLobbyConnections.get(port.dispatchGeneration()))) {
            port.replyToInboundConnection(message, CoopMessages.lobbyReject(network().nextSeq(),
                    clockMillis.getAsLong(), "This player already has a connection; use session resume"));
            return;
        }

        // A shared lobby password does not establish the identity of a live campaign member.
        // Before play starts the lobby can still be rebuilt after a process restart.
        if (port.hostWaiting() && session().lobbyReleased()) {
            var reject = CoopMessages.lobbyReject(network().nextSeq(), clockMillis.getAsLong(),
                    CoopReconnectCoordinator.LOBBY_REJECT_IN_GRACE);
            port.replyToInboundConnection(message, reject);
            port.outbound(reject);
            return;
        }

        CoopMessages.Payload payload = CoopMessages.payload(message);
        CoopPlayerInfo guest = new CoopPlayerInfo(
                payload.requiredString("playerId"),
                payload.requiredString("playerName"));
        String connectionIdentity = message.senderId();
        if (connectionIdentity != null && !connectionIdentity.trim().isEmpty()
                && !connectionIdentity.equals(guest.playerId())) {
            CoopMessages.Message reject = CoopMessages.lobbyReject(network().nextSeq(),
                    clockMillis.getAsLong(), "Lobby player ID does not match the TCP connection identity");
            port.replyToInboundConnection(message, reject);
            port.outbound(reject);
            CoopLog.warn(logOwner, "Coop refused LOBBY_HELLO because payload playerId="
                    + guest.playerId() + " differs from connection senderId=" + connectionIdentity);
            return;
        }

        if(port.hostWaiting() && (network().peerCapacity()>1 || session().peerRegistry().size()>1)) {
            // A pre-release multi-guest HELLO is not a proof of ownership of any reserved seat.
            // Leave the room and countdown intact. Only the authenticated resume can claim it.
            var retry=CoopMessages.lobbyReject(network().nextSeq(),clockMillis.getAsLong(),
                    CoopReconnectCoordinator.LOBBY_REJECT_IN_GRACE);
            port.replyToInboundConnection(message,retry);
            port.outbound(retry);
            return;
        }
        if (port.hostWaiting()) port.endHostWaitForReturningPartner();
        if(socket>0 && sender!=null && !sender.isBlank()
                && (socket!=port.dispatchGeneration() || !network().isCurrentInboundConnection(socket,sender)))return;
        int peerCapacity = network().peerCapacity();
        // An ACCEPT may be lost before the first handshake. Only a strictly
        // provisional row on the very same (or now superseded and gone)
        // connection may retry. Never substitute HELLO for authenticated resume.
        var existing=session().peerRegistry().find(guest.playerId()).orElse(null);
        boolean retry=socket>0 && guest.playerId().equals(sender) && existing!=null
                && existing.status()==coop.session.CoopPeerSessionRegistry.Status.CONNECTED
                && !existing.handshakeValidated() && !existing.seedLocked()
                && existing.sessionId()==null && existing.peerSessionId()==null
                && admittedLobbyConnections.containsValue(sender)
                && network().isCurrentInboundConnection(socket,sender)
                && !network().hasOtherPeerConnection(socket,sender)
                && admittedLobbyConnections.entrySet().stream().noneMatch(e->sender.equals(e.getValue())
                    && e.getKey()!=socket && network().isCurrentInboundConnection(e.getKey(),sender));
        if (!retry && !session().canAcceptLobbyHello(guest.playerId(), peerCapacity)) {
            String reason = session().rejectReasonForGuest(guest, peerCapacity);
            CoopMessages.Message reject = CoopMessages.lobbyReject(
                    network().nextSeq(),
                    clockMillis.getAsLong(),
                    reason);
            port.replyToInboundConnection(message, reject);
            port.outbound(reject);
            return;
        }

        // Only the first peer should clean up stale lobby rows left by a previous session. Once
        // multi-peer capacity is explicitly enabled, accepting a second guest must not delete the
        // first guest's ready/phase row or cancel their countdown.
        boolean firstPeer = session().peerRegistry().size() == 0;
        if (firstPeer) {
            port.forgetDepartedGuestLobbyRows(guest.playerId(),
                    "the host is starting a fresh lobby membership round");
        }
        if(retry)admittedLobbyConnections.entrySet().removeIf(e->sender.equals(e.getValue()));
        else session().hostAcceptGuest(guest, peerCapacity);
        admittedLobbyConnections.put(port.dispatchGeneration(), guest.playerId());
        while (admittedLobbyConnections.size() > 12) {
            admittedLobbyConnections.remove(admittedLobbyConnections.keySet().iterator().next());
        }
        CoopMessages.Message accept = CoopMessages.lobbyAccept(
                network().nextSeq(),
                clockMillis.getAsLong(),
                session().provisionalLobbyId(),
                session().localPlayerInfo());
        port.replyToInboundConnection(message, accept);
        port.outbound(accept);
        CoopLog.info(logOwner,
                "Coop lobby accepted provisionalLobbyId=" + session().provisionalLobbyId()
                        + " hostPlayerId=" + session().localPlayerId()
                        + " guestPlayerId=" + guest.playerId()
                        + " peerCount=" + session().peerRegistry().size()
                        + "/" + peerCapacity);
    }


    /**
     * Host side of the password gate. Returns true when the hello may proceed to the accept path.
     *
     * <p>The flow exists in this shape because {@code LOBBY_HELLO} is the <em>first</em> message on a
     * fresh connection: there is no host-issued id yet for a proof to be bound to, so the proof
     * cannot ride the first hello. The host answers a challenge carrying a fresh nonce instead,
     * without touching {@link CoopSessionState} — no slot is taken, so an attacker spraying guesses
     * cannot occupy the session while it guesses — and the guest sends a <em>second</em> hello with
     * {@code SHA-256(password + nonce)}. A wrong proof gets the ordinary {@code LOBBY_REJECT} and the
     * connection is dropped, which puts the guesser back at the transport's rate limiter.
     *
     * <p>With no password configured this method returns true immediately and the wire is
     * byte-identical to the pre-20.4 build: no challenge, no extra field, no extra round trip.
     */
    boolean checkLobbyPassword(CoopMessages.Message message) {
        return passwordGate(message,CoopMessages::parseLobbyProof,this::rejectLobbyPassword);
    }

    private void rejectLobbyPassword(CoopMessages.Message message) {

        CoopMessages.Message reject = CoopMessages.lobbyReject(
                network().nextSeq(), clockMillis.getAsLong(), LOBBY_REJECT_PASSWORD);
        port.replyToInboundConnection(message, reject);
        port.outbound(reject);
        // Push the reject onto the wire before the socket goes, then close: leaving the connection
        // open would let one guesser hold the single v1 slot open indefinitely.
        network().flushOutbound();
        network().removePeerConnection(port.dispatchGeneration(), message.senderId(), LOBBY_REJECT_PASSWORD);
        // DEBUG, not WARN (red-team A3): this line is one per guess, i.e. written by the attacker.
        // The once-per-cooldown WARN in CoopNetService is the one a log reader wants.
        CoopLog.debug(logOwner, "Coop lobby rejected a guest with the wrong password"
                + " and closed the connection");
    }
    /**
     * Host side of the password gate on the <em>resume</em> path (red-team A2).
     *
     * <p>A {@code SESSION_RESUME_REQUEST} carries a session id and a player id, both of which
     * travelled in cleartext on the connection that just died. Without this, a captured request
     * replays: an attacker who watched the lobby can wait for a blip and take the session, and on a
     * password-protected host the password never enters the exchange at all. It is the same
     * challenge/nonce/proof round {@code LOBBY_HELLO} already runs, deliberately reusing
     * {@code LOBBY_CHALLENGE} rather than inventing a second protocol.
     *
     * <p>A host with no password configured returns true immediately and the resume exchange is
     * byte-identical to the pre-fix build.
     *
     * @return true when the request may proceed to the coordinator's identity check
     */
    boolean checkResumePassword(CoopMessages.Message message) {
        return passwordGate(message,CoopMessages::parseResumeProof,this::rejectResumePassword);
    }

    private void rejectResumePassword(CoopMessages.Message message) {
        CoopMessages.Message reject = CoopMessages.sessionResumeReject(
                session().sessionId(), network().nextSeq(), clockMillis.getAsLong(),
                LOBBY_REJECT_PASSWORD);
        port.replyToInboundConnection(message, reject);
        port.outbound(reject);
        network().flushOutbound();
        network().removePeerConnection(port.dispatchGeneration(), message.senderId(), LOBBY_REJECT_PASSWORD);
        // Marker only, and deliberately after the drop: whoever failed the proof is not necessarily
        // the partner, and the host's grace window is still running for the one that is.
        port.noteResumePasswordFailure();
    }
    /** Mints a nonce and sends the challenge; shared by the hello and resume gates. */
    void issueLobbyChallenge(CoopMessages.Message message) {
        String nonce = newLobbyNonce();
        if (network().peerCapacity() > 1) {
            peerLobbyNonces.put(port.dispatchGeneration(), nonce);
            while (peerLobbyNonces.size() > 12) {
                peerLobbyNonces.remove(peerLobbyNonces.keySet().iterator().next());
            }
        } else {
            pendingLobbyNonce = nonce;
        }
        sendLobbyChallenge(message, nonce);
    }

    private void sendLobbyChallenge(CoopMessages.Message message, String nonce) {
        CoopMessages.Message challenge = CoopMessages.lobbyChallenge(
                network().nextSeq(), clockMillis.getAsLong(), nonce);
        port.replyToInboundConnection(message, challenge);
        port.outbound(challenge);
    }


    /**
     * Constant-time proof check against the nonce this host issued, consuming it either way. A proof
     * arriving with no outstanding challenge is a replay of somebody else's round and fails.
     */
    String lobbyNonce(CoopMessages.Message message) {
        return network().peerCapacity() > 1 ? peerLobbyNonces.get(port.dispatchGeneration())
                : pendingLobbyNonce;
    }


    boolean verifyPasswordProof(CoopMessages.Message message, String proof) {
        String nonce = lobbyNonce(message);
        String expected = CoopMessages.passwordProof(lobbyPassword,
                nonce == null ? "" : nonce);
        boolean accepted = nonce != null && java.security.MessageDigest.isEqual(
                expected.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                proof.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        if (network().peerCapacity() > 1) {
            peerLobbyNonces.remove(port.dispatchGeneration());
        } else {
            pendingLobbyNonce = null;
        }
        return accepted;
    }


    /**
     * Guest side: answer the challenge with a second hello — or, while reconnecting, a second resume
     * request (red-team A2), because that is the message the host is waiting for and a hello during
     * a grace window is answered "session in reconnect grace". A guest with no password configured
     * answers with an empty proof rather than going silent — the reject that comes back is what tells
     * the player why, and silence would look like a hung connection.
     */
    void handleLobbyChallenge(CoopMessages.Message message) {
        if (network().role() != CoopConnectionRole.GUEST) {
            return;
        }
        lobbyChallengeSeen = true;
        String nonce = CoopMessages.parseLobbyChallengeNonce(message);
        if (port.guestReconnecting()) {
            port.answerResumeChallenge(nonce);
            return;
        }
        if (lobbyPassword.isEmpty()) {
            CoopLog.warn(logOwner, "Coop host asked for a lobby password and none is"
                    + " configured here; launch with -D" + CoopNetStartupConfig.PASSWORD_PROPERTY
                    + "=<the host's password>. This connection will be rejected.");
        }
        CoopMessages.Message hello = CoopMessages.lobbyHello(
                network().nextSeq(),
                clockMillis.getAsLong(),
                session().localPlayerInfo(),
                lobbyPassword.isEmpty() ? "" : CoopMessages.passwordProof(lobbyPassword, nonce));
        network().send(hello);
        port.outbound(hello);
    }


    String newLobbyNonce() {
        byte[] bytes = new byte[8];
        lobbyNonceSource.nextBytes(bytes);
        StringBuilder nonce = new StringBuilder(16);
        for (byte b : bytes) {
            nonce.append(Character.forDigit((b >>> 4) & 0x0f, 16));
            nonce.append(Character.forDigit(b & 0x0f, 16));
        }
        return nonce.toString();
    }


    /** Launch-time read, defaulting to "no password" if the property stack is unusable. */
    String readLobbyPassword() {
        try {
            return CoopNetStartupConfig.passwordFromSystemProperties();
        } catch (RuntimeException ex) {
            CoopLog.warn(logOwner, "Unusable "
                    + CoopNetStartupConfig.PASSWORD_PROPERTY + "; hosting without a password", ex);
            return "";
        }
    }


    void handleLobbyAccept(CoopMessages.Message message) {
        if (network().role() != CoopConnectionRole.GUEST) {
            return;
        }
        if (!lobbyPassword.isEmpty() && !lobbyChallengeSeen && !lobbyPasswordUnusedWarned) {
            lobbyPasswordUnusedWarned = true;
            CoopLog.warn(logOwner, "Coop host did not ask for a password; the one configured"
                    + " here was not used. The session is unprotected on the host's port.");
        }

        CoopMessages.Payload payload = CoopMessages.payload(message);
        CoopPlayerInfo host = new CoopPlayerInfo(
                payload.requiredString("hostPlayerId"),
                payload.requiredString("hostName"));
        session().guestAcceptLobby(
                payload.requiredString("provisionalLobbyId"),
                host);
        CoopLog.info(logOwner,
                "Coop lobby connected provisionalLobbyId=" + session().provisionalLobbyId()
                        + " hostPlayerId=" + session().remotePlayerId()
                        + " guestPlayerId=" + session().localPlayerId());
    }


    /**
     * Guest side of {@code LOBBY_REJECT}, in two flavours (F4).
     *
     * <p>A <b>password</b> reject is terminal for this launch: the password is a JVM property read at
     * startup, so no amount of retrying can turn it into an accept, and every retry costs the host a
     * connection slot and pushes its proof throttle further out (three failures buy a 30 s silent
     * refusal, doubling to 10 minutes). The connect loop stops, one WARN says what to do about it,
     * and the reason reaches the HUD line and the campaign feed — before this, the only symptom a
     * player saw was a guest that never connected and never said why.
     *
     * <p>Every other reason — "Lobby already has a guest", a seed or handshake mismatch, the grace
     * window's {@link CoopReconnectCoordinator#LOBBY_REJECT_IN_GRACE} — is retryable, because the
     * host's answer can change without either side relaunching. Those keep the retry loop but back it
     * off to 5 s; a plain TCP drop with no reject still retries at 500 ms.
     *
     * <p>A fresh process without a lease must wait for the campaign reservation to expire.
     */
    void handleLobbyReject(CoopMessages.Message message) {
        // Parse once: the second parse used to run after guestRejectLobby had already changed state,
        // so a malformed payload threw from the log line rather than the state transition.
        String reason = CoopMessages.requiredPayloadString(message, "reason");
        if (network().role() != CoopConnectionRole.GUEST) {
            CoopLog.warn(logOwner, "Coop lobby rejected: " + reason);
            return;
        }
        if (CoopSessionState.HOST_ID_CONFLICT.equals(reason)
                && session().sessionId() == null && session().remotePlayerId() == null
                && session().localPlayerId().equals(message.senderId())) {
            session().guestRejectLobby(reason, true);
            network().stopReconnecting(reason);
            return;
        }
        if (LOBBY_REJECT_PASSWORD.equals(reason)) {
            session().guestRejectLobby(LOBBY_REJECT_PASSWORD_HELP, true);
            network().stopReconnecting(LOBBY_REJECT_PASSWORD);
            CoopLog.warn(logOwner, "Coop lobby rejected: the host's lobby password did not"
                    + " match. Not retrying; relaunch this client with -D"
                    + CoopNetStartupConfig.PASSWORD_PROPERTY + "=<the host's password>.");
            coop.ui.CoopFeed.post("联机：大厅密码不正确。请使用房主提供的密码重新启动加入者端。",
                    FEED_WARN_COLOR);
            port.noteEvent("联机：大厅密码不正确，请使用房主提供的密码重新启动加入者端。");
            return;
        }
        session().guestRejectLobby(reason);
        if (!port.guestReconnecting()) {
            network().noteLobbyRejected();
        }
        CoopLog.warn(logOwner, "Coop lobby rejected: " + reason);
    }


    /**
     * Resolves the authenticated host-side peer for a message. A missing envelope sender is accepted
     * only for the original one-peer compatibility path; an explicit unknown sender never inherits
     * the primary guest's identity.
     */
    String registeredHostPeerId(CoopMessages.Message message) {
        if (message == null || network().role() != CoopConnectionRole.HOST) {
            return null;
        }
        String senderId = message.senderId();
        if (senderId == null || senderId.trim().isEmpty()) {
            senderId = session().remotePlayerId();
        }
        if (senderId == null || senderId.trim().isEmpty()) {
            return null;
        }
        if (network().hasOtherPeerConnection(port.dispatchGeneration(), senderId)
                && !network().isPeerConnectionProven(port.dispatchGeneration(), senderId)
                && !senderId.equals(admittedLobbyConnections.get(port.dispatchGeneration()))) return null;
        coop.session.CoopPeerSessionRegistry.PeerSnapshot peer =
                session().peerRegistry().find(senderId).orElse(null);
        return peer != null && peer.status() == coop.session.CoopPeerSessionRegistry.Status.CONNECTED
                ? senderId : null;
    }


    private CoopNetService network() { return port.network(); }
    private CoopSessionState session() { return port.session(); }
    /** The same credential gate serves hello/resume; only the failed-proof protocol action varies. */
    private boolean passwordGate(CoopMessages.Message message,
                                 java.util.function.Function<CoopMessages.Message,String> proofReader,
                                 java.util.function.Consumer<CoopMessages.Message> reject) {
        if(lobbyPassword.isEmpty())return true;
        java.net.InetAddress peer=network().pinnedPeerAddress(port.dispatchGeneration(),message.senderId());
        if(network().isProofThrottled(peer))return false;
        String proof=proofReader.apply(message);
        if (proof.isEmpty()) {
            String nonce = lobbyNonce(message);
            if (nonce == null) {
                issueLobbyChallenge(message);
                return false;
            }
            // A retry without a proof can mean that the challenge itself was lost.
            // An explicit empty or incorrect answer still goes through password rejection.
            if (message.type() == CoopMessages.Type.SESSION_RESUME_REQUEST
                    && !CoopMessages.payload(message).raw().containsKey("proof")) {
                sendLobbyChallenge(message, nonce);
                return false;
            }
        }
        if(verifyPasswordProof(message,proof))return true;
        network().noteFailedProof(peer);
        reject.accept(message);
        return false;
    }
    void resetHello() { lobbyHelloSent=false; }
    void dropResetRound() { lobbyHelloSent=false;pendingLobbyNonce=null;lobbyChallengeSeen=false; }
    void clearPrimaryChallenge() { pendingLobbyNonce=null;lobbyChallengeSeen=false; }
    void endSessionAdmission() { admittedLobbyConnections.clear(); }
    boolean hasPassword() { return !lobbyPassword.isEmpty(); }
    void setPasswordForTest(String password) { lobbyPassword=password==null?"":password.trim(); }
    void warnIfResumePasswordEmpty() {
        if(lobbyPassword.isEmpty())CoopLog.warn(logOwner,"Coop host asked for a lobby password to resume and none"
                +" is configured here; launch with -D"+CoopNetStartupConfig.PASSWORD_PROPERTY
                +"=<the host's password>. This resume will be rejected.");
    }
    String resumePasswordProof(String nonce) {
        return lobbyPassword.isEmpty()?"":CoopMessages.passwordProof(lobbyPassword,nonce);
    }
    String admittedPlayerId(long generation) { return admittedLobbyConnections.get(generation); }
}
