package coop.combat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ShipAIPlugin;
import com.fs.starfarer.api.combat.ShipAPI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Applies already-authorized intent to native ship AI adapters on the game thread.
 * Owns the battle's installed adapters and each player's selected pilot. The coordinator chooses
 * when an owned scene may restore native AI; retiring an old runtime only discards its references.
 * This adapter neither admits peers nor deploys ships and never refers back to the coordinator.
 */
final class CoopCombatPilotControllers {
    private final Map<String, CoopCombatPilotShipAI> combatPilotAis = new LinkedHashMap<>();
    private final Map<String, String> activePilots = new LinkedHashMap<>();
    private final Function<String, ShipAPI> targetLookup;
    private final long staleAfterMillis;
    private boolean closed;
    private final Map<String,String> pilotLeases=new LinkedHashMap<>();

    void discardSelection(String id){activePilots.values().removeIf(id::equals);}
    void retainLeases(Map<String,String> ready) {
        if(closed)return;
        ready.forEach((owner,lease)->{
            String previous=pilotLeases.get(owner);
            if(previous!=null&&!previous.equals(lease))releaseOwner(owner);
        });
    }

    CoopCombatPilotControllers(Function<String, ShipAPI> targetLookup, long staleAfterMillis) {
        this.targetLookup = targetLookup;
        this.staleAfterMillis = staleAfterMillis;
    }

    void clearInputs() {
        if (closed) return;
        for (CoopCombatPilotShipAI pilot : combatPilotAis.values()) {
            if (pilot != null) pilot.setInput(null);
        }
    }

    void accepted(CoopCombatInputCommand command) {
        if (closed) return;
        pilotLeases.put(command.playerId(),command.peerSessionId());
        String old = command.deploymentOnly() ? activePilots.remove(command.playerId())
                : activePilots.put(command.playerId(), command.controlledEntityId());
        if (old == null || old.equals(command.controlledEntityId())) return;
        CoopCombatPilotShipAI previous = combatPilotAis.get(old);
        if (previous != null) {
            previous.setInput(null);
            previous.enableFleetCommandAI();
        }
    }

    void apply(CombatEngineAPI engine, Map<String, ShipAPI> remoteShips,
               CoopCombatAuthorityModel authority, long nowMillis, boolean reliableActions) {
        if (closed) return;
        restoreMissing(remoteShips);
        for (Map.Entry<String, ShipAPI> entry : remoteShips.entrySet()) {
            String entityId = entry.getKey();
            ShipAPI ship = entry.getValue();
            CoopCombatPilotShipAI pilot = combatPilotAis.get(entityId);
            if (pilot == null && authority.latestFreshInput(entityId, nowMillis, staleAfterMillis) == null) {
                continue; // Unpiloted escorts keep their original native AI.
            }
            pilot = ensureController(entityId, ship, pilot);
            if (pilot == null) continue;
            if (reliableActions) pilot.reliableActions();
            CoopCombatInputCommand input = authority.latestFreshInput(entityId, nowMillis, staleAfterMillis);
            if (input != null && !entityId.equals(activePilots.get(input.playerId()))) input = null;
            applyInput(engine, authority, ship, pilot, input, nowMillis);
        }
    }

    private void restoreMissing(Map<String, ShipAPI> remoteShips) {
        var iterator = combatPilotAis.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (!remoteShips.containsKey(entry.getKey())) {
                entry.getValue().restore();
                iterator.remove();
            }
        }
    }

    private CoopCombatPilotShipAI ensureController(String entityId, ShipAPI ship,
                                                    CoopCombatPilotShipAI pilot) {
        if (pilot != null && pilot.controls(ship)) return pilot;
        if (pilot != null) pilot.restore();
        ShipAIPlugin previousAI;
        try { previousAI = ship.getShipAI(); }
        catch (RuntimeException | LinkageError ex) { previousAI = null; }
        var replacement = new CoopCombatPilotShipAI(ship, previousAI);
        try { replacement.install(); }
        catch (RuntimeException | LinkageError ex) { return null; }
        combatPilotAis.put(entityId, replacement);
        return replacement;
    }

    boolean isPlayerShip(String entity) { return activePilots.containsValue(entity); }

    // A selection can arrive before the controller applies its first automatic input.
    // This only explains an empty command scope. It never admits a member.
    boolean pilotNotAutomatic(String entity) {
        if (closed || !isPlayerShip(entity)) return false;
        var controller = combatPilotAis.get(entity);
        return controller == null || !controller.nativePilotEngaged();
    }

    CoopCombatPilotShipAI installedPilot(String entity, ShipAPI ship) {
        if (closed || ship == null) return null;
        var pilot = combatPilotAis.get(entity);
        return pilot != null && pilot.attached(ship, ship.getShipAI()) ? pilot : null;
    }

    CoopCombatPilotShipAI tacticalAI(String entity, ShipAPI ship) {
        if (closed || isPlayerShip(entity) || ship.getShipAI() == null) return null;
        return ensureController(entity, ship, combatPilotAis.get(entity));
    }

    /** Peer invalidation releases selection only; restoration still belongs to the frame lifecycle. */
    void retainPlayers(Set<String> players) {
        if (!closed) activePilots.keySet().retainAll(players);
    }

    void releaseOwner(String player) {
        if (closed) return;
        activePilots.remove(player);pilotLeases.remove(player);
        for (var it=combatPilotAis.entrySet().iterator();it.hasNext();) {
            var entry=it.next();
            if (!CoopBattleEntityId.belongsToPlayer(entry.getKey(),player)) continue;
            entry.getValue().restore();
            it.remove();
        }
    }

    void clearPlayers() {
        if (!closed) {activePilots.clear();pilotLeases.clear();}
    }

    void restore() {
        if (closed) return;
        for (CoopCombatPilotShipAI pilot : combatPilotAis.values()) {
            if (pilot != null) pilot.restore();
        }
        combatPilotAis.clear();
    }

    /** A newer runtime may already own these ships; do not restore their old AI. */
    void discard() {
        if (!closed) combatPilotAis.clear();
    }

    void diagnostics(BiConsumer<String, String> output) {
        if (closed) return;
        for (var pilot : combatPilotAis.entrySet()) {
            output.accept(pilot.getKey(), pilot.getValue().diagnostics());
        }
    }

    /** Bookkeeping-only retirement, after the coordinator's restore-or-discard stage. */
    void close() {
        if (closed) return;
        closed = true;
        combatPilotAis.clear();
        activePilots.clear();pilotLeases.clear();
    }

    private void applyInput(CombatEngineAPI engine, CoopCombatAuthorityModel authority, ShipAPI ship,
                            CoopCombatPilotShipAI pilot, CoopCombatInputCommand input, long nowMillis) {
        if (input == null || !ship.isAlive() || ship.isHulk()) {
            pilot.setInput(null);
            return;
        }
        ShipAPI target = targetLookup.apply(input.targetEntityId());
        if (target != null && target.isAlive() && !target.isHulk() && target.getOwner() != ship.getOwner()) {
            ship.setShipTarget(target);
        } else if (input.targetEntityId().isEmpty()) {
            ship.setShipTarget(null);
        }
        pilot.setInput(input);
        // Reliable edges for a newer manual snapshot can beat its datagram.
        // They must neither execute on automatic control nor be drained by it.
        if (!input.autopilot() && !engine.isPaused()) {
            pilot.setDiscreteActions(authority.drainFreshActions(input.controlledEntityId(), nowMillis, staleAfterMillis));
        }
    }
}
