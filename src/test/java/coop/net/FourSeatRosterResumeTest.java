package coop.net;

import coop.fleet.CoopFleetRoster;
import coop.fleet.CoopFleetSnapshot;
import coop.fleet.CoopSensorSync;
import coop.testing.OwnedState;
import coop.session.CoopPeerRecoveryRuntime;
import java.util.*;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FourSeatRosterResumeTest {
    private static CoopFleetSnapshot snapshot(String id, String skill) {
        return CoopFleetSnapshot.create(id, id, "corvus", 1f, 2f, 0f, 0f, "player", true,
                CoopSensorSync.Profile.UNKNOWN, List.of(new CoopFleetSnapshot.Member(id + "-ship",
                        "wolf", "wolf_Assault", "Wolf", "Captain", .7f, .9f)), true, skill, 15);
    }

    @TestFactory Stream<DynamicTest> oneGuestRejoinsWhileOtherCommandersStayOnline() {
        return IntStream.rangeClosed(3, 4).boxed().flatMap(seats -> IntStream.range(0, seats - 1)
                .mapToObj(index -> DynamicTest.dynamicTest(seats + " seats, returning guest " + index,
                        () -> auditResume(seats, index))));
    }

    private static void auditResume(int seats, int returningIndex) throws Throwable {
        try (var room = new CoopRecoveryEquivalence311Test.Rig(CoopConnectionRole.HOST, seats)) {
            String session = room.session.sessionId();
            String token = CoopMessages.wireToken(session);
            String returning = room.guests.get(returningIndex);
            var registry = room.pump.playerFleetMirrorRegistryForTest();
            var watermarks = ((CoopDatagramInbox) OwnedState.get(room.pump, "datagramInbox")).watermark();
            Map<String, CoopFleetRoster> before = new HashMap<>();
            for (String guest : room.guests) {
                String skill = before.size() % 2 == 0 ? "derelict_contingent:1" : "";
                var roster = CoopFleetRoster.of(snapshot(guest, skill));
                var input = CoopMessages.fleetRoster(session, 4L + before.size(), 1000L, roster.encode()).withSenderId(guest);
                CoopRecoveryEquivalence311Test.invoke(room.pump, "handleFleetRoster", input);
                assertEquals(roster, registry.rosterCacheFor(guest).current());
                before.put(guest, roster);
                String sender = CoopMessages.wireToken(guest);
                watermarks.accept(CoopMessages.parseDatagram(CoopMessages.datagram(token, sender,
                        CoopMessages.Type.FLEET_SNAPSHOT, 100L, 1000L, "old")));
            }
            var priorHost = snapshot(room.session.localPlayerId(), "hull_restoration:1");
            room.pump.maybeSendFleetRoster(priorHost);
            room.net.strictRoutes.clear();
            var recovery = (CoopPeerRecoveryRuntime) OwnedState.get(room.pump, "peerRecovery");
            String oldLease = room.lease(returning);
            room.net.remoteSenderId = returning;
            recovery.registry().begin(returning, session, oldLease, room.now.get(), 0L).orElseThrow();
            room.session.peerRegistry().markReconnecting(returning);
            var request = CoopMessages.withResumePeerLease(CoopMessages.sessionResumeRequest(
                    session, 98, 1200, returning).withSenderId(returning), oldLease);
            CoopRecoveryEquivalence311Test.invoke(room.pump, "handleSessionResumeRequest", request);
            assertEquals(oldLease,room.lease(returning));room.apply(returning);
            assertNotEquals(oldLease, room.lease(returning));
            assertNull(registry.rosterCacheFor(returning).current());
            var restored = new HashMap<String, CoopFleetRoster>();
            for (var r : relayed(room.net.strictRoutes.get(returning))) restored.put(r.playerId(), r);
            for (String other : room.guests) {
                var wire = CoopMessages.wireToken(other);
                if (other.equals(returning)) {
                    assertEquals(Long.MIN_VALUE, watermarks.watermarkFor(wire, CoopMessages.Type.FLEET_SNAPSHOT));
                } else {
                    assertEquals(100L, watermarks.watermarkFor(wire, CoopMessages.Type.FLEET_SNAPSHOT));
                    assertEquals(before.get(other), registry.rosterCacheFor(other).current());
                    assertEquals(before.get(other), restored.get(other));
                    assertFalse(room.net.strictRoutes.containsKey(other));
                }
            }
            assertEquals(priorHost.fleetHash16(), room.pump.lastSentRosterHash());
            assertTrue(room.pump.maybeSendFleetRoster(priorHost));
            assertTrue(relayed(room.net.strictRoutes.get(returning)).contains(CoopFleetRoster.of(priorHost)));
            assertEquals(1, room.net.strictRoutes.get(returning).stream().filter(
                    m -> m.type() == CoopMessages.Type.FLEET_ROSTER_REQUEST).count());
        }
    }

    @Test void hostRelaysTheSameCompleteCommanderWhenAnOwnersNextHeaderIsMissing() throws Throwable {
        try (var room = new CoopRecoveryEquivalence311Test.Rig(CoopConnectionRole.HOST, 4)) {
            String session = room.session.sessionId();
            // An old packet has no commander header. Any seat already online, or still building
            // its first mirror, must receive the same version the host has for the owning player.
            String owner = room.guests.get(0);
            var known = CoopFleetRoster.of(snapshot(owner, "derelict_contingent:1"));
            CoopRecoveryEquivalence311Test.invoke(room.pump, "handleFleetRoster",
                    CoopMessages.fleetRoster(session, 20, 1050, known.encode()).withSenderId(owner));
            var partial = new CoopFleetRoster(owner, owner, known.factionId(), known.fleetHash16(), known.members());
            room.net.strictRoutes.clear();
            CoopRecoveryEquivalence311Test.invoke(room.pump, "handleFleetRoster",
                    CoopMessages.fleetRoster(session, 21, 1100, partial.encode()).withSenderId(owner));
            for (String remote : room.guests) {
                if (!remote.equals(owner)) {
                    var received = relayed(room.net.strictRoutes.get(remote)).get(0);
                    assertEquals(known, received);
                }
            }
        }
    }

    private static List<CoopFleetRoster> relayed(List<CoopMessages.Message> messages) {
        return messages.stream().filter(m -> m.type() == CoopMessages.Type.FLEET_ROSTER)
                .map(m -> CoopFleetRoster.decode(CoopMessages.parseFleetRoster(m))).toList();
    }
}
