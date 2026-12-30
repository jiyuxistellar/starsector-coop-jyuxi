package coop.session;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static coop.util.CoopText.requireText;

/**
 * Per-peer lifecycle state for the V1 multi-guest session runtime.
 *
 * <p>The V1 runtime supports up to three remote guest seats, for four total players including the
 * host. Each remote player has an independent connection status, handshake result and
 * seed-lock record rather than sharing the legacy singleton compatibility fields on
 * {@link CoopSessionState}. Keeping the model separate lets lifecycle policy be exercised without
 * the Starsector engine.
 *
 * <p><b>This class alone does not enable multiplayer.</b> The transport, message dispatch, player-fleet
 * mirrors, pause arbitration, guest-originated world mutations and reconnect handling must all use
 * the same authenticated player IDs. The production caller supplies the configured capacity, which
 * is clamped by {@link coop.net.CoopNetStartupConfig#MAX_GUESTS_V1}; the target capacity of four
 * guests is reserved for a future five-player mode and is not enabled by this V1 registry default.
 *
 * <p>Iteration order is join order. Snapshots are immutable copies; callers never receive the
 * registry's mutable peer rows.
 */
public final class CoopPeerSessionRegistry {
    /** Four remote players plus the host gives the requested five-player target. */
    public static final int MAX_GUESTS_TARGET = 4;

    public enum Status {
        CONNECTED,
        RECONNECTING,
        DISCONNECTED
    }

    /** Immutable view of a peer's independent session lifecycle. */
    public record PeerSnapshot(
            String playerId,
            String name,
            Status status,
            boolean handshakeValidated,
            String sessionId,
            String peerSessionId,
            Long seedLong,
            String seedString,
            String sectorFingerprint,
            boolean seedLockConfirmed) {
        public PeerSnapshot {
            playerId = requireText(playerId, "playerId");
            name = requireText(name, "name");
            status = Objects.requireNonNull(status, "status");
        }

        /** True only after this peer has acknowledged the lock, not merely after it was sent. */
        public boolean seedLocked() {
            return seedLockConfirmed && seedLong != null && seedString != null && sectorFingerprint != null;
        }

        /** Whether a lock offer has been recorded, even if its ACK has not arrived yet. */
        public boolean hasSeedLockOffer() {
            return seedLong != null && seedString != null && sectorFingerprint != null;
        }
    }

    private static final class Peer {
        private String name;
        private Status status = Status.CONNECTED;
        private boolean handshakeValidated;
        private String sessionId;
        /** Fresh host-issued lease for this peer connection; never shared with another visitor. */
        private String peerSessionId;
        private Long seedLong;
        private String seedString;
        private String sectorFingerprint;
        private boolean seedLockConfirmed;

        private Peer(String name) {
            this.name = name;
        }

        private PeerSnapshot snapshot(String playerId) {
            return new PeerSnapshot(playerId, name, status, handshakeValidated, sessionId, peerSessionId,
                    seedLong, seedString, sectorFingerprint, seedLockConfirmed);
        }

        private void clearSeedLock() {
            seedLong = null;
            seedString = null;
            sectorFingerprint = null;
            seedLockConfirmed = false;
        }
    }

    private final int capacity;
    private long membershipVersion;

    /** Local admission/removal revision. A retry or lease change is not a new member. */
    public synchronized long membershipVersion() { return membershipVersion; }
    private final LinkedHashMap<String, Peer> peers = new LinkedHashMap<>();

    public CoopPeerSessionRegistry() {
        this(coop.net.CoopNetStartupConfig.MAX_GUESTS_V1);
    }

    /**
     * @param capacity number of remote peer slots, from 1 through the five-player target of 4
     */
    public CoopPeerSessionRegistry(int capacity) {
        if (capacity < 1 || capacity > MAX_GUESTS_TARGET) {
            throw new IllegalArgumentException("capacity must be in range 1.." + MAX_GUESTS_TARGET);
        }
        this.capacity = capacity;
    }

    /** Whether a new peer can be registered, or an existing peer can reconnect in its reserved slot. */
    public synchronized boolean canRegister(String playerId) {
        String id = normalizeId(playerId);
        return peers.containsKey(id) || peers.size() < capacity;
    }

    /**
     * Registers a peer or refreshes the display name/status of an existing peer. Re-registering an
     * existing ID models reconnection: its handshake and seed lock survive until a new session ID is
     * explicitly accepted.
     *
     * @return false when this is a new peer and the registry is full
     */
    public synchronized boolean register(CoopPlayerInfo player) {
        Objects.requireNonNull(player, "player");
        Peer existing = peers.get(player.playerId());
        if (existing != null) {
            existing.name = player.name();
            existing.status = Status.CONNECTED;
            return true;
        }
        if (peers.size() >= capacity) {
            return false;
        }
        peers.put(player.playerId(), new Peer(player.name()));
        membershipVersion++;
        return true;
    }

    /** Starts a fresh accepted handshake for one known peer. */
    public synchronized void markHandshakeValidated(String playerId, String acceptedSessionId) {
        markHandshakeValidated(playerId,acceptedSessionId,UUID.randomUUID().toString());
    }

    synchronized void markHandshakeValidated(String playerId,String acceptedSessionId,String issuedLease) {
        Peer peer = requirePeer(playerId);
        String id = requireText(acceptedSessionId, "sessionId");
        if (!Objects.equals(peer.sessionId, id)) {
            peer.clearSeedLock();
        }
        peer.sessionId = id;
        // A fresh accepted handshake gets a unique connection lease even when the canonical
        // campaign session is shared with all other peers. Queued input from the prior connection
        // can therefore never be replayed after reconnecting under the same player ID.
        peer.peerSessionId = requireText(issuedLease, "issuedLease");
        peer.handshakeValidated = true;
        peer.status = Status.CONNECTED;
    }

    /**
     * Records a host's seed-lock offer for this peer without yet treating the peer as ready.
     * The roster/motion relay must wait for {@link #confirmSeedLock(String)}; otherwise an ACK
     * lost in transit could make a peer eligible for gameplay before it has accepted the campaign.
     */
    public synchronized void recordSeedLockOffer(String playerId, long seedLong, String seedString,
                                                 String sectorFingerprint) {
        Peer peer = requirePeer(playerId);
        requireHandshake(peer);
        String checkedSeedString = requireText(seedString, "seedString");
        String checkedFingerprint = requireText(sectorFingerprint, "sectorFingerprint");
        boolean sameOffer = peer.seedLong != null
                && peer.seedLong == seedLong
                && Objects.equals(peer.seedString, checkedSeedString)
                && Objects.equals(peer.sectorFingerprint, checkedFingerprint);
        peer.seedLong = seedLong;
        peer.seedString = checkedSeedString;
        peer.sectorFingerprint = checkedFingerprint;
        if (!sameOffer) {
            peer.seedLockConfirmed = false;
        }
    }

    /** Records that this peer independently matched the campaign seed and sector fingerprint. */
    public synchronized void recordSeedLock(String playerId, long seedLong, String seedString,
                                            String sectorFingerprint) {
        recordSeedLockOffer(playerId, seedLong, seedString, sectorFingerprint);
        confirmSeedLock(playerId);
    }

    /**
     * Confirms receipt of the offer after an authenticated seed-lock ACK, or after a guest has
     * locally matched the host's seed and fingerprint. Returns false when no offer exists.
     */
    public synchronized boolean confirmSeedLock(String playerId) {
        Peer peer = peers.get(normalizeId(playerId));
        if (peer == null || !peer.handshakeValidated || peer.sessionId == null
                || peer.seedLong == null || peer.seedString == null || peer.sectorFingerprint == null) {
            return false;
        }
        peer.seedLockConfirmed = true;
        return true;
    }

    private static void requireHandshake(Peer peer) {
        if (!peer.handshakeValidated || peer.sessionId == null) {
            throw new IllegalStateException("Seed lock requires an accepted peer handshake");
        }
    }

    /** Marks one link as reconnecting without disturbing the state of the other peers. */
    public synchronized boolean markReconnecting(String playerId) {
        Peer peer = peers.get(normalizeId(playerId));
        if (peer == null || peer.status == Status.RECONNECTING) {
            return false;
        }
        peer.status = Status.RECONNECTING;
        return true;
    }

    /** Marks a peer as disconnected while retaining its reserved slot for a reconnect grace window. */
    public synchronized boolean markDisconnected(String playerId) {
        Peer peer = peers.get(normalizeId(playerId));
        if (peer == null || peer.status == Status.DISCONNECTED) {
            return false;
        }
        peer.status = Status.DISCONNECTED;
        return true;
    }

    /** Removes one peer after its reconnect grace expires or the host rejects the membership. */
    public synchronized boolean remove(String playerId) {
        if (peers.remove(normalizeId(playerId)) == null) return false;
        membershipVersion++;
        return true;
    }

    public synchronized Optional<PeerSnapshot> find(String playerId) {
        Peer peer = peers.get(normalizeId(playerId));
        return peer == null ? Optional.empty() : Optional.of(peer.snapshot(normalizeId(playerId)));
    }

    /** Returns the current per-peer handshake lease, or null for an unknown/unhandshaken peer. */
    public synchronized String peerSessionId(String playerId) {
        Peer peer = peers.get(normalizeId(playerId));
        return peer == null || !peer.handshakeValidated ? null : peer.peerSessionId;
    }

    /** Immutable list in join order. */
    public synchronized List<PeerSnapshot> snapshot() {
        List<PeerSnapshot> result = new ArrayList<>(peers.size());
        for (Map.Entry<String, Peer> entry : peers.entrySet()) {
            result.add(entry.getValue().snapshot(entry.getKey()));
        }
        return Collections.unmodifiableList(result);
    }

    public synchronized int size() {
        return peers.size();
    }

    public synchronized int connectedCount() {
        int count = 0;
        for (Peer peer : peers.values()) {
            if (peer.status == Status.CONNECTED) {
                count++;
            }
        }
        return count;
    }

    public synchronized boolean isFull() {
        return peers.size() >= capacity;
    }

    public int capacity() {
        return capacity;
    }

    public synchronized void clear() {
        if (!peers.isEmpty()) membershipVersion++;
        peers.clear();
    }

    private Peer requirePeer(String playerId) {
        String id = normalizeId(playerId);
        Peer peer = peers.get(id);
        if (peer == null) {
            throw new IllegalArgumentException("Unknown peer: " + id);
        }
        return peer;
    }

    private static String normalizeId(String playerId) {
        return requireText(playerId, "playerId");
    }
}
