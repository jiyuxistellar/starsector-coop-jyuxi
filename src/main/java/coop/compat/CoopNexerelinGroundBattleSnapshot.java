package coop.compat;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Bounded, host-authored, read-only summary of Nexerelin GroundBattleIntel objects. */
public record CoopNexerelinGroundBattleSnapshot(long authorityTick, List<Battle> battles) {
    public static final int MAX_BATTLES = 24;
    public static final int MAX_EVENT_ID_CHARS = 28;
    public static final int MAX_MARKET_ID_CHARS = 64;
    public static final int MAX_MARKET_NAME_CHARS = 96;
    public static final int MAX_FACTION_ID_CHARS = 64;
    public static final int MAX_FACTION_NAME_CHARS = 96;
    public static final int MAX_OUTCOME_CHARS = 48;

    public enum Status { ACTIVE, ENDING, ENDED }

    public record Battle(String eventId, String marketId, String marketName,
                         String attackerFactionId, String attackerFactionName,
                         String defenderFactionId, String defenderFactionName,
                         Status status, String outcome, int turnNumber, boolean resolving,
                         int attackerUnitCount, int attackerDeployedUnitCount,
                         int defenderUnitCount, int defenderDeployedUnitCount,
                         Float attackerStrength, Float defenderStrength) {
        public Battle {
            eventId = required(eventId, MAX_EVENT_ID_CHARS, "eventId");
            marketId = optional(marketId, MAX_MARKET_ID_CHARS, "marketId");
            marketName = optional(marketName, MAX_MARKET_NAME_CHARS, "marketName");
            attackerFactionId = optional(attackerFactionId, MAX_FACTION_ID_CHARS, "attackerFactionId");
            attackerFactionName = optional(attackerFactionName, MAX_FACTION_NAME_CHARS, "attackerFactionName");
            defenderFactionId = optional(defenderFactionId, MAX_FACTION_ID_CHARS, "defenderFactionId");
            defenderFactionName = optional(defenderFactionName, MAX_FACTION_NAME_CHARS, "defenderFactionName");
            Objects.requireNonNull(status, "status");
            outcome = optional(outcome, MAX_OUTCOME_CHARS, "outcome");
            if (turnNumber < 0) throw new IllegalArgumentException("turnNumber must be non-negative");
            if (attackerUnitCount < 0 || attackerDeployedUnitCount < 0
                    || attackerDeployedUnitCount > attackerUnitCount) {
                throw new IllegalArgumentException("invalid attacker unit counts");
            }
            if (defenderUnitCount < 0 || defenderDeployedUnitCount < 0
                    || defenderDeployedUnitCount > defenderUnitCount) {
                throw new IllegalArgumentException("invalid defender unit counts");
            }
            if (attackerStrength != null && (!Float.isFinite(attackerStrength) || attackerStrength < 0f)) {
                throw new IllegalArgumentException("attackerStrength must be finite and non-negative");
            }
            if (defenderStrength != null && (!Float.isFinite(defenderStrength) || defenderStrength < 0f)) {
                throw new IllegalArgumentException("defenderStrength must be finite and non-negative");
            }
        }
    }

    public CoopNexerelinGroundBattleSnapshot {
        if (authorityTick < 0) throw new IllegalArgumentException("authorityTick must be non-negative");
        Objects.requireNonNull(battles, "battles");
        if (battles.size() > MAX_BATTLES) throw new IllegalArgumentException("too many ground battles");
        List<Battle> sorted = new ArrayList<>(battles);
        sorted.sort(Comparator.comparing(Battle::eventId));
        Set<String> ids = new HashSet<>();
        for (Battle battle : sorted) {
            Objects.requireNonNull(battle, "battle");
            if (!ids.add(battle.eventId())) throw new IllegalArgumentException("duplicate ground battle event id");
        }
        battles = List.copyOf(sorted);
    }

    public String summary() {
        int active = 0;
        int resolving = 0;
        int ended = 0;
        for (Battle battle : battles) {
            if (battle.status() == Status.ACTIVE) active++;
            if (battle.status() == Status.ENDED) ended++;
            if (battle.resolving()) resolving++;
        }
        return "tick=" + authorityTick + ",groundBattles=" + battles.size()
                + ",active=" + active + ",resolving=" + resolving + ",ended=" + ended;
    }

    private static String required(String raw, int max, String field) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty() || value.length() > max) throw new IllegalArgumentException(field + " is blank or too long");
        return value;
    }

    private static String optional(String raw, int max, String field) {
        String value = raw == null ? "" : raw.trim();
        if (value.length() > max) throw new IllegalArgumentException(field + " is too long");
        return value;
    }
}
