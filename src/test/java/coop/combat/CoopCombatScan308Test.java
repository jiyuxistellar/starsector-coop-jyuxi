package coop.combat;

import com.fs.starfarer.api.combat.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.function.Function;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopFleetCommandScopeBridgeTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Finite native-call counts coupled to command authorization and safe placement outcomes. */
class CoopCombatScan308Test {
    private static final class CommandRig implements AutoCloseable {
        final World world = new World();
        final Vessel own = world.add(GUEST, "own", false);
        final Map<ShipAPI, Integer> mapped = new IdentityHashMap<>();
        final Map<ShipAPI, Integer> deploymentReads = new IdentityHashMap<>();
        final CombatFleetManagerAPI friendly = manager(world.friendly), enemy = manager(world.enemy);
        final CombatEngineAPI engine;
        final CoopFleetCommandExecutor executor;
        Function<ShipAPI, String> mapping;
        int shipReads;
        boolean noPlayer;

        CommandRig() {
            engine = forwarding(CombatEngineAPI.class, (p, method, args) -> {
                if (method.getName().equals("getPlayerShip") && noPlayer) return null;
                if (method.getName().equals("getShips")) shipReads++;
                Object value = forward(method, world.engine, args);
                if (value == world.friendly) return friendly;
                if (value == world.enemy) return enemy;
                return value;
            });
            executor = new CoopFleetCommandExecutor(ship -> {
                mapped.merge(ship, 1, Integer::sum);
                return mapping == null ? world.entityId(ship) : mapping.apply(ship);
            }, () -> HOST, () -> 0L);
        }

        private CombatFleetManagerAPI manager(CombatFleetManagerAPI delegate) {
            return forwarding(CombatFleetManagerAPI.class, (p, method, args) -> {
                if (method.getName().equals("getDeployedFleetMember"))
                    deploymentReads.merge((ShipAPI) args[0], 1, Integer::sum);
                return forward(method, delegate, args);
            });
        }

        Vessel target(String owner, String id) {
            Vessel target = world.add(owner, id, false); target.side = 1; return target;
        }

        CoopFleetCommand.Request request(CoopFleetCommand.Action action, String target) {
            return new CoopFleetCommand.Request("s", "b", GUEST, 1, 0, action,
                    action == CoopFleetCommand.Action.ENGAGE_TARGET ? own.entityId() : "", target);
        }

        List<CoopFleetCommandScope.Binding> admit(CoopFleetCommand.Request request) {
            executor.refreshScope(engine, () -> true);
            var bindings = executor.select(request);
            assertFalse(bindings.isEmpty());
            resetCounts();
            return bindings;
        }

        void resetCounts() { shipReads = 0; mapped.clear(); deploymentReads.clear(); }
        CoopFleetCommand.Result apply(CoopFleetCommand.Request request, List<CoopFleetCommandScope.Binding> bindings) {
            return executor.apply(engine, request, bindings, () -> true);
        }
        public void close() { executor.close(true); }
    }

    private static String localTarget(String member) {
        return new CoopBattleEntityId(HOST, "fleet-member:" + member).wireKey();
    }

    @Test void engageSharesOneNativeRosterAndIdentityPassWithTargetLookup() {
        try (var r = new CommandRig()) {
            Vessel other = r.world.add(OTHER, "other", true);
            Vessel target = r.target(null, "enemy");
            var request = r.request(CoopFleetCommand.Action.ENGAGE_TARGET, localTarget("enemy"));
            var admitted = r.admit(request);
            assertEquals(CoopFleetCommand.Code.APPLIED, r.apply(request, admitted).code());
            assertEquals(1, r.shipReads);
            for (Vessel vessel : r.world.vessels) assertEquals(1, r.mapped.get(vessel.ship));
            assertEquals(1, r.deploymentReads.get(r.own.ship));
            assertEquals(1, r.deploymentReads.get(target.ship));
            assertFalse(r.deploymentReads.containsKey(other.ship));
            assertEquals(List.of(target.ship), r.own.targets);
            assertEquals(List.of("normal:orderSearchAndDestroy:own"), r.world.calls);
            assertEquals(99, r.world.normalPoints.getModifiedInt());
        }
    }

    @Test void executionRevalidatesAdmittedDeploymentsWithoutReadingOtherPlayersPermissions() {
        try (var r = new CommandRig()) {
            Vessel other = r.world.add(OTHER, "other", true);
            var request = r.request(CoopFleetCommand.Action.SEARCH_AND_DESTROY, "");
            var admitted = r.admit(request);
            // A late same-owner deployment is observed but never joins the admitted command.
            Vessel late = r.world.add(GUEST, "late", true);
            r.own.ai = null; // Search/retreat do not require the ENGAGE target-override AI capability.
            assertEquals(CoopFleetCommand.Code.APPLIED, r.apply(request, admitted).code());
            assertEquals(1, r.shipReads);
            assertEquals(1, r.deploymentReads.get(r.own.ship));
            assertFalse(r.deploymentReads.containsKey(other.ship));
            assertFalse(r.deploymentReads.containsKey(late.ship));
            assertEquals(List.of("normal:orderSearchAndDestroy:own"), r.world.calls);
            assertEquals(99, r.world.normalPoints.getModifiedInt());
        }
    }

    @TestFactory List<DynamicTest> commandCallbacksCannotGiveTheNextCommandStaleAuthority() {
        List<DynamicTest> tests = new ArrayList<>();
        for (String change : List.of("owner", "deployment", "ally-pool", "dead-duplicate", "replacement", "pilot", "target-side")) {
            tests.add(DynamicTest.dynamicTest(change, () -> {
                try (var r = new CommandRig()) {
                    Vessel target = r.target(null, "enemy");
                    var engage = r.request(CoopFleetCommand.Action.ENGAGE_TARGET, localTarget("enemy"));
                    var admitted = r.admit(engage);
                    r.own.ai = proxy(ShipAIPlugin.class, (name, args) -> {
                        if (!name.equals("setTargetOverride") || args[0] == null) return null;
                        r.own.targets.add((ShipAPI) args[0]);
                        switch (change) {
                            case "owner" -> r.own.owner = OTHER;
                            case "deployment" -> r.own.deployedNow = false;
                            case "ally-pool" -> r.own.ally = true;
                            case "dead-duplicate" -> r.world.add(GUEST, "own", true).alive = false;
                            case "replacement" -> { r.world.vessels.remove(r.own); r.world.add(GUEST, "own", false); }
                            case "pilot" -> {
                                var pilot = new CoopCombatPilotShipAI(r.own.ship, r.own.ai);
                                pilot.setInput(input()); r.own.ai = pilot;
                            }
                            case "target-side" -> target.side = 0;
                            default -> fail(change);
                        }
                        return null;
                    });
                    assertEquals(CoopFleetCommand.Code.APPLIED, r.apply(engage, admitted).code());
                    assertEquals(1, r.shipReads);
                    r.resetCounts();
                    var second = change.equals("target-side") ? engage
                            : new CoopFleetCommand.Request("s", "b", GUEST, 2, 0,
                                    CoopFleetCommand.Action.SEARCH_AND_DESTROY, "", "");
                    assertEquals(change.equals("target-side") ? CoopFleetCommand.Code.TARGET_NOT_HOSTILE
                            : CoopFleetCommand.Code.UNAUTHORIZED, r.apply(second, admitted).code());
                    assertEquals(1, r.shipReads, "each execution observes callback changes anew");
                    assertEquals(1, r.world.calls.size());
                    assertEquals(99, r.world.normalPoints.getModifiedInt(), "rejection cannot charge another CP");
                }
            }));
        }
        return tests;
    }

    @TestFactory List<DynamicTest> missingOrInvalidNativePlayerCannotReuseEarlierAuthority() {
        List<DynamicTest> tests = new ArrayList<>();
        for (String state : List.of("missing", "invalid-side")) {
            tests.add(DynamicTest.dynamicTest(state, () -> {
                try (var r = new CommandRig()) {
                    var request = r.request(CoopFleetCommand.Action.SEARCH_AND_DESTROY, "");
                    var admitted = r.admit(request);
                    if (state.equals("missing")) r.noPlayer = true;
                    else r.world.host.side = 2;
                    assertEquals(CoopFleetCommand.Code.UNAUTHORIZED, r.apply(request, admitted).code());
                    assertEquals(0, r.shipReads); assertTrue(r.mapped.isEmpty());
                    assertTrue(r.world.calls.isEmpty());
                    assertEquals(100, r.world.normalPoints.getModifiedInt());
                }
            }));
        }
        return tests;
    }

    @Test void targetUsesRemoteIdentityWithoutAlsoMatchingItsLocalFallback() {
        try (var r = new CommandRig()) {
            Vessel target = r.target(OTHER, "enemy");
            var request = r.request(CoopFleetCommand.Action.ENGAGE_TARGET, localTarget("enemy"));
            var admitted = r.admit(request);
            assertEquals(CoopFleetCommand.Code.TARGET_NOT_FOUND, r.apply(request, admitted).code());
            assertEquals(1, r.shipReads); assertTrue(r.world.calls.isEmpty());
            request = r.request(CoopFleetCommand.Action.ENGAGE_TARGET, target.entityId());
            assertEquals(CoopFleetCommand.Code.APPLIED, r.apply(request, admitted).code());
            assertEquals(List.of(target.ship), r.own.targets);
        }
    }

    @Test void failedRemoteMapperStillUsesTheOriginalNativeTargetFallback() {
        try (var r = new CommandRig()) {
            Vessel target = r.target(null, "enemy");
            r.mapping = ship -> {
                if (ship == target.ship) throw new IllegalStateException("mod mapper");
                return r.world.entityId(ship);
            };
            var request = r.request(CoopFleetCommand.Action.ENGAGE_TARGET, localTarget("enemy"));
            var admitted = r.admit(request);
            assertEquals(CoopFleetCommand.Code.APPLIED, r.apply(request, admitted).code());
            assertEquals(1, r.shipReads); assertEquals(List.of(target.ship), r.own.targets);
        }
    }

    @Test void duplicateNativeTargetRemainsAmbiguousEvenWhenOneCopyIsDead() {
        try (var r = new CommandRig()) {
            r.target(null, "enemy"); r.target(null, "enemy").alive = false;
            var request = r.request(CoopFleetCommand.Action.ENGAGE_TARGET, localTarget("enemy"));
            var admitted = r.admit(request);
            assertEquals(CoopFleetCommand.Code.TARGET_NOT_FOUND, r.apply(request, admitted).code());
            assertEquals(1, r.shipReads); assertTrue(r.world.calls.isEmpty());
            assertEquals(100, r.world.normalPoints.getModifiedInt());
        }
    }

    private static final class PlacementRig {
        final List<ShipAPI> ships = new ArrayList<>();
        final Set<ShipAPI> inPlay = Collections.newSetFromMap(new IdentityHashMap<>());
        int reads;
        float width = 10000f, height = 10000f;
        final CombatEngineAPI engine = proxy(CombatEngineAPI.class, (name, args) -> switch (name) {
            case "getMapWidth" -> width;
            case "getMapHeight" -> height;
            case "getShips" -> { reads++; yield ships; }
            case "isEntityInPlay" -> inPlay.contains((ShipAPI) args[0]);
            default -> null;
        });
        ShipAPI add(Vector2f at, float radius) {
            ShipAPI ship = proxy(ShipAPI.class, (name, args) -> switch (name) {
                case "getLocation" -> at;
                case "getCollisionRadius" -> radius;
                default -> null;
            });
            ships.add(ship); inPlay.add(ship); return ship;
        }
    }

    @Test void entryChecksSeveralCandidatesUsingOneRoster() {
        var r = new PlacementRig();
        Vector2f blocked = new Vector2f(0, -5500);
        r.add(blocked, 300f); r.ships.add(null);
        Vector2f at = CoopCombatSpawnPlacement.entry(r.engine, 300f, List.of());
        assertNotNull(at); assertEquals(1, r.reads);
        assertTrue(Vector2f.sub(at, blocked, null).length() >= 750f);
        assertEquals(new Vector2f(800f, -5500f), at);
    }

    @Test void radialSearchSharesItsRosterAcrossBlockedFirstRing() {
        var r = new PlacementRig(); r.add(new Vector2f(), 500f);
        Vector2f at = CoopCombatSpawnPlacement.find(r.engine, new Vector2f(), 300f, List.of());
        assertNotNull(at); assertEquals(1, r.reads);
        assertEquals(new Vector2f(1000f, 0f), at);
    }

    @TestFactory List<DynamicTest> eachPlacementReobservesNewHullsAndRetainsUnpublishedReservations() {
        List<DynamicTest> tests = new ArrayList<>();
        for (String search : List.of("entry", "reinforcement", "radial")) {
            tests.add(DynamicTest.dynamicTest(search, () -> {
                var r = new PlacementRig();
                List<CoopCombatSpawnPlacement.Reserved> reserved = new ArrayList<>();
                Vector2f first = placement(search, r.engine, reserved);
                assertNotNull(first); r.add(first, 300f);
                Vector2f second = placement(search, r.engine, reserved);
                assertNotNull(second); assertTrue(Vector2f.sub(first, second, null).length() >= 750f);
                reserved.add(new CoopCombatSpawnPlacement.Reserved(second, 300f));
                Vector2f third = placement(search, r.engine, reserved);
                assertNotNull(third);
                assertTrue(Vector2f.sub(first, third, null).length() >= 750f);
                assertTrue(Vector2f.sub(second, third, null).length() >= 750f);
                assertEquals(3, r.reads, "one fresh native roster for each separate search");
            }));
        }
        return tests;
    }

    @Test void tooSmallMapKeepsTheOriginalZeroRosterReadExit() {
        var r = new PlacementRig(); r.width = 500f;
        assertNull(CoopCombatSpawnPlacement.entry(r.engine, 300f, List.of()));
        assertNull(CoopCombatSpawnPlacement.reinforcement(r.engine, 300f, List.of()));
        assertNull(CoopCombatSpawnPlacement.find(r.engine, new Vector2f(), 300f, List.of()));
        assertEquals(0, r.reads);
    }

    @Test void searchesPreserveTheirExistingMissingLocationPolicies() {
        var r = new PlacementRig(); r.add(null, 300f);
        assertNotNull(CoopCombatSpawnPlacement.entry(r.engine, 300f, List.of()));
        assertThrows(NullPointerException.class,
                () -> CoopCombatSpawnPlacement.find(r.engine, new Vector2f(), 300f, List.of()));
        assertEquals(2, r.reads);
    }

    private static Vector2f placement(String kind, CombatEngineAPI engine,
                                      List<CoopCombatSpawnPlacement.Reserved> reserved) {
        return switch (kind) {
            case "entry" -> CoopCombatSpawnPlacement.entry(engine, 300f, reserved);
            case "reinforcement" -> CoopCombatSpawnPlacement.reinforcement(engine, 300f, reserved);
            case "radial" -> CoopCombatSpawnPlacement.find(engine, new Vector2f(), 300f, reserved);
            default -> throw new IllegalArgumentException(kind);
        };
    }

    @SuppressWarnings("unchecked")
    private static <T> T forwarding(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler);
    }

    private static Object forward(Method method, Object delegate, Object[] args) throws Throwable {
        try { return method.invoke(delegate, args); }
        catch (InvocationTargetException ex) { throw ex.getCause(); }
    }
}
