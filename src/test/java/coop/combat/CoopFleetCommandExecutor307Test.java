package coop.combat;

import com.fs.starfarer.api.combat.ShipAIPlugin;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import coop.net.CoopConnectionRole;
import coop.testing.RecordingNetService;
import coop.time.CoopSharedPauseCoordinator;
import java.util.List;
import org.junit.jupiter.api.Test;
import static coop.combat.CoopFleetCommandScopeBridgeTest.*;
import static coop.combat.CoopFleetCommandBridgeRoutingTest.field;
import static coop.combat.CoopFleetCommandBridgeRoutingTest.invoke;
import static org.junit.jupiter.api.Assertions.*;

/** Native executor lifetime and reuse; existing bridge suites retain admission/lease/CP regressions. */
class CoopFleetCommandExecutor307Test {
    static CoopFleetCommand.Request request(CoopFleetCommand.Action action, String own, String target) {
        return new CoopFleetCommand.Request("s", "b", GUEST, 1, 0, action, own, target);
    }

    @Test void scopeIsRevokedBeforeReadinessQueriesAndNullEngineDoesNotQuery() {
        var world = new World(); world.add(GUEST, "own", false);
        var executor = new CoopFleetCommandExecutor(world::entityId, () -> HOST, () -> 0L);
        var request = request(CoopFleetCommand.Action.SEARCH_AND_DESTROY, "", "");
        executor.refreshScope(world.engine, () -> true); var admitted = executor.select(request);
        assertEquals(1, admitted.size());
        executor.refreshScope(null, () -> { fail("null engine queried readiness"); return true; });
        assertTrue(executor.select(request).isEmpty());
        executor.refreshScope(world.engine, () -> true);
        assertThrows(IllegalStateException.class, () -> executor.apply(world.engine, request, admitted, () -> {
            assertTrue(executor.select(request).isEmpty(), "old permissions revoked before querying external readiness");
            throw new IllegalStateException("readiness unavailable");
        }));
        assertTrue(world.calls.isEmpty()); assertEquals(100, world.normalPoints.getModifiedInt());
        executor.close(true);
    }

    static final class TrackingService extends RecordingNetService {
        int polls;
        TrackingService() { super(CoopConnectionRole.HOST, 3); }
        @Override public boolean isConnected() { polls++; return true; }
    }

    @Test void realBridgeNullEngineRefreshAndApplyNeverPollTheNetwork() {
        var source = new CoopFleetCommandBridgeRoutingTest.Fixture();
        var service = new TrackingService();
        var bridge = new CoopBattleBridge(service, source.session, () -> 1000L, new CoopSharedPauseCoordinator());
        try {
            field(bridge, "sharedBattleTransition", field(source.bridge, "sharedBattleTransition"));
            field(bridge, "localBattleActive", true); field(bridge, "sawCombatFrame", true);
            field(bridge, "localBattleSharesTransition", true);
            invoke(bridge, "refreshFleetCommandScope", new Class<?>[]{CombatEngineAPI.class}, new Object[]{null});
            invoke(bridge, "applyFleetCommandToEngine",
                    new Class<?>[]{CombatEngineAPI.class, CoopFleetCommand.Request.class, List.class},
                    null, request(CoopFleetCommand.Action.SEARCH_AND_DESTROY, "", ""), List.of());
            assertEquals(0, service.polls, "null native engine exits before the readiness network poll");
            var world = new World(); world.add(GUEST, "own", false); bridge.setCombatEntityMapper(world::entityId);
            invoke(bridge, "refreshFleetCommandScope", new Class<?>[]{CombatEngineAPI.class}, world.engine);
            assertEquals(1, service.polls, "a real engine still performs the original readiness query");
        } finally { bridge.close(); source.bridge.close(); }
    }

    @Test void closedExecutorCannotRecaptureScopeSpendPointsOrExecuteOldBindings() {
        var world = new World(); var own = world.add(GUEST, "own", false);
        var executor = new CoopFleetCommandExecutor(world::entityId, () -> HOST, () -> 0L);
        var request = request(CoopFleetCommand.Action.SEARCH_AND_DESTROY, "", "");
        executor.refreshScope(world.engine, () -> true); var admitted = executor.select(request);
        assertEquals(CoopFleetCommand.Code.APPLIED, executor.apply(world.engine, request, admitted, () -> true).code());
        assertEquals(99, world.normalPoints.getModifiedInt());
        executor.close(true); executor.refreshScope(world.engine, () -> true);
        assertTrue(executor.select(request).isEmpty());
        assertEquals(CoopFleetCommand.Code.WRONG_BATTLE, executor.apply(world.engine, request, admitted, () -> true).code());
        assertEquals(List.of("normal:orderSearchAndDestroy:own"), world.calls);
        assertEquals(99, world.normalPoints.getModifiedInt(), "close and rejected late callbacks never refund or charge CP");
    }

    @Test void ordinaryBattleResetRestoresOwnTargetAndAllowsTheNextBattleWithoutRefund() {
        var world = new World(); var own = world.add(GUEST, "own", false);
        var enemy = world.add("enemy", "target", false); enemy.side = 1;
        var executor = new CoopFleetCommandExecutor(world::entityId, () -> HOST, () -> 0L);
        var engage = request(CoopFleetCommand.Action.ENGAGE_TARGET, own.entityId(), enemy.entityId());
        executor.refreshScope(world.engine, () -> true);
        assertEquals(CoopFleetCommand.Code.APPLIED,
                executor.apply(world.engine, engage, executor.select(engage), () -> true).code());
        assertEquals(List.of(enemy.ship), own.targets);
        executor.clearTargets(); executor.resetScope();
        assertEquals(2, own.targets.size()); assertNull(own.targets.get(1));
        assertEquals(99, world.normalPoints.getModifiedInt());
        var search = request(CoopFleetCommand.Action.SEARCH_AND_DESTROY, "", "");
        executor.refreshScope(world.engine, () -> true);
        assertEquals(CoopFleetCommand.Code.APPLIED,
                executor.apply(world.engine, search, executor.select(search), () -> true).code());
        assertEquals(98, world.normalPoints.getModifiedInt()); executor.close(true);
    }

    @Test void oldOwnerCloseCannotClearReplacementAiTargetsAndIsIdempotent() {
        var world = new World(); var own = world.add(GUEST, "own", false);
        var enemy = world.add("enemy", "target", false); enemy.side = 1;
        var executor = new CoopFleetCommandExecutor(world::entityId, () -> HOST, () -> 0L);
        var engage = request(CoopFleetCommand.Action.ENGAGE_TARGET, own.entityId(), enemy.entityId());
        executor.refreshScope(world.engine, () -> true);
        assertEquals(CoopFleetCommand.Code.APPLIED,
                executor.apply(world.engine, engage, executor.select(engage), () -> true).code());
        ShipAIPlugin replacement = proxy(ShipAIPlugin.class, (name, args) -> {
            if (name.equals("setTargetOverride")) fail("old owner changed replacement AI");
            return null;
        });
        own.ai = replacement; executor.close(false); executor.close(true); executor.clearTargets();
        assertSame(replacement, own.ai); assertEquals(List.of(enemy.ship), own.targets);
        assertEquals(99, world.normalPoints.getModifiedInt());
    }
}
