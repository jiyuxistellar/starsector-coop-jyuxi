package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.RecordingNetService;
import coop.testing.TestSessions;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;

import static coop.testing.ProxyDefaults.defaultValue;
import static org.junit.jupiter.api.Assertions.*;

class CoopFactionRelationsReplayTest {
    @Test
    void commissionedPeersReceiveTheirOwnNativeRowOnJoinAndReconnect() {
        var previous = Global.getSector();
        try {
            var nativeSector = new NativeFactions();
            Global.setSector(nativeSector.sector);
            nativeSector.set("alpha", "target", -0.8f);
            nativeSector.set("beta", "target", 0.4f);
            nativeSector.commissions.put("guest-player", "{\"faction\":\"alpha\"}");
            nativeSector.commissions.put("guest-b", "{\"faction\":\"beta\"}");
            var session = TestSessions.activeHostSession();
            admit(session, "guest-b");
            admit(session, "guest-c");
            var port = new RecordingNetService(CoopConnectionRole.HOST, 3);
            port.connectedPeerIds.addAll(List.of("guest-player", "guest-b", "guest-c"));
            var now = new AtomicLong(40_000);
            var replicator = new CoopCampaignReplicator(port, session, now::get);
            // The economy watcher may already have seeded both relations; no new diplomatic mutation is required.
            replicator.onEconomyTick(0);
            replicator.tickPlayerRepSync();
            assertEquals(-0.8f, standing(find(port, "guest-player", "alpha", "target")));
            assertEquals(0.4f, standing(find(port, "guest-b", "beta", "target")));
            assertFalse(port.strictRoutes.containsKey("guest-c"));
            assertTrue(port.strictRoutes.get("guest-player").stream().allMatch(m -> "alpha".equals(subject(m, "factionA"))));
            assertTrue(port.strictRoutes.get("guest-b").stream().allMatch(m -> "beta".equals(subject(m, "factionA"))));
            long firstSequence = find(port, "guest-player", "alpha", "target").seq();

            port.strictRoutes.clear();
            now.addAndGet(250);
            replicator.tickPlayerRepSync();
            assertTrue(port.strictRoutes.isEmpty(), "Completed standing rows do not resend on each poll");
            session.peerRegistry().markReconnecting("guest-player");
            now.addAndGet(250);
            replicator.tickPlayerRepSync();
            nativeSector.set("alpha", "target", -0.25f);
            session.peerRegistry().register(new CoopPlayerInfo("guest-player", "Guest"));
            now.addAndGet(250);
            replicator.tickPlayerRepSync();
            var resumed = find(port, "guest-player", "alpha", "target");
            assertTrue(resumed.seq() > firstSequence);
            assertEquals(-0.25f, standing(resumed));
            assertFalse(port.strictRoutes.containsKey("guest-b"));
        } finally {
            Global.setSector(previous);
        }
    }

    @Test
    void lateHostDeltasAndForeignTrafficCannotUndoANewerNativeRelationship() {
        var previous = Global.getSector();
        try {
            var nativeSector = new NativeFactions();
            Global.setSector(nativeSector.sector);
            var repl = new CoopCampaignReplicator(new RecordingNetService(CoopConnectionRole.GUEST),
                    TestSessions.activeGuestSession(), () -> 40_000);
            repl.handle(wire("session-a", "host-player", 8, "alpha", "target", -0.7f));
            repl.handle(wire("session-a", "host-player", 7, "target", "alpha", 0.7f));
            repl.handle(wire("session-a", "guest-b", 9, "alpha", "target", 0.8f));
            repl.handle(wire("another-session", "host-player", 10, "alpha", "target", 0.85f));
            repl.handle(wire("session-a", "host-player", 11, "player", "target", -1f));
            repl.handle(wire("session-a", "host-player", 12, "alpha", "target", 2f));
            repl.handle(wire("session-a", "host-player", 6, "beta", "target", 0.5f));
            assertEquals(-0.7f, nativeSector.value("target", "alpha"));
            assertEquals(0.5f, nativeSector.value("beta", "target"));
            assertEquals(0f, nativeSector.value("player", "target"));
            assertEquals(2, nativeSector.writes);
        } finally {
            Global.setSector(previous);
        }
    }

    private static void admit(CoopSessionState state, String id) {
        var registry = state.peerRegistry();
        assertTrue(registry.register(new CoopPlayerInfo(id, id)));
        registry.markHandshakeValidated(id, state.sessionId());
        registry.recordSeedLock(id, TestSessions.SEED, "seed-a", "fingerprint-a");
    }

    private static CoopMessages.Message wire(String session, String sender, long seq, String a, String b, float value) {
        return CoopMessages.factionRelDelta(session, seq, 40_000, a, b, value).withSenderId(sender);
    }

    private static CoopMessages.Message find(RecordingNetService port, String peer, String source, String target) {
        return port.strictRoutes.getOrDefault(peer, List.of()).stream()
                .filter(message -> source.equals(subject(message, "factionA")) && target.equals(subject(message, "factionB")))
                .findFirst().orElseThrow();
    }

    private static String subject(CoopMessages.Message message, String key) {
        return CoopMessages.requiredPayloadString(message, key);
    }

    private static float standing(CoopMessages.Message message) {
        return CoopMessages.requiredPayloadFloat(message, "resultingValue");
    }

    private static final class NativeFactions {
        final Map<String, Object> save = new LinkedHashMap<>();
        final Map<String, String> commissions = new LinkedHashMap<>();
        final Map<String, FactionAPI> factions = new LinkedHashMap<>();
        final Map<String, Float> relations = new LinkedHashMap<>();
        int writes;
        final SectorAPI sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getPersistentData" -> save;
            case "getFaction" -> factions.get(args[0]);
            case "getPlayerFaction" -> factions.get("player");
            case "getAllFactions" -> List.copyOf(factions.values());
            default -> null;
        });

        NativeFactions() {
            save.put("coop.career.commissions.v1", commissions);
            for (String faction : List.of("player", "alpha", "beta", "target")) {
                factions.put(faction, proxy(FactionAPI.class, (method, args) -> switch (method) {
                    case "getId" -> faction;
                    case "getRelationship" -> value(faction, (String) args[0]);
                    case "setRelationship" -> {
                        writes++;
                        set(faction, (String) args[0], (Float) args[1]);
                        yield null;
                    }
                    default -> null;
                }));
            }
        }

        void set(String a, String b, float value) {
            relations.put(CoopFactionRelations.pairKey(a, b), value);
        }

        float value(String a, String b) {
            return relations.getOrDefault(CoopFactionRelations.pairKey(a, b), 0f);
        }
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            Object value = values.apply(method.getName(), args);
            return value == null ? defaultValue(method.getReturnType()) : value;
        }));
    }
}
