package coop.campaign;

import coop.net.CoopJson;
import coop.net.CoopMessages;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** Human governor placements and the owner-scoped edits confirmed by the host. */
final class CoopColonyGovernanceState {
    private static final int MAX_ROWS = 96;
    private static final int MAX_MARKETS = 512;
    private static final int MAX_PERSON_CHARS = 2048;
    private static final int MAX_ID_CHARS = 256;

    record Governor(String owner, CoopPersonDetail person) {}
    record Edit(String market, String previous, CoopPersonDetail replacement) {}
    record Snapshot(int seats, long receipt, Set<String> markets, Map<String, Governor> placements) {}

    private CoopColonyGovernanceState() { }

    static List<Edit> edits(String owner, Map<String, Governor> before,
                            Map<String, Governor> after, Set<String> visible) {
        List<Edit> changes = new ArrayList<>();
        for (String market : visible) {
            CoopPersonDetail old = ownedPerson(before.get(market), owner);
            CoopPersonDetail current = ownedPerson(after.get(market), owner);
            if (java.util.Objects.equals(old, current)) continue;
            changes.add(new Edit(market, old == null ? "" : old.personId(), current));
        }
        return changes;
    }

    private static CoopPersonDetail ownedPerson(Governor governor, String owner) {
        return governor != null && owner.equals(governor.owner()) ? governor.person() : null;
    }

    /** Returns the complete next state, or null if any part of the move is stale or disallowed. */
    static Map<String, Governor> commit(Map<String, Governor> current, String actor,
                                         List<Edit> edits, Set<String> editable) {
        Map<String, Governor> next = new LinkedHashMap<>(current);
        Set<String> touched = new HashSet<>();
        for (Edit edit : edits) {
            if (!editable.contains(edit.market()) || !touched.add(edit.market())) return null;
            Governor previous = current.get(edit.market());
            if (previous != null && !actor.equals(previous.owner())) return null;
            String previousId = previous == null ? "" : previous.person().personId();
            if (!previousId.equals(edit.previous())) return null;
            if (edit.replacement() == null) next.remove(edit.market());
            else next.put(edit.market(), new Governor(actor, edit.replacement()));
        }
        if (next.size() > MAX_ROWS || !areGovernorsUnique(next.values())) return null;
        return next;
    }

    private static boolean areGovernorsUnique(Iterable<Governor> governors) {
        Set<String> people = new HashSet<>();
        for (Governor governor : governors) {
            if (!people.add(governor.person().personId())) return false;
        }
        return true;
    }

    static String encodeEdits(List<Edit> edits) {
        return "{\"edits\":\"" + CoopJson.escape(edits.stream()
                .map(edit -> row(edit.market(), edit.previous(), edit.replacement()))
                .collect(Collectors.joining("\n"))) + "\"}";
    }

    static List<Edit> decodeEdits(CoopMessages.Message message) {
        List<Edit> edits = new ArrayList<>();
        for (List<String> fields : rows(CoopMessages.payload(message).requiredString("edits"))) {
            String previous = fields.get(1);
            if (!previous.isEmpty()) id(previous);
            String encoded = fields.get(2);
            edits.add(new Edit(id(fields.get(0)), previous, encoded.isEmpty() ? null : person(encoded)));
        }
        if (edits.isEmpty()) throw new IllegalArgumentException("Missing colony governor edits");
        return edits;
    }

    static String encodeSnapshot(Snapshot snapshot) {
        String addresses = snapshot.markets().stream().sorted().map(CoopDelimited::field)
                .collect(Collectors.joining("|"));
        String records = new TreeMap<>(snapshot.placements()).entrySet().stream()
                .map(entry -> row(entry.getKey(), entry.getValue().owner(), entry.getValue().person()))
                .collect(Collectors.joining("\n"));
        return "{\"seats\":" + snapshot.seats() + ",\"receipt\":" + snapshot.receipt()
                + ",\"markets\":\"" + CoopJson.escape(addresses)
                + "\",\"placements\":\"" + CoopJson.escape(records) + "\"}";
    }

    static Snapshot decodeSnapshot(CoopMessages.Message message, int maxSeats) {
        var payload = CoopMessages.payload(message);
        long seats = payload.requiredLong("seats");
        long receipt = payload.requiredLong("receipt");
        if (seats < 1 || seats > maxSeats || receipt < 0) {
            throw new IllegalArgumentException("Invalid colony governance snapshot header");
        }
        Set<String> markets = new LinkedHashSet<>();
        String addresses = payload.requiredString("markets");
        if (!addresses.isEmpty()) {
            List<String> ids = CoopDelimited.split(addresses);
            if (ids.size() > MAX_MARKETS) throw new IllegalArgumentException("Too many managed colonies");
            for (String value : ids) {
                if (!markets.add(id(value))) throw new IllegalArgumentException("Duplicate colony address");
            }
        }
        Map<String, Governor> placements = new LinkedHashMap<>();
        for (List<String> fields : rows(payload.requiredString("placements"))) {
            Governor previous = placements.put(id(fields.get(0)), new Governor(id(fields.get(1)), person(fields.get(2))));
            if (previous != null) throw new IllegalArgumentException("Duplicate colony address");
        }
        if (!markets.containsAll(placements.keySet()) || !areGovernorsUnique(placements.values())) {
            throw new IllegalArgumentException("Invalid colony governor placements");
        }
        return new Snapshot((int) seats, receipt, Set.copyOf(markets), Map.copyOf(placements));
    }

    private static String row(String market, String ownerOrPrevious, CoopPersonDetail person) {
        return CoopDelimited.field(market) + "|" + CoopDelimited.field(ownerOrPrevious) + "|"
                + CoopDelimited.field(person == null ? "" : person.encode());
    }

    private static List<List<String>> rows(String encoded) {
        if (encoded.isEmpty()) return List.of();
        if (encoded.length() > MAX_ROWS * (MAX_PERSON_CHARS + 2 * MAX_ID_CHARS + 3) * 2) {
            throw new IllegalArgumentException("Colony governance payload too large");
        }
        var records = encoded.split("\n", -1);
        if (records.length > MAX_ROWS) throw new IllegalArgumentException("Too many colony governance records");
        List<List<String>> result = new ArrayList<>(records.length);
        for (String record : records) {
            List<String> fields = CoopDelimited.split(record);
            if (fields.size() != 3) throw new IllegalArgumentException("Invalid colony governance record");
            result.add(fields);
        }
        return result;
    }

    private static String id(String value) {
        if (value.isBlank() || value.length() > MAX_ID_CHARS) throw new IllegalArgumentException("Invalid colony governance ID");
        return value;
    }

    static CoopPersonDetail person(String encoded) {
        if (encoded.length() > MAX_PERSON_CHARS) throw new IllegalArgumentException("Governor detail too large");
        CoopPersonDetail detail = CoopPersonDetail.decode(encoded);
        id(detail.personId());
        if (detail.role() != CoopPersonDetail.Role.ADMIN || detail.first().isBlank() && detail.last().isBlank()
                || detail.skills().size() > 32 || detail.level() < 0 || detail.level() > 100) {
            throw new IllegalArgumentException("Invalid human governor detail");
        }
        for (float level : detail.skills().values()) {
            if (!Float.isFinite(level) || level < 0 || level > 10) {
                throw new IllegalArgumentException("Invalid governor skill level");
            }
        }
        return detail;
    }
}
