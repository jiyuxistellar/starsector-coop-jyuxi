package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static coop.combat.CoopFleetCommandBridgeRoutingTest.field;
import static coop.combat.CoopFleetCommandBridgeRoutingTest.invoke;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises production admission and application with live, mutable deployment/ownership state. */
class CoopFleetCommandScopeBridgeTest {
    static final String HOST = "host-player", GUEST = "guest-two", OTHER = "guest-one";
    static class Vessel {
        final String id;
        String owner;
        int side = 0;
        boolean alive = true, hulk, inPlay = true, fighter, station, module, ally;
        boolean deployedNow = true, orders = true, retreat = true, mismatchMember;
        ShipAIPlugin ai;
        final List<ShipAPI> targets = new ArrayList<>();
        final ShipAPI ship;
        final DeployedFleetMemberAPI deployed;
        final FleetMemberAPI member;
        Vessel(String owner, String id, boolean ally) {
            this.owner = owner; this.id = id; this.ally = ally;
            ai = proxy(ShipAIPlugin.class, (name, args) -> {
                if (name.equals("setTargetOverride")) targets.add((ShipAPI) args[0]);
                return null;
            });
            member = proxy(FleetMemberAPI.class, (name, args) ->
                    name.equals("getId") ? (mismatchMember ? "wrong" : id) : null);
            ship = proxy(ShipAPI.class, (name, args) -> switch (name) {
                case "getId", "getFleetMemberId" -> id;
                case "getOwner" -> side;
                case "isAlive" -> alive;
                case "isHulk" -> hulk;
                case "isFighter" -> fighter;
                case "isStation" -> station;
                case "isStationModule" -> module;
                case "getShipAI" -> ai;
                case "setShipAI" -> { ai = (ShipAIPlugin) args[0]; yield null; }
                default -> null;
            });
            deployed = proxy(DeployedFleetMemberAPI.class, (name, args) -> switch (name) {
                case "getShip" -> ship;
                case "getMember" -> member;
                case "isAlly" -> this.ally;
                case "isFighterWing" -> fighter;
                case "isStation" -> station;
                case "isStationModule" -> module;
                case "canBeGivenOrders" -> orders;
                case "canBeGivenRetreatOrders" -> retreat;
                default -> null;
            });
        }
        String entityId() { return owner == null ? null : new CoopBattleEntityId(owner, id).wireKey(); }
    }
    static class World {
        final List<Vessel> vessels = new ArrayList<>();
        final Vessel host = new Vessel(null, "host-pilot", false);
        final List<String> calls = new ArrayList<>();
        AtomicInteger mutations = new AtomicInteger();
        final CombatTaskManagerAPI normalTasks = tasks(false), allyTasks = tasks(true);
        boolean failRead, paused;
        final MutableStat normalPoints = new MutableStat(100);
        final MutableStat allyPoints = new MutableStat(100);
        String failingMember;
        boolean pauseAfterMutation;
        final CombatFleetManagerAPI friendly = manager(0), enemy = manager(1);
        final CombatEngineAPI engine = proxy(CombatEngineAPI.class, (name, args) -> switch (name) {
            case "getPlayerShip" -> host.ship;
            case "isPaused" -> paused;
            case "getShips" -> {
                if (failRead) throw new IllegalStateException("mod accessor");
                yield vessels.stream().map(v -> v.ship).toList();
            }
            case "isEntityInPlay" -> vessels.stream().anyMatch(v -> v.ship == args[0] && v.inPlay);
            case "getFleetManager" -> ((Integer) args[0]) == 0 ? friendly : enemy;
            default -> null;
        });
        World() { vessels.add(host); }
        Vessel add(String owner, String id, boolean ally) {
            Vessel v = new Vessel(owner, id, ally); vessels.add(v); return v;
        }
        String entityId(ShipAPI ship) {
            return vessels.stream().filter(v -> v.ship == ship).findFirst().map(Vessel::entityId).orElse(null);
        }
        CombatFleetManagerAPI manager(int side) {
            return proxy(CombatFleetManagerAPI.class, (name, args) -> switch (name) {
                case "getTaskManager" -> (Boolean) args[0] ? allyTasks : normalTasks;
                case "getDeployedFleetMember" -> vessels.stream().filter(v ->
                        v.ship == args[0] && v.side == side && v.deployedNow).map(v -> v.deployed).findFirst().orElse(null);
                default -> null;
            });
        }
        CombatTaskManagerAPI tasks(boolean ally) {
            return proxy(CombatTaskManagerAPI.class, (name, args) -> {
                if (name.equals("getCommandPointsStat")) return ally ? allyPoints : normalPoints;
                if (name.equals("getCommandPointsLeft")) return (ally ? allyPoints : normalPoints).getModifiedInt();
                if (name.equals("setFullAssault") || name.equals("orderFullRetreat")
                        || (name.equals("orderSearchAndDestroy") && (args == null || args.length == 0))) {
                    fail("side-wide task-manager mutation: " + name);
                }
                if (name.equals("createAssignment")) {
                    fail("creating a shared assignment reassigns other ships");
                }
                if (name.equals("orderRetreat") || name.equals("orderSearchAndDestroy") || name.equals("giveAssignment")) {
                    assertNotNull(args); assertInstanceOf(DeployedFleetMemberAPI.class, args[0]);
                    var member = (DeployedFleetMemberAPI) args[0];
                    calls.add((ally ? "ally:" : "normal:") + name + ":" + member.getMember().getId());
                    mutations.incrementAndGet();
                    if (pauseAfterMutation) paused = true;
                    assertEquals(false, args[args.length == 3 ? 1 : args.length - 1], "native API must not charge CP twice");
                    if (member.getMember().getId().equals(failingMember)) throw new IllegalStateException("mod failure after native write");
                }
                return null;
            });
        }
    }
    static class Fixture extends CoopFleetCommandBridgeRoutingTest.Fixture {
        final World world = new World();
        final Vessel own = world.add(GUEST, "own", false);
        Fixture() {
            bridge.setCombatEntityMapper(world::entityId);
            field(bridge, "fleetCommandEngine", world.engine);
        }
        CoopFleetCommand.Request request(CoopFleetCommand.Action action, String controlled, String target) {
            String battle = ((CoopBattleTransition) field(bridge, "sharedBattleTransition")).battleId();
            return new CoopFleetCommand.Request(session.sessionId(), battle, GUEST, 1, 0, action, controlled, target);
        }
        void queue(CoopFleetCommand.Action action) { receive(GUEST, request(action, "", "")); }
        @Override void apply() {
            invoke(bridge, "applyPendingFleetCommands", new Class<?>[]{CombatEngineAPI.class, long.class}, world.engine, 1000L);
        }
        CoopFleetCommand.Code code() { return service.lastResult().code(); }
    }

    @Test void searchOrdersOnlyOwnersShipsAndSelectsEachDeploymentTaskManager() {
        Fixture f = new Fixture(); f.world.add(GUEST, "ally-own", true);
        f.world.add(OTHER, "other", false); f.world.add(null, "nex-ally", true);
        f.world.add(HOST, "host-ai", false);
        f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY); f.apply();
        assertEquals(CoopFleetCommand.Code.APPLIED, f.code());
        assertEquals(List.of("ally:orderSearchAndDestroy:ally-own", "normal:orderSearchAndDestroy:own"), f.world.calls);
    }
    @Test void retreatOrdersOnlyAdmittedMembersWithoutSideWideRetreat() {
        Fixture f = new Fixture(); f.world.add(OTHER, "other", true);
        f.queue(CoopFleetCommand.Action.FULL_RETREAT); f.apply();
        assertEquals(List.of("normal:orderRetreat:own"), f.world.calls);
        assertEquals(CoopFleetCommand.Code.APPLIED, f.code());
    }
    @Test void fullAssaultFailsExplicitlyBecauseNativeFlagIsSideWide() {
        Fixture f = new Fixture(); f.queue(CoopFleetCommand.Action.FULL_ASSAULT); f.apply();
        assertEquals(CoopFleetCommand.Code.ENGINE_REJECTED, f.code());
        assertEquals(0, f.channel().pendingCount()); assertTrue(f.world.calls.isEmpty());
    }
    @Test void guessedOtherPlayersIdIsRejectedBeforeQueue() {
        Fixture f = new Fixture(); Vessel other = f.world.add(OTHER, "other", false);
        f.receive(GUEST, f.request(CoopFleetCommand.Action.ENGAGE_TARGET, other.entityId(), "enemy"));
        assertEquals(CoopFleetCommand.Code.UNAUTHORIZED, f.code()); assertEquals(0, f.channel().pendingCount());
    }
    @Test void guessedHostEntityIdIsRejectedBeforeQueue() {
        Fixture f = new Fixture(); f.receive(GUEST, f.request(CoopFleetCommand.Action.ENGAGE_TARGET,
                new CoopBattleEntityId(HOST, "fleet-member:host-pilot").wireKey(), "enemy"));
        assertEquals(CoopFleetCommand.Code.UNAUTHORIZED, f.code()); assertTrue(f.world.calls.isEmpty());
    }
    @Test void engageUsesLiveHostileDeploymentAndOwnersAllyTaskManager() {
        Fixture f = new Fixture(); f.own.ally = true;
        Vessel target = f.world.add(null, "enemy", false); target.side = 1;
        f.receive(GUEST, f.request(CoopFleetCommand.Action.ENGAGE_TARGET, f.own.entityId(),
                new CoopBattleEntityId(HOST, "fleet-member:enemy").wireKey())); f.apply();
        assertEquals(CoopFleetCommand.Code.APPLIED, f.code());
        assertEquals(List.of("ally:orderSearchAndDestroy:own"), f.world.calls);
        assertEquals(1, f.own.targets.size());
        assertSame(target.ship, f.own.targets.get(0));
    }
    @Test void ownershipTransferWhileQueuedRejectsWholeAdmittedSet() {
        Fixture f = new Fixture(); f.world.add(GUEST, "second", true);
        f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY); f.own.owner = OTHER; f.apply();
        assertEquals(CoopFleetCommand.Code.UNAUTHORIZED, f.code()); assertTrue(f.world.calls.isEmpty());
    }
    @Test void replacementWithSameIdCannotInheritQueuedOrder() {
        Fixture f = new Fixture(); f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY);
        f.world.vessels.remove(f.own); f.world.add(GUEST, "own", false); f.apply();
        assertEquals(CoopFleetCommand.Code.UNAUTHORIZED, f.code()); assertTrue(f.world.calls.isEmpty());
    }
    @Test void newlyDeployedShipDoesNotJoinQueuedGlobalOrder() {
        Fixture f = new Fixture(); f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY);
        f.world.add(GUEST, "late", true); f.apply();
        assertEquals(List.of("normal:orderSearchAndDestroy:own"), f.world.calls);
    }
    @Test void duplicateStableIdentityFailsClosedEvenWhenDuplicateIsDead() {
        Fixture f = new Fixture(); f.world.add(GUEST, "own", true).alive = false;
        f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY);
        assertEquals(CoopFleetCommand.Code.UNAUTHORIZED, f.code()); assertEquals(0, f.channel().pendingCount());
    }
    @Test void lostDeploymentWhileQueuedRejectsBeforeMutation() {
        Fixture f = new Fixture(); f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY);
        f.own.deployedNow = false; f.apply();
        assertEquals(CoopFleetCommand.Code.UNAUTHORIZED, f.code()); assertTrue(f.world.calls.isEmpty());
    }
    @Test void changedAllyTaskManagerWhileQueuedRejectsBeforeMutation() {
        Fixture f = new Fixture(); f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY);
        f.own.ally = true; f.apply();
        assertEquals(CoopFleetCommand.Code.UNAUTHORIZED, f.code()); assertTrue(f.world.calls.isEmpty());
    }
    @Test void nonOrderableStationModuleFighterAndDeadShipsNeverEnterAllowlist() {
        for (String invalid : List.of("orders", "station", "module", "fighter", "dead", "hulk", "out", "member", "hostile")) {
            Fixture f = new Fixture();
            switch (invalid) {
                case "orders" -> f.own.orders = false;
                case "station" -> f.own.station = true;
                case "module" -> f.own.module = true;
                case "fighter" -> f.own.fighter = true;
                case "dead" -> f.own.alive = false;
                case "hulk" -> f.own.hulk = true;
                case "out" -> f.own.inPlay = false;
                case "member" -> f.own.mismatchMember = true;
                case "hostile" -> f.own.side = 1;
            }
            f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY);
            assertEquals(CoopFleetCommand.Code.UNAUTHORIZED, f.code(), invalid);
            assertEquals(0, f.channel().pendingCount(), invalid);
        }
    }
    @Test void retreatEligibilityIsRecheckedAfterAdmission() {
        Fixture f = new Fixture(); f.queue(CoopFleetCommand.Action.FULL_RETREAT);
        f.own.retreat = false; f.apply();
        assertEquals(CoopFleetCommand.Code.ENGINE_REJECTED, f.code()); assertTrue(f.world.calls.isEmpty());
    }
    @Test void failingEngineReadCannotReuseEarlierAllowlist() {
        Fixture f = new Fixture(); f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY);
        f.world.failRead = true; f.apply();
        assertEquals(CoopFleetCommand.Code.UNAUTHORIZED, f.code()); assertTrue(f.world.calls.isEmpty());
    }
    @Test void previousBattleEngineCannotAdmitNewBattleCommand() {
        Fixture f = new Fixture(); field(f.bridge, "fleetCommandEngineBattleId", "previous-battle");
        f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY);
        assertEquals(CoopFleetCommand.Code.UNAUTHORIZED, f.code()); assertEquals(0, f.channel().pendingCount());
    }
    @Test void targetTurningFriendlyCannotReceiveAttackAssignment() {
        Fixture f = new Fixture(); Vessel target = f.world.add(null, "enemy", false); target.side = 1;
        f.receive(GUEST, f.request(CoopFleetCommand.Action.ENGAGE_TARGET, f.own.entityId(),
                new CoopBattleEntityId(HOST, "fleet-member:enemy").wireKey()));
        target.side = 0; f.apply();
        assertEquals(CoopFleetCommand.Code.TARGET_NOT_HOSTILE, f.code()); assertTrue(f.world.calls.isEmpty());
    }
    @Test void missingAiReportsRejectionBeforeMutation() {
        Fixture f = new Fixture(); f.world.add(null, "enemy", false).side = 1; f.own.ai = null;
        f.receive(GUEST, f.request(CoopFleetCommand.Action.ENGAGE_TARGET, f.own.entityId(),
                new CoopBattleEntityId(HOST, "fleet-member:enemy").wireKey())); f.apply();
        assertEquals(CoopFleetCommand.Code.ENGINE_REJECTED, f.code()); assertTrue(f.world.calls.isEmpty());
    }
    @Test void pilotingStartedWhileQueuedCannotBeOverridden() {
        Fixture f = new Fixture();
        ShipAIPlugin previous = proxy(ShipAIPlugin.class, (n, a) -> null);
        var pilot = new CoopCombatPilotShipAI(f.own.ship, previous); f.own.ai = pilot;
        f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY);
        pilot.setInput(input()); f.apply();
        assertEquals(CoopFleetCommand.Code.UNAUTHORIZED, f.code()); assertTrue(f.world.calls.isEmpty());
    }
    @Test void commandedIdlePilotAdapterDelegatesUntilPilotingResumes() {
        Fixture f = new Fixture(); AtomicInteger advances = new AtomicInteger();
        ShipAIPlugin previous = proxy(ShipAIPlugin.class, (n, a) -> {
            if (n.equals("advance")) advances.incrementAndGet(); return null;
        });
        var pilot = new CoopCombatPilotShipAI(f.own.ship, previous); f.own.ai = pilot;
        pilot.advance(.1f); assertEquals(0, advances.get());
        f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY); f.apply();
        assertEquals(CoopFleetCommand.Code.APPLIED, f.code());
        pilot.advance(.1f); assertEquals(1, advances.get());
        pilot.setInput(input()); pilot.advance(.1f); assertEquals(1, advances.get());
        pilot.setInput(null); pilot.advance(.1f); assertEquals(1, advances.get(), "expired piloting stays neutral");
    }
    @Test void subsequentSearchClearsOnlyCoopsEarlierTargetOverride() {
        Fixture f = new Fixture(); Vessel target = f.world.add(null, "enemy", false); target.side = 1;
        f.receive(GUEST, f.request(CoopFleetCommand.Action.ENGAGE_TARGET, f.own.entityId(),
                new CoopBattleEntityId(HOST, "fleet-member:enemy").wireKey())); f.apply();
        var first = f.request(CoopFleetCommand.Action.SEARCH_AND_DESTROY, "", "");
        f.receive(GUEST, new CoopFleetCommand.Request(first.sessionId(), first.battleId(), GUEST, 2, 1,
                first.action(), "", "")); f.apply();
        assertEquals(CoopFleetCommand.Code.APPLIED, f.code());
        assertEquals(2, f.own.targets.size()); assertSame(target.ship, f.own.targets.get(0));
        assertNull(f.own.targets.get(1));
    }
    @Test void battleCleanupClearsCoopsTargetOverride() {
        Fixture f = new Fixture(); f.world.add(null, "enemy", false).side = 1;
        f.receive(GUEST, f.request(CoopFleetCommand.Action.ENGAGE_TARGET, f.own.entityId(),
                new CoopBattleEntityId(HOST, "fleet-member:enemy").wireKey())); f.apply();
        invoke(f.bridge, "resetOptionalCombatFeatures", new Class<?>[]{});
        assertEquals(2, f.own.targets.size()); assertNull(f.own.targets.get(1));
    }
    @Test void resumedPilotingClearsTacticalTargetBeforeInputExpires() {
        Fixture f = new Fixture(); Vessel target = f.world.add(null, "enemy", false); target.side = 1;
        ShipAIPlugin previous = f.own.ai;
        var pilot = new CoopCombatPilotShipAI(f.own.ship, previous); f.own.ai = pilot;
        f.receive(GUEST, f.request(CoopFleetCommand.Action.ENGAGE_TARGET, f.own.entityId(),
                new CoopBattleEntityId(HOST, "fleet-member:enemy").wireKey())); f.apply();
        pilot.setInput(input());
        assertEquals(2, f.own.targets.size()); assertSame(target.ship, f.own.targets.get(0));
        assertNull(f.own.targets.get(1));
        invoke(f.bridge, "resetOptionalCombatFeatures", new Class<?>[]{});
        assertEquals(2, f.own.targets.size(), "cleanup must not clear an override already released to piloting");
    }
    static CoopCombatInputCommand input() {
        return new CoopCombatInputCommand("s", "b", GUEST, 1, 1, "entity", 0, 0, 0, 0, -1, false, false, "");
    }
    interface Calls { Object call(String name, Object[] args); }
    @SuppressWarnings("unchecked") static <T> T proxy(Class<T> type, Calls calls) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, m, a) -> {
            if (m.getDeclaringClass() == Object.class) return switch (m.getName()) {
                case "equals" -> p == a[0];
                case "hashCode" -> System.identityHashCode(p);
                default -> type.getSimpleName();
            };
            Object v = calls.call(m.getName(), a);
            if (v != null || !m.getReturnType().isPrimitive()) return v;
            if (m.getReturnType() == boolean.class) return false;
            if (m.getReturnType() == void.class) return null;
            if (m.getReturnType() == float.class) return 0f;
            if (m.getReturnType() == long.class) return 0L;
            if (m.getReturnType() == double.class) return 0d;
            return 0;
        });
    }
}
