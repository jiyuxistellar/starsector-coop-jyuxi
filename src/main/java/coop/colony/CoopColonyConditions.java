package coop.colony;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketConditionAPI;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathCells;
import com.fs.starfarer.api.impl.campaign.intel.bases.PirateActivity;
import coop.util.CoopLog;

import java.util.ArrayList;

/** Native events own their intel-backed conditions; colony snapshots only carry IDs and survey flags. */
public final class CoopColonyConditions {
    private CoopColonyConditions() {}

    static boolean replicates(String id) {
        return id != null && !Conditions.PIRATE_ACTIVITY.equals(id) && !Conditions.PATHER_CELLS.equals(id);
    }

    static void removeOrphans(MarketAPI market) {
        var conditions = market.getConditions();
        if (conditions == null) return;
        for (var condition : new ArrayList<>(conditions)) {
            if (condition != null && missingIntel(condition)) {
                market.removeSpecificCondition(condition.getIdForPluginModifications());
            }
        }
    }

    private static boolean missingIntel(MarketConditionAPI condition) {
        String id = condition.getId();
        if (Conditions.PIRATE_ACTIVITY.equals(id)) {
            return condition.getPlugin() instanceof PirateActivity activity && activity.getIntel() == null;
        }
        if (Conditions.PATHER_CELLS.equals(id)) {
            return condition.getPlugin() instanceof LuddicPathCells cells && cells.getIntel() == null;
        }
        return false;
    }

    /** Repair invalid entries left in older saves before the market's next economic tick. */
    public static void recoverLoadedMarkets(SectorAPI sector) {
        if (sector == null || sector.getEconomy() == null) return;
        for (var market : sector.getEconomy().getMarketsCopy()) {
            try {
                removeOrphans(market);
            } catch (RuntimeException | LinkageError failure) {
                CoopLog.warn(CoopColonyConditions.class, "Could not clean orphaned colony activity conditions", failure);
            }
        }
    }
}
