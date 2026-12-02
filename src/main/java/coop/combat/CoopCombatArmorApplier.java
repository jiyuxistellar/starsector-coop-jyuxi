package coop.combat;

import com.fs.starfarer.api.combat.*;
import java.util.IdentityHashMap;
import java.util.Map;

/** One replica's native armor boundary and decode-cache lifecycle. */
final class CoopCombatArmorApplier {
    private final Map<ShipAPI, CoopCombatArmorCache> caches = new IdentityHashMap<>();

    void apply(ShipAPI ship, CoopCombatAuthorityFrame.ShipState detail) {
        ArmorGridAPI armor = ship.getArmorGrid();
        if (armor == null) return;
        float[][] grid = armor.getGrid();
        if (grid == null) return;
        if (grid.length != detail.armorWidth()) throw new IllegalArgumentException("replica armor width mismatch");
        for (float[] column : grid) if (column.length != detail.armorHeight())
            throw new IllegalArgumentException("replica armor height mismatch");
        float[] values = caches.computeIfAbsent(ship, ignored -> new CoopCombatArmorCache())
                .decode(detail.armorWidth(), detail.armorHeight(), detail.armor());
        float maximum = armor.getMaxArmorInCell();
        int i = 0;
        for (int x=0; x<grid.length; x++) for (int y=0; y<grid[x].length; y++) {
            float target = targetValue(maximum, values[i++]);
            // Compare the live native grid, not the previous packet: local mods may change it.
            if (Float.compare(grid[x][y], target) != 0) armor.setArmorValue(x, y, target);
        }
    }

    static float targetValue(float maximum, float authority) {
        return maximum > 0 ? Math.min(maximum, authority) : authority;
    }
    void forget(ShipAPI ship) { caches.remove(ship); }
    void clear() { caches.clear(); }
}
