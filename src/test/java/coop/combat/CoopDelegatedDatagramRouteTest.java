package coop.combat;

import coop.net.CoopMessages;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopDelegatedDatagramRouteTest {
    private static CoopMessages.Datagram input(CoopDelegatedBattleCoordinatorTest.Rig room, String battle, String lease) {
        var guest = room.b;
        var command = new CoopCombatInputCommand(guest.session.sessionId(), battle, guest.id(), lease, 1, 1,
                new CoopBattleEntityId(guest.id(), "ship").wireKey(), 0, 0, 0, 1, -1, false, false, "");
        return CoopMessages.parseDatagram(CoopMessages.datagram("s", "b", CoopMessages.Type.COMBAT_INPUT, 5, 120, command.encodeBody()));
    }

    @Test void knownRoundConsumesStaleInputButUnknownRoundFallsThrough() {
        try (var room = new CoopDelegatedBattleCoordinatorTest.Rig(3)) {
            String battle = room.invite();
            room.active(battle);
            var current = input(room, battle, room.b.session.peerSessionId());
            assertFalse(room.h.co.relayDatagram(room.b.id(), input(room, "other", room.b.session.peerSessionId())));
            assertTrue(room.h.co.relayDatagram(room.b.id(), input(room, battle, "old-lease")));
            assertTrue(room.h.co.relayDatagram(room.a.id(), current));
            assertTrue(room.h.net.udp.isEmpty());
            assertTrue(room.h.co.relayDatagram(room.b.id(), current));
            assertEquals(List.of(room.a.id()), room.h.net.udp.stream().map(p -> p.to()).toList());
            assertEquals(current.sections(), CoopMessages.parseDatagram(room.h.net.udp.get(0).data()).sections());
        }
    }

    @Test void reliablePilotIsNotForwardedToAClosingRound(){
        try(var room=new CoopDelegatedBattleCoordinatorTest.Rig(3)){
            String battle=room.invite();room.active(battle);room.h.net.wire.clear();
            var replica=room.b;String lease=replica.session.peerSessionId(),sid=room.h.session.sessionId();
            var cmd=new CoopCombatInputCommand(sid,battle,replica.id(),lease,6,6,
                    new CoopBattleEntityId(replica.id(),"ship").wireKey(),1,0,0,0,-1,true,false,"");
            var payload=new CoopCombatSyncJson().put("action","INPUT").put("command",cmd.encodeBody()).put("epoch","frame")
                    .put("battleId",battle).put("lease",lease).put("target",room.a.id());
            var msg=new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,sid,6,6,payload.toString(),replica.id());
            assertTrue(room.h.co.relayControl(msg));assertEquals(1,room.h.net.wire.size());
            room.action(battle,room.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN,"WIN");
            room.h.net.wire.clear();assertTrue(room.h.co.relayControl(msg));assertTrue(room.h.net.wire.isEmpty());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"WIN","LOSS","DISENGAGED"})
    void oldPilotCannotReachTheAuthorityAfterOriginalReturnBegins(String result) {
        try (var room=new CoopDelegatedBattleCoordinatorTest.Rig(3)){
            String battle=room.invite();room.active(battle);
            var valid=input(room,battle,room.b.session.peerSessionId());
            assertTrue(room.h.co.relayDatagram(room.b.id(),valid));
            assertEquals(1,room.h.net.udp.size());room.h.net.udp.clear();
            room.action(battle,room.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN,result);
            assertTrue(room.h.co.relayDatagram(room.b.id(),valid));assertTrue(room.h.net.udp.isEmpty());
            String frame=CoopCombatStreamWire.encode(new byte[]{4,5},battle,"s","a",5,120).get(0);
            var echo=CoopMessages.parseDatagram(CoopCombatStreamWire.targetPacket(frame,room.b.id()));
            assertTrue(room.h.co.relayDatagram(room.a.id(),echo));
            assertEquals(java.util.List.of(room.b.id()),room.h.net.udp.stream().map(p->p.to()).toList());
        }
    }

    @Test void returningAuthorityFramesReachOnlyTheAddressedSupporterWithoutTheRoutingEnvelope() {
        try (var room = new CoopDelegatedBattleCoordinatorTest.Rig(3)) {
            String battle = room.invite();
            room.active(battle);
            room.action(battle, room.a, CoopMessages.BattleTransitionAction.RETURN_BEGIN, "WIN");
            String packet = CoopCombatStreamWire.encode(new byte[]{4, 5}, battle, "s", "a", 5, 120).get(0);
            var forGuest = CoopMessages.parseDatagram(CoopCombatStreamWire.targetPacket(packet, room.b.id()));
            var forHost = CoopMessages.parseDatagram(CoopCombatStreamWire.targetPacket(packet, room.h.id()));
            assertTrue(room.h.co.relayDatagram(room.a.id(), forHost));
            assertTrue(room.h.co.relayDatagram(room.b.id(), forGuest));
            assertTrue(room.h.net.udp.isEmpty());
            assertTrue(room.h.co.relayDatagram(room.a.id(), forGuest));
            assertEquals(List.of(room.b.id()), room.h.net.udp.stream().map(p -> p.to()).toList());
            assertEquals(CoopMessages.parseDatagram(packet).sections(), CoopMessages.parseDatagram(room.h.net.udp.get(0).data()).sections());
        }
    }
}
