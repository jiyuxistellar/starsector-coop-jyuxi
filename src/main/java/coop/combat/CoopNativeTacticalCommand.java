package coop.combat;

import com.fs.starfarer.api.combat.CombatAssignmentType;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import org.lwjgl.util.vector.Vector2f;

import java.util.Objects;

public record CoopNativeTacticalCommand(CombatAssignmentType type, Target target, boolean remove) {
    public enum Target { SHIP, OBJECTIVE, POINT, NONE }

    public CoopNativeTacticalCommand {
        Objects.requireNonNull(type);
        Objects.requireNonNull(target);
        boolean valid = switch (type) {
            case RECON, CAPTURE, CONTROL -> target == Target.OBJECTIVE;
            case RALLY_TASK_FORCE, RALLY_CARRIER, RALLY_CIVILIAN, RALLY_STRIKE_FORCE, RALLY_FIGHTERS -> target == Target.POINT;
            case DEFEND -> target != Target.NONE;
            case STRIKE, INTERCEPT, HARASS, ENGAGE, IGNORE, AVOID, LIGHT_ESCORT, MEDIUM_ESCORT, HEAVY_ESCORT -> target == Target.SHIP;
            case ASSAULT -> target == Target.SHIP || target == Target.OBJECTIVE;
            case REPAIR_AND_REFIT -> true;
            default -> false;
        };
        if (!valid) throw new IllegalArgumentException("assignment target type mismatch");
    }

    boolean friendlyTarget() {
        return switch (type) {
            case LIGHT_ESCORT, MEDIUM_ESCORT, HEAVY_ESCORT, DEFEND, REPAIR_AND_REFIT -> true;
            default -> false;
        };
    }

    static String encodePoint(Vector2f position) {
        if (position == null || !Float.isFinite(position.x) || !Float.isFinite(position.y)) return "";
        return Float.toHexString(position.x) + "," + Float.toHexString(position.y);
    }

    static Vector2f point(String wire, CombatEngineAPI engine) {
        var fields = wire.split(",", -1);
        if (fields.length != 2) return null;
        try {
            float x = Float.parseFloat(fields[0]), y = Float.parseFloat(fields[1]);
            float maxX = engine == null || engine.getMapWidth() <= 0f ? 100_000f : engine.getMapWidth() / 2f + 100f;
            float maxY = engine == null || engine.getMapHeight() <= 0f ? 100_000f : engine.getMapHeight() / 2f + 100f;
            return Float.isFinite(x) && Float.isFinite(y) && Math.abs(x) <= maxX && Math.abs(y) <= maxY ? new Vector2f(x,y) : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }
}
