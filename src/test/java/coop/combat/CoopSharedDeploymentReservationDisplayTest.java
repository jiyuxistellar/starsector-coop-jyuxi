package coop.combat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CombatUIAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.net.CoopMessages;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.lwjgl.util.vector.Vector2f;

import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.End;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.Rig;
import static org.junit.jupiter.api.Assertions.*;

/** Production runtime/state-flow simulation; no native renderer or Windows game is involved. */
class CoopSharedDeploymentReservationDisplayTest {
    private static final String BATTLE = "shared-display";

    private static final class View {
        List<FleetMemberAPI> selected = List.of();
        String hud;
        final CombatEngineAPI engine;

        View(CoopD11DTRuntimeTest.Scene scene) {
            var ui = api(CombatUIAPI.class, (method, args) -> switch (method) {
                case "isShowingDeploymentDialog" -> true;
                case "getCurrentlySelectedInFleetDeploymentDialog" -> selected;
                default -> null;
            });
            engine = api(CombatEngineAPI.class, (method, args) -> switch (method) {
                case "getCombatUI" -> ui;
                case "getFleetManager" -> scene.manager;
                case "getShips" -> scene.ships;
                case "isEntityInPlay" -> scene.ships.contains(args[0]);
                case "maintainStatusForPlayerShip" -> { hud = (String) args[3]; yield null; }
                default -> null;
            });
        }
    }

    private static final class Battle implements AutoCloseable {
        final Rig rig = new Rig();
        final List<End> ends;
        final End authority;
        final Set<String> players = new HashSet<>();
        final CoopD11DTRuntimeTest.Scene scene;
        final Map<End, CoopSharedDeploymentRuntime> runtimes = new LinkedHashMap<>();
        final Map<End, View> views = new LinkedHashMap<>();

        Battle(int count, boolean delegated) {
            ends = List.of(rig.h, rig.a, rig.b, rig.c).subList(0, count);
            authority = delegated ? rig.a : rig.h;
            ends.forEach(end -> players.add(end.id()));
            scene = new CoopD11DTRuntimeTest.Scene(ends);
            for (var end : ends) {
                runtimes.put(end, new CoopSharedDeploymentRuntime(end.net, end.session));
                views.put(end, new View(scene));
                tick(end, 100);
            }
            deliverPlans(101);
            publish(102);
        }

        void tick(End end, long now) {
            scene.local(end);
            runtimes.get(end).tick(views.get(end).engine, BATTLE, end == authority,
                    authority.id(), players, scene::key, scene::resolve, now);
        }

        FleetMemberAPI member(End end, int cost) {
            return scene.roster.stream().filter(m -> scene.memberOwners.get(m).equals(end.id())
                    && m.getDeploymentPointsCost() == cost).findFirst().orElseThrow();
        }

        void select(End end, List<FleetMemberAPI> selected, long now) {
            views.get(end).selected = selected;
            tick(end, now);
        }

        void deliverPlans(long now) {
            for (var end : ends) {
                var plans = end.net.wire.stream().filter(w -> isAction(w.m(), "PLAN")).toList();
                end.net.wire.removeAll(plans);
                scene.local(authority);
                for (var wire : plans) runtimes.get(authority).handle(wire.m(), now);
            }
        }

        CoopMessages.Message publish(long now) {
            tick(authority, now);
            var states = authority.net.wire.stream().filter(w -> isAction(w.m(), "STATE")).toList();
            assertFalse(states.isEmpty(), "authority must publish the dirty public reservation ledger");
            var latest = states.get(states.size() - 1).m();
            authority.net.wire.removeAll(states);
            for (var end : ends) if (end != authority) runtimes.get(end).handle(latest, now + 1);
            for (var end : ends) tick(end, now + 2);
            return latest;
        }

        void assertHud(float remaining) {
            String expected = "剩余 " + remaining + " / 600";
            for (var end : ends) assertEquals(expected, views.get(end).hud, "player=" + end.id());
        }

        public void close() { rig.close(); }
    }

    private static boolean isAction(CoopMessages.Message message, String action) {
        return message.type() == CoopMessages.Type.DEPLOYMENT_POOL
                && action.equals(new CoopCombatSyncJson(message.payloadJson()).optString("action"));
    }

    @TestFactory Collection<DynamicTest> twoToFourPlayersSeeEveryReservationAndChargeInBothDirections() {
        var tests = new ArrayList<DynamicTest>();
        for (int n = 2; n <= 4; n++) for (boolean delegated : List.of(false, true)) {
            int count = n;
            tests.add(DynamicTest.dynamicTest("players=" + n + ", guestAuthority=" + delegated, () -> {
                try (var battle = new Battle(count, delegated)) {
                    battle.assertHud(600);
                    long now = 300;
                    int selectedCount = 0;
                    for (var end : battle.ends) {
                        battle.select(end, List.of(battle.member(end, 40)), now);
                        battle.deliverPlans(now + 1);
                        battle.publish(now + 2);
                        battle.assertHud(600 - ++selectedCount * 40);
                        now += 300;
                    }

                    // Converting a confirmed reservation to an actual ship is one charge, not two.
                    var first = battle.ends.get(0);
                    var member = battle.member(first, 40);
                    var deployed = battle.scene.manager.spawnFleetMember(member, new Vector2f(), 90, 0);
                    battle.publish(now);
                    battle.assertHud(600 - count * 40);
                    assertEquals(560, battle.runtimes.get(battle.authority).pool.remaining());
                    now += 300;

                    // Everyone cancels remaining selections. All sides retain only the deployed 40.
                    for (var end : battle.ends) battle.select(end, List.of(), now);
                    battle.deliverPlans(now + 1);
                    battle.publish(now + 2);
                    battle.assertHud(560);

                    // The existing death refund remains global and happens exactly once.
                    battle.scene.ships.remove(deployed);
                    battle.scene.dead.add(member);
                    battle.publish(now + 602);
                    battle.assertHud(600);
                    battle.publish(now + 1202);
                    battle.assertHud(600);
                }
            }));
        }
        return tests;
    }

    @Test void localCancelWaitsForAuthorityAndLateStateCannotRestoreAnOldReservation() {
        try (var battle = new Battle(4, false)) {
            var guest = battle.rig.a;
            battle.select(guest, List.of(battle.member(guest, 40)), 300);
            battle.deliverPlans(301);
            var reserved = battle.publish(302);
            battle.assertHud(560);

            battle.select(guest, List.of(), 500);
            // No optimistic refund that could flicker back on receipt of an older authority state.
            battle.assertHud(560);
            battle.deliverPlans(501);
            battle.publish(502);
            battle.assertHud(600);

            for (var end : battle.ends) {
                battle.runtimes.get(end).handle(reserved, 600);
                battle.tick(end, 601);
            }
            battle.assertHud(600);
        }
    }

    @Test void onlyAuthorityAndOwnedRosterCanChangeSharedReservationDisplay() {
        try (var battle = new Battle(3, false)) {
            var guest = battle.rig.a;
            var stolen = battle.member(battle.rig.h, 40);
            var plan = new CoopMessages.Message(CoopMessages.Type.DEPLOYMENT_POOL,
                    guest.session.sessionId(), 900, 300,
                    new JSONObject(Map.of("action", "PLAN", "battleId", BATTLE,
                            "members", new JSONArray(List.of(stolen.getId())))).toString(), guest.id());
            battle.scene.local(battle.authority);
            battle.runtimes.get(battle.authority).handle(plan, 300);
            var state = battle.publish(302);
            battle.assertHud(600);

            var forged = new CoopCombatSyncJson(state.payloadJson());
            forged.put("plans", new JSONObject(Map.of(guest.id(), 500)));
            var message = new CoopMessages.Message(state.type(), state.sessionId(), 9999,
                    400, forged.toString(), guest.id());
            for (var end : battle.ends) {
                battle.runtimes.get(end).handle(message, 400);
                battle.tick(end, 401);
            }
            battle.assertHud(600);
        }
    }
}
