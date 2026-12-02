package coop.net;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Guards the restricted inbound dispatch policy used while the campaign pump is stopped in COMBAT. */
class CoopCombatInboundTypeTest {
    @Test
    void onlyCombatLifecycleAndTransitionMessagesMayDispatchDuringCombat() {
        assertTrue(CoopNetPump.isCombatInboundType(CoopMessages.Type.BATTLE_BEGIN));
        assertTrue(CoopNetPump.isCombatInboundType(CoopMessages.Type.BATTLE_STATUS));
        assertTrue(CoopNetPump.isCombatInboundType(CoopMessages.Type.BATTLE_END));
        assertTrue(CoopNetPump.isCombatInboundType(CoopMessages.Type.BATTLE_TRANSITION));

        for (var type : new CoopMessages.Type[]{CoopMessages.Type.REWARD_POOL,CoopMessages.Type.PING,CoopMessages.Type.PONG,
                CoopMessages.Type.LINK_STATUS,CoopMessages.Type.RELIABLE_ACK,CoopMessages.Type.COMBAT_ENTITY_ACK,CoopMessages.Type.COMBAT_PAUSE,
                CoopMessages.Type.BATTLE_INVITE_REQUEST,CoopMessages.Type.BATTLE_INVITE_DECLINE})
            assertTrue(CoopNetPump.isCombatInboundType(type));
        assertFalse(CoopNetPump.isCombatInboundType(CoopMessages.Type.ENGAGE_GUEST));
        assertFalse(CoopNetPump.isCombatInboundType(CoopMessages.Type.DIALOG_BEGIN));
        assertFalse(CoopNetPump.isCombatInboundType(CoopMessages.Type.BATTLE_RESULT));
        assertFalse(CoopNetPump.isCombatInboundType(CoopMessages.Type.NPC_FLEET_SET));
        assertTrue(CoopNetPump.isCombatInboundType(CoopMessages.Type.SESSION_LEAVE));
        assertTrue(CoopNetPump.isCombatInboundType(CoopMessages.Type.SESSION_RESUME_REQUEST));
        assertTrue(CoopNetPump.isCombatInboundType(CoopMessages.Type.SESSION_RESUME_ACCEPT));
        assertTrue(CoopNetPump.isCombatInboundType(CoopMessages.Type.LOBBY_CHALLENGE));
        assertFalse(CoopNetPump.isCombatInboundType(CoopMessages.Type.MARKET_TXN));
    }
}
