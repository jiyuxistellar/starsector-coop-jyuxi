package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import coop.net.CoopMessages;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatDeploymentEntry281Test.*;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopSupportMainIdentity282Test.*;
import static org.junit.jupiter.api.Assertions.*;

/** Receiver compatibility and rejection still pass through the actual Bridge prefix parser. */
class CoopSupportStateProtocol287Test {
    static SettingsAPI previous;
    @BeforeAll static void settings() {
        previous = Global.getSettings();
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
    }
    @AfterAll static void restore() { Global.setSettings(previous); }

    static class Receiver implements AutoCloseable {
        final CoopCombatPause280Test.Party party;
        final Scene scene = new Scene();
        final End owner;
        final CoopBattleBridge bridge;
        final CoopSharedDeploymentRuntime runtime;
        final List<String> players;
        Receiver(int count) throws Exception {
            party = new CoopCombatPause280Test.Party(count);
            owner = party.players.get(count - 1);
            bridge = party.bridges.get(owner);
            scene.roster.add(CoopD11DTDeploymentPoolTest.member("reserve", 40.5f));
            scene.local(party.room.saved);
            scope(bridge);
            bridge.prepareCombatScene(scene.engine);
            runtime = runtime(bridge);
            players = party.players.stream().map(End::id).toList();
            runtime.tick(scene.engine, party.battle, false, party.room.h.id(),
                    new LinkedHashSet<>(players), ship -> null, id -> null, 1);
        }
        JSONObject state(long revision, String destroyed) {
            return new JSONObject(Map.of("action", "STATE", "battleId", party.battle,
                    "revision", revision,
                    "entries", new JSONArray(List.of(new JSONArray(List.of(
                            key(owner, "reserve"), "40.5", destroyed)))),
                    "plans", new JSONObject(Map.of(party.room.h.id(), "20.25")),
                    "acks", new JSONObject(), "players", new JSONArray(players)));
        }
        CoopMessages.Message message(JSONObject body, long sequence) {
            return new CoopMessages.Message(CoopMessages.Type.DEPLOYMENT_POOL,
                    owner.session.sessionId(), sequence, 10, body.toString(), party.room.h.id());
        }
        public void close() { party.close(); }
    }

    @TestFactory Collection<DynamicTest> quotedStateIsCompatibleWithExistingReceiverForTwoToFourPlayers() {
        var tests = new ArrayList<DynamicTest>();
        for (int n = 2; n <= 4; n++) {
            int count = n;
            tests.add(DynamicTest.dynamicTest(count + " participants", () -> {
                try (var receiver = new Receiver(count)) {
                    var alive = receiver.message(receiver.state(1, "false"), 30);
                    assertEquals(1, CoopMessages.payload(alive).requiredLong("revision"));
                    receiver.bridge.handle(alive);
                    var entry = receiver.runtime.pool.snapshot().get(key(receiver.owner, "reserve"));
                    assertNotNull(entry);
                    assertEquals(40.5f, entry.cost());
                    assertFalse(entry.destroyed());
                    assertEquals(559.5f, receiver.runtime.pool.remaining());
                    assertEquals(539.25f, receiver.runtime.visibleRemaining(),
                            "foreign fractional reservation must survive receiver getDouble");

                    var dead = receiver.message(receiver.state(2, "true"), 31);
                    receiver.bridge.handle(dead);
                    assertTrue(receiver.runtime.pool.snapshot().get(key(receiver.owner, "reserve")).destroyed());
                    assertEquals(600, receiver.runtime.pool.remaining());
                    assertEquals(579.75f, receiver.runtime.visibleRemaining());
                    receiver.bridge.handle(dead);
                    receiver.bridge.handle(receiver.message(receiver.state(3, "false"), 30));
                    assertTrue(receiver.runtime.pool.snapshot().get(key(receiver.owner, "reserve")).destroyed());
                    assertEquals(600, receiver.runtime.pool.remaining(), "duplicate/stale STATE cannot charge again");
                }
            }));
        }
        return tests;
    }

    @Test void rejectedCostsPlansOwnersAndRostersCannotConsumeSequenceOrAcknowledgePending() throws Exception {
        try (var receiver = new Receiver(4)) {
            receiver.scene.local(receiver.party.room.saved);
            receiver.runtime.request(2);
            var first = CoopSupportStateAck287Test.last(receiver.owner, "REQUEST");
            String nonce = CoopSupportStateAck287Test.nonce(first);
            var valid = receiver.state(1, "false");
            valid.getJSONObject("acks").put(receiver.owner.id(), nonce);
            var invalid = new ArrayList<CoopMessages.Message>();
            for (String cost : List.of("NaN", "Infinity", "-0.5", "10000.5")) {
                var body = new JSONObject(valid.toString());
                body.getJSONArray("entries").getJSONArray(0).put(1, cost);
                invalid.add(receiver.message(body, 50));
            }
            for (String plan : List.of("NaN", "Infinity", "-0.5", "100000.5")) {
                var body = new JSONObject(valid.toString());
                body.getJSONObject("plans").put(receiver.party.room.h.id(), plan);
                invalid.add(receiver.message(body, 50));
            }
            var foreignOwner = new JSONObject(valid.toString());
            foreignOwner.getJSONArray("entries").getJSONArray(0).put(0,
                    new CoopBattleEntityId("outside-player", "reserve").wireKey());
            invalid.add(receiver.message(foreignOwner, 50));
            var foreignPlan = new JSONObject(valid.toString());
            foreignPlan.getJSONObject("plans").put("outside-player", "1");
            invalid.add(receiver.message(foreignPlan, 50));
            var missingInitialPlayer = new JSONObject(valid.toString());
            missingInitialPlayer.put("players", new JSONArray(List.of(receiver.party.room.h.id(),
                    receiver.party.room.a.id(), receiver.owner.id())));
            invalid.add(receiver.message(missingInitialPlayer, 50));
            var invalidBoolean = new JSONObject(valid.toString());
            invalidBoolean.getJSONArray("entries").getJSONArray(0).put(2, "invalid");
            invalid.add(receiver.message(invalidBoolean, 50));
            var invalidRevision = new JSONObject(valid.toString());
            invalidRevision.put("revision", -1);
            invalid.add(receiver.message(invalidRevision, 50));
            var authorityMessage = receiver.message(valid, 50);
            invalid.add(new CoopMessages.Message(authorityMessage.type(), authorityMessage.sessionId(),
                    authorityMessage.seq(), authorityMessage.sentAtMillis(), authorityMessage.payloadJson(),
                    receiver.party.room.a.id()));
            var oldBattle = new JSONObject(valid.toString());
            oldBattle.put("battleId", "old-battle");
            invalid.add(receiver.message(oldBattle, 50));

            for (var message : invalid) {
                receiver.bridge.handle(message);
                assertTrue(receiver.runtime.pool.snapshot().isEmpty());
                assertEquals(600, receiver.runtime.visibleRemaining());
                receiver.runtime.request(3);
                assertEquals(nonce, CoopSupportStateAck287Test.nonce(
                        CoopSupportStateAck287Test.last(receiver.owner, "REQUEST")),
                        "rejected state must not ACK the pending request");
            }
            receiver.bridge.handle(receiver.message(valid, 50));
            assertEquals(539.25f, receiver.runtime.visibleRemaining(),
                    "corrected state at the same sequence must still be accepted");
            receiver.runtime.request(4);
            assertNotEquals(nonce, CoopSupportStateAck287Test.nonce(
                    CoopSupportStateAck287Test.last(receiver.owner, "REQUEST")));
        }
    }

    @Test void strictWireBooleanFractionAndDepthRulesRemainAtBridgeAdmission() throws Exception {
        try (var receiver = new Receiver(3)) {
            var invalid = new ArrayList<CoopMessages.Message>();
            var rawBoolean = receiver.state(1, "false");
            rawBoolean.getJSONArray("entries").getJSONArray(0).put(2, false);
            invalid.add(receiver.message(rawBoolean, 50));
            var rawFraction = receiver.state(1, "false");
            rawFraction.getJSONArray("entries").getJSONArray(0).put(1, 40.5);
            invalid.add(receiver.message(rawFraction, 50));
            var rawPlan = receiver.state(1, "false");
            rawPlan.getJSONObject("plans").put(receiver.party.room.h.id(), 20.25);
            invalid.add(receiver.message(rawPlan, 50));
            var deep = receiver.state(1, "false");
            Object nested = "bounded";
            for (int i = 0; i < 70; i++) nested = new JSONArray(List.of(nested));
            deep.put("extra", nested);
            invalid.add(receiver.message(deep, 50));
            for (var message : invalid) {
                assertThrows(IllegalArgumentException.class, () -> CoopMessages.payload(message));
                receiver.bridge.handle(message);
                assertTrue(receiver.runtime.pool.snapshot().isEmpty());
            }
            receiver.bridge.handle(receiver.message(receiver.state(1, "false"), 50));
            assertEquals(539.25f, receiver.runtime.visibleRemaining());
        }
    }
}
