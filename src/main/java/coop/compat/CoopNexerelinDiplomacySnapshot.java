package coop.compat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Read-only, host-authored view of the small set of Nexerelin diplomacy fields we have audited.
 * This is a transport/mirror model, not an instruction to mutate AllianceManager or DiplomacyManager.
 */
public record CoopNexerelinDiplomacySnapshot(long authorityTick,
                                              List<Alliance> alliances,
                                              Map<String, FactionMetrics> factions) {
    public static final int MAX_ALLIANCES = 128;
    public static final int MAX_FACTIONS = 512;
    public static final int MAX_MEMBERS_PER_ALLIANCE = 128;
    public static final int MAX_ID_CHARS = 128;
    public static final int MAX_NAME_CHARS = 256;
    public static final int MAX_ALIGNMENT_CHARS = 64;

    public CoopNexerelinDiplomacySnapshot {
        if (authorityTick < 0) {
            throw new IllegalArgumentException("authorityTick must be non-negative");
        }
        Objects.requireNonNull(alliances, "alliances");
        Objects.requireNonNull(factions, "factions");
        if (alliances.size() > MAX_ALLIANCES) {
            throw new IllegalArgumentException("too many alliances");
        }
        if (factions.size() > MAX_FACTIONS) {
            throw new IllegalArgumentException("too many factions");
        }

        List<Alliance> sortedAlliances = new ArrayList<>(alliances);
        sortedAlliances.sort((a, b) -> a.id().compareTo(b.id()));
        String previousId = null;
        for (Alliance alliance : sortedAlliances) {
            Objects.requireNonNull(alliance, "alliance");
            if (alliance.id().equals(previousId)) {
                throw new IllegalArgumentException("duplicate alliance id: " + alliance.id());
            }
            previousId = alliance.id();
        }
        alliances = List.copyOf(sortedAlliances);

        TreeMap<String, FactionMetrics> sortedFactions = new TreeMap<>();
        for (Map.Entry<String, FactionMetrics> entry : factions.entrySet()) {
            String key = requireText(entry.getKey(), MAX_ID_CHARS, "faction key");
            FactionMetrics metrics = Objects.requireNonNull(entry.getValue(), "faction metrics");
            if (!key.equals(metrics.factionId())) {
                throw new IllegalArgumentException("faction map key differs from metric faction id");
            }
            if (sortedFactions.putIfAbsent(key, metrics) != null) {
                throw new IllegalArgumentException("duplicate faction id: " + key);
            }
        }
        factions = Collections.unmodifiableMap(new LinkedHashMap<>(sortedFactions));
    }

    public record Alliance(String id, String name, String alignment, List<String> members) {
        public Alliance {
            id = requireText(id, MAX_ID_CHARS, "alliance id");
            name = requireText(name, MAX_NAME_CHARS, "alliance name");
            alignment = requireText(alignment, MAX_ALIGNMENT_CHARS, "alliance alignment");
            Objects.requireNonNull(members, "members");
            if (members.size() > MAX_MEMBERS_PER_ALLIANCE) {
                throw new IllegalArgumentException("too many alliance members");
            }
            List<String> sorted = new ArrayList<>(members.size());
            for (String member : members) {
                sorted.add(requireText(member, MAX_ID_CHARS, "alliance member id"));
            }
            sorted.sort(String::compareTo);
            for (int i = 1; i < sorted.size(); i++) {
                if (sorted.get(i - 1).equals(sorted.get(i))) {
                    throw new IllegalArgumentException("duplicate alliance member id");
                }
            }
            members = List.copyOf(sorted);
        }
    }

    /** Null metric means the audited API could not provide that field; zero is a real value. */
    public record FactionMetrics(String factionId, Float warWeariness, Float badboy) {
        public FactionMetrics {
            factionId = requireText(factionId, MAX_ID_CHARS, "faction id");
            if (warWeariness != null && !Float.isFinite(warWeariness)) {
                throw new IllegalArgumentException("warWeariness must be finite when present");
            }
            if (badboy != null && !Float.isFinite(badboy)) {
                throw new IllegalArgumentException("badboy must be finite when present");
            }
        }
    }

    public String summary() {
        int wearinessCount = 0;
        int badboyCount = 0;
        for (FactionMetrics metrics : factions.values()) {
            if (metrics.warWeariness() != null) wearinessCount++;
            if (metrics.badboy() != null) badboyCount++;
        }
        return "tick=" + authorityTick + ",alliances=" + alliances.size()
                + ",factions=" + factions.size() + ",warWeariness=" + wearinessCount
                + ",badboy=" + badboyCount;
    }

    private static String requireText(String raw, int maxChars, String field) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty() || value.length() > maxChars) {
            throw new IllegalArgumentException(field + " is blank or too long");
        }
        return value;
    }
}
