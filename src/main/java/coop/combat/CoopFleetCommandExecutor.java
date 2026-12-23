package coop.combat;

import com.fs.starfarer.api.combat.*;
import coop.util.CoopLog;
import java.util.*;
import java.util.function.Function;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.function.Predicate;
import java.util.function.BiFunction;

/** Native player-scoped orders, CP accounting and target overrides for one bridge instance. */
final class CoopFleetCommandExecutor {
    private final Function<ShipAPI, String> mapper;
    private final Supplier<String> localPlayer;
    private final LongSupplier revision;
    private final CoopFleetCommandBudget budget = new CoopFleetCommandBudget();
    private final Map<ShipAPI, ShipAIPlugin> targetAis = new IdentityHashMap<>();
    private final Map<ShipAPI, CoopCombatPilotShipAI> tacticalAis = new IdentityHashMap<>();
    private final Map<ShipAPI, NativeOrder> nativeOrders = new IdentityHashMap<>();

    private record NativeOrder(CoopNativeTacticalCommand type, String target, Object applied,
                               AssignmentTargetAPI waypoint, CoopFleetCommandScope.Binding binding, CombatEngineAPI engine) {
        boolean matches(CoopFleetCommand.Request request) {
            return type.type() == request.nativeOrder().type() && type.target() == request.nativeOrder().target()
                    && target.equals(request.targetEntityId());
        }
    }
    private Predicate<String> piloted = ignored -> false;
    private BiFunction<String, ShipAPI, CoopCombatPilotShipAI> tacticalController = (id, ship) -> null;
    private CoopFleetCommandScope scope = CoopFleetCommandScope.empty();
    private boolean closed;

    CoopFleetCommandExecutor(Function<ShipAPI, String> mapper, Supplier<String> localPlayer, LongSupplier revision) {
        this.mapper = Objects.requireNonNull(mapper);
        this.localPlayer = Objects.requireNonNull(localPlayer);
        this.revision = Objects.requireNonNull(revision);
    }

    void refreshScope(CombatEngineAPI engine, BooleanSupplier ready) {
        var observation = observe(engine, ready, null);
        if (observation != null) scope = CoopFleetCommandScope.capture(engine, observation);
    }

    private CoopFleetCommandObservation observe(CombatEngineAPI engine, BooleanSupplier ready, String targetId) {
        scope = CoopFleetCommandScope.empty();
        if (closed || engine == null || !ready.getAsBoolean()) return null;
        try { return CoopFleetCommandObservation.capture(engine, localPlayer.get(), mapper, targetId); }
        catch (RuntimeException | LinkageError ex) {
            CoopLog.debug(CoopFleetCommandExecutor.class, "Fleet command scope unavailable: " + ex.getClass().getSimpleName());
            return null;
        }
    }

    void tacticalControllers(Predicate<String> pilotCheck, BiFunction<String, ShipAPI, CoopCombatPilotShipAI> controller) {
        piloted = Objects.requireNonNull(pilotCheck);
        tacticalController = Objects.requireNonNull(controller);
    }

    private BiFunction<String,ShipAPI,CoopCombatPilotShipAI> installedPilot = (id,ship) -> null;

    void pilotLookup(BiFunction<String,ShipAPI,CoopCombatPilotShipAI> lookup) {
        installedPilot=Objects.requireNonNull(lookup);
    }

    private CoopCombatPilotShipAI pilotOf(CoopFleetCommandScope.Binding binding) {
        var ship=binding.ship();
        if (ship.getShipAI() instanceof CoopCombatPilotShipAI pilot && pilot.controls(ship)) return pilot;
        return installedPilot.apply(binding.entityId(),ship);
    }

    private boolean playerLocked(CoopFleetCommand.Request request,CoopFleetCommandScope.Binding binding) {
        var pilot=pilotOf(binding);
        boolean auto=pilot!=null && pilot.nativePilotEngaged();
        if (pilot!=null && !auto && !pilot.canAcceptFleetCommand()) return true;
        if(auto && request.action()==CoopFleetCommand.Action.FULL_RETREAT)return false;
        return auto || piloted.test(binding.entityId());
    }
    List<CoopFleetCommandScope.Binding> select(CoopFleetCommand.Request request) {
        return scope.select(request).stream().filter(binding -> !playerLocked(request,binding)).toList();
    }
    void resetScope() { scope = CoopFleetCommandScope.empty(); }

    /** Public-API member orders only: never toggles a side-wide task-manager flag. */
    CoopFleetCommand.Result apply(CombatEngineAPI engine, CoopFleetCommand.Request request,
                                  List<CoopFleetCommandScope.Binding> acceptedShips, BooleanSupplier ready) {
        if (closed) return rejected(request, CoopFleetCommand.Code.WRONG_BATTLE, "fleet executor closed", acceptedShips);
        var exact = request.nativeOrder();
        var observation = observe(engine, ready, request.action().shipTarget()
                || exact != null && exact.target() == CoopNativeTacticalCommand.Target.SHIP ? request.targetEntityId() : null);
        if (observation != null) scope = CoopFleetCommandScope.revalidate(engine, observation, acceptedShips);
        if (acceptedShips == null || acceptedShips.isEmpty())
            return rejected(request, CoopFleetCommand.Code.UNAUTHORIZED, "no accepted player-owned command scope", acceptedShips);
        // Validate the entire admitted set before the first mutation. New deployments cannot join
        // a queued global order, and a replacement ship with the same stable ID cannot inherit it.
        for (CoopFleetCommandScope.Binding binding : acceptedShips) {
            if (playerLocked(request,binding) || !binding.playerId().equals(request.playerId())
                    || !binding.sameDeployment(scope.find(binding.entityId())))
                return rejected(request, CoopFleetCommand.Code.UNAUTHORIZED, "ship ownership, deployment or pilot control changed while queued", acceptedShips);
            if (request.action() == CoopFleetCommand.Action.FULL_RETREAT
                    && !binding.deployed().canBeGivenRetreatOrders())
                return rejected(request, CoopFleetCommand.Code.ENGINE_REJECTED, "ship cannot retreat", acceptedShips);
        }
        if (request.action() == CoopFleetCommand.Action.FULL_ASSAULT)
            return rejected(request, CoopFleetCommand.Code.ENGINE_REJECTED, "side-wide assault is not authorized", acceptedShips);
        ShipAPI engageTarget = null;
        if (request.action() == CoopFleetCommand.Action.ENGAGE_TARGET) {
            if (acceptedShips.size() != 1 || !acceptedShips.get(0).entityId().equals(request.controlledEntityId()))
                return rejected(request, CoopFleetCommand.Code.UNAUTHORIZED, "controlled ship differs from admitted scope", acceptedShips);
            ShipAPI target = observation == null ? null : observation.target();
            if (target == null || !target.isAlive() || target.isHulk() || !engine.isEntityInPlay(target))
                return rejected(request, CoopFleetCommand.Code.TARGET_NOT_FOUND, "target not in play", acceptedShips);
            int side = acceptedShips.get(0).ship().getOwner();
            if (target.getOwner() != 1 - side)
                return rejected(request, CoopFleetCommand.Code.TARGET_NOT_HOSTILE, "target must be on the hostile tactical side", acceptedShips);
            CombatFleetManagerAPI targetManager = engine.getFleetManager(target.getOwner());
            DeployedFleetMemberAPI targetMember = targetManager == null ? null : targetManager.getDeployedFleetMember(target);
            if (targetMember == null || targetMember.getShip() != target)
                return rejected(request, CoopFleetCommand.Code.TARGET_NOT_FOUND, "target has no current deployment", acceptedShips);
            if (acceptedShips.get(0).ship().getShipAI() == null)
                return rejected(request, CoopFleetCommand.Code.ENGINE_REJECTED, "controlled ship has no AI for a scoped target override", acceptedShips);
            engageTarget = target;
        }
        CoopTacticalOrder tactical = null;
        if (request.action().tactical()) {
            CombatEntityAPI target = request.action().objective() ? CoopTacticalOrder.objective(engine, request.targetEntityId())
                    : observation == null ? null : observation.target();
            if (request.action() != CoopFleetCommand.Action.ASSAULT_OWNED
                    && (target == null || !request.action().objective() && !engine.isEntityInPlay(target))) {
                return rejected(request, CoopFleetCommand.Code.TARGET_NOT_FOUND, "tactical target is absent", acceptedShips);
            }
            tactical = new CoopTacticalOrder(request.action(), target);
            for (var binding : acceptedShips) {
                if (!tactical.validFor(binding.ship()) || binding.ship().getShipAI() == null)
                    return rejected(request, CoopFleetCommand.Code.ENGINE_REJECTED, "tactical target or ship AI is unavailable", acceptedShips);
            }
        }
        AssignmentTargetAPI nativeTarget = null;
        org.lwjgl.util.vector.Vector2f point = null;
        if (exact != null) {
            if (acceptedShips.stream().anyMatch(binding -> !CoopRc8MemberOrders.supports(binding.tasks())))
                return rejected(request, CoopFleetCommand.Code.ENGINE_REJECTED, "native RC8 member orders are unavailable", acceptedShips);
            if (!exact.remove()) {
                switch (exact.target()) {
                    case SHIP -> {
                        var target = observation == null ? null : observation.target();
                        if (target == null || !target.isAlive() || target.isHulk() || !engine.isEntityInPlay(target))
                            return rejected(request, CoopFleetCommand.Code.TARGET_NOT_FOUND, "ship target is absent", acceptedShips);
                        int side = acceptedShips.get(0).ship().getOwner();
                        if (target.getOwner() != (exact.friendlyTarget() ? side : 1 - side))
                            return rejected(request, exact.friendlyTarget() ? CoopFleetCommand.Code.TARGET_NOT_FRIENDLY
                                    : CoopFleetCommand.Code.TARGET_NOT_HOSTILE, "ship target is on the wrong side", acceptedShips);
                        var targetFleet = engine.getFleetManager(target.getOwner());
                        if (targetFleet != null) nativeTarget = targetFleet.getDeployedFleetMember(target);
                        if (request.controlledEntityId().isEmpty())
                            acceptedShips = acceptedShips.stream().filter(binding -> binding.ship() != target).toList();
                    }
                    case OBJECTIVE -> nativeTarget = CoopTacticalOrder.objective(engine, request.targetEntityId());
                    case POINT -> point = CoopNativeTacticalCommand.point(request.targetEntityId(), engine);
                    case NONE -> { }
                }
                if (acceptedShips.isEmpty() || exact.target() == CoopNativeTacticalCommand.Target.POINT && point == null
                        || (exact.target() == CoopNativeTacticalCommand.Target.OBJECTIVE || exact.target() == CoopNativeTacticalCommand.Target.SHIP)
                            && nativeTarget == null)
                    return rejected(request, CoopFleetCommand.Code.TARGET_NOT_FOUND, "native assignment target is absent", acceptedShips);
            } else {
                acceptedShips = acceptedShips.stream().filter(binding -> {
                    var active = nativeOrders.get(binding.ship());
                    return active != null && active.matches(request);
                }).toList();
                if (acceptedShips.isEmpty()) return new CoopFleetCommand.Result(request.sessionId(), request.battleId(),
                        request.playerId(), request.sequence(), revision.getAsLong(), CoopFleetCommand.Code.APPLIED, "no matching owned order");
            }
        }
        boolean groupNative = exact != null && request.controlledEntityId().isEmpty();
        boolean groupPaid = false;
        int applied = 0, failed = 0, uncertain = 0, paused = 0;
        List<CoopFleetCommand.MemberResult> details = new ArrayList<>();
        for (CoopFleetCommandScope.Binding binding : acceptedShips) {
            CoopFleetCommand.MemberCode memberCode = CoopFleetCommand.MemberCode.UNCERTAIN;
            String memberReason = "native command may have changed engine state";
            try {
                if (engine.isPaused()) {
                    memberCode = CoopFleetCommand.MemberCode.PAUSED_NOT_EXECUTED;
                    memberReason = "combat paused during batch; no CP charged for this member";
                } else if (!(exact != null && exact.remove()) && !(groupNative && groupPaid)
                        // RC8 exposes zero free CP once this very task manager has
                        // entered full retreat. Propagate that existing order only
                        // to the authenticated, revalidated deployments above.
                        && !(request.action()==CoopFleetCommand.Action.FULL_RETREAT
                            && binding.tasks().isInFullRetreat())
                        && !budget.trySpend(binding.tasks())) {
                    memberCode = CoopFleetCommand.MemberCode.NO_COMMAND_POINTS;
                    memberReason = "shared native command points exhausted";
                } else {
                    if (groupNative) groupPaid = true;
                    // Do not clear an unrelated newer direct order when this removes an old mark.
                    if (exact == null || !exact.remove()) {
                        if (request.action() != CoopFleetCommand.Action.ENGAGE_TARGET) clearFleetCommandTarget(binding.ship());
                        clearTacticalOrder(binding.ship());
                    }
                    clearNativeOrder(binding.ship());
                    switch (request.action()) {
                        case FULL_RETREAT -> {
                            binding.tasks().orderRetreat(binding.deployed(), false, false);
                            CoopLog.info(getClass(),"Coop native retreat order round="+request.battleId()
                                    +" entity="+binding.entityId()+" seq="+request.sequence());
                        }
                        case SEARCH_AND_DESTROY -> binding.tasks().orderSearchAndDestroy(binding.deployed(), false);
                        case ENGAGE_TARGET -> {
                            binding.tasks().orderSearchAndDestroy(binding.deployed(), false);
                            ShipAIPlugin ai = binding.ship().getShipAI();
                            var pilot = pilotOf(binding);
                            if (pilot != null) {
                                pilot.setFleetCommandTarget(engageTarget);
                                ai=pilot;
                            } else ai.setTargetOverride(engageTarget);
                            targetAis.put(binding.ship(), ai);
                        }
                        case CAPTURE_OBJECTIVE, DEFEND_OBJECTIVE, ESCORT_TARGET, AVOID_TARGET, ASSAULT_OWNED -> {
                            var ai = tacticalController.apply(binding.entityId(), binding.ship());
                            if (ai == null) throw new IllegalStateException("cannot attach owned AI controller");
                            binding.tasks().orderSearchAndDestroy(binding.deployed(), false);
                            ai.setTacticalOrder(tactical);
                            tacticalAis.put(binding.ship(), ai);
                        }
                        case NATIVE_ASSIGNMENT -> {
                            if (!exact.remove()) applyNative(engine, request, binding, nativeTarget, point);
                        }
                        default -> throw new IllegalStateException("unsupported scoped action");
                    }
                    var installed=pilotOf(binding);
                    if (installed!=null) installed.enableFleetCommandAI();
                    memberCode = CoopFleetCommand.MemberCode.APPLIED;
                    memberReason = "native member API invoked";
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                memberReason = "uncertain after engine/CP attempt: " + ex.getClass().getSimpleName();
                CoopLog.warn(CoopFleetCommandExecutor.class, "Fleet member command failed for " + binding.entityId(), ex);
            }
            if (memberCode == CoopFleetCommand.MemberCode.APPLIED) applied++;
            else {
                failed++;
                if (memberCode == CoopFleetCommand.MemberCode.UNCERTAIN) uncertain++;
                if (memberCode == CoopFleetCommand.MemberCode.PAUSED_NOT_EXECUTED) paused++;
            }
            if (details.size() < CoopFleetCommand.MAX_MEMBER_DETAILS) {
                details.add(new CoopFleetCommand.MemberResult(binding.entityId(), memberCode, memberReason));
            } else if (memberCode != CoopFleetCommand.MemberCode.APPLIED) {
                for (int i = details.size() - 1; i >= 0; i--) {
                    if (details.get(i).code() == CoopFleetCommand.MemberCode.APPLIED) {
                        details.set(i, new CoopFleetCommand.MemberResult(binding.entityId(), memberCode, memberReason)); break;
                    }
                }
            }
        }
        CoopFleetCommand.Code code = failed == 0 ? CoopFleetCommand.Code.APPLIED
                : applied > 0 ? CoopFleetCommand.Code.PARTIAL_APPLIED
                : uncertain > 0 ? CoopFleetCommand.Code.ENGINE_UNCERTAIN
                : paused > 0 ? CoopFleetCommand.Code.BUSY : CoopFleetCommand.Code.NO_COMMAND_POINTS;
        return new CoopFleetCommand.Result(request.sessionId(), request.battleId(), request.playerId(),
                request.sequence(), revision.getAsLong(), code,
                "applied=" + applied + ", failed=" + failed + ", uncertain=" + uncertain
                        + (groupNative ? "; one shared CP per group command" : "; one shared CP per attempt"),
                acceptedShips.size(), applied, failed, details);
    }

    CoopFleetCommand.Result rejected(CoopFleetCommand.Request request, CoopFleetCommand.Code code,
                                                        String reason, List<CoopFleetCommandScope.Binding> ships) {
        int total = ships == null ? 0 : ships.size();
        return new CoopFleetCommand.Result(request.sessionId(), request.battleId(), request.playerId(),
                request.sequence(), revision.getAsLong(), code, reason, total, 0, total, List.of());
    }

    private void clearFleetCommandTarget(ShipAPI ship) {
        ShipAIPlugin ai = targetAis.remove(ship);
        if (ai == null) return;
        try {
            if (ai instanceof CoopCombatPilotShipAI pilot) {
                if (pilot.attached(ship,ship.getShipAI())) pilot.clearFleetCommandTarget();
            } else if (ship.getShipAI() == ai) ai.setTargetOverride(null);
        } catch (RuntimeException | LinkageError ignored) { }
    }

    private void applyNative(CombatEngineAPI engine, CoopFleetCommand.Request request, CoopFleetCommandScope.Binding binding,
                             AssignmentTargetAPI target, org.lwjgl.util.vector.Vector2f point) throws ReflectiveOperationException {
        AssignmentTargetAPI waypoint = point == null ? null : binding.tasks().createWaypoint2(new org.lwjgl.util.vector.Vector2f(point),
                binding.deployed().isAlly());
        if (point != null && waypoint == null) throw new IllegalStateException("could not create native waypoint");
        Object applied;
        try {
            applied = CoopRc8MemberOrders.apply(binding.tasks(), binding.deployed(), request.nativeOrder().type(),
                    waypoint == null ? target : waypoint);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failed) {
            if (waypoint != null) engine.removeObject(waypoint);
            throw failed;
        }
        nativeOrders.put(binding.ship(), new NativeOrder(request.nativeOrder(), request.targetEntityId(), applied, waypoint, binding, engine));
    }

    private void clearNativeOrder(ShipAPI ship) throws ReflectiveOperationException {
        var old = nativeOrders.get(ship);
        if (old == null) return;
        CoopRc8MemberOrders.clear(old.binding().tasks(), old.binding().deployed(), old.applied());
        if (old.waypoint() != null) old.engine().removeObject(old.waypoint());
        nativeOrders.remove(ship);
    }

    void clearTargets() {
        for (ShipAPI ship : new ArrayList<>(targetAis.keySet())) clearFleetCommandTarget(ship);
        for (ShipAPI ship : new ArrayList<>(tacticalAis.keySet())) clearTacticalOrder(ship);
        for (ShipAPI ship : new ArrayList<>(nativeOrders.keySet())) {
            try {
                clearNativeOrder(ship);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopFleetCommandExecutor.class, "Could not clear the native member order", ex);
            }
        }
        nativeOrders.clear();
    }

    private void clearTacticalOrder(ShipAPI ship) {
        var ai = tacticalAis.remove(ship);
        if (ai != null) ai.setTacticalOrder(null);
    }

    void close(boolean restoreTargets) {
        if (closed) return;
        closed = true;
        if (restoreTargets) clearTargets();
        else { targetAis.clear(); tacticalAis.clear(); nativeOrders.clear(); }
        resetScope();
        // CP spending is a native stat modifier; lifecycle cleanup must never refund it.
    }
}
