package coop.combat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CombatFleetManagerAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.util.CoopLog;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import org.lwjgl.util.vector.Vector2f;

/** Owns a battle's participant deployment requests, retry history and shared entry reservations. */
final class CoopCombatParticipantDeployer {
    record Result(ShipAPI ship, boolean noSafeSlot) {
        private static final Result NO_SHIP = new Result(null, false);
        private static final Result NO_SAFE_SLOT = new Result(null, true);
    }

    record Deployment(String entityId, String playerId, ShipAPI ship) { }

    private final Function<String, FleetMemberAPI> memberResolver;
    private final List<CoopCombatSpawnPlacement.Reserved> deploymentSlots = new ArrayList<>();
    private final Set<String> deployedRemoteEntityIds = new HashSet<>();
    private final Map<String, Long> remoteDeployRetryAt = new LinkedHashMap<>();
    private final Map<String, String> remoteDeploymentRequests = new LinkedHashMap<>();
    private final Map<String,String> requestLeases=new LinkedHashMap<>();
    private boolean closed;

    void bindLease(String player,String lease) {
        if(closed)return;
        var old=requestLeases.put(player,lease);
        if(old!=null&&!old.equals(lease))remoteDeploymentRequests.values().removeIf(player::equals);
    }

    boolean pendingFor(String id,String player,String lease) {
        return pendingFor(id,player) && lease.equals(requestLeases.getOrDefault(player,lease));
    }


    interface PlacementAudit {
        void observe(String key,String route,FleetMemberAPI resolved,ShipAPI ship);
    }
    private PlacementAudit audit;
    private int traced;
    void placementAudit(PlacementAudit observer) { traced=0; audit=observer; }
    boolean observingPlacement() { return audit!=null; }
    // No ship yet. Do not spend the successful-placement audit budget on attempts.
    private void previewInput(String key,String stage,FleetMemberAPI member) {
        if (audit!=null && traced<96) try { audit.observe(key,stage,member,null); }
        catch (RuntimeException | LinkageError ignored) { }
    }
    private void tracePlacement(String key,String route,FleetMemberAPI resolved,ShipAPI ship) {
        if (audit!=null && traced++<96) try { audit.observe(key,route,resolved,ship); }
        catch (RuntimeException | LinkageError ignored) { }
    }

    CoopCombatParticipantDeployer(Function<String, FleetMemberAPI> memberResolver) {
        this.memberResolver = memberResolver;
    }

    /** Only the native entry adapter shares this list; the coordinator never mutates it. */
    List<CoopCombatSpawnPlacement.Reserved> entryReservations() { return deploymentSlots; }

    boolean pendingFor(String entityId, String playerId) {
        return !closed && playerId.equals(remoteDeploymentRequests.get(entityId));
    }

    boolean hasPendingDeployment(Set<String> activePlayers) {
        if (closed) return false;
        for (var request : remoteDeploymentRequests.entrySet()) {
            if (!activePlayers.contains(request.getValue()) || deployedRemoteEntityIds.contains(request.getKey())) continue;
            var member = eligibleMember(request.getKey());
            if (member != null && member.canBeDeployedForCombat()) return true;
        }
        return false;
    }

    void recordPresence(CoopHostedParticipation presence) {
        for (String key:deployedRemoteEntityIds) presence.observed(key);
    }

    void retainPlayers(Set<String> players) {
        if (!closed) {
            remoteDeploymentRequests.entrySet().removeIf(e -> !players.contains(e.getValue()));
            requestLeases.keySet().retainAll(players);
        }
    }

    void clearRequests() {
        if (!closed) {remoteDeploymentRequests.clear();requestLeases.clear();}
    }

    /** The caller has already authenticated the session, battle, player and connection lease. */
    void requestManifest(String playerId, List<String> members) {
        if (closed) return;
        for (String memberId : members) {
            if (memberId.isBlank() || memberId.length() > 128 || remoteDeploymentRequests.size() >= 256) continue;
            String id = new CoopBattleEntityId(playerId, memberId).wireKey();
            // Resolve the authenticated player's roster, never a client-provided variant.
            FleetMemberAPI member = memberResolver.apply(id);
            if (member != null && !member.isFighterWing()) remoteDeploymentRequests.put(id, playerId);
        }
    }

    void markObserved(Map<String, ShipAPI> remoteShips) {
        if (closed) return;
        for (var entry : remoteShips.entrySet()) {
            if (!deployedRemoteEntityIds.contains(entry.getKey())) {
                ShipAPI ship = entry.getValue();
                if (!ship.isFighter() && !ship.isDrone()) ship.setAlly(true);
            }
        }
        deployedRemoteEntityIds.addAll(remoteShips.keySet());
    }

    boolean beginInputAttempt(String entityId, long nowMillis) {
        if (closed || !(remoteDeployRetryAt.containsKey(entityId) || remoteDeployRetryAt.size() < 256)
                || deployedRemoteEntityIds.contains(entityId)
                || nowMillis < remoteDeployRetryAt.getOrDefault(entityId, 0L)) return false;
        remoteDeployRetryAt.put(entityId, nowMillis + 1000);
        return true;
    }

    void recordDeployed(String entityId) {
        if (!closed) deployedRemoteEntityIds.add(entityId);
    }

    void deployRequested(CombatEngineAPI engine, long nowMillis, Set<String> activePlayers,
                         int deployBudget, Consumer<Deployment> registration) {
        if (closed) return;
        for (var request : remoteDeploymentRequests.entrySet()) {
            if (deployBudget <= 0) break;
            String id = request.getKey();
            if (deployedRemoteEntityIds.contains(id) || nowMillis < remoteDeployRetryAt.getOrDefault(id, 0L)) continue;
            if (!activePlayers.contains(request.getValue())) continue;
            remoteDeployRetryAt.put(id, nowMillis + 1000);
            deployBudget--;
            try {
                ShipAPI deployed = forManifest(engine, id);
                if (deployed != null) {
                    registration.accept(new Deployment(id, request.getValue(), deployed));
                    CoopLog.info(CoopCombatParticipantDeployer.class, "Coop manifest deployed participant ship entityId=" + id);
                }
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopCombatParticipantDeployer.class, "Coop deployment page member will retry", ex);
            }
        }
    }

    /** Authority-stream reset does not erase an open native entry scene or pending manifest. */
    void resetAuthorityState() {
        traced=0;
        if (closed) return;
        deployedRemoteEntityIds.clear();
        remoteDeployRetryAt.clear();
    }

    void resetInputState() {
        if (closed) return;
        deploymentSlots.clear();
        remoteDeploymentRequests.clear();requestLeases.clear();
    }

    /** Reference cleanup only; native listeners and engines are released separately by their owner. */
    void close() {
        if (closed) return;
        closed = true;
        deploymentSlots.clear();
        remoteDeploymentRequests.clear();requestLeases.clear();
        deployedRemoteEntityIds.clear();
        remoteDeployRetryAt.clear();
    }

    Result forInput(CombatEngineAPI engine, String entityId) {
        if (closed) return Result.NO_SHIP;
        FleetMemberAPI member = eligibleMember(entityId);
        if (member == null) return Result.NO_SHIP;
        CombatFleetManagerAPI manager = engine.getFleetManager(0);
        // Preserve the input path's reserve-before-placement behavior, including failed placement.
        previewInput(entityId,"input-resolved",member);
        ensureReserve(manager, member);
        float radius = placementRadius(member);
        Vector2f at = CoopCombatSpawnPlacement.entry(engine, radius, deploymentSlots);
        if (at == null) return Result.NO_SAFE_SLOT;
        previewInput(entityId,"input-pre-spawn",member);
        ShipAPI ship = spawn(engine, manager, member, at);
        if (ship == null) return Result.NO_SHIP;
        rememberPlacement(entityId, ship, radius);
        tracePlacement(entityId,"input",member,ship);
        return new Result(ship, false);
    }

    ShipAPI forManifest(CombatEngineAPI engine, String entityId) {
        if (closed) return null;
        FleetMemberAPI member = eligibleMember(entityId);
        if (member == null) return null;
        CombatFleetManagerAPI manager = engine.getFleetManager(0);
        // A native deployment already in play is reused in place, without zeroing its velocity.
        ShipAPI ship = manager.getShipFor(member);
        boolean reuse = ship != null && engine.isEntityInPlay(ship);
        if (!reuse) {
            Vector2f at = CoopCombatSpawnPlacement.entry(engine, placementRadius(member), deploymentSlots);
            if (at == null) return null;
            ensureReserve(manager, member);
            ship = spawn(engine, manager, member, at);
        }
        if (ship != null) {
            rememberPlacement(entityId, ship, Math.max(300f, ship.getCollisionRadius()));
            tracePlacement(entityId,reuse?"reuse":"manifest",member,ship);
        }
        return ship;
    }

    private FleetMemberAPI eligibleMember(String entityId) {
        FleetMemberAPI member = memberResolver.apply(entityId);
        return member == null || member.isFighterWing() ? null : member;
    }

    private static float placementRadius(FleetMemberAPI member) {
        return member.getHullSpec() == null ? 300f : Math.max(300f, member.getHullSpec().getCollisionRadius());
    }

    private static void ensureReserve(CombatFleetManagerAPI manager, FleetMemberAPI member) {
        if (!manager.getReservesCopy().contains(member)) manager.addToReserves(member);
    }

    private static ShipAPI spawn(CombatEngineAPI engine, CombatFleetManagerAPI manager,
                                  FleetMemberAPI member, Vector2f at) {
        ShipAPI ship = CoopCombatDeploymentEntry.explicit(engine, member,
                () -> manager.spawnFleetMember(member, at, 90f, 0f));
        if (ship != null) {
            ship.getLocation().set(at);
            ship.getVelocity().set(0, 0);
        }
        return ship;
    }

    private void rememberPlacement(String entityId, ShipAPI ship, float radius) {
        deploymentSlots.add(new CoopCombatSpawnPlacement.Reserved(new Vector2f(ship.getLocation()), radius));
        ship.setAlly(true);
        CoopLog.info(CoopCombatParticipantDeployer.class, "Coop deployment placement id=" + entityId
                + " x=" + ship.getLocation().x + " y=" + ship.getLocation().y + " ally=" + ship.isAlly());
    }
}
