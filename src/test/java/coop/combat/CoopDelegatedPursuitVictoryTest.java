package coop.combat;

import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CoopDelegatedPursuitVictoryTest {
    @Test
    void lossAndUnconfirmedReturnRejectTheAuthoritysPursuitBeforeAndAfterClosure() {
        for (String outcome : List.of("LOSS", "", "UNKNOWN")) {
            try (var room = new CoopDelegatedBattleCoordinatorTest.Rig(3)) {
                String round = room.invite();
                room.active(round);
                room.action(round, room.a, CoopMessages.BattleTransitionAction.RETURN_BEGIN, outcome);
                room.h.net.wire.clear();

                assertTrue(room.a.co.requestPursuit());
                room.deliver(room.a, room.h);
                assertTrue(hasAction(room, "PURSUIT_CANCEL"), outcome);
                room.deliver(room.h, room.a);
                assertFalse(room.a.co.pursuitPending());

                finishReturn(room, round);
                assertTrue(room.a.co.requestPursuit());
                room.deliver(room.a, room.h);
                room.now.addAndGet(1001);
                room.h.co.tick(null);
                assertTrue(hasAction(room, "PURSUIT_CANCEL"), outcome);
                assertFalse(hasAction(room, "CONFIG"));
                room.deliver(room.h, room.a);
                assertFalse(room.a.co.pursuitPending());
                assertEquals(round, room.a.binding.battleId());
            }
        }
    }

    @Test
    void verifiedVictoryInheritsOnlyTheActualRoundPlayers() {
        try (var room = new CoopDelegatedBattleCoordinatorTest.Rig(3)) {
            String prior = room.invite();
            room.active(prior);
            room.action(prior, room.a, CoopMessages.BattleTransitionAction.RETURN_BEGIN, "WIN");
            finishReturn(room, prior);
            assertTrue(room.a.co.requestPursuit());
            room.deliver(room.a, room.h);
            room.now.addAndGet(1001);
            room.h.co.tick(null);
            assertTrue(hasAction(room, "CONFIG"));
            room.deliver(room.h, room.a);
            room.deliver(room.h, room.b);
            assertNotEquals(prior, room.a.binding.battleId());
            assertEquals(room.a.binding, room.b.binding);
            assertEquals(Set.of(room.a.id(), room.b.id()), room.a.binding.players());
            assertNull(room.h.binding);
            assertEquals(2, room.h.session.peerRegistry().snapshot().size());
        }
    }

    @Test
    void pursuitFromAReplicaOrAnUnrelatedRoundCannotOpenTheInheritedBattle() {
        try (var room = new CoopDelegatedBattleCoordinatorTest.Rig(3)) {
            String prior = room.invite();
            room.active(prior);
            room.action(prior, room.a, CoopMessages.BattleTransitionAction.RETURN_BEGIN, "WIN");
            finishReturn(room, prior);
            room.h.net.wire.clear();
            assertTrue(room.a.co.requestPursuit());
            var request = room.a.net.wire.stream().map(CoopDelegatedBattleCoordinatorTest.Wire::m)
                    .filter(message -> message.type() == CoopMessages.Type.DELEGATED_BATTLE)
                    .filter(message -> "PURSUIT".equals(CoopMessages.payload(message).requiredString("action")))
                    .findFirst().orElseThrow();

            room.h.co.handle(new CoopMessages.Message(request.type(), request.sessionId(), request.seq(), request.sentAtMillis(),
                    request.payloadJson(), room.b.id()));
            var anotherRound = new LinkedHashMap<>(CoopJson.parseObject(request.payloadJson()));
            anotherRound.put("battle", CoopBattleIdentity.createId(request.sessionId(), room.a.id(), 99_000));
            room.h.co.handle(new CoopMessages.Message(request.type(), request.sessionId(), request.seq(), request.sentAtMillis(),
                    CoopNexCommandLedger.json(anotherRound), room.a.id()));
            room.now.addAndGet(1001);
            room.h.co.tick(null);
            assertFalse(hasAction(room, "PURSUIT_WAIT"));
            assertFalse(hasAction(room, "CONFIG"));

            room.deliver(room.a, room.h);
            assertTrue(hasAction(room, "PURSUIT_WAIT"));
            room.now.addAndGet(1001);
            room.h.co.tick(null);
            assertTrue(hasAction(room, "CONFIG"));
        }
    }

    @Test
    void retriesForTheSamePursuitTargetDoNotDiscardTheOldSurvivorTwice() {
        try (var room = new CoopDelegatedBattleCoordinatorTest.Rig(3)) {
            String parent = room.invite();
            room.active(parent);
            String authority = room.a.id();
            room.h.co.presence(CoopMessages.battleBegin(room.h.session.sessionId(), 1L, room.now.get(), parent,
                    authority, "Corvus", "enemy", "npc,wing", CoopMessages.BattleKind.PLAYER).withSenderId(authority));
            room.a.co.rememberEncounterTargets(authority, parent, List.of("npc", "wing"));
            room.action(parent, room.a, CoopMessages.BattleTransitionAction.RETURN_BEGIN, "WIN");
            room.h.net.wire.clear();

            assertTrue(room.a.co.requestPursuit("wing"));
            var request = room.a.net.wire.stream().map(CoopDelegatedBattleCoordinatorTest.Wire::m)
                    .filter(row -> row.type() == CoopMessages.Type.DELEGATED_BATTLE)
                    .filter(row -> "PURSUIT".equals(CoopMessages.payload(row).requiredString("action")))
                    .findFirst().orElseThrow();
            room.h.co.handle(request);
            room.h.co.handle(request);

            assertTrue(hasAction(room, "PURSUIT_WAIT"));
            assertEquals(1, room.h.abandonedSurvivors);
            assertFalse(hasAction(room, "CONFIG"), "the parent still needs a committed return");
        }
    }

    private static void finishReturn(CoopDelegatedBattleCoordinatorTest.Rig room, String round) {
        room.loss(round);
        room.action(round, room.b, CoopMessages.BattleTransitionAction.RETURN_READY);
        room.action(round, room.a, CoopMessages.BattleTransitionAction.RETURN_COMMIT);
        room.a.co.localClosed();
        room.b.co.localClosed();
        room.h.net.wire.removeIf(wire -> wire.m().type() != CoopMessages.Type.DELEGATED_BATTLE);
    }

    private static boolean hasAction(CoopDelegatedBattleCoordinatorTest.Rig room, String action) {
        return room.h.net.wire.stream().map(CoopDelegatedBattleCoordinatorTest.Wire::m)
                .filter(message -> message.type() == CoopMessages.Type.DELEGATED_BATTLE)
                .anyMatch(message -> action.equals(CoopMessages.payload(message).requiredString("action")));
    }
}
