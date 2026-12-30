package coop.combat;

import coop.net.CoopMessages;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Host-owned recovery records for the original participants, retained across a transport drop. */
final class CoopBattleReturnJournal {
    record Encounter(String enemy, String location, String fleets) { }

    static final class Entry {
        private final String session, transition, battle, outcome;
        private final Set<String> players;
        private final Encounter encounter;
        private boolean closed, journalSealed;
        private List<CoopAllyBattleOutcome> results = List.of();

        Entry(CoopBattleTransition round, String outcome, Encounter encounter) {
            this.session = round.sessionId();
            this.transition = round.transitionId();
            this.battle = round.battleId();
            this.outcome = outcome;
            this.players = round.committedParticipantPlayerIds();
            this.encounter = encounter;
        }

        String session() { return session; }
        String transition() { return transition; }
        String outcome() { return outcome; }
        boolean closed() { return closed; }
        boolean journalSealed() { return journalSealed; }
        List<CoopAllyBattleOutcome> results() { return results; }

        private boolean includes(String session, String player) {
            return this.session.equals(session) && players.contains(player);
        }

        CoopMessages.Message message(long sequence, long now, CoopMessages.BattleTransitionAction action, String reason) {
            return CoopMessages.battleTransition(session, sequence, now, transition, battle, action, reason,
                    encounter.enemy(), encounter.location(), encounter.fleets());
        }
    }

    private static final int CAPACITY = 32;
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();

    void begin(CoopBattleTransition round, String outcome, Encounter encounter) {
        entries.computeIfAbsent(round.battleId(), key -> new Entry(round, outcome, encounter));
        if (entries.size() > CAPACITY) entries.remove(entries.keySet().iterator().next());
    }

    void closeRound(String battle) {
        var entry = entries.get(battle);
        if (entry != null) entry.closed = true;
    }

    boolean seal(String battle, List<CoopAllyBattleOutcome> results) {
        var entry = entries.get(battle);
        if (entry == null || entry.journalSealed) return false;
        entry.results = List.copyOf(results);
        entry.journalSealed = true;
        return true;
    }

    boolean original(CoopBattleTransition round) {
        var entry=entries.get(round.battleId());
        return entry!=null && entry.session.equals(round.sessionId())
                && entry.transition.equals(round.transitionId()) && entry.outcome.equals(round.outcome())
                && entry.players.equals(round.committedParticipantPlayerIds());
    }

    boolean confirmed(CoopBattleTransition round,List<CoopAllyBattleOutcome> results) {
        var entry=entries.get(round.battleId());
        return original(round) && entry.journalSealed && entry.results.equals(results);
    }

    Entry match(String session, String sender, CoopMessages.BattleTransitionData data) {
        var entry = entries.get(data.battleId());
        if (entry == null || !entry.includes(session, sender) || !entry.transition.equals(data.transitionId())) return null;
        return entry;
    }

    void forPlayer(String session, String player, Consumer<Entry> consumer) {
        for (var entry : entries.values()) {
            if (entry.includes(session, player)) consumer.accept(entry);
        }
    }

    void clear() { entries.clear(); }

    /** Preserve captured rows and their order. Append a neutral row for each missing committed owner. */
    static List<CoopAllyBattleOutcome> withParticipants(List<CoopAllyBattleOutcome> captured, Set<String> players) {
        var results = new ArrayList<>(captured);
        if (players.isEmpty()) return results;
        var owners = new HashSet<String>();
        for (var result : captured) owners.add(result.ownerPlayerId());
        for (String player : players) {
            if (owners.add(player)) results.add(new CoopAllyBattleOutcome(player, List.of(), List.of()));
        }
        return results;
    }
}
