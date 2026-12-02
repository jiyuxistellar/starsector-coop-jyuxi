package coop.combat;

import coop.net.CoopMessages;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopBattleReturnJournalTest {
    private static CoopBattleTransition committed(String battle) {
        var round = new CoopBattleTransition("session", "invite-" + battle, battle, "host", Set.of("guest"), 0);
        round.apply(CoopBattleTransition.Action.OFFER, "host", "", 1);
        round.apply(CoopBattleTransition.Action.ACCEPT, "guest", "", 2);
        round.apply(CoopBattleTransition.Action.START, "host", "", 3);
        round.apply(CoopBattleTransition.Action.SCENE_READY, "guest", "", 4);
        round.apply(CoopBattleTransition.Action.COMMIT, "host", "", 5);
        return round;
    }

    private static CoopMessages.BattleTransitionData ready(String battle, String transition) {
        return CoopMessages.parseBattleTransition(CoopMessages.battleTransition("session", 1, 7,
                transition, battle, CoopMessages.BattleTransitionAction.RETURN_READY, "", "enemy", "place", "fleet"));
    }

    @Test void duplicateBeginAndLateReceiptCannotChangeSealedResults() {
        var journal = new CoopBattleReturnJournal();
        var round = committed("battle");
        var encounter = new CoopBattleReturnJournal.Encounter("enemy", "place", "fleet");
        journal.begin(round, "WIN", encounter);
        var owner = new CoopAllyBattleOutcome("host", List.of("ship"), List.of());
        var results = new ArrayList<>(List.of(owner));
        assertTrue(journal.seal("battle", results));
        results.clear();
        round.withdrawParticipant("guest", 6);
        journal.begin(round, "LOSS", encounter);
        journal.closeRound("battle");
        var ack = ready("battle", "invite-battle");
        var guest = journal.match("session", "guest", ack);
        assertNotNull(guest);
        assertTrue(guest.closed());
        assertTrue(guest.journalSealed());
        assertEquals(List.of(owner), guest.results());
        assertFalse(journal.seal("battle", List.of()));
        assertNull(journal.match("other", "guest", ack));
        assertNull(journal.match("session", "outsider", ack));
        assertNull(journal.match("session", "guest", ready("battle", "later")));
        var replay = CoopMessages.parseBattleTransition(guest.message(2, 8,
                CoopMessages.BattleTransitionAction.RETURN_BEGIN, guest.outcome()));
        assertEquals("WIN", replay.reason());
        journal.clear();
        assertNull(journal.match("session", "guest", ack));
    }

    @Test void evictionKeepsOnlyTheLast32DifferentRounds() {
        var journal = new CoopBattleReturnJournal();
        var encounter = new CoopBattleReturnJournal.Encounter("", "", "");
        for (int i = 0; i < 33; i++) journal.begin(committed("b" + i), "WIN", encounter);
        var records = new ArrayList<CoopBattleReturnJournal.Entry>();
        journal.forPlayer("session", "guest", records::add);
        assertEquals(32, records.size());
        assertNull(journal.match("session", "guest", ready("b0", "invite-b0")));
        assertNotNull(journal.match("session", "guest", ready("b1", "invite-b1")));
    }

    @Test void recordedRowsStayInOrderAndOnlyMissingParticipantsAreAppended() {
        var owner = new CoopAllyBattleOutcome("host", List.of("ship"), List.of());
        var captured = List.of(owner, owner);
        var players = new LinkedHashSet<>(List.of("guest", "host"));
        var actual = CoopBattleReturnJournal.withParticipants(captured, players);
        assertEquals(List.of("host", "host", "guest"), actual.stream().map(CoopAllyBattleOutcome::ownerPlayerId).toList());
        assertEquals(List.of(), actual.get(2).destroyedMemberIds());
        assertEquals(2, captured.size());
        assertEquals(captured, CoopBattleReturnJournal.withParticipants(captured, Set.of()));
    }
}
