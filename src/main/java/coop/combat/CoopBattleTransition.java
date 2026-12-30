package coop.combat;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

import coop.net.CoopNetStartupConfig;

import static coop.util.CoopText.requireText;

/**
 * Explicit campaign-to-combat and combat-to-campaign transition transaction (Phase 34B).
 *
 * <p>This borrows the useful part of a level transition in a co-op dungeon game: clients do not
 * infer that a transition has completed merely because a message arrived. The authority offers one
 * logical battle; the participant accepts; the authority sends START to release both held native
 * Engage callbacks; only after the participant reports that scene's first frame does the authority
 * commit the logical shared transition. Return is a second
 * handshake so the campaign does not resume on one side while the other is still resolving combat.
 *
 * <p>The {@code participantIds} collection contains remote guest seats and excludes the authority.
 * V1 permits up to three such guests, so a host-authority transition represents four players
 * (host + three guests). In delegated mode the authority is itself a guest and the room host remains
 * outside this battle transition while it stays on the campaign map.
 *
 * <p>This class is a pure protocol state machine. It deliberately does not call Starsector's
 * {@code startBattle}, change a {@code CombatEngineAPI}, or write campaign results. Those operations
 * belong to a later runtime adapter and must only run after the corresponding transition action is
 * accepted. Aborting this transaction aborts the join attempt; it does not roll back or end the
 * authority's local battle.
 */
public final class CoopBattleTransition {

    public enum Phase {
        CAMPAIGN,
        OFFERED,
        ACCEPTED,
        STARTING,
        SCENE_READY,
        ACTIVE,
        RETURNING,
        RETURN_READY,
        CLOSED,
        ABORTED;

        /** Uncommitted admission/scene creation; ACTIVE cannot be aborted. */
        public boolean entryPending() {
            return switch (this) {
                case OFFERED, ACCEPTED, STARTING, SCENE_READY -> true;
                default -> false;
            };
        }

        public boolean returnPending() { return this == RETURNING || this == RETURN_READY; }

        boolean hasReturnMenu() { return returnPending() || this == CLOSED; }

        public boolean admittingNativeScene() { return this == STARTING || this == SCENE_READY; }

        /** A committed scene still owns final journals and suppresses replica campaign results. */
        public boolean committedOpen() { return this == ACTIVE || returnPending(); }

        public boolean terminal() { return this == CLOSED || this == ABORTED; }
    }

    public enum Action {
        OFFER,
        ACCEPT,
        START,
        SCENE_READY,
        COMMIT,
        RETURN_BEGIN,
        RETURN_READY,
        RETURN_COMMIT,
        ABORT
    }

    /** Human invitation choices need a separate window from scene creation. */
    public static final long DEFAULT_JOIN_TIMEOUT_MILLIS = 60_000L;
    /** Campaign-to-combat scene loading can be much slower than a normal protocol round-trip. */
    public static final long DEFAULT_START_TIMEOUT_MILLIS = 45_000L;
    public static final long DEFAULT_RETURN_TIMEOUT_MILLIS = 30_000L;

    private final String sessionId;
    private final String transitionId;
    private final String battleId;
    private final String authorityPlayerId;
    private final String participantPlayerId;
    private final long createdAtMillis;
    private final java.util.LinkedHashSet<String> participants=new java.util.LinkedHashSet<>();
    // Battle-scoped proof of admission. Withdrawal changes the live readiness barrier,
    // but cannot erase the terminal return owed to a player whose scene was committed.
    private final java.util.LinkedHashSet<String> committedParticipants=new java.util.LinkedHashSet<>();
    private final EnumMap<Action,java.util.Set<String>> participantActions=new EnumMap<>(Action.class);
    private final EnumMap<Action, String> acceptedActions = new EnumMap<>(Action.class);

    private Phase phase = Phase.CAMPAIGN;
    private long lastProgressAtMillis;
    private String abortReason = "";
    private String outcome = "";

    public CoopBattleTransition(String sessionId, String transitionId, String battleId,
                               String authorityPlayerId, String participantPlayerId,
                               long nowMillis) {
        this.sessionId = requireText(sessionId, "sessionId");
        this.transitionId = requireText(transitionId, "transitionId");
        this.battleId = requireText(battleId, "battleId");
        this.authorityPlayerId = requireText(authorityPlayerId, "authorityPlayerId");
        this.participantPlayerId = requireText(participantPlayerId, "participantPlayerId");
        if (this.authorityPlayerId.equals(this.participantPlayerId)) {
            throw new IllegalArgumentException("authority and participant must be different players");
        }
        if (nowMillis < 0L) {
            throw new IllegalArgumentException("nowMillis must be non-negative");
        }
        participants.add(this.participantPlayerId);
        this.createdAtMillis = nowMillis;
        this.lastProgressAtMillis = nowMillis;
    }

    public CoopBattleTransition(String sessionId,String transitionId,String battleId,String authorityPlayerId,
            java.util.Collection<String> participantIds,long now) {
        this.sessionId=requireText(sessionId,"sessionId");this.transitionId=requireText(transitionId,"transitionId");this.battleId=requireText(battleId,"battleId");this.authorityPlayerId=requireText(authorityPlayerId,"authorityPlayerId");
        if(now<0)throw new IllegalArgumentException("now must be non-negative");this.createdAtMillis=this.lastProgressAtMillis=now;
        this.participantPlayerId=participantIds.isEmpty()?"":requireText(participantIds.iterator().next(),"participant");
        for(String id:participantIds) {
            id=requireText(id,"participant");
            if(id.equals(this.authorityPlayerId))throw new IllegalArgumentException("authority cannot be a guest");
            if(!participants.add(id))throw new IllegalArgumentException("duplicate battle guest");
        }
        if(participants.size()>CoopNetStartupConfig.MAX_GUESTS_V1
                || 1+participants.size()>CoopNetStartupConfig.MAX_BATTLE_PARTICIPANTS)
            throw new IllegalArgumentException("at most " + CoopNetStartupConfig.MAX_GUESTS_V1 + " battle guests");
    }
    // A transport omission during return cannot reopen the old scene. Keep its
    // provenance separate from combat expiry, non-deployment and an explicit decline.
    private final java.util.Set<String> removedDuringReturn=new java.util.LinkedHashSet<>();
    synchronized boolean leftDuringReturn(String id) {return removedDuringReturn.contains(id);}

    /** A disconnected guest is excluded for this battle; reconnect cannot reuse its old scene/control lease. */
    public synchronized boolean withdrawParticipant(String id,long now) {
        if(phase.terminal() || !participants.remove(id))return false;
        if(phase.returnPending() && committedParticipants.contains(id))removedDuringReturn.add(id);
        lastProgressAtMillis=Math.max(now,lastProgressAtMillis);
        if(phase==Phase.OFFERED || phase==Phase.ACCEPTED) {
            if(participants.isEmpty()){phase=Phase.ABORTED;abortReason="all invited guests disconnected";}
            else if(participantActions.getOrDefault(Action.ACCEPT,java.util.Set.of()).containsAll(participants))phase=Phase.ACCEPTED;
        } else if(phase==Phase.STARTING && participantActions.getOrDefault(Action.SCENE_READY,java.util.Set.of()).containsAll(participants))phase=Phase.SCENE_READY;
        else if(phase==Phase.RETURNING && participantActions.getOrDefault(Action.RETURN_READY,java.util.Set.of()).containsAll(participants))phase=Phase.RETURN_READY;
        return true;
    }
    public synchronized java.util.Set<String> participantPlayerIds(){return java.util.Set.copyOf(participants);}
    public synchronized java.util.Set<String> acceptedParticipantPlayerIds(){
        var ids=new java.util.LinkedHashSet<>(participantActions.getOrDefault(Action.ACCEPT,java.util.Set.of()));
        ids.retainAll(participants);return java.util.Set.copyOf(ids);
    }
    public synchronized java.util.Set<String> committedParticipantPlayerIds(){return java.util.Set.copyOf(committedParticipants);}
    public synchronized boolean isParticipant(String id){return participants.contains(id);}

    /** Only the renewed seat must re-attest its original live engine before COMMIT.
     * Consent, the initial START and its deadline do not change on reconnect. */
    synchronized void requireCurrentScene(String player) {
        if (!phase.admittingNativeScene() || !participants.contains(player)) return;
        var ready = participantActions.get(Action.SCENE_READY);
        if (ready == null || !ready.remove(player)) return;
        acceptedActions.remove(Action.SCENE_READY);
        phase = Phase.STARTING;
    }

    synchronized java.util.Set<String> waitingForScene() {
        if (!phase.admittingNativeScene()) return java.util.Set.of();
        var waiting = new java.util.LinkedHashSet<>(participants);
        waiting.removeAll(participantActions.getOrDefault(Action.SCENE_READY, java.util.Set.of()));
        return java.util.Set.copyOf(waiting);
    }

    public String sessionId() { return sessionId; }
    public String transitionId() { return transitionId; }
    public String battleId() { return battleId; }
    public String authorityPlayerId() { return authorityPlayerId; }
    public String participantPlayerId() { return participantPlayerId; }

    public synchronized Phase phase() { return phase; }
    public synchronized long createdAtMillis() { return createdAtMillis; }
    public synchronized long lastProgressAtMillis() { return lastProgressAtMillis; }
    public synchronized String abortReason() { return abortReason; }
    public synchronized String outcome() { return outcome; }
    public synchronized Map<Action, String> acceptedActions() {
        return Collections.unmodifiableMap(new EnumMap<>(acceptedActions));
    }

    record CommittedRound(String id, String authority, java.util.Set<String> rewardPlayers, Phase phase) {}

    private final java.util.Set<String> unusedDepartures=new java.util.LinkedHashSet<>();
    synchronized boolean expireActiveParticipant(String id,long now,boolean unused) {
        if (phase!=Phase.ACTIVE || !committedParticipants.contains(id) || !withdrawParticipant(id,now)) return false;
        if (unused) unusedDepartures.add(id);
        return true;
    }
    synchronized CommittedRound committedRound() {
        if (!acceptedActions.containsKey(Action.COMMIT)) return null;
        var roster = new java.util.LinkedHashSet<>(committedParticipants);
        roster.removeAll(unusedDepartures);
        roster.add(authorityPlayerId);
        return new CommittedRound(battleId, authorityPlayerId, java.util.Set.copyOf(roster), phase);
    }

    synchronized boolean returnedVictory() {
        return phase.hasReturnMenu() && "WIN".equals(outcome);
    }

    /** Applies one authenticated protocol action. Replays of the same action from the same actor are no-ops. */
    public synchronized boolean apply(Action action, String actorPlayerId, String reason, long nowMillis) {
        return applyGated(action,actorPlayerId,reason,nowMillis,null);
    }

    /** Only the original COMMIT may transfer an inherited order. Check actor, phase and replay
     * before the campaign-thread write. A refused write leaves the same scene ready to retry. */
    synchronized boolean commitPursuit(String actor, String reason, long now, java.util.function.BooleanSupplier transfer) {
        return applyGated(Action.COMMIT,actor,reason,now,Objects.requireNonNull(transfer));
    }

    /**
     * Separate admission for campaign desks. No synthetic SCENE_READY and no START
     * may imply COMMIT. Caller owns either H's matching live engine and immutable
     * dispatch record, or the original authority decision at a rendered seat.
     */
    synchronized boolean commitRemote(CoopRemoteControlRound proof,String actor,long now,
                                       java.util.function.BooleanSupplier publish) {
        if (proof==null || !proof.owns(this) || !authorityPlayerId.equals(actor)
                || phase!=Phase.STARTING || !acceptedActions.containsKey(Action.START)
                || now<lastProgressAtMillis || !proof.original.equals(participants)
                || !proof.seats.keySet().equals(participants) || proof.fault || proof.entered
                || proof.host && !proof.dispatched || !proof.host && proof.desk==null
                || proof.seats.values().stream().anyMatch(s->!s.ready) || issuingRemote) return false;
        issuingRemote=true;
        try {
            if (!publish.getAsBoolean() || phase!=Phase.STARTING || !proof.owns(this)
                    || !participants.equals(proof.original)) return false;
            committedParticipants.addAll(participants);
            acceptedActions.put(Action.COMMIT,actor);
            lastProgressAtMillis=now;
            proof.entered=true;
            phase=Phase.ACTIVE;
            return true;
        } finally { issuingRemote=false; }
    }
    private boolean issuingRemote;

    synchronized boolean returnRemote(CoopRemoteControlRound proof,String local,String sender,String reason,long now) {
        if(proof==null || !proof.owns(this) || !proof.awaitingDecision(local) || !authorityPlayerId.equals(sender)
                || !participants.equals(proof.original) || !participants.equals(java.util.Set.of(local))
                || !acceptedActions.containsKey(Action.START) || now<lastProgressAtMillis
                || proof.fault || proof.host || issuingRemote)return false;
        committedParticipants.addAll(participants);
        acceptedActions.put(Action.COMMIT,sender);
        proof.entered=true;
        phase=Phase.ACTIVE;
        return apply(Action.RETURN_BEGIN,sender,reason,now);
    }

    private boolean applyGated(Action action,String actorPlayerId,String reason,long nowMillis,
                               java.util.function.BooleanSupplier transfer) {
        Objects.requireNonNull(action, "action");
        String actor = requireText(actorPlayerId, "actorPlayerId");
        if (nowMillis < lastProgressAtMillis) {
            throw new IllegalArgumentException("transition time moved backwards");
        }
        validateActor(action, actor);
        if (phase.terminal()) {
            // Either participant may independently detect a failed scene/connection and send ABORT.
            // Once one abort has been accepted, a second authenticated abort must remain harmless.
            return false;
        }
        if(action==Action.ABORT && !actor.equals(authorityPlayerId) && participants.size()>1
                && (phase==Phase.OFFERED || phase==Phase.ACCEPTED)) {
            participants.remove(actor);
            phase=participantActions.getOrDefault(Action.ACCEPT,java.util.Set.of()).containsAll(participants)
                ? Phase.ACCEPTED:Phase.OFFERED;
            lastProgressAtMillis=nowMillis;
            return true;
        }
        if(action==Action.ACCEPT || action==Action.SCENE_READY || action==Action.RETURN_READY) {
            var actors=participantActions.computeIfAbsent(action,ignored->new java.util.HashSet<>());
            if(actors.contains(actor))return false;
            if(nextPhase(action)==null)throw new IllegalStateException("unexpected participant action "+action);
            actors.add(actor);lastProgressAtMillis=nowMillis;
            if(!actors.containsAll(participants))return true;
        }
        String priorActor = acceptedActions.get(action);
        if (priorActor != null) {
            if (!priorActor.equals(actor)) {
                throw new IllegalArgumentException("transition action replayed by a different actor: " + action);
            }
            return false;
        }

        Phase next = nextPhase(action);
        if (next == null) {
            throw new IllegalStateException("action " + action + " is not valid from phase " + phase);
        }
        if (transfer!=null && !transfer.getAsBoolean()) return false;
        if(coop.presence.Flight.on())coop.presence.Flight.log("BATTLE","TRANSITION_DECISION","APPLY","OK","CHECKS_PASSED",transitionId,battleId,actor,"","actionKind",action,"before",phase,"next",next,"participants",participants.size(),"timeMs",nowMillis,"elapsedMs",nowMillis-lastProgressAtMillis);
        phase = next;
        // An inherited pursuit may continue with only its original authority after every
        // other committed participant has exhausted reconnect grace. No synthetic peer
        // or readiness acknowledgment is invented for that new native scene.
        if(participants.isEmpty()&&action==Action.OFFER)phase=Phase.ACCEPTED;
        if(participants.isEmpty()&&action==Action.START)phase=Phase.SCENE_READY;
        if (action == Action.COMMIT) committedParticipants.addAll(participants);
        if(coop.presence.Flight.on()&&action==Action.COMMIT)for(var seat:committedParticipants)
            coop.presence.Flight.log("BATTLE","COMMITTED_SEAT","AFTER","OK","NOT_DEPLOYMENT",transitionId,battleId,seat,"","committed",true,"phase",phase);
        acceptedActions.put(action, actor);
        lastProgressAtMillis = nowMillis;
        if (action == Action.ABORT) {
            abortReason = reason == null ? "" : reason.trim();
        }
        if(action==Action.RETURN_BEGIN && participants.isEmpty())phase=Phase.RETURN_READY;
        if (action == Action.RETURN_BEGIN) {
            outcome = reason == null || reason.isBlank() ? "UNKNOWN" : reason.trim();
        }
        return true;
    }

    /** Whether the current handshake leg has stalled; ACTIVE is an unbounded gameplay phase. */
    public synchronized boolean isTimedOut(long nowMillis) {
        if (nowMillis < lastProgressAtMillis) {
            return false;
        }
        long timeout = phase.returnPending()
                ? DEFAULT_RETURN_TIMEOUT_MILLIS
                : phase.admittingNativeScene()
                    ? DEFAULT_START_TIMEOUT_MILLIS : DEFAULT_JOIN_TIMEOUT_MILLIS;
        boolean expired=switch (phase) {
            case OFFERED, ACCEPTED, STARTING, SCENE_READY, RETURNING, RETURN_READY ->
                    nowMillis - lastProgressAtMillis >= timeout;
            default -> false;
        };
        if(expired)coop.presence.Flight.log("BATTLE","TRANSITION_DEADLINE","TIMEOUT","HOLD","EXPIRED",transitionId,battleId,"","","phase",phase,"elapsedMs",nowMillis-lastProgressAtMillis,"budgetMs",timeout);
        return expired;
    }


            private Phase nextPhase(Action action) {
        return switch (action) {
            case OFFER -> phase == Phase.CAMPAIGN ? Phase.OFFERED : null;
            case ACCEPT -> phase == Phase.OFFERED ? Phase.ACCEPTED : null;
            case START -> phase == Phase.ACCEPTED ? Phase.STARTING : null;
            case SCENE_READY -> phase == Phase.STARTING ? Phase.SCENE_READY : null;
            case COMMIT -> phase == Phase.SCENE_READY ? Phase.ACTIVE : null;
            case RETURN_BEGIN -> phase == Phase.ACTIVE ? Phase.RETURNING : null;
            case RETURN_READY -> phase == Phase.RETURNING ? Phase.RETURN_READY : null;
            case RETURN_COMMIT -> phase == Phase.RETURN_READY ? Phase.CLOSED : null;
            // Abort is only valid before the shared battle has been committed. Once ACTIVE,
            // normal RETURN_BEGIN/RETURN_READY/RETURN_COMMIT must close the local scene; changing
            // the transaction to ABORTED mid-combat would leave battle ownership ambiguous.
            case ABORT -> phase.entryPending() ? Phase.ABORTED : null;
        };
    }

    private void validateActor(Action action, String actor) {
        boolean authorityAction = switch (action) {
            case OFFER, START, COMMIT, RETURN_BEGIN, RETURN_COMMIT -> true;
            case ACCEPT, SCENE_READY, RETURN_READY -> false;
            case ABORT -> actor.equals(authorityPlayerId);
        };
        if (action == Action.ABORT) {
            if (!actor.equals(authorityPlayerId) && !participants.contains(actor)) {
                throw new IllegalArgumentException("only transition participants may abort");
            }
            return;
        }
        String expected = authorityAction ? authorityPlayerId : participantPlayerId;
        if (authorityAction ? !expected.equals(actor) : !participants.contains(actor)) {
            throw new IllegalArgumentException("only " + expected + " may send " + action);
        }
    }
}
