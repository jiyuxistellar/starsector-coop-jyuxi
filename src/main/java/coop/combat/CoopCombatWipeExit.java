package coop.combat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Tracks confirmed hull losses on one committed authority scene. */
final class CoopCombatWipeExit {
    private static final long WIPE_CONFIRM_MILLIS = 1_000;
    private final Set<ShipAPI> observedFriendly = Collections.newSetFromMap(new IdentityHashMap<>());
    private CombatEngineAPI engine;
    private String battle = "";
    private long wipedSince = -1;

    boolean defeated(CombatEngineAPI current, String battleId, long now, BooleanSupplier pendingDeployment) {
        if (engine != current || !battle.equals(battleId)) {
            clear();
            engine = current;
            battle = battleId;
        }
        var ships = current.getShips();
        if (ships == null) return waitForEvidence();
        boolean friendlyAlive = false;
        boolean hostileAlive = false;
        for (var ship : ships) {
            if (!mainHull(ship) || !ship.isAlive() || ship.isHulk()) continue;
            if (ship.getOwner() == 0) {
                friendlyAlive = true; // A native pending-add hull may not be in play yet.
                if (current.isEntityInPlay(ship)) observedFriendly.add(ship);
            } else if (ship.getOwner() == 1 && current.isEntityInPlay(ship)) {
                hostileAlive = true;
            }
        }
        if (friendlyAlive || !hostileAlive || observedFriendly.isEmpty() || blockingUi(current)
                || !allRecordedHullLosses(current) || pendingDeployment.getAsBoolean()) return waitForEvidence();
        if (wipedSince < 0 || now < wipedSince) wipedSince = now;
        return now - wipedSince >= WIPE_CONFIRM_MILLIS;
    }

    private boolean allRecordedHullLosses(CombatEngineAPI current) {
        var fleet = current.getFleetManager(0);
        if (fleet == null) return false;
        var reserves = fleet.getReservesCopy();
        var destroyed = fleet.getDestroyedCopy();
        var disabled = fleet.getDisabledCopy();
        var retreated = fleet.getRetreatedCopy();
        if (reserves == null || destroyed == null || disabled == null || retreated == null || !retreated.isEmpty()) return false;

        var casualties = new HashSet<String>();
        rememberMemberIds(casualties, destroyed);
        rememberMemberIds(casualties, disabled);
        for (var ship : observedFriendly) {
            String member = ship.getFleetMemberId();
            if (!ship.isHulk() && !(ship.getHitpoints() <= 0) && !casualties.contains(member)) return false;
            if (member != null && !member.isBlank()) casualties.add(member);
        }
        for (var reserve : reserves) {
            if (reserve != null && !reserve.isFighterWing() && reserve.canBeDeployedForCombat()
                    && !casualties.contains(reserve.getId())) return false;
        }
        return true;
    }

    private static void rememberMemberIds(Set<String> ids, List<FleetMemberAPI> members) {
        for (var member : members) {
            if (member != null && member.getId() != null && !member.getId().isBlank()) ids.add(member.getId());
        }
    }

    private static boolean mainHull(ShipAPI ship) {
        return ship != null && !ship.isFighter() && !ship.isDrone() && !ship.isShuttlePod()
                && !ship.isStationModule() && ship.getParentStation() == null;
    }

    private static boolean blockingUi(CombatEngineAPI engine) {
        if (engine.isPaused() || engine.isUIShowingDialog()) return true;
        var ui = engine.getCombatUI();
        return ui != null && (ui.isShowingDeploymentDialog() || ui.isShowingCommandUI());
    }

    private boolean waitForEvidence() {
        wipedSince = -1;
        return false;
    }

    void clear() {
        engine = null;
        battle = "";
        observedFriendly.clear();
        wipedSince = -1;
    }
}
