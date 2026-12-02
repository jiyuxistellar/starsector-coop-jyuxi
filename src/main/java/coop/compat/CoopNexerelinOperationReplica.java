package coop.compat;

import coop.net.CoopMessages;

/** Guest-side latest-wins mirror. It stores summaries only and never creates/modifies Nexerelin Intel. */
public final class CoopNexerelinOperationReplica {
    public enum Outcome { ACCEPTED, WRONG_TYPE, WRONG_SESSION, WRONG_SENDER, WRONG_AUTHORITY, INVALID_BODY, INVALID_RECEIVE_TIME, STALE_TICK }
    public record Result(Outcome outcome, CoopNexerelinOperationSnapshot snapshot) { }

    public static final long DEFAULT_MAX_AGE_MILLIS = 20_000L;
    private String sessionId;
    private String authorityPlayerId;
    private long latestTick = -1L;
    private long receivedAtMillis = -1L;
    private CoopNexerelinOperationSnapshot latest;

    public synchronized Result accept(String expectedSessionId, String authenticatedHostPlayerId,
                                      CoopMessages.Message message, long localReceiveTimeMillis) {
        if (sessionId != null && !sessionId.equals(expectedSessionId)) reset();
        if (sessionId != null && authorityPlayerId != null
                && !authorityPlayerId.equals(authenticatedHostPlayerId)) {
            clearVisibleMirror();
            return new Result(Outcome.WRONG_AUTHORITY, null);
        }
        if (message == null || message.type() != CoopMessages.Type.NEX_OPERATION_INTEL_SNAPSHOT) {
            return new Result(Outcome.WRONG_TYPE, null);
        }
        if (blank(expectedSessionId) || !expectedSessionId.equals(message.sessionId())) return new Result(Outcome.WRONG_SESSION, null);
        if (blank(authenticatedHostPlayerId) || !authenticatedHostPlayerId.equals(message.senderId())) return new Result(Outcome.WRONG_SENDER, null);
        if (localReceiveTimeMillis < 0L) return new Result(Outcome.INVALID_RECEIVE_TIME, null);
        final CoopNexerelinOperationSnapshot decoded;
        try {
            decoded = CoopNexerelinOperationCodec.decode(CoopMessages.parseNexOperationIntelSnapshot(message));
        } catch (RuntimeException ex) {
            return new Result(Outcome.INVALID_BODY, null);
        }
        if (decoded.authorityTick() <= latestTick) return new Result(Outcome.STALE_TICK, null);
        sessionId = expectedSessionId;
        authorityPlayerId = authenticatedHostPlayerId;
        latestTick = decoded.authorityTick();
        receivedAtMillis = localReceiveTimeMillis;
        latest = decoded;
        return new Result(Outcome.ACCEPTED, decoded);
    }

    public synchronized CoopNexerelinOperationSnapshot latest(long nowMillis, long maxAgeMillis) {
        expireIfStale(nowMillis, maxAgeMillis);
        return latest;
    }

    public synchronized boolean isFresh(long nowMillis, long maxAgeMillis) {
        expireIfStale(nowMillis, maxAgeMillis);
        return latest != null;
    }

    public synchronized long latestTick() { return latestTick; }

    public synchronized void reset() {
        sessionId = null;
        authorityPlayerId = null;
        latestTick = -1L;
        receivedAtMillis = -1L;
        latest = null;
    }

    private void expireIfStale(long nowMillis, long maxAgeMillis) {
        if (maxAgeMillis < 0L || nowMillis < 0L || receivedAtMillis < 0L || nowMillis < receivedAtMillis
                || nowMillis - receivedAtMillis > maxAgeMillis) {
            clearVisibleMirror();
        }
    }

    private void clearVisibleMirror() { latest = null; receivedAtMillis = -1L; }
    private static boolean blank(String value) { return value == null || value.isBlank(); }
}
