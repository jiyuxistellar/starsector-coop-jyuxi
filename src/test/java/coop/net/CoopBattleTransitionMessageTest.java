package coop.net;

import coop.combat.CoopBattleTransition;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoopBattleTransitionMessageTest {

    @Test
    void transitionMessageRoundTripsActionAndOpaqueIds() {
        var original = CoopMessages.battleTransition("session", 77, 900,
                "trans-1", "battle-1", CoopMessages.BattleTransitionAction.RETURN_BEGIN,
                "victory | exit\nready");
        var decoded = CoopMessages.decode(CoopMessages.encode(original));
        var payload = CoopMessages.payload(decoded);
        assertEquals(CoopMessages.Type.BATTLE_TRANSITION, decoded.type());
        assertEquals("session", decoded.sessionId());
        assertEquals("trans-1", payload.requiredString("transitionId"));
        assertEquals("battle-1", payload.requiredString("battleId"));
        assertEquals("RETURN_BEGIN", payload.requiredString("action"));
        assertEquals("victory | exit\nready", payload.requiredString("reason"));
    }

    @Test
    void contextBearingOfferRoundTripsEncounterContext() {
        var original = CoopMessages.battleTransition("session", 78, 901,
                "trans-2", "battle-host", CoopMessages.BattleTransitionAction.OFFER,
                "host started combat", "Pirate Raiders", "Corvus", "npc-a,npc-b");
        var decoded = CoopMessages.decode(CoopMessages.encode(original));
        var data = CoopMessages.parseBattleTransition(decoded);

        assertEquals("trans-2", data.transitionId());
        assertEquals("battle-host", data.battleId());
        assertEquals(CoopMessages.BattleTransitionAction.OFFER, data.action());
        assertEquals("Pirate Raiders", data.enemySummary());
        assertEquals("Corvus", data.locationName());
        assertEquals("npc-a,npc-b", data.npcFleetIds());
    }

    @Test
    void legacyTransitionWithoutContextRemainsReadable() {
        var original = CoopMessages.battleTransition("session", 79, 902,
                "trans-legacy", "battle-legacy", CoopMessages.BattleTransitionAction.ACCEPT, "ready");
        var decoded = CoopMessages.decode(CoopMessages.encode(original));
        var data = CoopMessages.parseBattleTransition(decoded);

        assertEquals("trans-legacy", data.transitionId());
        assertEquals("", data.enemySummary());
        assertEquals("", data.locationName());
        assertEquals("", data.npcFleetIds());
    }

    @Test
    void transitionActionsStayAlignedBetweenWireCodecAndStateMachine() {
        assertArrayEquals(
                java.util.Arrays.stream(CoopBattleTransition.Action.values()).map(Enum::name).toArray(String[]::new),
                java.util.Arrays.stream(CoopMessages.BattleTransitionAction.values()).map(Enum::name).toArray(String[]::new));
    }

    @Test
    void transitionActionFactoryRejectsMissingIdentityAndIsTransient() {
        assertThrows(IllegalArgumentException.class, () -> CoopMessages.battleTransition(
                "session", 1, 1, "", "battle", CoopMessages.BattleTransitionAction.OFFER, ""));
        assertFalse(CoopMessages.isReliableOneShot(CoopMessages.Type.BATTLE_TRANSITION));
        assertTrue(CoopNetService.isConnectionScopedControl(CoopMessages.Type.BATTLE_TRANSITION));
    }
}
