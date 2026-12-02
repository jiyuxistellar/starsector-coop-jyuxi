package coop.combat;

import coop.net.CoopMessages;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoopCommittedPursuitTest {
    @ParameterizedTest(name = "uncommitted guest remains connected: {0}")
    @ValueSource(booleans = {true, false})
    void optedOutGuestDoesNotBlockOrRejoinPursuit(boolean remainedConnected) {
        try (var r = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            assertTrue(r.h.co.offer("npc", r.a.id(), 1, "enemy", "Corvus"));
            var guests = List.of(r.a, r.b, r.c);
            for (var guest : guests) r.deliver(r.h, guest);
            r.b.co.decide(r.invited(r.b), true);
            r.c.co.decide(r.invited(r.c), true);
            r.deliver(r.b, r.h);
            r.deliver(r.c, r.h);
            for (var guest : guests) r.deliver(r.h, guest);

            String prior = r.a.binding.battleId();
            assertEquals(Set.of(r.a.id(), r.b.id(), r.c.id()), r.a.binding.players());
            r.action(prior, r.b, CoopMessages.BattleTransitionAction.ACCEPT);
            var decline = CoopMessages.battleTransition(r.h.session.sessionId(), 12, r.now.get(),
                    "st1." + prior, prior, CoopMessages.BattleTransitionAction.ABORT,
                    "participant declined battle invitation", "enemy", "Corvus", "npc");
            assertTrue(r.h.co.relayControl(decline.withSenderId(r.c.id())));
            r.action(prior, r.a, CoopMessages.BattleTransitionAction.START);
            r.action(prior, r.b, CoopMessages.BattleTransitionAction.SCENE_READY);
            r.action(prior, r.a, CoopMessages.BattleTransitionAction.COMMIT);
            r.action(prior, r.a, CoopMessages.BattleTransitionAction.RETURN_BEGIN);
            r.loss(prior);
            r.action(prior, r.b, CoopMessages.BattleTransitionAction.RETURN_READY);
            r.action(prior, r.a, CoopMessages.BattleTransitionAction.RETURN_COMMIT);
            assertEquals(1, r.h.settled);
            for (var guest : guests) r.deliver(r.h, guest);
            r.a.co.localClosed();
            r.b.co.localClosed();
            if (!remainedConnected) r.h.net.connected.remove(r.c.id());

            assertTrue(r.a.co.requestPursuit());
            r.deliver(r.a, r.h);
            r.now.addAndGet(1001);
            r.h.co.tick(null);
            for (var guest : guests) r.deliver(r.h, guest);

            assertNotEquals(prior, r.a.binding.battleId(), "C's nonexistent return must not block pursuit");
            assertEquals(r.a.binding, r.b.binding);
            assertEquals(Set.of(r.a.id(), r.b.id()), r.a.binding.players());
            assertEquals(prior, r.c.binding.battleId(), "C must receive no pursuit configuration");
            assertFalse(r.a.co.pursuitPending());
        }
    }
}
