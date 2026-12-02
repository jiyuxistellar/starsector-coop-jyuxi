package coop.combat;

import coop.net.CoopMessages;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Actual runtime/state flow with the pairwise guest transition used by the real OFFER path. */
class CoopSharedDeploymentMembershipTest {
    private static final String BATTLE = "membership";

    private static final class Battle implements AutoCloseable {
        final CoopDelegatedBattleCoordinatorTest.Rig rig = new CoopDelegatedBattleCoordinatorTest.Rig();
        final CoopD11DTRuntimeTest.Scene scene;
        final CoopSharedDeploymentRuntime host = new CoopSharedDeploymentRuntime(rig.h.net, rig.h.session);
        final CoopSharedDeploymentRuntime guest = new CoopSharedDeploymentRuntime(rig.a.net, rig.a.session);
        final Set<String> all;
        final Set<String> pair = Set.of(rig.h.id(), rig.a.id());

        Battle() { this(3); }

        Battle(int count) {
            var ends = List.of(rig.h, rig.a, rig.b, rig.c).subList(0, count);
            scene = new CoopD11DTRuntimeTest.Scene(ends);
            all = ends.stream().map(CoopDelegatedBattleCoordinatorTest.End::id)
                    .collect(java.util.stream.Collectors.toSet());
            hostTick(all, 100);
            scene.local(rig.a);
            guest.tick(scene.engine, BATTLE, false, rig.h.id(), pair, scene::key, scene::resolve, 100);
        }

        void hostTick(Set<String> players, long now) {
            scene.local(rig.h);
            host.tick(scene.engine, BATTLE, true, rig.h.id(), players, scene::key, scene::resolve, now);
        }

        CoopMessages.Message plan(String player, long seq) throws Exception {
            String member = scene.roster.stream().filter(m -> player.equals(scene.memberOwners.get(m))
                    && m.getDeploymentPointsCost() == 40).findFirst().orElseThrow().getId();
            return new CoopMessages.Message(CoopMessages.Type.DEPLOYMENT_POOL, rig.h.session.sessionId(),
                    seq, 200, new JSONObject().put("action", "PLAN").put("battleId", BATTLE)
                    .put("members", new JSONArray(List.of(member))).toString(), player);
        }

        void deployB(long now) throws Exception {
            deploy(rig.b, "deploy-b", now);
        }

        void deploy(CoopDelegatedBattleCoordinatorTest.End player, String nonce, long now) throws Exception {
            scene.local(rig.h);
            var request = scene.request(rig, player, nonce);
            var body = new JSONObject(request.payloadJson()).put("battleId", BATTLE);
            host.handle(copy(request, body), now);
        }

        CoopMessages.Message latestState() {
            return rig.h.net.wire.stream().filter(w -> "STATE".equals(
                    new CoopCombatSyncJson(w.m().payloadJson()).optString("action")))
                    .reduce((a, b) -> b).orElseThrow().m();
        }

        void receive(CoopMessages.Message message, long now) {
            scene.local(rig.a);
            guest.handle(message, now);
        }

        public void close() { rig.close(); }
    }

    private static CoopMessages.Message copy(CoopMessages.Message original, JSONObject body) {
        return new CoopMessages.Message(original.type(), original.sessionId(), original.seq(),
                original.sentAtMillis(), body.toString(), original.senderId());
    }

    @Test void pairwiseGuestAcceptsAuthorityReservationAndShipChargeForThirdParticipant() throws Exception {
        try (var battle = new Battle()) {
            battle.host.handle(battle.plan(battle.rig.b.id(), 1), 200);
            battle.hostTick(battle.all, 201);
            battle.receive(battle.latestState(), 202);
            assertEquals(600, battle.guest.pool.remaining());
            assertEquals(560, battle.guest.visibleRemaining(), "B's reservation must be visible to A");
            battle.deployB(300);
            battle.receive(battle.latestState(), 301);
            assertEquals(560, battle.guest.pool.remaining(), "B's deployed ship is charged once");
            assertEquals(560, battle.guest.visibleRemaining(), "reservation is replaced by the charge");
        }
    }

    @Test void departedOwnerKeepsItsChargeButCannotSendDeploymentCommands() throws Exception {
        try (var battle = new Battle()) {
            battle.deployB(200);
            battle.hostTick(battle.pair, 1000);
            battle.receive(battle.latestState(), 1001);
            assertEquals(560, battle.guest.pool.remaining(), "departure cannot refund deployed ships");
            int spawned = battle.scene.count.get();
            battle.host.handle(battle.plan(battle.rig.b.id(), 2), 1002);
            var request = battle.scene.request(battle.rig, battle.rig.b, "after-departure");
            battle.host.handle(copy(request, new JSONObject(request.payloadJson()).put("battleId", BATTLE)), 1003);
            assertEquals(spawned, battle.scene.count.get());
            assertEquals(560, battle.host.pool.remaining());
        }
    }

    @Test void foreignSenderCannotPublishRosterOrRefundShips() throws Exception {
        try (var battle = new Battle()) {
            battle.deployB(200);
            var state = battle.latestState();
            battle.receive(new CoopMessages.Message(state.type(), state.sessionId(), state.seq(),
                    state.sentAtMillis(), state.payloadJson(), battle.rig.b.id()), 201);
            assertEquals(600, battle.guest.pool.remaining());
            battle.receive(state, 202);
            assertEquals(560, battle.guest.pool.remaining());
        }
    }

    @Test void malformedOwnerOrPlanCannotHalfCommitStateOrConsumeItsSequence() throws Exception {
        try (var battle = new Battle()) {
            battle.deployB(200);
            var state = battle.latestState();
            var bad = new JSONObject(state.payloadJson());
            bad.getJSONObject("plans").put(battle.rig.c.id(), 40);
            assertThrows(IllegalArgumentException.class, () -> battle.receive(copy(state, bad), 201));
            assertEquals(600, battle.guest.pool.remaining());
            battle.receive(state, 202);
            assertEquals(560, battle.guest.pool.remaining(), "corrected same sequence must still apply");
        }
    }

    @Test void authorityRosterIsBoundedDistinctAndMustContainThisGuest() throws Exception {
        try (var battle = new Battle()) {
            battle.deployB(200);
            var state = battle.latestState();
            for (var players : List.of(
                    List.of(battle.rig.h.id(), battle.rig.h.id()),
                    List.of(battle.rig.h.id(), battle.rig.b.id()),
                    List.of(battle.rig.h.id(), battle.rig.a.id(), battle.rig.b.id(), battle.rig.c.id(), "fifth"))) {
                var bad = new JSONObject(state.payloadJson()).put("players", new JSONArray(players));
                assertThrows(IllegalArgumentException.class, () -> battle.receive(copy(state, bad), 201));
            }
            battle.receive(state, 202);
            assertEquals(560, battle.guest.pool.remaining());
        }
    }

    @Test void unchangedPlanHeartbeatRefreshesLeaseWithoutImmediateStateBroadcast() throws Exception {
        try (var battle = new Battle()) {
            battle.host.handle(battle.plan(battle.rig.b.id(), 1), 200);
            battle.hostTick(battle.all, 201);
            battle.rig.h.net.wire.clear();
            battle.host.handle(battle.plan(battle.rig.b.id(), 2), 250);
            battle.hostTick(battle.all, 251);
            assertTrue(battle.rig.h.net.wire.isEmpty(), "unchanged PLAN must not dirty the shared STATE");
        }
    }

    @Test void oneHostAndThreeGuestsRecognizeTheSameLedgerFromAsymmetricLocalTransitions() throws Exception {
        try (var battle = new Battle(4)) {
            battle.deploy(battle.rig.b, "b", 200);
            battle.deploy(battle.rig.c, "c", 201);
            var state = battle.latestState();
            for (var end : List.of(battle.rig.a, battle.rig.b, battle.rig.c)) {
                battle.scene.local(end);
                var replica = new CoopSharedDeploymentRuntime(end.net, end.session);
                replica.tick(battle.scene.engine, BATTLE, false, battle.rig.h.id(),
                        Set.of(battle.rig.h.id(), end.id()), battle.scene::key, battle.scene::resolve, 202);
                assertDoesNotThrow(() -> replica.handle(state, 203), "guest=" + end.id());
                assertEquals(520, replica.pool.remaining(), "all three guests must count B and C");
            }
        }
    }
}
