package coop.combat;

import com.fs.starfarer.api.combat.*;
import coop.util.CoopLog;
import java.util.*;
import java.util.function.Function;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Native player-scoped orders, CP accounting and target overrides for one bridge instance. */
final class CoopFleetCommandExecutor {
    private final Function<ShipAPI, String> mapper;
    private final Supplier<String> localPlayer;
    private final LongSupplier revision;
    private final CoopFleetCommandBudget budget = new CoopFleetCommandBudget();
    private final Map<ShipAPI, ShipAIPlugin> targetAis = new IdentityHashMap<>();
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

    List<CoopFleetCommandScope.Binding> select(CoopFleetCommand.Request request) { return scope.select(request); }
    void resetScope() { scope = CoopFleetCommandScope.empty(); }

    /** Public-API member orders only: never toggles a side-wide task-manager flag. */
    CoopFleetCommand.Result apply(CombatEngineAPI engine, CoopFleetCommand.Request request,
                                  List<CoopFleetCommandScope.Binding> acceptedShips, BooleanSupplier ready) {
        if (closed) return rejected(request, CoopFleetCommand.Code.WRONG_BATTLE, "fleet executor closed", acceptedShips);
        var observation = observe(engine, ready,
                request.action() == CoopFleetCommand.Action.ENGAGE_TARGET ? request.targetEntityId() : null);
        if (observation != null) scope = CoopFleetCommandScope.revalidate(engine, observation, acceptedShips);
        if (acceptedShips == null || acceptedShips.isEmpty())
            return rejected(request, CoopFleetCommand.Code.UNAUTHORIZED, "no accepted player-owned command scope", acceptedShips);
        // Validate the entire admitted set before the first mutation. New deployments cannot join
        // a queued global order, and a replacement ship with the same stable ID cannot inherit it.
        for (CoopFleetCommandScope.Binding binding : acceptedShips) {
            if (!binding.playerId().equals(request.playerId())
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
        int applied = 0, failed = 0, uncertain = 0, paused = 0;
        List<CoopFleetCommand.MemberResult> details = new ArrayList<>();
        for (CoopFleetCommandScope.Binding binding : acceptedShips) {
            CoopFleetCommand.MemberCode memberCode = CoopFleetCommand.MemberCode.UNCERTAIN;
            String memberReason = "native command may have changed engine state";
            try {
                if (engine.isPaused()) {
                    memberCode = CoopFleetCommand.MemberCode.PAUSED_NOT_EXECUTED;
                    memberReason = "combat paused during batch; no CP charged for this member";
                } else if (!budget.trySpend(binding.tasks())) {
                    memberCode = CoopFleetCommand.MemberCode.NO_COMMAND_POINTS;
                    memberReason = "shared native command points exhausted";
                } else {
                    // Native false avoids a second charge after the Coop modifier has paid.
                    if (request.action() != CoopFleetCommand.Action.ENGAGE_TARGET) clearFleetCommandTarget(binding.ship());
                    switch (request.action()) {
                        case FULL_RETREAT -> binding.tasks().orderRetreat(binding.deployed(), false, false);
                        case SEARCH_AND_DESTROY -> binding.tasks().orderSearchAndDestroy(binding.deployed(), false);
                        case ENGAGE_TARGET -> {
                            binding.tasks().orderSearchAndDestroy(binding.deployed(), false);
                            ShipAIPlugin ai = binding.ship().getShipAI();
                            if (ai instanceof CoopCombatPilotShipAI pilot) pilot.setFleetCommandTarget(engageTarget);
                            else ai.setTargetOverride(engageTarget);
                            targetAis.put(binding.ship(), ai);
                        }
                        default -> throw new IllegalStateException("unsupported scoped action");
                    }
                    if (binding.ship().getShipAI() instanceof CoopCombatPilotShipAI pilot) pilot.enableFleetCommandAI();
                    memberCode = CoopFleetCommand.MemberCode.APPLIED;
                    memberReason = "native member API invoked";
                }
            } catch (RuntimeException | LinkageError ex) {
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
                "applied=" + applied + ", failed=" + failed + ", uncertain=" + uncertain + "; one shared CP per attempt",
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
            if (ship.getShipAI() == ai) {
                if (ai instanceof CoopCombatPilotShipAI pilot) pilot.clearFleetCommandTarget();
                else ai.setTargetOverride(null);
            }
        } catch (RuntimeException | LinkageError ignored) { }
    }

    void clearTargets() {
        for (ShipAPI ship : new ArrayList<>(targetAis.keySet())) clearFleetCommandTarget(ship);
    }

    void close(boolean restoreTargets) {
        if (closed) return;
        closed = true;
        if (restoreTargets) clearTargets(); else targetAis.clear();
        resetScope();
        // CP spending is a native stat modifier; lifecycle cleanup must never refund it.
    }
}
