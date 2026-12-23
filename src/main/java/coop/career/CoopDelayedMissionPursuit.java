package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.ai.FleetAIFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.DelayedFleetEncounter;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers.OrderFleetInterceptPlayerAction;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger.TriggerAction;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger.TriggerActionContext;
import com.fs.starfarer.api.util.Misc;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.*;

/** Keep the native retaliatory roll and fleet composition, but hand its timing and pursuit to the original raider. */
final class CoopDelayedMissionPursuit {
    private static final VarHandle CHECKER = field(DelayedFleetEncounter.class,"checker",DelayedFleetEncounter.CanSpawnFleetConditionChecker.class);
    private static final VarHandle CONNECTIONS = field(BaseHubMission.class,"connections",List.class);
    private static final VarHandle WAIT = field(DelayedFleetEncounter.class,"waitDays",float.class);
    private static final VarHandle STRENGTH = field(DelayedFleetEncounter.class,"estimatedFleetPoints",float.class);
    private static final VarHandle ABORT = field(DelayedFleetEncounter.class,"playerFleetSizeAbortMult",float.class);
    private static final VarHandle DEEP_HYPER = field(DelayedFleetEncounter.class,"onlyCheckForSpawnInSystemDays",float.class);
    private static final VarHandle IN_SYSTEM_DAYS = field(DelayedFleetEncounter.CanSpawnFleetConditionChecker.class,"daysBeforeInSystem",float.class);
    private static final VarHandle OUTSIDE_DAYS = field(DelayedFleetEncounter.CanSpawnFleetConditionChecker.class,"daysBeforeInHyper",float.class);

    private CoopDelayedMissionPursuit() {}

    private static VarHandle field(Class<?> owner, String name, Class<?> type) {
        try { return MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).findVarHandle(owner,name,type); }
        catch (ReflectiveOperationException unavailable) { return null; }
    }

    static void run(SectorAPI sector, String mission, String actor, String faction, Runnable original) {
        if (sector.getScripts() == null) {
            original.run();
            return;
        }
        var prior = Collections.newSetFromMap(new IdentityHashMap<EveryFrameScript,Boolean>());
        prior.addAll(sector.getScripts());
        try { original.run(); }
        finally {
            for (var script : List.copyOf(sector.getScripts())) {
                if (script == null || script.getClass() != DelayedFleetEncounter.class || prior.contains(script)) continue;
                var encounter = (DelayedFleetEncounter)script;
                if (!mission.equals(encounter.getMissionId())) continue;
                if (!bind(encounter,actor,faction)) {
                    // A changed native layout cannot be allowed to redirect a guest's retaliation at the host.
                    sector.removeScript(encounter);
                    if (sector.getListenerManager() != null) sector.getListenerManager().removeListener(encounter);
                    if (sector.getIntelManager() != null) sector.getIntelManager().removeIntel(encounter);
                    if (actor != null) coop.util.CoopLog.warn(CoopDelayedMissionPursuit.class,"Unknown delayed mission pursuit: "+mission,
                            new IllegalStateException("Delayed pursuit must identify its original player"));
                }
            }
        }
    }

    private static boolean bind(DelayedFleetEncounter encounter, String actor, String faction) {
        if (CHECKER == null || CONNECTIONS == null || WAIT == null || STRENGTH == null || ABORT == null || actor == null
                || DEEP_HYPER==null || IN_SYSTEM_DAYS==null || OUTSIDE_DAYS==null
                || encounter.getCurrentStage() != DelayedFleetEncounter.Stage.WAITING) return false;
        var stock = (DelayedFleetEncounter.CanSpawnFleetConditionChecker)CHECKER.get(encounter);
        var candidates = encounter.getTriggers().stream().filter(t -> t.getCondition() == stock).toList();
        if (stock == null || candidates.size() != 1) return false;
        var trigger = candidates.get(0);
        int order = CoopKallichorePatrol.uniqueAction(trigger,OrderFleetInterceptPlayerAction.class);
        int placement = CoopKallichorePatrol.uniqueAction(trigger,DelayedFleetEncounter.DFEPlaceFleetAction.class);
        if (order < 0 || placement < 0) return false;
        @SuppressWarnings("unchecked")
        var connections = (List<BaseHubMission.StageConnection>)CONNECTIONS.get(encounter);
        var abort = connections.stream().filter(link -> link.to == DelayedFleetEncounter.Stage.ENDED
                && !(link.checker instanceof BaseHubMission.GlobalBooleanChecker)).toList();
        if (abort.size() != 1) return false;
        var spawn = new ActorCondition(encounter,stock,actor,faction);
        trigger.getActions().set(placement,new Placement(spawn));
        trigger.getActions().remove(order);
        abort.get(0).checker = new Abort(spawn);
        trigger.setCondition(spawn);
        CHECKER.set(encounter,spawn);
        return true;
    }

    private static final class ActorCondition extends DelayedFleetEncounter.CanSpawnFleetConditionChecker {
        private final DelayedFleetEncounter encounter;
        private final String owner;
        private final String faction;
        private final float wait;
        private final float limit;
        private long startedAt;
        private boolean dated;
        private NativeKantaRetaliation.Placement placement;

        ActorCondition(DelayedFleetEncounter encounter, DelayedFleetEncounter.CanSpawnFleetConditionChecker stock, String owner, String faction) {
            encounter.super();
            this.encounter = encounter;
            this.owner = owner;
            this.faction = faction;
            this.wait = (float)WAIT.get(encounter);
            this.limit = (float)STRENGTH.get(encounter) * (float)ABORT.get(encounter);
            this.daysBeforeInSystem=(float)IN_SYSTEM_DAYS.get(stock);
            this.daysBeforeInHyper=(float)OUTSIDE_DAYS.get(stock);
            var sector = Global.getSector();
            if (sector != null && sector.getClock() != null) {
                startedAt = sector.getClock().getTimestamp();
                dated = true;
            }
        }

        CampaignFleetAPI fleet() {
            var actor = CoopKallichorePatrol.mirror(owner);
            return actor != null && actor.isAlive() && !actor.isDespawning() ? actor : null;
        }

        boolean escaped(SectorAPI sector, CampaignFleetAPI fleet) {
            if (!dated) return false;
            var clock = sector.getClock();
            for (var transit : CoopGuestGateTransit.confirmed(sector,owner,startedAt)) {
                if (clock.getElapsedDaysSince(startedAt) - clock.getElapsedDaysSince(transit.campaignTimestamp()) >= wait * .9f
                        && Misc.getDistanceLY(transit.from(),transit.to()) > 2f
                        && Misc.getDistanceLY(transit.from().getLocationInHyperspace(),fleet.getLocationInHyperspace()) > 2f) return true;
            }
            return false;
        }

        @Override public void advance(float amount) {
            var actor = fleet();
            if (actor == null || conditionsMet || actor.getStarSystem() == null) return;
            StarSystemAPI now = actor.getStarSystem();
            if (lastSystemPlayerWasIn != now) daysInSystem = 0f;
            lastSystemPlayerWasIn = now;
            daysInSystem += Global.getSector().getClock().convertToDays(amount);
        }

        @Override public void doCheck() {
            var sector = Global.getSector();
            var actor = fleet();
            if (conditionsMet || sector == null || sector.getClock() == null || actor == null || actor.getBattle() != null
                    || actor.isInHyperspaceTransition() || actor.getContainingLocation() == null || actor.getLocation() == null
                    || actor.getLocationInHyperspace() == null || DelayedFleetEncounter.isInTimeout() || tooStrong(actor)
                    || escaped(sector,actor) || !nearIssuer(sector,actor)) return;
            placement=NativeKantaRetaliation.pickPlacement(actor,lastSystemPlayerWasIn,daysInSystem,daysBeforeInHyper,daysBeforeInSystem,
                    encounter.getElapsedInCurrentStage()>(float)DEEP_HYPER.get(encounter),encounter.getGenRandom());
            conditionsMet=placement!=null;
        }

        private boolean nearIssuer(SectorAPI sector, CampaignFleetAPI actor) {
            if (NativeBlueprintLead.ID.equals(encounter.getMissionId())) return actor.isInHyperspace();
            if ("dcom".equals(encounter.getMissionId())) return NativeKantaRetaliation.inInnerSector(sector,lastSystemPlayerWasIn,actor);
            if (sector.getEconomy() == null) return false;
            var issuer = sector.getFaction(faction);
            if (issuer == null) return false;
            var markets = sector.getEconomy().getMarketsCopy();
            var relevant = actor.getStarSystem();
            if (relevant != null && markets.stream().filter(m -> m.getContainingLocation() == relevant && !m.isHidden())
                    .max(Comparator.comparingInt(com.fs.starfarer.api.campaign.econ.MarketAPI::getSize))
                    .filter(m -> m.getFaction().isHostileTo(issuer)).isPresent()) return false;
            return markets.stream().anyMatch(m -> !m.isHidden() && m.getContainingLocation() != null
                    && m.getContainingLocation().hasTag(Tags.THEME_CORE_POPULATED) && m.getLocationInHyperspace() != null
                    && Misc.getDistance(m.getLocationInHyperspace(),actor.getLocationInHyperspace()) < 5000f);
        }

        private boolean tooStrong(CampaignFleetAPI fleet) { return limit > 0f && fleet.getFleetPoints() > limit; }
    }

    private record Abort(ActorCondition condition) implements BaseHubMission.ConditionChecker {
        @Override public boolean conditionsMet() {
            var sector = Global.getSector();
            var actor = condition.fleet();
            if (sector == null || sector.getClock() == null || actor == null || actor.getLocationInHyperspace() == null) return false;
            var encounter = condition.encounter;
            var stage = encounter.getCurrentStage();
            return condition.escaped(sector,actor) || condition.tooStrong(actor)
                    && (stage == DelayedFleetEncounter.Stage.SPAWN_FLEET || encounter.getElapsedInCurrentStage() >= condition.wait * .9f);
        }
    }

    private record Placement(ActorCondition condition) implements TriggerAction {
        @Override public void doAction(TriggerActionContext context) {
            var actor = condition.fleet();
            if (actor == null || context.fleet == null || actor.getContainingLocation() == null || condition.placement==null) return;
            var patrol = context.fleet;
            condition.placement.position(patrol,actor);
            CoopMissionPursuit.bind(patrol,condition.owner,1000f);
            if (!patrol.hasScriptOfClass(com.fs.starfarer.api.impl.campaign.missions.hub.MissionFleetAutoDespawn.class))
                patrol.addScript(new NativeKantaRetaliation.GuestCleanup(context.mission,patrol,condition.owner,null));
            patrol.getMemoryWithoutUpdate().set(FleetAIFlags.PLACE_TO_LOOK_FOR_TARGET,Misc.getPointAtRadius(actor.getLocation(),2000f),2f);
            DelayedFleetEncounter.setTimeout();
        }
    }
}
