package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.Nex_SpecialForcesCommands;
import coop.combat.CoopBattleBridge;
import coop.util.CoopLog;
import exerelin.campaign.econ.FleetPoolManager;
import exerelin.campaign.econ.ResourcePoolManager;
import exerelin.campaign.intel.specialforces.SpecialForcesIntel;
import exerelin.campaign.intel.specialforces.SpecialForcesManager;
import exerelin.campaign.intel.specialforces.SpecialForcesRouteAI.TaskType;
import exerelin.utilities.NexConfig;
import exerelin.utilities.NexUtilsMarket;

import java.util.List;
import java.util.Objects;

import static coop.career.NexGuestStrategicFleets.*;

/** Loaded only with supported Nexerelin. The normal strategic AI owns fleet and route simulation. */
final class NexGuestStrategicNative implements NexGuestStrategicFleets.Native {
    private static final int FP = Math.round(SpecialForcesManager.POINTS_TO_SPAWN * SpecialForcesManager.SIZE_MULT);

    @Override public Terms terms(MarketAPI port) {
        var manager = SpecialForcesManager.getManager();
        var pool = FleetPoolManager.getManager();
        if (port == null || manager == null || pool == null || !pool.isEnabled()
                || port.getMemoryWithoutUpdate() == null || !port.getMemoryWithoutUpdate().getBoolean(MemFlags.MARKET_MILITARY)
                || !NexUtilsMarket.hasWorkingSpaceport(port)) return null;
        var faction = port.getFaction();
        String factionId = faction.getId();
        if (manager.getMaxFleets(factionId) <= manager.getActiveIntelCopy().stream()
                .filter(intel -> !intel.isEnding() && !intel.isEnded() && intel.getFaction() == faction).count()) return null;
        float available = pool.getCurrentPool(factionId);
        float price = FP * NexConfig.fleetRequestCostPerFP;
        return Float.isFinite(available) && available >= FP && Float.isFinite(price) && price >= 1 && price <= 100_000_000
                ? new Terms(FP, Math.round(price)) : null;
    }

    @Override public IntelInfoPlugin prepare(MarketAPI port, Terms wanted) {
        return wanted.equals(terms(port)) ? new SpecialForcesIntel(port, port.getFaction(), wanted.fleetPoints()) : null;
    }

    @Override public Launch launch(MarketAPI port, Terms wanted, IntelInfoPlugin pinned) {
        if (!(pinned instanceof SpecialForcesIntel intel) || intel.getRoute() != null || !wanted.equals(terms(port)))
            return Launch.REFUND;
        var pool = FleetPoolManager.getManager();
        String faction = port.getFactionId();
        float before = pool.getCurrentPool(faction);
        float after = before - wanted.fleetPoints();
        var requisition = new ResourcePoolManager.RequisitionParams(wanted.fleetPoints());
        requisition.thresholdBeforeAbort = 0f;
        requisition.abortIfNotAtLeast = wanted.fleetPoints();
        try {
            if (Float.compare(pool.drawFromPool(faction, requisition), wanted.fleetPoints()) != 0
                    || Float.compare(pool.getCurrentPool(faction), after) != 0) {
                return undoUnlaunched(pool, faction, wanted.fleetPoints(), before, after);
            }
            intel.init(null);
            return launched(port, intel) ? Launch.ACTIVE : Launch.REVIEW;
        } catch (RuntimeException | LinkageError failure) {
            CoopLog.warn(getClass(), "Could not confirm the strategic fleet launch", failure);
            if (launched(port, intel)) return Launch.ACTIVE;
            return intel.getRoute() == null ? undoUnlaunched(pool, faction, wanted.fleetPoints(), before, after) : Launch.REVIEW;
        }
    }

    private static Launch undoUnlaunched(FleetPoolManager pool, String faction, int points, float before, float after) {
        float current = pool.getCurrentPool(faction);
        if (Float.compare(current, before) == 0) return Launch.REFUND;
        if (Float.compare(current, after) == 0 && Float.compare(pool.modifyPool(faction, points), before) == 0) return Launch.REFUND;
        return Launch.REVIEW;
    }

    @Override public boolean launched(MarketAPI port, IntelInfoPlugin pinned) {
        if (port == null || !(pinned instanceof SpecialForcesIntel intel) || intel.isPlayer() || intel.getFaction() != port.getFaction())
            return false;
        var route = intel.getRoute();
        if (route == null || route.getSpawner() != intel || route.getMarket() != port || intel.getRouteAI() == null) return false;
        var manager = SpecialForcesManager.getManager();
        var router = RouteManager.getInstance();
        if (manager == null || router == null || !manager.getActiveIntelCopy().contains(intel)) return false;
        var registered = router.getRoutesForSource(route.getSource());
        return registered != null && registered.stream().anyMatch(other -> other == route);
    }

    @Override public RouteView observe(MarketAPI port, IntelInfoPlugin pinned, CampaignFleetAPI owner) {
        if (!launched(port, pinned)) return null;
        var intel = (SpecialForcesIntel) pinned;
        var route = intel.getRoute();
        var segment = route.getCurrent();
        var task = intel.getRouteAI().getCurrentTask();
        if (segment == null || task == null || route.isExpired()) return null;
        var fleet = route.getActiveFleet();
        CampaignFleetAPI commander = owner;
        if (owner == null || !owner.isAlive() || owner.getBattle() != null || owner.getContainingLocation() == null
                || fleet != null && (!fleet.isAlive() || fleet.getContainingLocation() == null || fleet.getLocation() == null
                        || SpecialForcesIntel.getIntelFromMemory(fleet) != intel || held(fleet))
                || List.of(TaskType.REBUILD, TaskType.ASSEMBLE, TaskType.DISBAND).contains(task.type)) commander = null;
        var destination = task.getEntity();
        if (destination == null) destination = segment.getDestination();
        String region = fleet == null ? "超空间航线" : Objects.toString(fleet.getContainingLocation() == null
                ? null : fleet.getContainingLocation().getName(), "未知位置");
        var point = fleet == null ? route.getInterpolatedHyperLocation() : fleet.getLocation();
        if (point != null && Float.isFinite(point.x) && Float.isFinite(point.y))
            region += " " + Math.round(point.x / 500f) + "，" + Math.round(point.y / 500f);
        return new RouteView(route, segment, task, fleet, commander, destination, patrolCenter(commander),
                port.getPrimaryEntity(), task.type.name(), region);
    }

    private static SectorEntityToken patrolCenter(CampaignFleetAPI actor) {
        if (actor == null) return null;
        var system = actor.getStarSystem();
        return system == null || system != actor.getContainingLocation() || system != Global.getSector().getStarSystem(system.getId())
                ? null : system.getCenter();
    }

    @Override public boolean assign(RouteView view, Action action) {
        if (view.actor() == null || view.destination(action) == null || view.route().getCurrent() != view.segment()
                || view.route().getActiveFleet() != view.fleet() || view.fleet() != null && held(view.fleet())
                || !(view.route().getSpawner() instanceof SpecialForcesIntel intel) || intel.getRoute() != view.route()
                || intel.getRouteAI().getCurrentTask() != view.task()) return false;
        SectorEntityToken destination = view.destination(action);
        var stock = new Nex_SpecialForcesCommands();
        var task = stock.generateTask(action == Action.PATROL ? "patrol" : "wait_orbit", destination);
        if (action == Action.RECALL) task.time = 100_000f;
        intel.getRouteAI().assignTask(task);
        return intel.getRouteAI().getCurrentTask() == task
                && view.route().getSegments().stream().anyMatch(segment -> segment.getDestination() == destination);
    }

    private static boolean held(CampaignFleetAPI fleet) {
        var bridge = CoopBattleBridge.active();
        return fleet.getBattle() != null || bridge != null && bridge.holdsEncounterTarget(fleet);
    }
}
