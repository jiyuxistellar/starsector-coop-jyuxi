package coop.combat;

import com.fs.starfarer.api.combat.BattleObjectiveAPI;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipCommand;
import org.lwjgl.util.vector.Vector2f;

/** One AI ship's order. Targeting and steering stay inside that ship's controller. */
record CoopTacticalOrder(CoopFleetCommand.Action action, CombatEntityAPI target) {
    static String objectiveId(BattleObjectiveAPI target) {
        var pos = target.getLocation();
        if (pos == null || !Float.isFinite(pos.x) || !Float.isFinite(pos.y) || target.getType() == null) return "";
        return "objective:" + target.getType() + ':' + Math.round(pos.x) + ':' + Math.round(pos.y);
    }

    static BattleObjectiveAPI objective(CombatEngineAPI engine, String id) {
        if (engine.getObjectives() == null) return null;
        BattleObjectiveAPI result = null;
        for (var target : engine.getObjectives()) {
            if (target == null || target.isExpired() || !id.equals(objectiveId(target))) continue;
            if (result != null) return null;
            result = target;
        }
        return result;
    }

    boolean validFor(ShipAPI ship) {
        if (action == CoopFleetCommand.Action.ASSAULT_OWNED) return true;
        if (target == null || target.isExpired() || target.getLocation() == null) return false;
        if (target instanceof ShipAPI vessel) {
            if (vessel == ship || !vessel.isAlive() || vessel.isHulk()) return false;
            int expectedSide = action == CoopFleetCommand.Action.ESCORT_TARGET ? ship.getOwner() : 1 - ship.getOwner();
            return vessel.getOwner() == expectedSide;
        }
        return target instanceof BattleObjectiveAPI;
    }

    void steer(ShipAPI ship) {
        if (action == CoopFleetCommand.Action.ASSAULT_OWNED || ship.getLocation() == null) return;
        if (action == CoopFleetCommand.Action.CAPTURE_OBJECTIVE && target.getOwner() == ship.getOwner()) return;
        var from = ship.getLocation();
        var to = target.getLocation();
        float dx = to.x - from.x, dy = to.y - from.y;
        float distance = (float) Math.hypot(dx, dy);
        if (!Float.isFinite(distance)) return;
        float range = ship.getCollisionRadius() + target.getCollisionRadius();
        boolean avoid = action == CoopFleetCommand.Action.AVOID_TARGET;
        float desired = avoid ? range + 1_600f : target instanceof ShipAPI ? range + 425f : 125f;
        if (avoid ? distance >= desired : distance <= desired) return;

        var heading = avoid ? new Vector2f(from.x - dx, from.y - dy) : new Vector2f(to);
        if (distance < 1f) heading.set(from.x - 100f, from.y);
        float bearing = (float) Math.toDegrees(Math.atan2(heading.y - from.y, heading.x - from.x));
        float error = ((bearing - ship.getFacing()) % 360f + 540f) % 360f - 180f;
        if (error > 7f) ship.giveCommand(ShipCommand.TURN_LEFT, heading, 0);
        else if (error < -7f) ship.giveCommand(ShipCommand.TURN_RIGHT, heading, 0);
        if (Math.abs(error) < 60f) ship.giveCommand(ShipCommand.ACCELERATE, heading, 0);
    }
}
