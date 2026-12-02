package coop.compat;

import coop.net.CoopMessages;

/** Guest-side, read-only latest-wins mirror. This class deliberately performs no world writes. */
public final class CoopNexerelinDiplomacyReplica {
    public enum Outcome {
        ACCEPTED, WRONG_TYPE, WRONG_SESSION, WRONG_SENDER, WRONG_AUTHORITY,
        INVALID_BODY, INVALID_RECEIVE_TIME, STALE_TICK
    }

    public record Result(Outcome outcome, CoopNexerelinDiplomacySnapshot snapshot) { }

    /** Three missed 15-second polls make the mirror unavailable rather than silently stale. */
    public static final long DEFAULT_MAX_AGE_MILLIS = 45_000L;

    private String sessionId;
    private String authorityPlayerId;
    private long latestTick = -1L;
    private long receivedAtMillis = -1L;
    private CoopNexerelinDiplomacySnapshot latest;

    /**
     * Accept a host-authored snapshot. {@code receivedAtMillis} must come from the guest's local
     * monotonic-ish clock, never from the untrusted remote message timestamp. The session and first
     * authenticated authority are pinned until {@link #reset()} or an explicitly new session.
     */
    public synchronized Result accept(String expectedSessionId, String authenticatedHostPlayerId,
                                      CoopMessages.Message message, long receivedAtMillis) {
        if (sessionId != null && !sessionId.equals(expectedSessionId)) {
            reset();
        }
        if (sessionId != null && sessionId.equals(expectedSessionId)
                && authorityPlayerId != null && !authorityPlayerId.equals(authenticatedHostPlayerId)) {
            // A host identity change without a session transition is not a host migration protocol.
            // Clear the visible mirror even when the incoming payload is from the old host and would
            // otherwise fail sender validation first. Keep the original authority pin until reset.
            clearLatestPreservingFence();
            return new Result(Outcome.WRONG_AUTHORITY, null);
        }
        if (message == null || message.type() != CoopMessages.Type.NEX_DIPLOMACY_SNAPSHOT) {
            return new Result(Outcome.WRONG_TYPE, null);
        }
        if (blank(expectedSessionId) || !expectedSessionId.equals(message.sessionId())) {
            return new Result(Outcome.WRONG_SESSION, null);
        }
        if (blank(authenticatedHostPlayerId) || !authenticatedHostPlayerId.equals(message.senderId())) {
            return new Result(Outcome.WRONG_SENDER, null);
        }
        if (receivedAtMillis < 0L) {
            return new Result(Outcome.INVALID_RECEIVE_TIME, null);
        }

        final CoopNexerelinDiplomacySnapshot decoded;
        try {
            decoded = CoopNexerelinDiplomacyCodec.decode(CoopMessages.parseNexDiplomacySnapshot(message));
        } catch (RuntimeException ex) {
            return new Result(Outcome.INVALID_BODY, null);
        }
        if (decoded.authorityTick() <= latestTick) {
            return new Result(Outcome.STALE_TICK, null);
        }
        sessionId = expectedSessionId;
        authorityPlayerId = authenticatedHostPlayerId;
        latestTick = decoded.authorityTick();
        receivedAtMillis = Math.max(receivedAtMillis, 0L);
        this.receivedAtMillis = receivedAtMillis;
        latest = decoded;
        return new Result(Outcome.ACCEPTED, decoded);
    }

    /** Compatibility helper for model-only callers; production must provide local receive time. */
    public synchronized Result accept(String expectedSessionId, String authenticatedHostPlayerId,
                                      CoopMessages.Message message) {
        return accept(expectedSessionId, authenticatedHostPlayerId, message, System.currentTimeMillis());
    }

    /** Returns the mirror only while it is fresh; expiration preserves the tick replay fence. */
    public synchronized CoopNexerelinDiplomacySnapshot latest(long nowMillis, long maxAgeMillis) {
        expireIfStale(nowMillis, maxAgeMillis);
        return latest;
    }

    /** Receive time for diagnostics, or -1 if no mirror is currently available. */
    public synchronized long latestReceivedAtMillis(long nowMillis, long maxAgeMillis) {
        expireIfStale(nowMillis, maxAgeMillis);
        return latest == null ? -1L : receivedAtMillis;
    }

    public synchronized long latestTick() {
        return latestTick;
    }

    public synchronized boolean isFresh(long nowMillis, long maxAgeMillis) {
        expireIfStale(nowMillis, maxAgeMillis);
        return latest != null;
    }

    /** Full lifecycle reset: clears session/authority identity and replay fence. */
    public synchronized void reset() {
        sessionId = null;
        authorityPlayerId = null;
        latestTick = -1L;
        receivedAtMillis = -1L;
        latest = null;
    }

    private void expireIfStale(long nowMillis, long maxAgeMillis) {
        if (nowMillis < 0L || maxAgeMillis <= 0L) {
            throw new IllegalArgumentException("clock must be non-negative and maxAge must be positive");
        }
        if (latest == null) return;
        long age = nowMillis - receivedAtMillis;
        if (age < 0L || age > maxAgeMillis) {
            clearLatestPreservingFence();
        }
    }

    private void clearLatestPreservingFence() {
        latest = null;
        receivedAtMillis = -1L;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
