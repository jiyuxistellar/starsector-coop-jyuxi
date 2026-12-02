package coop.ui;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CoopBattlePresenceStatusTest {
    @Test void connectedFightingPeerHasExplicitNameAndBattleState() {
        assertEquals("玩家A 战斗中",CoopHudState.battlePresenceStatus(CoopHudState.STATUS_SESSION_ACTIVE,true,true,"玩家A"));
        assertEquals("联机伙伴 战斗中",CoopHudState.battlePresenceStatus(CoopHudState.STATUS_SESSION_ACTIVE,true,true,""));
    }
    @Test void actualDisconnectionOrLobbyStatusIsNeverHiddenByAnOldBattleFlag() {
        assertEquals(CoopHudState.STATUS_RECONNECTING,CoopHudState.battlePresenceStatus(CoopHudState.STATUS_RECONNECTING,false,true,"玩家A"));
        assertEquals(CoopHudState.STATUS_IN_LOBBY,CoopHudState.battlePresenceStatus(CoopHudState.STATUS_IN_LOBBY,true,true,"玩家A"));
        assertEquals(CoopHudState.STATUS_SESSION_ACTIVE,CoopHudState.battlePresenceStatus(CoopHudState.STATUS_SESSION_ACTIVE,true,false,"玩家A"));
    }
}
