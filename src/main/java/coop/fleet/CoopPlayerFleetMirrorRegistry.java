package coop.fleet;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * PlayerId-keyed state for remote player fleet mirrors (Phase 27 M3).
 *
 * <p>The compatibility pump previously held one {@link CoopFleetMirror}, one
 * {@link CoopRosterCache}, and one motion timeline. This registry moves those three pieces into a
 * bounded per-player row so one guest's roster or sample-time watermark cannot overwrite another's.
 * A row may borrow the compatibility mirror/cache/timeline for the first remote player; additional
 * guests receive isolated instances.
 *
 * <p>This is intentionally not a session-admission mechanism: callers must authenticate a sender
 * and establish its membership before asking the registry to create a row. Its four-row hard bound
 * is the future five-player target, not permission to exceed the V1 lobby cap of three guests.
 */
public final class CoopPlayerFleetMirrorRegistry {
    public static final int MAX_REMOTE_PLAYERS = 4;
    private static final long MAX_SAMPLE_ADVANCE_MILLIS = 300_000L;

    public enum ApplyResult {
        APPLIED,
        UNKNOWN_PLAYER,
        CAPACITY_REACHED,
        INVALID_SAMPLE_STAMP
    }

    private static final class PlayerState {
        private final String playerId;
        private String playerName;
        private final CoopFleetMirror mirror;
        private final CoopRosterCache rosterCache;
        private final CoopMotionTimeline motionTimeline;
        private long latestAcceptedSampleMillis = Long.MIN_VALUE;

        private PlayerState(String playerId, String playerName, CoopFleetMirror mirror,
                            CoopRosterCache rosterCache, CoopMotionTimeline motionTimeline) {
            this.playerId = playerId;
            this.playerName = playerName;
            this.mirror = mirror;
            this.rosterCache = rosterCache;
            this.motionTimeline = motionTimeline;
        }
    }

    private final int capacity;
    private final Function<String, CoopFleetMirror> mirrorFactory;
    private final LinkedHashMap<String, PlayerState> players = new LinkedHashMap<>();

    public CoopPlayerFleetMirrorRegistry() {
        this(id -> new CoopFleetMirror(), MAX_REMOTE_PLAYERS);
    }

    public CoopPlayerFleetMirrorRegistry(Function<String, CoopFleetMirror> mirrorFactory) {
        this(mirrorFactory, MAX_REMOTE_PLAYERS);
    }

    public CoopPlayerFleetMirrorRegistry(Function<String, CoopFleetMirror> mirrorFactory, int capacity) {
        this.mirrorFactory = Objects.requireNonNull(mirrorFactory, "mirrorFactory");
        if (capacity < 1 || capacity > MAX_REMOTE_PLAYERS) {
            throw new IllegalArgumentException("capacity must be in range 1.." + MAX_REMOTE_PLAYERS);
        }
        this.capacity = capacity;
    }

    /**
     * Ensures a row for an already-authenticated peer. The preferred objects let the pump reuse its
     * existing V1 singleton objects for the current partner; other players receive isolated objects.
     * Returns false if the four-peer bound is full.
     */
    public synchronized boolean ensurePeer(String playerId, String playerName,
                                           CoopFleetMirror preferredMirror,
                                           CoopRosterCache preferredRosterCache,
                                           CoopMotionTimeline preferredTimeline) {
        String id = requireId(playerId);
        String name = normalizeName(playerName, id);
        PlayerState existing = players.get(id);
        if (existing != null) {
            existing.playerName = name;
            return true;
        }
        if (players.size() >= capacity) {
            return false;
        }
        // A primary peer may change while the former primary still has a row in its grace period.
        // Each remote character, reliable roster and movement timeline belong to exactly one owner.
        for (PlayerState other : players.values()) {
            if (other.mirror == preferredMirror) preferredMirror = null;
            if (other.rosterCache == preferredRosterCache) preferredRosterCache = null;
            if (other.motionTimeline == preferredTimeline) preferredTimeline = null;
        }
        CoopFleetMirror mirror = preferredMirror != null
                ? preferredMirror : Objects.requireNonNull(mirrorFactory.apply(id), "mirrorFactory result");
        CoopRosterCache cache = preferredRosterCache != null ? preferredRosterCache : new CoopRosterCache();
        CoopMotionTimeline timeline = preferredTimeline != null ? preferredTimeline : new CoopMotionTimeline();
        players.put(id, new PlayerState(id, name, mirror, cache, timeline));
        return true;
    }

    /** Stores a roster only under the identity carried by that roster; mismatched body identities fail closed. */
    public synchronized boolean acceptRoster(String authenticatedPlayerId, String playerName,
                                             CoopFleetRoster roster,
                                             CoopFleetMirror preferredMirror,
                                             CoopRosterCache preferredRosterCache,
                                             CoopMotionTimeline preferredTimeline) {
        if (roster == null || authenticatedPlayerId == null
                || !authenticatedPlayerId.equals(roster.playerId())) {
            return false;
        }
        if (!ensurePeer(authenticatedPlayerId, playerName, preferredMirror,
                preferredRosterCache, preferredTimeline)) {
            return false;
        }
        PlayerState state = players.get(authenticatedPlayerId);
        state.playerName = normalizeName(roster.username(), authenticatedPlayerId);
        state.rosterCache.accept(roster);
        state.mirror.acceptReliableCommander(state.rosterCache.current());
        return true;
    }

    /**
     * Applies a per-player motion tick using only that player's roster cache and time watermark.
     * The source identity must already have been authenticated by the caller (normally the pump's
     * session token + senderId check).
     */
    public synchronized ApplyResult applyTick(String authenticatedPlayerId, String playerName,
                                               CoopFleetSnapshot.Tick tick,
                                               long sampleTimeMillis,
                                               long receiverGameTimeMillis,
                                               long nowMillis,
                                               String localPlayerFactionId,
                                               CoopFleetMirror preferredMirror,
                                               CoopRosterCache preferredRosterCache,
                                               CoopMotionTimeline preferredTimeline) {
        if (authenticatedPlayerId == null || authenticatedPlayerId.trim().isEmpty()) {
            return ApplyResult.UNKNOWN_PLAYER;
        }
        if (!ensurePeer(authenticatedPlayerId, playerName, preferredMirror,
                preferredRosterCache, preferredTimeline)) {
            return ApplyResult.CAPACITY_REACHED;
        }
        PlayerState state = players.get(authenticatedPlayerId);
        if (!acceptSampleStamp(state, sampleTimeMillis, receiverGameTimeMillis)) {
            return ApplyResult.INVALID_SAMPLE_STAMP;
        }
        CoopFleetSnapshot snapshot = state.rosterCache.compose(tick, state.playerId,
                state.playerName, nowMillis);
        double sampleTimeSeconds = sampleTimeMillis / 1000.0;
        state.motionTimeline.noteSample(sampleTimeSeconds);
        state.mirror.apply(snapshot, localPlayerFactionId, sampleTimeSeconds);
        return ApplyResult.APPLIED;
    }

    private static boolean acceptSampleStamp(PlayerState state, long sampleTimeMillis,
                                             long receiverGameTimeMillis) {
        if (sampleTimeMillis < 0L) {
            return false;
        }
        if (state.latestAcceptedSampleMillis != Long.MIN_VALUE) {
            long ceiling = Math.max(state.latestAcceptedSampleMillis,
                    Math.max(0L, receiverGameTimeMillis)) + MAX_SAMPLE_ADVANCE_MILLIS;
            if (sampleTimeMillis > ceiling) {
                return false;
            }
        }
        state.latestAcceptedSampleMillis = Math.max(state.latestAcceptedSampleMillis, sampleTimeMillis);
        return true;
    }

    /** Advances every player's mirror, reusing the shared V1 cursor only for the designated primary peer. */
    public synchronized void advanceMotion(String primaryPlayerId,
                                            CoopMotionTimeline sharedTimeline,
                                            double sharedCursorSeconds,
                                            double gameDtSeconds) {
        for (PlayerState state : players.values()) {
            double cursor;
            if (sharedTimeline != null && state.playerId.equals(primaryPlayerId)
                    && state.motionTimeline == sharedTimeline) {
                cursor = sharedCursorSeconds;
            } else {
                cursor = state.motionTimeline.advance(gameDtSeconds);
            }
            if (!Double.isNaN(cursor)) {
                state.mirror.advanceMotion(cursor, gameDtSeconds);
            }
        }
    }

    public synchronized void assertEngagementShields(long nowMillis) {
        for (PlayerState state : players.values()) {
            state.mirror.assertEngagementShield(nowMillis);
        }
    }

    public synchronized void assertSensorStates() {
        for (PlayerState state : players.values()) {
            state.mirror.assertSensorState();
        }
    }

    public synchronized void setDelaySeconds(double seconds) {
        for (PlayerState state : players.values()) {
            state.motionTimeline.setDelaySeconds(seconds);
        }
    }

    /** Clears only roster material; used on reconnect, when the session survives but snapshots must be resent. */
    public synchronized void resetRosters() {
        for (PlayerState state : players.values()) {
            state.rosterCache.reset();
        }
    }

    /** A rotated connection starts a new stream for exactly one seat in a live room. */
    public synchronized void resetForResume(String playerId) {
        PlayerState state = players.get(playerId);
        if (state == null) return;
        state.rosterCache.reset();
        state.latestAcceptedSampleMillis = Long.MIN_VALUE;
        state.motionTimeline.reset();
    }

    /** Clears per-player stream watermarks and motion buffers after a transport edge. */
    public synchronized void resetStreamState() {
        for (PlayerState state : players.values()) {
            state.latestAcceptedSampleMillis = Long.MIN_VALUE;
            state.motionTimeline.reset();
        }
    }

    public synchronized boolean anyRosterMismatchLogged() {
        for (PlayerState state : players.values()) {
            if (state.rosterCache.mismatchLogged()) {
                return true;
            }
        }
        return false;
    }

    public synchronized boolean containsMirror(CoopFleetMirror mirror) {
        for (PlayerState state : players.values()) {
            if (state.mirror == mirror) {
                return true;
            }
        }
        return false;
    }

    public synchronized CoopFleetMirror mirrorFor(String playerId) {
        PlayerState state = playerId == null ? null : players.get(playerId);
        return state == null ? null : state.mirror;
    }

    /** Identity of a deployed engine member that was built from a validated remote player's roster. */
    public record MirrorMemberIdentity(String playerId, String ownerFleetMemberId) { }

    /**
     * Resolves a combat-engine FleetMember id back to its authenticated owner and source member id.
     * No ship name, faction, slot index, or local ShipAPI id participates in this lookup.
     */
    public synchronized MirrorMemberIdentity identityForEngineMemberId(String engineMemberId) {
        if (engineMemberId == null || engineMemberId.isBlank()) {
            return null;
        }
        MirrorMemberIdentity match = null;
        for (PlayerState state : players.values()) {
            String owner = state.mirror.ownerPlayerId();
            if (owner.isEmpty() || !owner.equals(state.playerId)) {
                continue;
            }
            String sourceMemberId = state.mirror.senderMemberIdForEngineId(engineMemberId);
            if (sourceMemberId.isEmpty()) {
                continue;
            }
            MirrorMemberIdentity candidate = new MirrorMemberIdentity(owner, sourceMemberId);
            if (match != null && !match.equals(candidate)) {
                // Two player mirrors claiming one engine member is corrupt identity state: fail closed.
                return null;
            }
            match = candidate;
        }
        return match;
    }

    public synchronized CoopRosterCache rosterCacheFor(String playerId) {
        PlayerState state = playerId == null ? null : players.get(playerId);
        return state == null ? null : state.rosterCache;
    }

    /** True only after a reliable roster arrived for this peer; a motion tick alone cannot establish one. */
    public synchronized boolean hasRoster(String playerId) {
        PlayerState state = playerId == null ? null : players.get(playerId);
        return state != null && state.rosterCache.current() != null;
    }

    public synchronized String playerNameFor(String playerId) {
        PlayerState state = playerId == null ? null : players.get(playerId);
        return state == null ? null : state.playerName;
    }

    public synchronized List<String> playerIds() {
        return Collections.unmodifiableList(new ArrayList<>(players.keySet()));
    }

    public synchronized int size() {
        return players.size();
    }

    public int capacity() {
        return capacity;
    }

    public synchronized boolean removePeer(String playerId) {
        PlayerState state = playerId == null ? null : players.remove(playerId);
        if (state == null) {
            return false;
        }
        state.rosterCache.reset();
        state.motionTimeline.reset();
        state.mirror.dispose();
        return true;
    }

    public synchronized void disposeAll() {
        Set<CoopFleetMirror> disposed = Collections.newSetFromMap(new IdentityHashMap<>());
        for (PlayerState state : players.values()) {
            state.rosterCache.reset();
            state.motionTimeline.reset();
            if (disposed.add(state.mirror)) {
                state.mirror.dispose();
            }
        }
        players.clear();
    }

    private static String requireId(String playerId) {
        if (playerId == null || playerId.trim().isEmpty()) {
            throw new IllegalArgumentException("playerId must not be blank");
        }
        return playerId.trim();
    }

    private static String normalizeName(String playerName, String playerId) {
        return playerName == null || playerName.trim().isEmpty() ? playerId : playerName.trim();
    }
}
