package coop.combat;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Bounded revision/sequence/idempotence ledger for a single live battle. Game mutations remain in CoopBattleBridge. */
public final class CoopFleetCommandChannel {
    public static final int MAX_PENDING = 32;
    public static final int MAX_CACHED_RESULTS = 128;
    private final ArrayDeque<CoopFleetCommand.Request> pending = new ArrayDeque<>();
    private final Map<String, Long> lastAcceptedSequenceByPlayer = new LinkedHashMap<>();
    private final LinkedHashMap<String, CoopFleetCommand.Result> results = new LinkedHashMap<>();
    private final Map<String, Boolean> inFlight = new LinkedHashMap<>();
    private String sessionId = "";
    private String battleId = "";
    private long revision;

    public synchronized void reset(String sessionId, String battleId) {
        this.sessionId = Objects.requireNonNullElse(sessionId, "");
        this.battleId = Objects.requireNonNullElse(battleId, "");
        revision = 0;
        pending.clear(); lastAcceptedSequenceByPlayer.clear(); results.clear(); inFlight.clear();
    }
    public synchronized long revision() { return revision; }
    /** Re-checks optimistic concurrency immediately before engine mutation, not just at queue admission. */
    public synchronized boolean isCurrentRevision(CoopFleetCommand.Request request) {
        return request != null && sessionId.equals(request.sessionId()) && battleId.equals(request.battleId())
                && request.baseRevision() == revision;
    }
    public synchronized int pendingCount() { return pending.size(); }
    public synchronized CoopFleetCommand.Result cached(String playerId, long sequence) {
        return results.get(key(playerId, sequence));
    }
    public synchronized boolean isPending(String playerId, long sequence) {
        return inFlight.containsKey(key(playerId, sequence));
    }

    /** Admission never mutates the game; it authenticates and queues at most once. */
    public synchronized CoopFleetCommand.Result admit(CoopFleetCommand.Request request,
                                                       String authenticatedPlayerId,
                                                       String expectedSessionId, String expectedBattleId) {
        Objects.requireNonNull(request, "request");
        if (!request.playerId().equals(authenticatedPlayerId)) return result(request, CoopFleetCommand.Code.UNAUTHORIZED, "sender identity mismatch");
        if (!sessionId.equals(expectedSessionId) || !sessionId.equals(request.sessionId())) return result(request, CoopFleetCommand.Code.WRONG_SESSION, "session changed");
        if (!battleId.equals(expectedBattleId) || !battleId.equals(request.battleId())) return result(request, CoopFleetCommand.Code.WRONG_BATTLE, "battle changed");
        String key = key(request.playerId(), request.sequence());
        CoopFleetCommand.Result old = results.get(key);
        if (old != null) return old;
        if (inFlight.containsKey(key)) return result(request, CoopFleetCommand.Code.BUSY, "request already queued");
        long last = lastAcceptedSequenceByPlayer.getOrDefault(request.playerId(), 0L);
        if (request.sequence() <= last) return result(request, CoopFleetCommand.Code.OUT_OF_ORDER, "sequence is not newer");
        if (request.baseRevision() != revision) return result(request, CoopFleetCommand.Code.STALE_REVISION, "authoritative revision is " + revision);
        if (pending.size() >= MAX_PENDING) return result(request, CoopFleetCommand.Code.BUSY, "command queue is full");
        lastAcceptedSequenceByPlayer.put(request.playerId(), request.sequence());
        pending.addLast(request);
        inFlight.put(key, Boolean.TRUE);
        return null; // admitted; definitive ACK follows after the engine applies/rejects it
    }
    public synchronized CoopFleetCommand.Request poll() { return pending.pollFirst(); }
    public synchronized CoopFleetCommand.Result complete(CoopFleetCommand.Request request,
                                                           CoopFleetCommand.Code code, String reason) {
        Objects.requireNonNull(request, "request"); Objects.requireNonNull(code, "code");
        return complete(request, new CoopFleetCommand.Result(request.sessionId(), request.battleId(),
                request.playerId(), request.sequence(), revision, code, reason));
    }
    public synchronized CoopFleetCommand.Result complete(CoopFleetCommand.Request request, CoopFleetCommand.Result outcome) {
        Objects.requireNonNull(outcome, "outcome");
        CoopFleetCommand.Result old = cached(request.playerId(), request.sequence());
        if (old != null) return old;
        if (!outcome.terminal()) throw new IllegalArgumentException("cannot complete a queued receipt");
        if (!request.sessionId().equals(outcome.sessionId()) || !request.battleId().equals(outcome.battleId())
                || !request.playerId().equals(outcome.playerId()) || request.sequence() != outcome.sequence())
            throw new IllegalArgumentException("outcome identity mismatch");
        if (outcome.advancesRevision()) revision++;
        CoopFleetCommand.Result result = new CoopFleetCommand.Result(request.sessionId(), request.battleId(),
                request.playerId(), request.sequence(), revision, outcome.code(), outcome.reason(),
                outcome.totalCount(), outcome.appliedCount(), outcome.failedCount(), outcome.members());
        String key = key(request.playerId(), request.sequence());
        inFlight.remove(key);
        results.put(key, result);
        while (results.size() > MAX_CACHED_RESULTS) results.remove(results.keySet().iterator().next());
        return result;
    }
    private CoopFleetCommand.Result result(CoopFleetCommand.Request req, CoopFleetCommand.Code code, String reason) {
        return new CoopFleetCommand.Result(req.sessionId(), req.battleId(), req.playerId(), req.sequence(), revision, code, reason);
    }
    private static String key(String playerId, long sequence) { return playerId + ':' + sequence; }
}
