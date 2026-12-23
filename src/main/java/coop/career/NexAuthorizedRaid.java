package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.econ.impl.OrbitalStation;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager.RouteData;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.Nex_MarketCMD;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopMirrorTags;
import exerelin.campaign.battle.NexWarSimScript;
import exerelin.campaign.battle.NexWarSimScript.FactionStrengthReport;
import exerelin.campaign.battle.NexWarSimScript.FactionStrengthReportEntry;
import exerelin.campaign.intel.raid.NexRaidActionStage;
import exerelin.campaign.intel.raid.NexRaidIntel;

import java.util.List;
import java.util.Random;

/** An explicitly funded raid confined to the market on its quote. */
final class NexAuthorizedRaid extends NexRaidIntel {
    NexAuthorizedRaid(FactionAPI sponsor,MarketAPI origin,MarketAPI target,float fp,float days) {
        super(sponsor,origin,target,fp,days);
    }

    @Override protected void addOrQueueIntelIfNeeded() {
        if (action!=null && action.getClass()==NexRaidActionStage.class) {
            var scoped=new ScopedAction(this);
            scoped.setAbortFP(fp*.4f);
            stages.set(getStageIndex(action),scoped);
            action=scoped;
        }
        super.addOrQueueIntelIfNeeded();
    }

    static boolean matchesTarget(MarketAPI original,MarketAPI visited,FactionAPI defender,MarketAPI registered) {
        return visited!=null && visited==original && visited==registered && defender!=null && visited.getFaction()==defender
                && visited.isInEconomy() && !visited.isHidden() && !defender.isPlayerFaction();
    }

    private boolean targetValid(MarketAPI visited) {
        return matchesTarget(target,visited,targetFaction,Global.getSector().getEconomy().getMarket(target.getId()));
    }

    @Override public boolean doesSystemHaveHostileMarkets() { return targetValid(target); }

    @Override public void checkForTermination() {
        if (getOutcome()!=null) return;
        if (getCurrentStage()==0 && (!from.isInEconomy() || from.getFaction()!=faction)) terminateEvent(OffensiveOutcome.OTHER);
        else if (!targetValid(target)) terminateEvent(OffensiveOutcome.MARKET_NO_LONGER_EXISTS);
    }

    @Override protected void applyRelationshipEffect() {
        // The payer's signed dispatch order already carries the personal standing consequence.
    }

    private String hostilityFlag() { return MemFlags.MEMORY_KEY_MAKE_HOSTILE+"_"+targetFaction.getId(); }

    @Override public CampaignFleetAPI spawnFleet(RouteData route) {
        var fleet=super.spawnFleet(route);
        if (fleet!=null && route.getSpawner()==this && getOutcome()==null)
            Misc.setFlagWithReason(fleet.getMemoryWithoutUpdate(),hostilityFlag(),getRouteSourceId(),true,-1);
        return fleet;
    }

    @Override public void reportOutcome(OffensiveOutcome outcome) {
        super.reportOutcome(outcome);
        for (var route:RouteManager.getInstance().getRoutesForSource(getRouteSourceId())) {
            var fleet=route.getActiveFleet();
            if (route.getSpawner()==this && fleet!=null)
                Misc.setFlagWithReason(fleet.getMemoryWithoutUpdate(),hostilityFlag(),getRouteSourceId(),false,-1);
        }
    }

    private static final class ScopedAction extends NexRaidActionStage {
        private boolean startedRaid;
        private boolean raidApplied;

        ScopedAction(NexAuthorizedRaid raid) { super(raid,raid.getSystem()); }

        private NexAuthorizedRaid raid() { return (NexAuthorizedRaid)intel; }

        @Override protected List<MarketAPI> getTargets() {
            var raid=raid();
            return raid.targetValid(raid.target) ? List.of(raid.target) : List.of();
        }

        @Override public List<RouteData> getRoutes() {
            return super.getRoutes().stream().filter(route->route.getSpawner()==raid()).toList();
        }

        @Override public void notifyStarted() {
            updateRoutes();
            raid().setForceSpawnInSystem(true,30);
        }

        @Override public boolean canRaid(CampaignFleetAPI fleet,MarketAPI port) {
            return !startedRaid && fleet!=null && fleet.isAlive() && !held(fleet)
                    && raid().getOutcome()==null && raid().targetValid(port)
                    && getRoutes().stream().anyMatch(route->route.getActiveFleet()==fleet);
        }

        @Override public void performRaid(CampaignFleetAPI fleet,MarketAPI port) {
            if (canRaid(fleet,port)) applyRaid(fleet,port);
        }

        private void applyRaid(CampaignFleetAPI fleet,MarketAPI port) {
            float strength=intel.getRaidFP()/Math.max(1,intel.getNumFleets())*Misc.FP_TO_GROUND_RAID_STR_APPROX_MULT;
            if (fleet!=null && fleet.getCargo().getMaxPersonnel()>0) strength=Nex_MarketCMD.getRaidStr(fleet);
            if (!Float.isFinite(strength) || strength<=0) return;
            startedRaid=true;
            var cmd=new Nex_MarketCMD(port.getPrimaryEntity());
            var industry=pickIndustryToDisrupt(port);
            if (industry!=null) cmd.doIndustryRaid(intel.getFaction(),strength,industry,.4f);
            cmd.doGenericRaid(intel.getFaction(),strength,3f);
            raidApplied=true;
        }

        @Override protected void updateStatus() {
            if (raidApplied) { finish(true);return; }
            if (startedRaid || getTargets().isEmpty() || raid().getOutcome()!=null) { finish(false);return; }
            abortIfNeededBasedOnFP(true);
            if (status!=RaidStageStatus.ONGOING || !steps.isEmpty() || elapsed<=maxDays) return;
            var raids=getRoutes();
            if (raids.stream().anyMatch(route->route.getActiveFleet()!=null && held(route.getActiveFleet()))) return;
            if (!RouteManager.isPlayerInSpawnRange(system.getCenter())
                    && raids.stream().noneMatch(route->route.getActiveFleet()!=null && route.getActiveFleet().isAlive())) autoresolve();
            else finish(false);
        }

        @Override protected void autoresolve() {
            var raid=raid();
            var port=raid.target;
            var attackers=new FactionStrengthReport(raid.faction.getId());
            var defenders=new FactionStrengthReport(raid.targetFaction.getId());
            var routes=RouteManager.getInstance().getRoutesInLocation(system);
            for (var route:getRoutes()) {
                if (routes.contains(route) && route.getActiveFleet()==null && route.getExtra()!=null && route.getExtra().strength!=null)
                    attackers.addEntry(new FactionStrengthReportEntry(route));
            }
            for (var fleet:system.getFleets()) if (defends(fleet,raid.targetFaction))
                defenders.addEntry(new FactionStrengthReportEntry(fleet));
            for (var route:routes) if (route.getActiveFleet()==null && raid.targetFaction.getId().equals(route.getFactionId())
                    && route.getExtra()!=null && route.getExtra().strength!=null)
                defenders.addEntry(new FactionStrengthReportEntry(route));
            var station=Misc.getStationFleet(port);
            if (station!=null && station.isAlive() && station.getFaction()==raid.targetFaction && !held(station))
                defenders.addEntry(new FactionStrengthReportEntry(station));
            if (attackers.totalStrength>0 && (defenders.totalStrength<=0 || wins(port,attackers,defenders))) {
                var industry=Misc.getStationIndustry(port);
                if (industry!=null) OrbitalStation.disrupt(industry);
                applyRaid(null,port);
            }
            finish(raidApplied);
        }

        private boolean wins(MarketAPI port,FactionStrengthReport attackers,FactionStrengthReport defenders) {
            var battle=new NexWarSimScript(system,intel.getFaction(),port.getFaction(),port,new Random());
            battle.setFsr1(attackers);
            battle.setFsr2(defenders);
            return Boolean.TRUE.equals(battle.resolveAction());
        }

        private static boolean defends(CampaignFleetAPI fleet,FactionAPI faction) {
            if (fleet.getFaction()!=faction || !fleet.isAlive() || fleet.isPlayerFleet() || fleet.isStationMode()
                    || held(fleet)) return false;
            var memory=fleet.getMemoryWithoutUpdate();
            return !memory.contains(CoopMirrorTags.PLAYER_MIRROR_TAG) && !memory.contains(CoopMirrorTags.NPC_MIRROR_TAG)
                    && !memory.getBoolean(MemFlags.MEMORY_KEY_TRADE_FLEET) && !memory.getBoolean(MemFlags.MEMORY_KEY_SMUGGLER);
        }

        private static boolean held(CampaignFleetAPI fleet) {
            return fleet.getBattle()!=null || Boolean.TRUE.equals(fleet.isDoNotAdvanceAI());
        }

        private void finish(boolean success) {
            status=success?RaidStageStatus.SUCCESS:RaidStageStatus.FAILURE;
            removeMilScripts();
        }
    }
}
