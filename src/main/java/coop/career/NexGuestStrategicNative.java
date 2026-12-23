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

    private static SpecialForcesIntel commandable(RouteView view){
        if(view.actor()==null || view.route()==null || view.route().getCurrent()!=view.segment()
                || view.route().getActiveFleet()!=view.fleet() || view.fleet()!=null && held(view.fleet())
                || !(view.route().getSpawner() instanceof SpecialForcesIntel intel) || intel.isPlayer()
                || intel.getRoute()!=view.route() || intel.getRouteAI().getCurrentTask()!=view.task())return null;
        return intel;
    }
    @Override public boolean canRebuild(RouteView view){
        var intel=commandable(view);
        var extra=intel==null?null:view.route().getExtra();
        return extra!=null && extra.damage!=null && extra.damage>0f && intel.getRouteAI().getCurrentTaskType()!=TaskType.REBUILD;
    }
    @Override public boolean canRelease(RouteView view){
        var intel=commandable(view);
        var home=view.home();
        return intel!=null && home!=null && home.getMarket()!=null && home.getMarket().isInEconomy()
                && home.getMarket().getFaction()==intel.getFaction() && view.fleet()!=null
                && view.fleet()!=view.actor() && view.fleet().isAlive() && !view.fleet().isDespawning()
                && SpecialForcesIntel.getIntelFromMemory(view.fleet())==intel && NativeCareerMissions.near(view.fleet(),home);
    }
    @Override public boolean release(MarketAPI port,IntelInfoPlugin pinned,CampaignFleetAPI fleet){
        if(!(pinned instanceof SpecialForcesIntel intel) || intel.isPlayer() || port==null || fleet==null
                || fleet==Global.getSector().getPlayerFleet() || intel.getRoute()==null || intel.getRoute().getSpawner()!=intel)return false;
        var route=intel.getRoute();var router=RouteManager.getInstance();
        if(router==null || route.getActiveFleet()!=null && route.getActiveFleet()!=fleet)return false;
        if(!intel.isEnding() && !intel.isEnded()){
            if(!port.isInEconomy() || port.getFaction()!=intel.getFaction() || held(fleet)
                    || !NativeCareerMissions.near(fleet,port.getPrimaryEntity()) || SpecialForcesIntel.getIntelFromMemory(fleet)!=intel)return false;
            // Mirrors the stock NPC endEvent and preserves the faction's native respawn delay.
            intel.getRouteAI().resetRoute(route);
            intel.endAfterDelay();
            intel.sendUpdateIfPlayerHasIntel(SpecialForcesIntel.ENDED_UPDATE,false,false);
        }
        if(fleet.isAlive() && !fleet.isDespawning()){
            if(held(fleet) || !NativeCareerMissions.near(fleet,port.getPrimaryEntity()))return false;
            fleet.despawn(com.fs.starfarer.api.campaign.CampaignEventListener.FleetDespawnReason.REACHED_DESTINATION,port.getPrimaryEntity());
        }
        if(fleet.isAlive() && !fleet.isDespawning())return false;
        if(router.getRoutesForSource(route.getSource()).contains(route))router.removeRoute(route);
        return (intel.isEnding() || intel.isEnded()) && !router.getRoutesForSource(route.getSource()).contains(route);
    }
    @Override public List<Raid> raids(RouteView view){
        var intel=commandable(view);if(intel==null)return List.of();
        var ai=intel.getRouteAI();
        var result=new java.util.ArrayList<Raid>();
        for(boolean offensive:List.of(false,true)){
            var events=offensive?ai.getActiveEventsFriendly():ai.getActiveRaidsHostile();
            for(var event:events){
                if(!(event instanceof com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel || event instanceof com.fs.starfarer.api.impl.campaign.intel.group.FleetGroupIntel)
                        || event.isEnding() || event.isEnded() || !Global.getSector().getIntelManager().hasIntel(event))continue;
                var site=event.getMapLocation(null);
                var description=site==null || site.getName()==null?event.getSortString():site.getName();
                if(description==null || description.isBlank())continue;
                result.add(new Raid(event,offensive,(offensive?"支援进攻 · ":"协防 · ")+description.substring(0,Math.min(100,description.length()))));
            }
        }
        result.sort(java.util.Comparator.comparing(Raid::label));
        return result;
    }
    @Override public boolean join(RouteView view,Raid raid){
        var intel=commandable(view);
        if(intel==null || !raids(view).contains(raid))return false;
        var ai=intel.getRouteAI();
        var task=raid.offensive()?ai.generateRaidAssistTask(raid.intel(),ai.getEventAttackPriority(raid.intel()))
                :ai.generateRaidDefenseTask(raid.intel(),ai.getEventDefendPriority(raid.intel()));
        if(task==null || task.getEntity()==null && task.getMarket()==null && task.system==null)return false;
        ai.assignTask(task);
        return ai.getCurrentTask()==task && task.raid==raid.intel();
    }
    @Override public boolean assign(RouteView view, Action action) {
        return assignAt(view, action, view.destination(action));
    }

    @Override public boolean assignAt(RouteView view, Action action, SectorEntityToken site) {
        var intel=commandable(view);
        if(intel==null)return false;
        if(action==Action.REBUILD){
            if(!canRebuild(view))return false;
            intel.orderFleetRebuild(true);
            return intel.getRouteAI().getCurrentTaskType()==TaskType.REBUILD;
        }
        var ai = intel.getRouteAI();
        if (action == Action.AUTO) {
            var next = ai.pickTask(false);
            if (next == null) return false;
            ai.assignTask(next);
            return ai.getCurrentTask() == next;
        }
        String type = switch (action) {
            case FOLLOW -> "follow_player";
            case PATROL -> "patrol";
            default -> "wait_orbit";
        };
        if (action == Action.FOLLOW) site = view.actor();
        if (action == Action.HOLD) {
            var fleet = view.actor();
            if (fleet.getContainingLocation() == null || fleet.getLocation() == null) return false;
            site = fleet.getContainingLocation().createToken(fleet.getLocation());
            site.addTag("nex_player_location_token");
        }
        if (site == null) return false;
        final SectorEntityToken destination = site;
        var task = new Nex_SpecialForcesCommands().generateTask(type, destination);
        if (action != Action.PATROL) task.time = 100_000f;
        ai.assignTask(task);
        return ai.getCurrentTask() == task && view.route().getSegments().stream()
                .anyMatch(segment -> segment.getDestination() == destination);
    }

    private static boolean held(CampaignFleetAPI fleet) {
        var bridge = CoopBattleBridge.active();
        return fleet.getBattle() != null || bridge != null && bridge.holdsEncounterTarget(fleet);
    }
}
