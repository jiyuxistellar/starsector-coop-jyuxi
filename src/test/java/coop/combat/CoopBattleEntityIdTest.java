package coop.combat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoopBattleEntityIdTest {
    @Test
    void sameLocalEntityIdFromDifferentPlayersHasDistinctWireIdentity() {
        String alice = new CoopBattleEntityId("alice", "ship-1").wireKey();
        String bob = new CoopBattleEntityId("bob", "ship-1").wireKey();

        assertNotEquals(alice, bob);
        assertEquals(new CoopBattleEntityId("alice", "ship-1"),
                CoopBattleEntityId.fromWireKey(alice));
        assertEquals(new CoopBattleEntityId("bob", "ship-1"),
                CoopBattleEntityId.fromWireKey(bob));
    }

    @Test
    void arbitraryUtf8AndSeparatorCharactersRoundTripWithoutKeyCollisions() {
        CoopBattleEntityId first = new CoopBattleEntityId("玩家.一", "ship|42/α");
        CoopBattleEntityId second = new CoopBattleEntityId("玩家", "一.ship|42/α");

        assertNotEquals(first.wireKey(), second.wireKey());
        assertEquals(first, CoopBattleEntityId.fromWireKey(first.wireKey()));
        assertEquals(second, CoopBattleEntityId.fromWireKey(second.wireKey()));
    }

    @Test
    void emptyLocalEngineIdCanStillBeScopedToItsReporter() {
        CoopBattleEntityId id = new CoopBattleEntityId("alice", null);
        assertEquals("", id.localEntityId());
        assertEquals(id, CoopBattleEntityId.fromWireKey(id.wireKey()));
        assertNotEquals(id.wireKey(), new CoopBattleEntityId("bob", "").wireKey());
    }

    @Test
    void malformedOrUnknownEntityKeyIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> CoopBattleEntityId.fromWireKey("alice:ship-1"));
        assertThrows(IllegalArgumentException.class, () -> CoopBattleEntityId.fromWireKey("ce1.!.eA"));
    }

    @Test
    void playerIdentityMustNotBeBlank() {
        assertThrows(IllegalArgumentException.class, () -> new CoopBattleEntityId("  ", "ship-1"));
    }
}
