package coop.compat;

import coop.net.CoopMessages;

/** Guest-side latest-wins mirror for ground-battle summaries; it never creates units or writes battle state. */
public final class CoopNexerelinGroundBattleReplica {
    public enum Outcome { ACCEPTED, WRONG_TYPE, WRONG_SESSION, WRONG_SENDER, WRONG_AUTHORITY, INVALID_BODY, INVALID_RECEIVE_TIME, STALE_TICK }
    public record Result(Outcome outcome, CoopNexerelinGroundBattleSnapshot snapshot) { }
    public static final long DEFAULT_MAX_AGE_MILLIS = 45_000L;

    private String sessionId;
    private String authorityPlayerId;
    private long latestTick = -1L;
    private long receivedAtMillis = -1L;
    private CoopNexerelinGroundBattleSnapshot latest;

    public synchronized Result accept(String expectedSessionId, String authenticatedHostPlayerId,
                                      CoopMessages.Message message, long localReceiveTimeMillis) {
        if (sessionId != null && !sessionId.equals(expectedSessionId)) reset();
        if (sessionId != null && authorityPlayerId != null && !authorityPlayerId.equals(authenticatedHostPlayerId)) {
            clearVisiblePreservingFence();
            return new Result(Outcome.WRONG_AUTHORITY, null);
        }
        if (message == null || message.type() != CoopMessages.Type.NEX_GROUND_BATTLE_SNAPSHOT) {
            return new Result(Outcome.WRONG_TYPE, null);
        }
        if (blank(expectedSessionId) || !expectedSessionId.equals(message.sessionId())) return new Result(Outcome.WRONG_SESSION, null);
        if (blank(authenticatedHostPlayerId) || !authenticatedHostPlayerId.equals(message.senderId())) return new Result(Outcome.WRONG_SENDER, null);
        if (localReceiveTimeMillis < 0) return new Result(Outcome.INVALID_RECEIVE_TIME, null);
        final CoopNexerelinGroundBattleSnapshot decoded;
        try { decoded = CoopNexerelinGroundBattleCodec.decode(CoopMessages.parseNexGroundBattleSnapshot(message)); }
        catch (RuntimeException ex) { return new Result(Outcome.INVALID_BODY, null); }
        if (decoded.authorityTick() <= latestTick) return new Result(Outcome.STALE_TICK, null);
        sessionId = expectedSessionId;
        authorityPlayerId = authenticatedHostPlayerId;
        latestTick = decoded.authorityTick();
        receivedAtMillis = localReceiveTimeMillis;
        latest = decoded;
        return new Result(Outcome.ACCEPTED, decoded);
    }

    public synchronized CoopNexerelinGroundBattleSnapshot latest(long nowMillis, long maxAgeMillis) {
        if (nowMillis < 0 || maxAgeMillis <= 0) throw new IllegalArgumentException("invalid freshness window");
        if (latest != null && (nowMillis < receivedAtMillis || nowMillis - receivedAtMillis > maxAgeMillis)) {
            clearVisiblePreservingFence();
        }
        return latest;
    }

    public synchronized long latestTick() { return latestTick; }

    public synchronized void reset() {
        sessionId = null;
        authorityPlayerId = null;
        latestTick = -1L;
        receivedAtMillis = -1L;
        latest = null;
    }

    private void clearVisiblePreservingFence() { latest = null; receivedAtMillis = -1L; }
    private static boolean blank(String value) { return value == null || value.isBlank(); }
}
