package coop.fleet;

import java.util.HashSet;
import java.util.function.Predicate;

/** Complete owner roster evidence for the unique Ziggurat handover. */
public enum CoopDiktatHullPresence {
    UNKNOWN, PRESENT, ABSENT;

    public static CoopDiktatHullPresence in(String owner, String member, CoopFleetRoster roster,
                                            Predicate<String> isZiggurat) {
        if (owner == null || member == null || member.isBlank() || roster == null || !owner.equals(roster.playerId())
                || roster.fleetHash16().isBlank() || roster.members().isEmpty() || roster.members().size() > 512) return UNKNOWN;
        var ids = new HashSet<String>();
        String hull = null;
        for (var row : roster.members()) {
            String id = row.fleetMemberId();
            if (id.isBlank() || !ids.add(id) || row.hullId().isBlank()) return UNKNOWN;
            if (member.equals(id)) hull = row.hullId();
        }
        if (hull == null) return ABSENT;
        return isZiggurat.test(hull) ? PRESENT : UNKNOWN;
    }
}
