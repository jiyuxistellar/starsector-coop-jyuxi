package coop.combat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import java.util.*;
import java.util.function.Function;

/** One synchronous command observation. Never retained across a native command or deployment. */
final class CoopFleetCommandObservation {
    record Member(String entityId, CoopBattleEntityId identity, ShipAPI ship) { }

    private final String hostId;
    private final ShipAPI player;
    private final Map<String, Member> members;
    private final ShipAPI target;

    private CoopFleetCommandObservation(String hostId, ShipAPI player,
                                        Map<String, Member> members, ShipAPI target) {
        this.hostId = hostId;
        this.player = player;
        this.members = Map.copyOf(members);
        this.target = target;
    }

    static CoopFleetCommandObservation capture(CombatEngineAPI engine, String hostId,
                                               Function<ShipAPI, String> mapper, String targetId) {
        ShipAPI player = engine.getPlayerShip();
        if (player == null || (player.getOwner() != 0 && player.getOwner() != 1))
            return new CoopFleetCommandObservation(hostId, player, Map.of(), null);
        List<ShipAPI> ships = engine.getShips();
        if (ships == null) return new CoopFleetCommandObservation(hostId, player, Map.of(), null);
        Map<String, Member> members = new LinkedHashMap<>();
        Set<String> ambiguous = new HashSet<>();
        ShipAPI target = null;
        boolean duplicateTarget = false;
        boolean findTarget = targetId != null && !targetId.isBlank();
        for (ShipAPI ship : new ArrayList<>(ships)) {
            if (ship == null) continue;
            String remoteId;
            try { remoteId = mapper.apply(ship); }
            catch (RuntimeException | LinkageError ex) { remoteId = null; }
            if (findTarget && targetId.equals(targetId(ship, remoteId, hostId))) {
                if (target != null) duplicateTarget = true;
                else target = ship;
            }
            if (remoteId == null || remoteId.isBlank()) continue;
            try {
                CoopBattleEntityId identity = CoopBattleEntityId.fromWireKey(remoteId);
                // Even a dead or non-orderable duplicate revokes this stable identity.
                if (ambiguous.contains(remoteId)) continue;
                if (members.putIfAbsent(remoteId, new Member(remoteId, identity, ship)) != null) {
                    members.remove(remoteId);
                    ambiguous.add(remoteId);
                }
            } catch (IllegalArgumentException ignored) { }
        }
        return new CoopFleetCommandObservation(hostId, player, members, duplicateTarget ? null : target);
    }

    private static String targetId(ShipAPI ship, String remoteId, String hostId) {
        if (remoteId != null && !remoteId.isBlank()) return remoteId;
        String memberId;
        try { memberId = ship.getFleetMemberId(); }
        catch (RuntimeException | LinkageError ex) { memberId = ""; }
        if (memberId != null && !memberId.isBlank())
            return new CoopBattleEntityId(hostId, "fleet-member:" + memberId).wireKey();
        String shipId;
        try { shipId = ship.getId(); }
        catch (RuntimeException | LinkageError ex) { shipId = ""; }
        return new CoopBattleEntityId(hostId, "engine-ship:" + (shipId == null ? "" : shipId)).wireKey();
    }

    String hostId() { return hostId; }
    ShipAPI player() { return player; }
    Collection<Member> members() { return members.values(); }
    Member find(String entityId) { return members.get(entityId); }
    ShipAPI target() { return target; }
}
