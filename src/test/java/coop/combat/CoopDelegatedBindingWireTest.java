package coop.combat;

import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CoopDelegatedBindingWireTest {
    @Test
    void configurationRejectsDuplicateLeaseRowsBeforeInstallingTheNativeScene() {
        try (var room = new CoopDelegatedBattleCoordinatorTest.Rig(3)) {
            assertTrue(room.h.co.offer("npc", room.a.id(), 19, "enemy", "Corvus"));
            room.deliver(room.h, room.a);
            room.deliver(room.h, room.b);
            room.b.co.decide(room.invited(room.b), true);
            room.deliver(room.b, room.h);
            var configuration = configurationFor(room, room.a.id());
            var fields = fields(configuration);
            var rows = CoopCombatEngineReplica.unpack((String) fields.get("leases"));
            fields.put("leases", CoopCombatEngineReplica.pack(List.of(rows.get(0), rows.get(1), rows.get(0), rows.get(3))));

            assertThrows(IllegalArgumentException.class, () -> room.a.co.handle(withFields(configuration, fields)));
            assertNull(room.a.co.binding());
            room.deliver(room.h, room.a);
            room.deliver(room.h, room.b);
            assertEquals(room.a.co.binding(), room.b.co.binding());
            assertEquals(2, room.h.session.peerRegistry().snapshot().size());
        }
    }

    @Test
    void leaseRenewalUpdatesOnlyTheCurrentSceneAndRejectsConflictingOrOldRevisions() {
        try (var room = new CoopDelegatedBattleCoordinatorTest.Rig(3)) {
            room.h.co.offer("npc", room.a.id(), 19, "enemy", "Corvus");
            room.deliver(room.h, room.a);
            room.deliver(room.h, room.b);
            room.b.co.decide(room.invited(room.b), true);
            room.deliver(room.b, room.h);
            var configuration = configurationFor(room, room.a.id());
            room.deliver(room.h, room.a);
            room.deliver(room.h, room.b);
            var starting = room.a.co.binding();

            var renewed = fields(configuration);
            renewed.put("action", "LEASES");
            renewed.put("revision", "1");
            renewed.put("available", renewed.get("players"));
            renewed.put("withdrawn", CoopCombatEngineReplica.pack(List.of()));
            renewed.put("leases", CoopCombatEngineReplica.pack(List.of(room.a.id(), starting.leases().get(room.a.id()),
                    room.b.id(), "b-reconnected")));

            var wrongTarget = new LinkedHashMap<>(renewed);
            wrongTarget.put("target", "previous-encounter-target");
            assertThrows(IllegalArgumentException.class,
                    () -> room.a.co.handle(withFields(configuration, wrongTarget)));
            assertEquals(starting, room.a.co.binding());

            room.a.co.handle(withFields(configuration, renewed));
            assertEquals("b-reconnected", room.a.co.binding().leases().get(room.b.id()));
            assertEquals(starting.permit(), room.a.co.binding().permit());
            var current = room.a.co.binding();

            var sameRevisionWithOldLease = new LinkedHashMap<>(renewed);
            sameRevisionWithOldLease.put("leases", fields(configuration).get("leases"));
            assertThrows(IllegalArgumentException.class,
                    () -> room.a.co.handle(withFields(configuration, sameRevisionWithOldLease)));
            sameRevisionWithOldLease.put("revision", "0");
            room.a.co.handle(withFields(configuration, sameRevisionWithOldLease));
            assertEquals(current, room.a.co.binding());
        }
    }

    private static CoopMessages.Message configurationFor(CoopDelegatedBattleCoordinatorTest.Rig room, String player) {
        return room.h.net.wire.stream().filter(wire -> wire.to().equals(player))
                .map(CoopDelegatedBattleCoordinatorTest.Wire::m)
                .filter(message -> CoopMessages.payload(message).requiredString("action").equals("CONFIG"))
                .findFirst().orElseThrow();
    }

    private static Map<String, Object> fields(CoopMessages.Message original) {
        return new LinkedHashMap<>(CoopJson.parseObject(original.payloadJson()));
    }

    private static CoopMessages.Message withFields(CoopMessages.Message original, Map<String, Object> fields) {
        return new CoopMessages.Message(original.type(), original.sessionId(), original.seq(),
                original.sentAtMillis(), CoopNexCommandLedger.json(fields), original.senderId());
    }
}
