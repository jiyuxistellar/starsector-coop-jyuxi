package coop.compat;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Bounded, host-authored, read-only mirror of Nexerelin CovertActionIntel. */
public record CoopNexerelinCovertActionSnapshot(long authorityTick, List<Action> actions) {
    public static final int MAX_ACTIONS = 40;
    public static final int MAX_EVENT_ID_CHARS = 32;
    public static final int MAX_DEFINITION_ID_CHARS = 80;
    public static final int MAX_ACTION_NAME_CHARS = 128;
    public static final int MAX_DISPLAY_NAME_CHARS = 160;
    public static final int MAX_MARKET_ID_CHARS = 64;
    public static final int MAX_MARKET_NAME_CHARS = 96;
    public static final int MAX_FACTION_ID_CHARS = 64;
    public static final int MAX_FACTION_NAME_CHARS = 96;
    public static final int MAX_STATUS_CHARS = 48;
    public static final int MAX_RESULT_CHARS = 48;

    public enum Lifecycle { ACTIVE, ENDING, ENDED }

    public record Action(String eventId, String definitionId, String actionName, String displayName,
                         String marketId, String marketName,
                         String agentFactionId, String agentFactionName,
                         String targetFactionId, String targetFactionName,
                         String thirdFactionId, String thirdFactionName,
                         Lifecycle lifecycle, String actionStatus, String result,
                         int level, int cost, float timeNeededDays, float remainingDays,
                         boolean playerInvolved) {
        public Action {
            eventId = required(eventId, MAX_EVENT_ID_CHARS, "eventId");
            definitionId = required(definitionId, MAX_DEFINITION_ID_CHARS, "definitionId");
            actionName = optional(actionName, MAX_ACTION_NAME_CHARS, "actionName");
            displayName = required(displayName, MAX_DISPLAY_NAME_CHARS, "displayName");
            marketId = optional(marketId, MAX_MARKET_ID_CHARS, "marketId");
            marketName = optional(marketName, MAX_MARKET_NAME_CHARS, "marketName");
            agentFactionId = optional(agentFactionId, MAX_FACTION_ID_CHARS, "agentFactionId");
            agentFactionName = optional(agentFactionName, MAX_FACTION_NAME_CHARS, "agentFactionName");
            targetFactionId = optional(targetFactionId, MAX_FACTION_ID_CHARS, "targetFactionId");
            targetFactionName = optional(targetFactionName, MAX_FACTION_NAME_CHARS, "targetFactionName");
            thirdFactionId = optional(thirdFactionId, MAX_FACTION_ID_CHARS, "thirdFactionId");
            thirdFactionName = optional(thirdFactionName, MAX_FACTION_NAME_CHARS, "thirdFactionName");
            Objects.requireNonNull(lifecycle, "lifecycle");
            actionStatus = optional(actionStatus, MAX_STATUS_CHARS, "actionStatus");
            result = optional(result, MAX_RESULT_CHARS, "result");
            if (level < 0 || level > 100) throw new IllegalArgumentException("level outside safe bounds");
            if (cost < 0 || cost > 100_000_000) throw new IllegalArgumentException("cost outside safe bounds");
            if (!Float.isFinite(timeNeededDays) || timeNeededDays < 0f || timeNeededDays > 1_000_000f) {
                throw new IllegalArgumentException("timeNeededDays outside safe bounds");
            }
            if (!Float.isFinite(remainingDays) || Math.abs(remainingDays) > 1_000_000f) {
                throw new IllegalArgumentException("remainingDays outside safe bounds");
            }
        }
    }

    public CoopNexerelinCovertActionSnapshot {
        if (authorityTick < 0) throw new IllegalArgumentException("authorityTick must be non-negative");
        Objects.requireNonNull(actions, "actions");
        if (actions.size() > MAX_ACTIONS) throw new IllegalArgumentException("too many covert actions");
        List<Action> sorted = new ArrayList<>(actions);
        sorted.sort(Comparator.comparing(Action::eventId));
        Set<String> ids = new HashSet<>();
        for (Action action : sorted) {
            Objects.requireNonNull(action, "action");
            if (!ids.add(action.eventId())) throw new IllegalArgumentException("duplicate covert action event id");
        }
        actions = List.copyOf(sorted);
    }

    public String summary() {
        long active = actions.stream().filter(a -> a.lifecycle() != Lifecycle.ENDED).count();
        long ended = actions.stream().filter(a -> a.lifecycle() == Lifecycle.ENDED).count();
        return "tick=" + authorityTick + ",covertActions=" + actions.size() + ",active=" + active + ",ended=" + ended;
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
