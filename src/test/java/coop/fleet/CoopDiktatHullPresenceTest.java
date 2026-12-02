package coop.fleet;

import org.junit.jupiter.api.Test;

import java.util.List;

import static coop.fleet.CoopDiktatHullPresence.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

class CoopDiktatHullPresenceTest {
    @Test
    void onlyACompleteRosterFromTheSameOwnerCanProveTheExactHullsPresenceOrAbsence() {
        var escort = member("escort", "kite");
        var original = member("original", "ziggurat");
        assertEquals(UNKNOWN, examine(null));
        assertEquals(UNKNOWN, examine(roster("another-owner", List.of(escort))));
        assertEquals(UNKNOWN, examine(roster("owner", List.of())));
        assertEquals(UNKNOWN, examine(roster("owner", List.of(escort, escort))));
        assertEquals(UNKNOWN, examine(roster("owner", List.of(member("original", "kite")))));
        assertEquals(PRESENT, examine(roster("owner", List.of(escort, original))));
        assertEquals(ABSENT, examine(roster("owner", List.of(escort, member("different-ziggurat", "ziggurat")))));
    }

    private CoopDiktatHullPresence examine(CoopFleetRoster roster) {
        return CoopDiktatHullPresence.in("owner", "original", roster, "ziggurat"::equals);
    }

    private CoopFleetRoster roster(String owner, List<CoopFleetSnapshot.Member> members) {
        return new CoopFleetRoster(owner, "Player", "player", "0123456789abcdef", members);
    }

    private CoopFleetSnapshot.Member member(String id, String hull) {
        return new CoopFleetSnapshot.Member(id, hull, hull + "_Hull", "Ship", "", .5f, .9f);
    }
}
