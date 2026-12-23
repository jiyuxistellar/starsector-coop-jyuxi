package coop.compat;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI;
import com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel;
import com.fs.starfarer.api.impl.campaign.procgen.themes.BaseAssignmentAI.FleetActionDelegate;
import exerelin.campaign.intel.colony.ColonyExpeditionIntel;
import exerelin.campaign.intel.fleets.NexBlockadeFGI;
import exerelin.campaign.intel.fleets.OffensiveFleetIntel;

import java.util.Set;

/** Exact Nexerelin campaign expedition types and their original markets. */
public final class CoopNexCrisisTarget {
    private static final String BLOCKADE="exerelin.campaign.intel.fleets.NexBlockadeFGI";
    private static final Set<String> OFFENSIVES=Set.of(
            "exerelin.campaign.intel.invasion.InvasionIntel",
            "exerelin.campaign.intel.invasion.CounterInvasionIntel",
            "exerelin.campaign.intel.invasion.RespawnInvasionIntel",
            "exerelin.campaign.intel.raid.NexRaidIntel",
            "exerelin.campaign.intel.raid.RemnantRaidIntel",
            "exerelin.campaign.intel.satbomb.SatBombIntel",
            "exerelin.campaign.intel.colony.ColonyExpeditionIntel");
    private static final Set<String> ACTIONS=Set.of(
            "exerelin.campaign.intel.invasion.InvActionStage",
            "exerelin.campaign.intel.raid.NexRaidActionStage",
            "exerelin.campaign.intel.raid.RemnantRaidActionStage",
            "exerelin.campaign.intel.satbomb.SatBombActionStage",
            "exerelin.campaign.intel.colony.ColonyActionStage");

    private CoopNexCrisisTarget() {}

    public static boolean supports(String type) { return OFFENSIVES.contains(type); }

    public static boolean supports(FleetActionDelegate action) {
        return action!=null && ACTIONS.contains(action.getClass().getName());
    }

    public static MarketAPI market(RaidIntel intel) {
        if (!supports(intel.getClass().getName())) return null;
        return Native.market(intel);
    }

    public static boolean isBlockade(GenericRaidFGI intel) { return BLOCKADE.equals(intel.getClass().getName()); }

    public static MarketAPI blockadeMarket(SectorAPI sector,GenericRaidFGI intel) {
        return isBlockade(intel) ? Native.blockadeMarket(sector,intel) : null;
    }

    private static final class Native {
        static MarketAPI blockadeMarket(SectorAPI sector,GenericRaidFGI intel) {
            var blockade=(NexBlockadeFGI)intel;
            var wrapper=blockade.getWrapper();
            var params=blockade.getBlockadeParams();
            var target=wrapper==null?null:wrapper.getTarget();
            if (wrapper==null || wrapper.fgi!=blockade || params==null || params.where==null || params.targetFaction==null
                    || target==null || target.getStarSystem()!=params.where || !params.targetFaction.equals(target.getFactionId())
                    || !target.isInEconomy() || target.isHidden() || target.getPrimaryEntity()==null || target.getPrimaryEntity().isDiscoverable()
                    || sector.getEconomy()==null || sector.getEconomy().getMarket(target.getId())!=target) return null;
            return target;
        }

        static MarketAPI market(RaidIntel intel) {
            if (!(intel instanceof OffensiveFleetIntel raid) || raid.isPlayerSpawned() || raid.isEnding()
                    || raid.isEnded() || raid.getOutcome()!=null || raid.isFailed()) return null;
            var target=raid.getTarget();
            if (target==null || !target.isInEconomy() || !target.isPlayerOwned() || target.getFaction()==raid.getFaction()) return null;
            // A D expedition can contest a world colonized after launch. Other offensives must still
            // be at war with the original target faction, so a market handover ends its interception.
            if (raid instanceof ColonyExpeditionIntel colony) return colony.getColonyOutcome()==null ? target : null;
            return target.getFaction()==raid.getTargetFaction() && raid.getFaction().isHostileTo(target.getFaction()) ? target : null;
        }
    }
}
