package coop.combat;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Guest-side gate for host-authoritative combat snapshots and exactly-once visual hit events.
 * It accepts latest-wins state only from the configured authority. The bridge forwards accepted frames to CoopCombatEngineReplica on the combat thread;
 * optional transient rendering remains separate from damage and campaign results.
 */
public final class CoopCombatAuthorityReplica {
    public enum Status {
        APPLIED,
        DUPLICATE_TICK,
        STALE_TICK,
        WRONG_SENDER,
        WRONG_SESSION,
        WRONG_BATTLE,
        WRONG_AUTHORITY,
        ENTITY_OWNER_MISMATCH
    }

    public record ApplyResult(Status status, List<CoopCombatAuthorityFrame.HitEvent> newHitEvents) {
        public ApplyResult {
            newHitEvents = newHitEvents == null ? List.of() : List.copyOf(newHitEvents);
        }
        public boolean applied() { return status == Status.APPLIED; }
    }

    public static final int MAX_REMEMBERED_HIT_EVENTS = 4096;
    private final String sessionId;
    private final String battleId;
    private final String authorityPlayerId;
    private final boolean requireNamespacedOwnership;
    private final Set<String> seenHitEventIds = new HashSet<>();
    private final Deque<String> hitEventOrder = new ArrayDeque<>();
    private CoopCombatAuthorityFrame latestFrame;

    public CoopCombatAuthorityReplica(String sessionId, String battleId, String authorityPlayerId) {
        this(sessionId, battleId, authorityPlayerId, false);
    }

    /** Runtime form verifies every player-owned entity against its namespaced player identity. */
    public CoopCombatAuthorityReplica(String sessionId, String battleId, String authorityPlayerId,
                                       boolean requireNamespacedOwnership) {
        this.sessionId = requireText(sessionId, "sessionId");
        this.battleId = requireText(battleId, "battleId");
        this.authorityPlayerId = requireText(authorityPlayerId, "authorityPlayerId");
        this.requireNamespacedOwnership = requireNamespacedOwnership;
    }

    public synchronized ApplyResult apply(CoopCombatAuthorityFrame frame, String authenticatedSenderId) {
        Objects.requireNonNull(frame, "frame");
        if (!authorityPlayerId.equals(authenticatedSenderId)) return result(Status.WRONG_SENDER, List.of());
        if (!sessionId.equals(frame.sessionId())) return result(Status.WRONG_SESSION, List.of());
        if (!battleId.equals(frame.battleId())) return result(Status.WRONG_BATTLE, List.of());
        if (!authorityPlayerId.equals(frame.authorityPlayerId())) return result(Status.WRONG_AUTHORITY, List.of());
        if (requireNamespacedOwnership) {
            for (CoopCombatAuthorityFrame.EntityState entity : frame.entities()) {
                if (!CoopBattleEntityId.hasConsistentOwnerTag(entity.entityId(), entity.ownerPlayerId(), frame.authorityPlayerId())) {
                    return result(Status.ENTITY_OWNER_MISMATCH, List.of());
                }
            }
        }
        if (requireNamespacedOwnership) for (var removal : frame.removals()) {
            try { CoopBattleEntityId.fromWireKey(removal.entityId()); }
            catch (IllegalArgumentException ex) { return result(Status.ENTITY_OWNER_MISMATCH,List.of()); }
        }
        if (latestFrame != null) {
            if (frame.authorityTick() == latestFrame.authorityTick()) return result(Status.DUPLICATE_TICK, List.of());
            if (frame.authorityTick() < latestFrame.authorityTick()) return result(Status.STALE_TICK, List.of());
        }
        latestFrame = frame;
        List<CoopCombatAuthorityFrame.HitEvent> newEvents = new ArrayList<>();
        for (CoopCombatAuthorityFrame.HitEvent event : frame.hitEvents()) {
            if (seenHitEventIds.add(event.eventId())) {
                hitEventOrder.addLast(event.eventId());
                newEvents.add(event);
            }
        }
        while (hitEventOrder.size() > MAX_REMEMBERED_HIT_EVENTS) {
            seenHitEventIds.remove(hitEventOrder.removeFirst());
        }
        return result(Status.APPLIED, newEvents);
    }

    public synchronized CoopCombatAuthorityFrame latestFrame() { return latestFrame; }
    public synchronized int rememberedHitEventCount() { return seenHitEventIds.size(); }

    private static ApplyResult result(Status status, List<CoopCombatAuthorityFrame.HitEvent> events) {
        return new ApplyResult(status, events);
    }
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field); String text = value.trim();
        if (text.isEmpty()) throw new IllegalArgumentException(field + " must not be blank"); return text;
    }
}
