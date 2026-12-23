package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignEventListener.FleetDespawnReason;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.JumpPointAPI;
import com.fs.starfarer.api.campaign.JumpPointAPI.JumpDestination;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.ai.FleetAIFlags;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.FleetTypes;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.DelayedFleetEncounter;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionFleetAutoDespawn;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger.TriggerAction;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger.TriggerActionContext;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import org.lwjgl.util.vector.Vector2f;

import java.util.Random;

/** Inner-sector retaliation against the player who made the original story choice. */
final class NativeKantaRetaliation extends DelayedFleetEncounter {
    static final String RETALIATION = "$gaVIP_kantaConsequences";
    static final String SCHEDULE = "$coopVipKantaSchedule";
    private static final float INTERCEPT_DAYS = 1000f;

    private final String id;
    private final String owner;
    private final boolean hamatsu;
    private final long startedAt;
    private boolean armed;
    private long latestGate = Long.MIN_VALUE;

    private NativeKantaRetaliation(String id, String owner, long startedAt, Random random, boolean hamatsu) {
        super(random, hamatsu ? "gaRH" : "gaVIP");
        this.id = id;
        this.owner = owner;
        this.startedAt = startedAt;
        this.hamatsu = hamatsu;
    }

    static boolean ensureScheduled(SectorAPI sector, String id, String owner, Random random) {
        return ensureScheduled(sector,id,owner,random,false);
    }

    static boolean ensureHamatsu(SectorAPI sector, String id, String owner, Random random) {
        return ensureScheduled(sector,id,owner,random,true);
    }

    private static boolean ensureScheduled(SectorAPI sector, String id, String owner, Random random, boolean hamatsu) {
        if (sector != Global.getSector() || sector.getClock() == null || sector.getScripts() == null
                || sector.getListenerManager() == null || sector.getIntelManager() == null) return false;
        var schedules = CareerBoard.table(sector.getPersistentData(), hamatsu ? "hamatsuRetaliations" : "vipKantaRetaliations");
        String recorded = schedules.get(id);
        if (recorded != null) return owner.equals(recorded);
        for (var script : sector.getScripts()) {
            if (script instanceof NativeKantaRetaliation existing && id.equals(existing.id)) {
                if (!owner.equals(existing.owner) || existing.hamatsu!=hamatsu) return false;
                schedules.put(id, owner);
                return true;
            }
        }
        var encounter = new NativeKantaRetaliation(id, owner, sector.getClock().getTimestamp(), random,hamatsu);
        try {
            encounter.install();
            if (!sector.getScripts().contains(encounter)) throw new IllegalStateException("Missing native Kanta retaliation schedule");
            schedules.put(id, owner);
            return true;
        } catch (RuntimeException | LinkageError failure) {
            sector.removeScript(encounter);
            sector.getIntelManager().removeIntel(encounter);
            sector.getListenerManager().removeListener(encounter);
            throw failure;
        }
    }

    static boolean arm(SectorAPI sector, String id, String owner) {
        if (sector.getScripts() == null) return false;
        for (var script : sector.getScripts()) {
            if (script instanceof NativeKantaRetaliation existing && id.equals(existing.id) && owner.equals(existing.owner)) {
                existing.armed = true;
                return true;
            }
        }
        return false;
    }

    private void install() {
        setDelayMedium();
        setLocationInnerSector(false, Factions.INDEPENDENT);
        beginCreate();
        triggerCreateFleet(hamatsu ? FleetSize.MEDIUM : FleetSize.LARGE, hamatsu ? FleetQuality.VERY_HIGH : FleetQuality.SMOD_3,
                Factions.MERCENARY, FleetTypes.PATROL_LARGE, new Vector2f());
        triggerSetFleetOfficers(OfficerNum.MORE, hamatsu ? OfficerQuality.HIGHER : OfficerQuality.UNUSUALLY_HIGH);
        triggerFleetSetFaction(Factions.INDEPENDENT);
        if (!hamatsu) triggerFleetMakeFaster(true, 2, true);
        triggerSetFleetFlag(hamatsu ? "$gaRH_consequences" : RETALIATION);
        triggerMakeNoRepImpact();
        triggerSetStandardAggroInterceptFlags();
        endCreate();
    }

    @Override public void beginCreate() {
        super.beginCreate();
        checker = new GuestSpawnChecker();
        getCurrTrigger().setCondition(checker);
        for (var link : connections) {
            if (link.to == Stage.ENDED && !(link.checker instanceof GlobalBooleanChecker)) link.checker = new GuestAbort();
        }
    }

    @Override public void endCreate() {
        triggerCustomAction(new GuestPlacement());
        triggerSetGlobalMemoryValue(globalEndFlag, true);
        endTrigger();
        int linked = 0;
        for (var trigger : getTriggers()) {
            if (trigger.getCondition() != checker) continue;
            int index = CoopKallichorePatrol.uniqueAction(trigger, OrderFleetInterceptPlayerAction.class);
            if (index < 0) continue;
            var actions = trigger.getActions();
            actions.set(index, new CoopKallichorePatrol.GuestIntercept(owner, actions.get(index),
                    hamatsu ? HamatsuReturn.PURSUIT_OWNER : CoopAcademyVipAmbush.OWNER));
            linked++;
        }
        if (linked != 1) throw new IllegalStateException("Unexpected native Kanta retaliation trigger layout");
        accept(null, null);
    }

    private CampaignFleetAPI actor() {
        var fleet = CoopKallichorePatrol.mirror(owner);
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() ? fleet : null;
    }

    // The host's native gate callback belongs to its own fleet. The guest callback is resolved through the room receipt.
    @Override public void reportFleetTransitingGate(CampaignFleetAPI fleet, SectorEntityToken from, SectorEntityToken to) { }

    private void checkGateReceipts(SectorAPI sector) {
        var clock = sector.getClock();
        if (clock == null) return;
        for (var transit : CoopGuestGateTransit.confirmed(sector, owner, startedAt)) {
            long stamp = transit.campaignTimestamp();
            if (stamp < latestGate || stamp > clock.getTimestamp()) continue;
            float elapsed = clock.getElapsedDaysSince(startedAt) - clock.getElapsedDaysSince(stamp);
            if (elapsed >= waitDays * 0.9f) {
                if (initialTransitFrom == null) initialTransitFrom = transit.from().getContainingLocation();
                if (Misc.getDistanceLY(transit.from(), transit.to()) > 2f) madeGateTransit = true;
            }
            latestGate = stamp;
        }
    }

    private boolean escaped(CampaignFleetAPI fleet) {
        checkGateReceipts(Global.getSector());
        return madeGateTransit && initialTransitFrom != null && fleet.getLocationInHyperspace() != null
                && Misc.getDistanceLY(initialTransitFrom.getLocation(), fleet.getLocationInHyperspace()) > 2f;
    }

    private final class GuestAbort implements ConditionChecker {
        @Override public boolean conditionsMet() {
            var fleet = actor();
            if (!armed || fleet == null) return false;
            if (fleet.getFleetPoints() > estimatedFleetPoints * playerFleetSizeAbortMult) {
                return getCurrentStage() == Stage.SPAWN_FLEET
                        || getCurrentStage() == Stage.WAITING && getElapsedInCurrentStage() > waitDays * 0.9f;
            }
            return escaped(fleet);
        }
    }

    private final class GuestSpawnChecker extends CanSpawnFleetConditionChecker {
        @Override public void advance(float amount) {
            var fleet = actor();
            if (fleet == null || conditionsMet || fleet.getStarSystem() == null) return;
            var system = fleet.getStarSystem();
            if (system != lastSystemPlayerWasIn) daysInSystem = 0f;
            lastSystemPlayerWasIn = system;
            daysInSystem += Global.getSector().getClock().convertToDays(amount);
        }

        @Override public void doCheck() {
            var fleet = actor();
            var sector = Global.getSector();
            if (!armed || conditionsMet || fleet == null || fleet.getContainingLocation() == null || fleet.getLocationInHyperspace() == null
                    || fleet.getBattle() != null || fleet.isInHyperspaceTransition() || isInTimeout()
                    || fleet.getFleetPoints() > estimatedFleetPoints * playerFleetSizeAbortMult || escaped(fleet)
                    || !inInnerSector(sector, lastSystemPlayerWasIn, fleet)) return;
            var pick=pickPlacement(fleet,lastSystemPlayerWasIn,daysInSystem,daysBeforeInHyper,daysBeforeInSystem,
                    getElapsedInCurrentStage()>onlyCheckForSpawnInSystemDays,genRandom);
            if(pick==null)return;
            location=pick.point();foundEntity=pick.anchor();select(pick.type());
        }

        private void select(EncounterType type) {
            typePicked = type;
            conditionsMet = true;
        }

        void position(CampaignFleetAPI patrol, CampaignFleetAPI fleet) {
            new Placement(typePicked,location,foundEntity).position(patrol,fleet);
        }
    }

    static Placement pickPlacement(CampaignFleetAPI fleet,StarSystemAPI lastSystem,float daysInSystem,
                                   float daysBeforeInHyper,float daysBeforeInSystem,boolean canUseDeepHyper,Random random) {
        if(fleet.isInHyperspace()){
            if(canUseDeepHyper && fleet.getFleetData()!=null && fleet.getVelocity()!=null && fleet.getLocation()!=null
                    && fleet.getVelocity().length()>=Misc.getSpeedForBurnLevel(fleet.getFleetData().getBurnLevel())*.9f){
                float distance=getRandomValue(2500f);
                float direction=Misc.getAngleInDegrees(fleet.getVelocity())+75f-150f*random.nextFloat();
                var point=Misc.getUnitVectorAtDegreeAngle(direction);
                point.scale(distance);
                Vector2f.add(point,fleet.getLocation(),point);
                return new Placement(EncounterType.IN_HYPER_EN_ROUTE,point,null);
            }
            if(lastSystem!=null && daysInSystem>daysBeforeInHyper
                    && Misc.getDistance(lastSystem.getLocation(),fleet.getLocationInHyperspace())<3000f)
                return new Placement(EncounterType.OUTSIDE_SYSTEM,null,null);
            return null;
        }
        if(lastSystem==null || fleet.getStarSystem()!=lastSystem || daysInSystem<=daysBeforeInSystem)return null;
        SectorEntityToken anchor=Misc.findNearestJumpPointTo(fleet);
        if(anchor==null || Misc.getDistance(fleet,anchor)>=3000f)anchor=Misc.findNearestPlanetTo(fleet,true,false);
        return anchor!=null && Misc.getDistance(fleet,anchor)<3000f?new Placement(EncounterType.JUMP_IN_NEAR_PLAYER,null,anchor):null;
    }

    record Placement(EncounterType type,Vector2f point,SectorEntityToken anchor){
        void position(CampaignFleetAPI patrol, CampaignFleetAPI fleet) {
            fleet.getContainingLocation().addEntity(patrol);
            switch (type) {
                case OUTSIDE_SYSTEM -> {
                    var point = Misc.getPointAtRadius(fleet.getLocationInHyperspace(), 1000f);
                    patrol.setLocation(point.x, point.y);
                }
                case IN_HYPER_EN_ROUTE -> patrol.setLocation(point.x, point.y);
                case JUMP_IN_NEAR_PLAYER -> {
                    var destination = new JumpDestination(anchor, null);
                    if (anchor instanceof JumpPointAPI jump) {
                        jump.open();
                        patrol.setLocation(jump.getLocation().x, jump.getLocation().y);
                    } else if (anchor instanceof PlanetAPI planet) {
                        destination.setMinDistFromToken(planet.getRadius() + 50f);
                        destination.setMaxDistFromToken(planet.getRadius() + 400f);
                    }
                    var sector = Global.getSector();
                    patrol.updateFleetView();
                    patrol.getContainingLocation().removeEntity(patrol);
                    sector.getHyperspace().addEntity(patrol);
                    patrol.setLocation(1_000_000_000f, 0f);
                    sector.doHyperspaceTransition(patrol, null, destination);
                }
                default -> throw new IllegalStateException("Unexpected native Kanta placement");
            }
        }
    }

    static boolean inInnerSector(SectorAPI sector, LocationAPI lastSystem, CampaignFleetAPI actor) {
        if (sector.getEconomy() == null || actor.getLocationInHyperspace() == null) return false;
        var center = new Vector2f();
        var position = actor.getLocationInHyperspace();
        MarketAPI nearest = null;
        float min = Float.MAX_VALUE;
        int coreMarkets = 0;
        boolean nearCore = false;
        boolean nearOther = false;
        for (var market : sector.getEconomy().getMarketsCopy()) {
            if (market.isHidden() || market.getContainingLocation() == null || market.getLocation() == null) continue;
            boolean core = market.getContainingLocation().hasTag(Tags.THEME_CORE_POPULATED);
            if (core && market.getLocationInHyperspace() != null) {
                Vector2f.add(center, market.getLocationInHyperspace(), center);
                coreMarkets++;
            }
            if (core ? nearCore : nearOther) continue;
            float distance = Misc.getDistance(market.getLocation(), position);
            if (core) nearCore = distance < 5000f;
            else nearOther = distance < 5000f;
            if (distance < min) {
                nearest = market;
                min = distance;
            }
        }
        if ((nearCore || nearOther) && !actor.isInHyperspace() && nearest != null && lastSystem == nearest.getStarSystem()) return false;
        if (coreMarkets > 0) center.scale(1f / coreMarkets);
        return nearCore || Misc.getDistance(center, position) <= 46_000f;
    }

    private final class GuestPlacement implements TriggerAction {
        @Override public void doAction(TriggerActionContext context) {
            var actor = actor();
            var patrol = context.fleet;
            if (actor == null || patrol == null || patrol.getAI() == null) throw new IllegalStateException("Missing Kanta actor or native fleet");
            ((GuestSpawnChecker) checker).position(patrol, actor);
            var memory = patrol.getMemoryWithoutUpdate();
            memory.set(hamatsu ? "$coopHamatsuSchedule" : SCHEDULE, id);
            if (patrol.getScripts() != null) for (var script : java.util.List.copyOf(patrol.getScripts())) {
                if (script.getClass() == MissionFleetAutoDespawn.class) patrol.removeScript(script);
            }
            patrol.addScript(new GuestCleanup(context.mission, patrol, owner, actor));
            var host = Global.getSector().getPlayerFleet();
            if (host != null && host != actor) patrol.getAI().doNotAttack(host, INTERCEPT_DAYS);
            for (var observer : CoopGuestMirrorHandle.allCurrent().values()) {
                if (observer != actor) patrol.getAI().doNotAttack(observer, INTERCEPT_DAYS);
            }
            memory.set(FleetAIFlags.PLACE_TO_LOOK_FOR_TARGET,
                    Misc.getPointAtRadius(actor.getLocation(), 2000f * (0.5f + 0.5f * genRandom.nextFloat())), 2f);
            setTimeout();
        }
    }

    static final class GuestCleanup extends MissionFleetAutoDespawn {
        private final String owner;
        private CampaignFleetAPI previousActor;

        GuestCleanup(HubMission mission, CampaignFleetAPI fleet, String owner, CampaignFleetAPI actor) {
            super(mission, fleet);
            this.owner = owner;
            this.previousActor = actor;
        }

        @Override public boolean isDone() { return !fleet.isAlive() || fleet.isDespawning(); }

        @Override public void advance(float amount) {
            var sector = Global.getSector();
            if (sector == null || sector.getClock() == null || fleet.getBattle() != null) return;
            var actor = CoopGuestMirrorHandle.current(owner);
            var assignment = fleet.getCurrentAssignment();
            if (actor != null && actor != previousActor && assignment != null && assignment.getTarget() == previousActor
                    && assignment.getAssignment() == FleetAssignment.INTERCEPT) {
                float remaining = assignment.getMaxDurationInDays() - assignment.getElapsedDays();
                if (remaining > 0f) {
                    fleet.removeFirstAssignment();
                    fleet.addAssignmentAtStart(FleetAssignment.INTERCEPT, actor, remaining, assignment.getOnCompletion());
                    previousActor = actor;
                }
            }
            if (isMissionEnded() && assignment == null) Misc.giveStandardReturnToSourceAssignments(fleet);
            boolean away = actor == null || actor.getContainingLocation() != fleet.getContainingLocation()
                    && actor.getLocationInHyperspace() != null && fleet.getLocationInHyperspace() != null
                    && Misc.getDistanceLY(actor, fleet) > 3f;
            if (!away || !isMissionEnded()) {
                elapsedWaitingForDespawn = 0f;
                return;
            }
            elapsedWaitingForDespawn += sector.getClock().convertToDays(amount);
            if (elapsedWaitingForDespawn > 30f) fleet.despawn(FleetDespawnReason.PLAYER_FAR_AWAY, null);
        }
    }
}
