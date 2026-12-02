package coop.session;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Tracks READY_STATE reports independently for each remote lobby participant.
 *
 * <p>The old host lobby kept one phase, one ready value and one pending bit for the whole remote
 * side. That happened to work with one visitor, but when a second visitor was admitted its report
 * could overwrite the first visitor's not-yet-applied ready toggle. This registry deliberately
 * contains only wire-reported progress; the authoritative handshake and seed-lock floors continue
 * to come from {@link CoopPeerSessionRegistry.PeerSnapshot}.
 *
 * <p>A monotonically increasing local revision protects the deferred apply edge. If a newer report
 * arrives between reading a snapshot and marking it applied, the newer report stays pending.
 */
public final class CoopLobbyPeerProgressRegistry {
    public record ProgressSnapshot(String playerId, CoopJoinPhase reportedPhase,
                                   boolean reportedReady, boolean pending, long revision) {
        public ProgressSnapshot {
            playerId = normalizePlayerId(playerId);
            Objects.requireNonNull(reportedPhase, "reportedPhase");
            if (revision < 0L) {
                throw new IllegalArgumentException("revision must not be negative");
            }
        }
    }

    private static final class Progress {
        private CoopJoinPhase phase = CoopJoinPhase.LINK_ESTABLISHED;
        private boolean ready;
        private boolean pending;
        private long revision;

        private ProgressSnapshot snapshot(String playerId) {
            return new ProgressSnapshot(playerId, phase, ready, pending, revision);
        }
    }

    private final Map<String, Progress> byPlayer = new LinkedHashMap<>();
    private long nextRevision;

    /** Store the latest report from this player without affecting another player's pending state. */
    public synchronized ProgressSnapshot report(String playerId, CoopJoinPhase phase, boolean ready) {
        String id = normalizePlayerId(playerId);
        Objects.requireNonNull(phase, "phase");
        Progress progress = byPlayer.computeIfAbsent(id, ignored -> new Progress());
        progress.phase = phase;
        progress.ready = ready;
        progress.pending = true;
        progress.revision = ++nextRevision;
        return progress.snapshot(id);
    }

    public synchronized ProgressSnapshot find(String playerId) {
        String id = normalizePlayerId(playerId);
        Progress progress = byPlayer.get(id);
        return progress == null ? null : progress.snapshot(id);
    }

    public synchronized CoopJoinPhase reportedPhase(String playerId) {
        Progress progress = byPlayer.get(normalizePlayerId(playerId));
        return progress == null ? null : progress.phase;
    }

    /**
     * Marks exactly the snapshot the caller applied. Returns false if a newer report is pending or
     * the player no longer has a report, so the caller can retry it on the next lobby tick.
     */
    public synchronized boolean markApplied(String playerId, long expectedRevision) {
        Progress progress = byPlayer.get(normalizePlayerId(playerId));
        if (progress == null || !progress.pending || progress.revision != expectedRevision) {
            return false;
        }
        progress.pending = false;
        return true;
    }

    public synchronized boolean remove(String playerId) {
        return byPlayer.remove(normalizePlayerId(playerId)) != null;
    }

    public synchronized List<ProgressSnapshot> snapshots() {
        List<ProgressSnapshot> result = new ArrayList<>(byPlayer.size());
        for (Map.Entry<String, Progress> entry : byPlayer.entrySet()) {
            result.add(entry.getValue().snapshot(entry.getKey()));
        }
        return Collections.unmodifiableList(result);
    }

    public synchronized int size() {
        return byPlayer.size();
    }

    public synchronized void clear() {
        byPlayer.clear();
        // Deliberately retain nextRevision. An old deferred callback can never coincidentally apply
        // to a new session's report for the same player ID after a whole-lobby reset.
    }

    private static String normalizePlayerId(String playerId) {
        if (playerId == null || playerId.trim().isEmpty()) {
            throw new IllegalArgumentException("playerId must not be blank");
        }
        return playerId.trim();
    }
}
