package coop.combat;

import com.fs.starfarer.api.combat.*;

import java.util.*;

/** Combat-thread snapshot of host-registered remote fleet members; side is never ownership. */
final class CoopFleetCommandScope {
    // Owner mapping is only identity evidence. Native pods or detached parts
    // can retain their parent id and may never inherit its pilot or CP budget.
    static boolean commandHull(ShipAPI ship) {
        return ship.isAlive() && !ship.isHulk() && !ship.isFighter() && !ship.isDrone()
                && !ship.isShuttlePod() && !ship.isStationModule();
    }

    record Binding(String entityId, String playerId, ShipAPI ship, CombatFleetManagerAPI manager,
                   DeployedFleetMemberAPI deployed, CombatTaskManagerAPI tasks) {
        boolean sameDeployment(Binding other) {
            return other != null && entityId.equals(other.entityId) && playerId.equals(other.playerId)
                    && ship == other.ship && manager == other.manager && deployed == other.deployed
                    && tasks == other.tasks;
        }
    }

    private final Map<String, Binding> members;
    private CoopFleetCommandScope(Map<String, Binding> members) { this.members = Map.copyOf(members); }
    static CoopFleetCommandScope empty() { return new CoopFleetCommandScope(Map.of()); }

    static CoopFleetCommandScope capture(CombatEngineAPI engine, String hostId,
                                         java.util.function.Function<ShipAPI, String> mapper) {
        return capture(engine, CoopFleetCommandObservation.capture(engine, hostId, mapper, null));
    }

    static CoopFleetCommandScope capture(CombatEngineAPI engine, CoopFleetCommandObservation observation) {
        Map<String, Binding> members = new LinkedHashMap<>();
        for (var member : observation.members()) {
            try {
                Binding binding = resolveBinding(engine, observation, member);
                if (binding != null) members.put(binding.entityId(), binding);
            } catch (RuntimeException | LinkageError ignored) {
                // A faulty modded accessor must never broaden another ship's permissions.
            }
        }
        return new CoopFleetCommandScope(members);
    }

    /** Recheck only the originally admitted set; late deployments never acquire a queued order. */
    static CoopFleetCommandScope revalidate(CombatEngineAPI engine, CoopFleetCommandObservation observation,
                                            List<Binding> accepted) {
        if (accepted == null || accepted.isEmpty()) return empty();
        Map<String, Binding> members = new LinkedHashMap<>();
        for (Binding binding : accepted) {
            var member = observation.find(binding.entityId());
            if (member == null) continue;
            try {
                Binding current = resolveBinding(engine, observation, member);
                if (current != null) members.put(current.entityId(), current);
            } catch (RuntimeException | LinkageError ignored) { }
        }
        return new CoopFleetCommandScope(members);
    }

    private static Binding resolveBinding(CombatEngineAPI engine, CoopFleetCommandObservation observation,
                                           CoopFleetCommandObservation.Member member) {
        ShipAPI ship = member.ship(), player = observation.player();
        CoopBattleEntityId identity = member.identity();
        if (identity.playerId().equals(observation.hostId()) || identity.localEntityId().isBlank()
                || identity.localEntityId().startsWith("transient:")) return null;
        if (ship == player || ship.getOwner() != player.getOwner() || !commandHull(ship)
                || ship.isStation()
                || !engine.isEntityInPlay(ship)) return null;
        if (ship.getShipAI() instanceof CoopCombatPilotShipAI pilot && !pilot.canAcceptFleetCommand() && !pilot.nativePilotEngaged()) return null;
        CombatFleetManagerAPI manager = engine.getFleetManager(ship.getOwner());
        DeployedFleetMemberAPI deployed = manager == null ? null : manager.getDeployedFleetMember(ship);
        if (deployed == null || deployed.getShip() != ship || deployed.isFighterWing()
                || deployed.isStation() || deployed.isStationModule() || !deployed.canBeGivenOrders()
                || deployed.getMember() == null
                || !Objects.equals(ship.getFleetMemberId(), deployed.getMember().getId())) return null;
        CombatTaskManagerAPI tasks = manager.getTaskManager(deployed.isAlly());
        return tasks == null ? null
                : new Binding(member.entityId(), identity.playerId(), ship, manager, deployed, tasks);
    }

    Binding find(String entityId) { return members.get(entityId); }

    List<Binding> forPlayer(String playerId) {
        return members.values().stream().filter(b -> b.playerId().equals(playerId))
                .sorted(Comparator.comparing(Binding::entityId)).toList();
    }

    List<Binding> select(CoopFleetCommand.Request request) {
        if (request.controlledEntityId().isEmpty()) return forPlayer(request.playerId());
        Binding binding = members.get(request.controlledEntityId());
        return binding != null && binding.playerId().equals(request.playerId()) ? List.of(binding) : List.of();
    }
}
