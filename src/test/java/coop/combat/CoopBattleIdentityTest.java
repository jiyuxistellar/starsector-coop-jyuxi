package coop.combat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoopBattleIdentityTest {
    @Test
    void localSequenceCollisionAcrossPlayersDoesNotCollideBattleIds() {
        String alice = CoopBattleIdentity.createId("session-a", "alice", 7L);
        String bob = CoopBattleIdentity.createId("session-a", "bob", 7L);
        assertNotEquals(alice, bob);
        assertTrue(alice.startsWith("cb1."));
        assertTrue(bob.startsWith("cb1."));
    }

    @Test
    void battleIdChangesWhenSessionOrSequenceChanges() {
        String baseline = CoopBattleIdentity.createId("session-a", "alice", 7L);
        assertNotEquals(baseline, CoopBattleIdentity.createId("session-b", "alice", 7L));
        assertNotEquals(baseline, CoopBattleIdentity.createId("session-a", "alice", 8L));
    }

    @Test
    void namespacedIdRoundTripsSessionOwnerAndSequence() {
        String battleId = CoopBattleIdentity.createId("session.特殊", "玩家|α", 42L);
        CoopBattleIdentity.ParsedId parsed = CoopBattleIdentity.parseId(battleId);
        assertEquals("session.特殊", parsed.sessionId());
        assertEquals("玩家|α", parsed.playerId());
        assertEquals(42L, parsed.localSequence());
        assertTrue(CoopBattleIdentity.belongsTo(battleId, "session.特殊", "玩家|α"));
        assertFalse(CoopBattleIdentity.belongsTo(battleId, "another-session", "玩家|α"));
        assertFalse(CoopBattleIdentity.belongsTo(battleId, "session.特殊", "attacker"));
    }

    @Test
    void parserRejectsLegacyAndMalformedNamespacedIds() {
        assertFalse(CoopBattleIdentity.isNamespacedId("battle-old"));
        assertThrows(IllegalArgumentException.class, () -> CoopBattleIdentity.parseId("battle-old"));
        assertThrows(IllegalArgumentException.class, () -> CoopBattleIdentity.parseId("cb1.bad.base64.not-a-number"));
    }

    @Test
    void unsafeOrMissingInputIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> CoopBattleIdentity.createId("session-a", "alice", -1L));
        assertThrows(IllegalArgumentException.class,
                () -> CoopBattleIdentity.createId(" ", "alice", 1L));
        assertThrows(IllegalArgumentException.class,
                () -> CoopBattleIdentity.createId("session-a", " ", 1L));
    }
}
