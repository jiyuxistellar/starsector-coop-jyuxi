package coop.compat;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Bounded, read-only summary of selected Nexerelin invasion and raid Intel entries.
 * This record is a presentation mirror only: it is never an order to create Intel or change campaign state.
 */
public record CoopNexerelinOperationSnapshot(long authorityTick, List<Operation> operations) {
    public static final int MAX_OPERATIONS = 40;
    public static final int MAX_EVENT_ID_CHARS = 24;
    public static final int MAX_TYPE_CHARS = 48;
    public static final int MAX_NAME_CHARS = 96;
    public static final int MAX_FACTION_ID_CHARS = 64;
    public static final int MAX_MARKET_ID_CHARS = 64;
    public static final int MAX_MARKET_NAME_CHARS = 80;
    public static final int MAX_OUTCOME_CHARS = 48;

    public enum Kind { INVASION, RAID, OFFENSIVE_FLEET }
    public enum Status { ACTIVE, ENDING, ENDED }

    public CoopNexerelinOperationSnapshot {
        if (authorityTick < 0) throw new IllegalArgumentException("authorityTick must be non-negative");
        Objects.requireNonNull(operations, "operations");
        if (operations.size() > MAX_OPERATIONS) throw new IllegalArgumentException("too many operations");
        List<Operation> sorted = new ArrayList<>(operations);
        sorted.sort(Comparator.comparing(Operation::eventId));
        Set<String> ids = new HashSet<>();
        for (Operation operation : sorted) {
            Objects.requireNonNull(operation, "operation");
            if (!ids.add(operation.eventId())) throw new IllegalArgumentException("duplicate operation event id");
        }
        operations = List.copyOf(sorted);
    }

    public record Operation(String eventId, Kind kind, String operationType, String name,
                            String factionId, String targetFactionId,
                            String sourceMarketId, String sourceMarketName,
                            String targetMarketId, String targetMarketName,
                            Status status, String outcome, int currentStage,
                            Float etaDays, Float raidStrength) {
        public Operation {
            eventId = required(eventId, MAX_EVENT_ID_CHARS, "eventId");
            Objects.requireNonNull(kind, "kind");
            operationType = required(operationType, MAX_TYPE_CHARS, "operationType");
            name = required(name, MAX_NAME_CHARS, "name");
            factionId = optional(factionId, MAX_FACTION_ID_CHARS, "factionId");
            targetFactionId = optional(targetFactionId, MAX_FACTION_ID_CHARS, "targetFactionId");
            sourceMarketId = optional(sourceMarketId, MAX_MARKET_ID_CHARS, "sourceMarketId");
            sourceMarketName = optional(sourceMarketName, MAX_MARKET_NAME_CHARS, "sourceMarketName");
            targetMarketId = optional(targetMarketId, MAX_MARKET_ID_CHARS, "targetMarketId");
            targetMarketName = optional(targetMarketName, MAX_MARKET_NAME_CHARS, "targetMarketName");
            Objects.requireNonNull(status, "status");
            outcome = optional(outcome, MAX_OUTCOME_CHARS, "outcome");
            if (currentStage < -1) throw new IllegalArgumentException("currentStage must be -1 or non-negative");
            if (etaDays != null && (!Float.isFinite(etaDays) || etaDays < 0f)) {
                throw new IllegalArgumentException("etaDays must be finite and non-negative when present");
            }
            if (raidStrength != null && (!Float.isFinite(raidStrength) || raidStrength < 0f)) {
                throw new IllegalArgumentException("raidStrength must be finite and non-negative when present");
            }
        }
    }

    public String summary() {
        int invasions = 0;
        int raids = 0;
        int offensiveFleets = 0;
        int active = 0;
        int ended = 0;
        for (Operation operation : operations) {
            switch (operation.kind()) {
                case INVASION -> invasions++;
                case RAID -> raids++;
                case OFFENSIVE_FLEET -> offensiveFleets++;
            }
            if (operation.status() == Status.ACTIVE) active++;
            if (operation.status() == Status.ENDED) ended++;
        }
        return "tick=" + authorityTick + ",operations=" + operations.size() + ",invasions=" + invasions
                + ",raids=" + raids + ",offensiveFleets=" + offensiveFleets
                + ",active=" + active + ",ended=" + ended;
    }

    private static String required(String raw, int max, String field) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty() || value.length() > max) {
            throw new IllegalArgumentException(field + " is blank or too long");
        }
        return value;
    }

    private static String optional(String raw, int max, String field) {
        String value = raw == null ? "" : raw.trim();
        if (value.length() > max) throw new IllegalArgumentException(field + " is too long");
        return value;
    }
}
