package coop.net;

import coop.session.CoopJoinPhase;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoopRunningLobbyReturnTest {
    @org.junit.jupiter.api.Test void displaysSavedAndNetworkReadyResetReasonsInChinese() {
        assertEquals("有玩家超过了重连等待时间", CoopLobbyFlow.displayReadyResetReason("a participant's reconnect grace expired"));
        assertEquals("Mercury 已离开，请其余玩家重新准备", CoopLobbyFlow.displayReadyResetReason("Mercury left; remaining players must ready up again"));
        assertEquals("房主更改了设置", CoopLobbyFlow.displayReadyResetReason("房主更改了设置"));
    }

    @Test void readyFourthSeatReceivesTheReleasedRoomOnItsOwnTcpConnection() throws Exception {
        try (var room = new MissionTcpRoom312(4)) {
            var returning = room.ends.get(3);
            report(room, returning, CoopJoinPhase.SNAPSHOT_APPLIED, false);
            assertTrue(releases(returning).isEmpty());

            report(room, returning, CoopJoinPhase.READY, true);
            room.await(() -> !releases(returning).isEmpty(), "returning guest received the running lobby");
            var status = releases(returning).get(0);
            assertEquals(-1L, status.countdownRemainingMillis());
            assertEquals(room.host.id(), status.players().get(0).playerId());
            assertEquals(Set.copyOf(room.ends.stream().map(MissionTcpRoom312.End::id).toList()),
                    status.players().stream().map(CoopMessages.LobbyPlayer::playerId).collect(Collectors.toSet()));
            assertTrue(status.players().stream().anyMatch(p -> p.playerId().equals(returning.id()) && p.ready()));
            assertTrue(releases(room.ends.get(1)).isEmpty());
            assertTrue(releases(room.ends.get(2)).isEmpty());

            report(room, returning, CoopJoinPhase.READY, true);
            room.await(() -> releases(returning).size() == 2, "repeated ready can recover a missed release");
            assertEquals(status.players(), releases(returning).get(1).players());
            assertTrue(releases(room.ends.get(1)).isEmpty());
            assertTrue(releases(room.ends.get(2)).isEmpty());
        }
    }

    @Test void anUnlockedSeatCannotEnterWithAReadyReport() throws Exception {
        try (var room = new MissionTcpRoom312(4, 3)) {
            var guest = room.ends.get(3);
            report(room, guest, CoopJoinPhase.READY, true);
            assertTrue(releases(guest).isEmpty());
        }
    }

    private static void report(MissionTcpRoom312 room, MissionTcpRoom312.End guest,
                               CoopJoinPhase phase, boolean ready) throws Exception {
        long seq = guest.net.nextSeq();
        guest.net.send(CoopMessages.readyState(guest.session.sessionId(), seq, room.now.get(), phase.name(), ready));
        room.await(() -> room.host.net.received.stream().anyMatch(message ->
                message.type() == CoopMessages.Type.READY_STATE && message.seq() == seq
                        && guest.id().equals(message.senderId())), "ready report crossed the guest socket");
        room.step();
    }

    private static List<CoopMessages.LobbyStatus> releases(MissionTcpRoom312.End end) {
        return end.net.received.stream().filter(message -> message.type() == CoopMessages.Type.LOBBY_STATUS)
                .map(CoopMessages::parseLobbyStatus).filter(CoopMessages.LobbyStatus::released).toList();
    }
}
