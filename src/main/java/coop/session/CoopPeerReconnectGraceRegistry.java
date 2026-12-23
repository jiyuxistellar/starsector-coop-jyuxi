package coop.session;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Independent reconnect windows for host-side guest peers.
 *
 * <p>The legacy {@code CoopReconnectCoordinator} remains responsible for the original primary link
 * and its world-pause/dialog semantics. This registry is deliberately peer-local: a secondary peer
 * may reconnect or expire without extending, ending, or clearing another peer's window. It is a
 * lifecycle ledger, not permission to resume by itself; callers must also validate the live TCP
 * sender binding, session, and peer-session lease before accepting a resume.
 */
public final class CoopPeerReconnectGraceRegistry {
    public static final long MAX_WINDOW_MILLIS = coop.net.CoopNetStartupConfig.MAX_RECONNECT_GRACE_SECONDS * 1000L;

    public enum ResumeDecision {
        ACCEPT,
        REJECT_NOT_WAITING,
        REJECT_EXPIRED,
        REJECT_SESSION_MISMATCH,
        REJECT_PLAYER_MISMATCH,
        REJECT_LEASE_MISMATCH
    }

    public record Window(String playerId, String sessionId, String peerSessionId,
                         long openedAtMillis, long expiresAtMillis, long attachGeneration) {
        public Window {
            playerId = requireText(playerId, "playerId");
            sessionId = requireText(sessionId, "sessionId");
            peerSessionId = requireText(peerSessionId, "peerSessionId");
            if (expiresAtMillis < openedAtMillis) {
                throw new IllegalArgumentException("expiresAtMillis precedes openedAtMillis");
            }
        }

        public long remainingMillis(long nowMillis) {
            return Math.max(0L, expiresAtMillis - nowMillis);
        }
    }

    private final long graceMillis;
    private final LinkedHashMap<String, Window> windows = new LinkedHashMap<>();

    public CoopPeerReconnectGraceRegistry(long graceMillis) {
        this.graceMillis = Math.min(MAX_WINDOW_MILLIS, Math.max(0L, graceMillis));
    }

    /** Opens one window per peer. A repeated drop cannot reset or extend the existing deadline. */
    public synchronized Optional<Window> begin(String playerId, String sessionId, String peerSessionId,
                                                long nowMillis, long attachGeneration) {
        if (graceMillis == 0L) return Optional.empty();
        return Optional.of(recordDrop(playerId, sessionId, peerSessionId, nowMillis, attachGeneration));
    }

    /** Include a due-only record when G=0, consumed by the same expiry path as positive windows. */
    synchronized Window recordDrop(String playerId, String sessionId, String peerSessionId,
                                   long nowMillis, long attachGeneration) {
        String player = requireText(playerId, "playerId");
        String session = requireText(sessionId, "sessionId");
        String lease = requireText(peerSessionId, "peerSessionId");
        // A due window must go through expire(), even when a duplicate drop is queued first.
        Window existing = windows.get(player);
        if (existing != null) return existing;
        long expiry = safeAdd(nowMillis, graceMillis);
        Window created = new Window(player, session, lease, nowMillis, expiry, attachGeneration);
        windows.put(player, created);
        return created;
    }

    public synchronized Optional<Window> find(String playerId) {
        return Optional.ofNullable(windows.get(normalize(playerId)));
    }

    public synchronized long remainingMillis(String playerId, long nowMillis) {
        Window window = windows.get(normalize(playerId));
        return window == null ? 0L : window.remainingMillis(nowMillis);
    }

    public synchronized boolean active(String playerId, long nowMillis) {
        return remainingMillis(playerId, nowMillis) > 0L;
    }

    public synchronized ResumeDecision evaluate(String playerId, String sessionId, String peerSessionId,
                                                 long nowMillis) {
        String player = normalize(playerId);
        Window window = windows.get(player);
        if (window == null) return ResumeDecision.REJECT_NOT_WAITING;
        if (window.remainingMillis(nowMillis) <= 0L) return ResumeDecision.REJECT_EXPIRED;
        if (!window.sessionId().equals(normalize(sessionId))) return ResumeDecision.REJECT_SESSION_MISMATCH;
        if (!window.playerId().equals(player)) return ResumeDecision.REJECT_PLAYER_MISMATCH;
        if (!window.peerSessionId().equals(normalize(peerSessionId))) return ResumeDecision.REJECT_LEASE_MISMATCH;
        return ResumeDecision.ACCEPT;
    }

    /** Closes only the named player's window after all network and identity checks have succeeded. */
    public synchronized Optional<Window> resume(String playerId, String sessionId, String oldPeerSessionId,
                                                long nowMillis) {
        if (evaluate(playerId, sessionId, oldPeerSessionId, nowMillis) != ResumeDecision.ACCEPT) {
            return Optional.empty();
        }
        return Optional.ofNullable(windows.remove(normalize(playerId)));
    }

    /**
     * Completes one peer's reconnect only after its connection lease has rotated.
     * The window is consumed only when the original session and old lease still match; another
     * player's grace window is never touched. An unchanged/blank new lease is not a resume.
     */
    public synchronized Optional<Window> completeResumeWithRotatedLease(
            String playerId, String sessionId, String oldPeerSessionId,
            String newPeerSessionId, long nowMillis) {
        String player = normalize(playerId);
        String newLease = normalize(newPeerSessionId);
        if (newLease.isEmpty()) return Optional.empty();
        if (evaluate(player, sessionId, oldPeerSessionId, nowMillis) != ResumeDecision.ACCEPT) {
            return Optional.empty();
        }
        Window window = windows.get(player);
        if (window == null || newLease.equals(window.peerSessionId())) {
            return Optional.empty();
        }
        windows.remove(player);
        return Optional.of(window);
    }

    /** Returns and removes expired windows; other peers remain untouched. */
    public synchronized List<Window> expire(long nowMillis) {
        List<Window> expired = new ArrayList<>();
        windows.entrySet().removeIf(entry -> {
            boolean due = entry.getValue().remainingMillis(nowMillis) <= 0L;
            if (due) expired.add(entry.getValue());
            return due;
        });
        return Collections.unmodifiableList(expired);
    }

    public synchronized Optional<Window> remove(String playerId) {
        return Optional.ofNullable(windows.remove(normalize(playerId)));
    }

    public synchronized Map<String, Window> snapshot() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(windows));
    }

    public synchronized void clear() {
        windows.clear();
    }

    public long graceMillis() {
        return graceMillis;
    }

    private static String requireText(String text, String name) {
        String result = normalize(text);
        if (result.isEmpty()) throw new IllegalArgumentException(name + " must not be blank");
        return result;
    }

    private static String normalize(String text) {
        return text == null ? "" : text.trim();
    }

    private static long safeAdd(long a, long b) {
        if (b > 0 && a > Long.MAX_VALUE - b) return Long.MAX_VALUE;
        if (b < 0 && a < Long.MIN_VALUE - b) return Long.MIN_VALUE;
        return a + b;
    }
}
