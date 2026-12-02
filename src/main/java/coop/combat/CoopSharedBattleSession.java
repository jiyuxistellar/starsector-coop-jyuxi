package coop.combat;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;

/**
 * Per-battle join/lifecycle state for a shared tactical combat. This is deliberately separate from
 * {@link CoopBattleBridge}'s legacy spectator flag: receiving {@code BATTLE_BEGIN} is not proof that
 * a peer has entered the local combat engine.
 *
 * <p>The first shared-combat slice uses this as a protocol contract. The runtime bridge must not mark
 * a participant READY until that participant's local combat scene has been created and the combat
 * plugin has observed its first frame. Likewise, the authority must be the only peer that closes the
 * logical battle and publishes the campaign result.
 */
public final class CoopSharedBattleSession {

    public enum Phase {
        ACTIVE,
        ENDING,
        CLOSED,
        ABORTED
    }

    public enum ParticipantState {
        INVITED,
        ACCEPTED,
        READY,
        DECLINED,
        DISCONNECTED
    }

    private final String sessionId;
    private final String battleId;
    private final String authorityPlayerId;
    private final LinkedHashMap<String, ParticipantState> participants = new LinkedHashMap<>();
    private Phase phase = Phase.ACTIVE;
    private String outcome = "";
    private String abortReason = "";

    private CoopSharedBattleSession(String sessionId, String battleId, String authorityPlayerId,
                                    Collection<String> participantIds) {
        this.sessionId = requireText(sessionId, "sessionId");
        this.battleId = requireText(battleId, "battleId");
        this.authorityPlayerId = requireText(authorityPlayerId, "authorityPlayerId");

        LinkedHashSet<String> unique = new LinkedHashSet<>();
        LinkedHashSet<String> provided = new LinkedHashSet<>();
        unique.add(this.authorityPlayerId);
        if (participantIds != null) {
            for (String raw : participantIds) {
                String id = requireText(raw, "participantId");
                if (!provided.add(id)) {
                    throw new IllegalArgumentException("duplicate participant id: " + id);
                }
                if (id.equals(this.authorityPlayerId)) {
                    // Accept a complete roster that includes the authority as well as a guest-only list.
                    continue;
                }
                unique.add(id);
            }
        }
        if (unique.size() < 2) {
            throw new IllegalArgumentException("shared combat requires the authority and at least one participant");
        }
        participants.put(this.authorityPlayerId, ParticipantState.READY);
        for (String id : unique) {
            if (!id.equals(this.authorityPlayerId)) {
                participants.put(id, ParticipantState.INVITED);
            }
        }
    }

    /** Opens an already-running authority-owned battle; guests may attach while it is in progress. */
    public static CoopSharedBattleSession active(String sessionId, String battleId,
                                                 String authorityPlayerId,
                                                 Collection<String> participantIds) {
        return new CoopSharedBattleSession(sessionId, battleId, authorityPlayerId, participantIds);
    }

    public String sessionId() {
        return sessionId;
    }

    public String battleId() {
        return battleId;
    }

    public String authorityPlayerId() {
        return authorityPlayerId;
    }

    public synchronized Phase phase() {
        return phase;
    }

    public synchronized String outcome() {
        return outcome;
    }

    public synchronized String abortReason() {
        return abortReason;
    }

    public synchronized Map<String, ParticipantState> participants() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(participants));
    }

    /** A join acceptance only prepares the peer; it does not claim that combat is locally running. */
    public synchronized boolean acceptJoin(String playerId) {
        requireActivePhase();
        ParticipantState current = requireParticipant(playerId);
        if (current == ParticipantState.ACCEPTED || current == ParticipantState.READY) {
            return false;
        }
        if (current != ParticipantState.INVITED) {
            throw new IllegalStateException("participant cannot accept from " + current);
        }
        participants.put(playerId, ParticipantState.ACCEPTED);
        return true;
    }

    /** Must only be called after the local combat plugin reports its first frame. */
    public synchronized boolean markReady(String playerId) {
        requireActivePhase();
        ParticipantState current = requireParticipant(playerId);
        if (current == ParticipantState.READY) {
            return false;
        }
        if (current != ParticipantState.ACCEPTED) {
            throw new IllegalStateException("participant cannot become ready from " + current);
        }
        participants.put(playerId, ParticipantState.READY);
        return true;
    }

    /** Declines or cancels the local join without ending the authority's ongoing battle. */
    public synchronized boolean declineJoin(String playerId) {
        requireActivePhase();
        ParticipantState current = requireParticipant(playerId);
        if (current == ParticipantState.DECLINED) {
            return false;
        }
        if (current == ParticipantState.READY || current == ParticipantState.DISCONNECTED) {
            throw new IllegalStateException("participant cannot decline from " + current);
        }
        if (playerId.equals(authorityPlayerId)) {
            throw new IllegalArgumentException("authority cannot decline its own shared battle");
        }
        participants.put(playerId, ParticipantState.DECLINED);
        return true;
    }

    /** A disconnect never pretends the guest left combat cleanly; the authority still owns resolution. */
    public synchronized boolean markDisconnected(String playerId) {
        requireActivePhase();
        ParticipantState current = requireParticipant(playerId);
        if (current == ParticipantState.DISCONNECTED) {
            return false;
        }
        if (playerId.equals(authorityPlayerId)) {
            throw new IllegalArgumentException("authority disconnect terminates the session externally");
        }
        participants.put(playerId, ParticipantState.DISCONNECTED);
        return true;
    }

    /**
     * Accepts entity frames only for this session/battle and only from a registered, ready participant.
     * The authority can always publish frames while ACTIVE or ENDING; a joining guest cannot stream
     * frames before its local engine exists.
     */
    public synchronized boolean acceptsFrame(String frameSessionId, String frameBattleId,
                                              String senderPlayerId) {
        if (phase != Phase.ACTIVE && phase != Phase.ENDING) {
            return false;
        }
        if (!sessionId.equals(frameSessionId) || !battleId.equals(frameBattleId)
                || senderPlayerId == null || senderPlayerId.isBlank()) {
            return false;
        }
        ParticipantState state = participants.get(senderPlayerId);
        return senderPlayerId.equals(authorityPlayerId) || state == ParticipantState.READY;
    }

    /** Only authority owns end-of-combat and the authoritative campaign result. */
    public synchronized boolean beginEnding(String actorPlayerId, String outcome) {
        requireAuthority(actorPlayerId);
        if (phase == Phase.ENDING || phase == Phase.CLOSED || phase == Phase.ABORTED) {
            return false;
        }
        if (phase != Phase.ACTIVE) {
            throw new IllegalStateException("cannot end shared combat from " + phase);
        }
        this.outcome = outcome == null ? "UNKNOWN" : outcome.trim();
        if (this.outcome.isEmpty()) {
            this.outcome = "UNKNOWN";
        }
        phase = Phase.ENDING;
        return true;
    }

    /** Close only after the authority's end payload has been committed to the network/result path. */
    public synchronized boolean close(String actorPlayerId) {
        requireAuthority(actorPlayerId);
        if (phase == Phase.CLOSED) {
            return false;
        }
        if (phase != Phase.ENDING) {
            throw new IllegalStateException("cannot close shared combat from " + phase);
        }
        phase = Phase.CLOSED;
        return true;
    }

    /** Fail-closed cleanup for a failed local scene join or an unrecoverable sync mismatch. */
    public synchronized boolean abort(String actorPlayerId, String reason) {
        requireAuthority(actorPlayerId);
        if (phase == Phase.CLOSED || phase == Phase.ABORTED) {
            return false;
        }
        phase = Phase.ABORTED;
        abortReason = reason == null ? "" : reason.trim();
        return true;
    }

    private void requireActivePhase() {
        if (phase != Phase.ACTIVE) {
            throw new IllegalStateException("shared battle is not active: " + phase);
        }
    }

    private ParticipantState requireParticipant(String playerId) {
        String id = requireText(playerId, "playerId");
        ParticipantState state = participants.get(id);
        if (state == null) {
            throw new IllegalArgumentException("unknown shared battle participant: " + id);
        }
        return state;
    }

    private void requireAuthority(String actorPlayerId) {
        if (!authorityPlayerId.equals(actorPlayerId)) {
            throw new IllegalArgumentException("only the battle authority may resolve this shared battle");
        }
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return normalized;
    }
}
