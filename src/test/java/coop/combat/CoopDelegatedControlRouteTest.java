package coop.combat;

import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;

import static coop.net.CoopMessages.BattleTransitionAction.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopDelegatedControlRouteTest {
    @Test
    void tacticalForwardingUsesTheRecipientLeaseAndDeliversOnlyToThatReplica() {
        try (var room = new CoopDelegatedBattleCoordinatorTest.Rig(3)) {
            String battle = room.invite();
            room.active(battle);
            room.h.net.wire.clear();
            var expired = CoopMessages.combatPause(room.h.session.sessionId(), 10, 100, battle,
                    true, 1, "pause", room.b.id(), "expired").withSenderId(room.a.id());
            assertThrows(IllegalArgumentException.class, () -> room.h.co.relayControl(expired));
            assertTrue(room.h.net.wire.isEmpty());

            var pause = CoopMessages.combatPause(room.h.session.sessionId(), 11, 100, battle,
                    true, 1, "pause", room.b.id(), room.b.session.peerSessionId()).withSenderId(room.a.id());
            assertTrue(room.h.co.relayControl(pause));
            assertEquals(List.of(room.b.id()), room.h.net.wire.stream().map(row -> row.to()).toList());
            room.deliver(room.h, room.b);
            assertEquals(1, room.b.controls.size());
            assertEquals(pause.payloadJson(), room.b.controls.get(0).payloadJson());
            assertEquals(room.a.id(), room.b.controls.get(0).senderId());
        }
    }

    @Test
    void sealedLossReplaysReachTheOwnerWithoutWritingTheJournalAgain() {
        try (var room = new CoopDelegatedBattleCoordinatorTest.Rig(3)) {
            var journal = new CountingJournal();
            room.saved.put("coop.delegatedBattleJournal.v1", journal);
            String battle = room.invite();
            room.active(battle);
            assertThrows(IllegalArgumentException.class, () -> room.loss(battle));
            room.action(battle, room.a, RETURN_BEGIN);
            room.loss(battle);
            room.action(battle, room.b, RETURN_READY);
            room.action(battle, room.a, RETURN_COMMIT);
            room.h.net.wire.clear();

            assertFalse(room.h.co.relayControl(CoopMessages.allyBattleResult(room.h.session.sessionId(), 2, 2,
                    "shared:older-round:" + room.b.id(), room.a.id(),
                    new CoopAllyBattleOutcome(room.b.id(), List.of("lost"), List.of())).withSenderId(room.a.id())));
            room.loss(battle);
            assertEquals(1, journal.lossWrites);
            assertEquals(1, room.h.settled);
            assertEquals(List.of(room.b.id()), room.h.net.wire.stream().map(row -> row.to()).toList());
        }
    }

    private static final class CountingJournal extends LinkedHashMap<String, String> {
        private int lossWrites;

        @Override
        public String put(String key, String value) {
            if (key.contains(":loss:")) lossWrites++;
            return super.put(key, value);
        }
    }
}
