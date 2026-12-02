package coop.colony;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.combat.MutableStat;

/** Adds the other seats' base allowance to the stat used by vanilla's UI and economy. */
public final class CoopColonyCapacity {
    private static final String MODIFIER = "coop_colony_capacity";

    private CoopColonyCapacity() { }

    public static void apply(SectorAPI sector, int seats) {
        if (sector == null || sector.getPlayerStats() == null) return;
        MutableStat allowance = sector.getPlayerStats().getOutpostNumber();
        if (allowance == null) return;
        float extra = Math.max(0, seats - 1) * allowance.getBaseValue();
        MutableStat.StatMod existing = allowance.getFlatStatMod(MODIFIER);
        if (extra == 0) {
            if (existing != null) allowance.unmodifyFlat(MODIFIER);
        } else if (existing == null || existing.getValue() != extra) {
            allowance.modifyFlat(MODIFIER, extra, "联机玩家基础殖民地管理额度");
        }
    }
}
