package coop.combat;

import com.fs.starfarer.api.combat.CombatTaskManagerAPI;
import com.fs.starfarer.api.combat.MutableStat;

/** Shared native CP policy: one base point per attempted member; preserve all other modifiers. */
final class CoopFleetCommandBudget {
    private static final String COST_KEY = "coop_fleet_commands_spent";

    boolean trySpend(CombatTaskManagerAPI tasks) {
        MutableStat stat = tasks.getCommandPointsStat();
        if (stat == null || tasks.getCommandPointsLeft() < 1 || stat.getModifiedValue() < 1f) {
            coop.util.CoopLog.info(CoopFleetCommandBudget.class,"Coop native command budget refused left="
                    +tasks.getCommandPointsLeft()+" stat="+(stat==null?"absent":stat.getModifiedValue())
                    +" fullRetreat="+tasks.isInFullRetreat());
            return false;
        }
        MutableStat.StatMod existing = stat.getFlatStatMod(COST_KEY);
        float oldCost = existing == null ? 0f : existing.value;
        stat.modifyFlat(COST_KEY, oldCost - 1f);
        return true;
    }
}
