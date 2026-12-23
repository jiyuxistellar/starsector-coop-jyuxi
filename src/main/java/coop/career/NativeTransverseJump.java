package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.ai.FleetAIFlags;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepRewards;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.FleetTypes;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.academy.GATransverseJump;
import com.fs.starfarer.api.impl.campaign.missions.academy.GATransverseJump.Stage;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger;
import com.fs.starfarer.api.impl.campaign.rulecmd.AddAbility;
import com.fs.starfarer.api.impl.campaign.rulecmd.BaseCommandPlugin;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.Misc.Token;
import coop.campaign.CoopStoryChainGate;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.lwjgl.util.vector.Vector2f;

/** Retains the native extraction guards and puts the permanent drive patch in the rescuer's own save. */
public final class NativeTransverseJump extends BaseCommandPlugin {
    static final String CHOICE = "GA_TRANSVERSE_JUMP_EXTRACT";
    static final String HAND_IN = "GA_TRANSVERSE_JUMP_RETURN";
    static final String KIND = "ACADEMY_TRANSVERSE_JUMP";
    static final String REPUTATION_EFFECT = "ACADEMY_TRANSVERSE_JUMP_REP";
    static final String OWNER = "$coopTransverseJumpOwner";
    private static final String MERC = "$gaTJ_merc";
    private static final String NATIVE_MISSION = "$coopGaTJNativeMission";
    private static final String PURSUING = "$coopGaTJPursuing";
    private static final String REFERENCE = "$gaTJ_ref";
    private static final String PLANET = "$gaTJ_targetPlanet";
    private static final String RETURN = "$gaTJ_needToReturn";
    private static final String COMPLETE = "$gaTJ_completed";
    private static final String BAIRD_FOLLOW_UP = "$asebSayBairdWantsToTalk";
    static final String AWARD = "gaTJ-fracture-jump";
    private static final float INTERCEPT_DAYS = 1000f;
    private static final Set<String> NATIVE_CHOICES = Set.of("gaTJ_contact3", "gaTJ_haveTJ", "gaTJ_investigateChip2", "gaTJ_finish");

    private record Route(String owner, String target, int patrols, boolean requested, boolean awarded) {
        String saved() {
            return CoopNexCommandLedger.json(Map.of("owner", owner, "target", target, "patrols", patrols,
                    "requested", requested ? 1 : 0, "awarded", awarded ? 1 : 0));
        }
    }

    private record Delivery(String owner, int credits) {
        String saved() {
            return CoopNexCommandLedger.json(Map.of("owner", owner, "credits", credits));
        }

        static Delivery parse(String raw) {
            var values = CoopJson.parseObject(raw);
            return new Delivery((String) values.get("owner"), Math.toIntExact(((Number) values.get("credits")).longValue()));
        }
    }

    private record Patrols(List<MissionTrigger> pending, List<CampaignFleetAPI> present) { }

    private static Map<String, String> routes(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "transverseJumpRoutes");
    }

    private static Map<String, String> spawned(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "transverseJumpPatrols");
    }

    private static Map<String, String> deliveries(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "transverseJumpDeliveries");
    }

    static boolean deliveryPending(SectorAPI sector, String id) {
        return deliveries(sector).containsKey(id);
    }

    private static Route route(SectorAPI sector, String id) {
        String raw = routes(sector).get(id);
        if (raw == null) return null;
        var values = CoopJson.parseObject(raw);
        return new Route((String) values.get("owner"), (String) values.get("target"),
                Math.toIntExact(((Number) values.get("patrols")).longValue()),
                Long.valueOf(1).equals(values.get("requested")), Long.valueOf(1).equals(values.get("awarded")));
    }

    static boolean bound(SectorAPI sector, String id) { return routes(sector).containsKey(id); }

    private static PlanetAPI target(SectorAPI sector, GATransverseJump mission) {
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null || memory.get(REFERENCE) != mission || mission.getClass() != GATransverseJump.class
                || !"gaTJ".equals(mission.getMissionId())
                || mission.isEnded() || mission.isEnding()) return null;
        var saved = repairOldTarget(sector,mission);
        PlanetAPI target = null;
        for (var row : mission.getData(Stage.GO_TO_OUTPOST).important) {
            if (row == null || !PLANET.equals(row.flag)) continue;
            if (!(row.entity instanceof PlanetAPI point) || point.getId() == null
                    || sector.getEntityById(point.getId()) != point) return null;
            if (target != null) return null;
            target = point;
        }
        if (target != null) return saved == null || saved == target ? target : null;
        // Some older saves retain the original mission target and patrols after losing the Intel marker.
        return saved != null && saved.isAlive() && saved.getId() != null && sector.getEntityById(saved.getId()) == saved ? saved : null;
    }

    private static PlanetAPI repairOldTarget(SectorAPI sector,GATransverseJump mission) {
        var saved=CoopTransverseTarget.saved(mission);
        if (saved==null && CoopTransverseTarget.PLANET!=null && mission.getCurrentStage()==Stage.GO_TO_OUTPOST) {
            var live=LegacyAcademyPlanet.fromMarker(sector,mission,PLANET);
            if (live==null || mission.getData(Stage.GO_TO_OUTPOST).important.stream().anyMatch(mark->PLANET.equals(mark.flag)
                    && (mark.entity!=live || mark.memory!=live.getMemoryWithoutUpdate()))) return null;
            CoopTransverseTarget.PLANET.set(mission,live);
            restoreMarker(mission,live);
            return live;
        }
        if (saved==null || mission.getCurrentStage()!=Stage.GO_TO_OUTPOST || saved.getId()==null
                || sector.getEntityById(saved.getId())==saved) return saved;
        var live=LegacyAcademyPlanet.replacement(sector,saved);
        if (live==null) return saved;
        var stage=mission.getData(Stage.GO_TO_OUTPOST);
        var marks=stage.important.stream().filter(row->PLANET.equals(row.flag)).toList();
        if (marks.size()>1 || marks.size()==1 && (marks.get(0).entity!=saved || marks.get(0).memory!=saved.getMemoryWithoutUpdate()))
            return saved;
        var conditions=new ArrayList<BaseHubMission.InHyperRangeOfEntityChecker>();
        for (var trigger:mission.getTriggers()) {
            if (!trigger.getStages().equals(Set.of(Stage.GO_TO_OUTPOST))) continue;
            var checker=trigger.getCondition();
            if (checker instanceof RescuerRange rescuer) checker=rescuer.stock;
            if (!(checker instanceof BaseHubMission.InHyperRangeOfEntityChecker range)) continue;
            if (range.getClass()!=BaseHubMission.InHyperRangeOfEntityChecker.class || range.entity!=saved
                    || range.rangeLY!=3f || range.requirePlayerInHyperspace) return saved;
            conditions.add(range);
        }
        stage.important.removeAll(marks);
        CoopTransverseTarget.PLANET.set(mission,live);
        for (var condition:conditions) condition.entity=live;
        restoreMarker(mission,live);
        return live;
    }

    private static final class CoopTransverseTarget {
        private static final java.lang.invoke.VarHandle PLANET = field(GATransverseJump.class, "planet", PlanetAPI.class);
        private static final java.lang.invoke.VarHandle SPAWN_POINT = field(
                HubMissionWithTriggers.PickLocationAroundEntityAction.class, "entity", SectorEntityToken.class);
        private static final java.lang.invoke.VarHandle PATROL_POINTS = field(
                HubMissionWithTriggers.OrderFleetPatrolPointsAction.class, "patrolPoints", List.class);
        private static final java.lang.invoke.VarHandle FLEET_FLAG = field(
                HubMissionWithTriggers.SetFleetFlagAction.class, "flag", String.class);
        private static java.lang.invoke.VarHandle field(Class<?> owner, String name, Class<?> type) {
            try {
                return java.lang.invoke.MethodHandles.privateLookupIn(owner, java.lang.invoke.MethodHandles.lookup())
                        .findVarHandle(owner, name, type);
            } catch (ReflectiveOperationException unavailable) { return null; }
        }
        static PlanetAPI saved(GATransverseJump mission) { return PLANET == null ? null : (PlanetAPI)PLANET.get(mission); }
    }

    private static Patrols originalPatrols(GATransverseJump mission, PlanetAPI target, boolean legacyConfirmed) {
        if (target == null || target.getStarSystem() == null || mission.getCurrentStage() != Stage.GO_TO_OUTPOST) return null;
        var system = target.getStarSystem();
        var points = system.getJumpPoints();
        if (points == null || points.size() < 2) return null;
        var pending = new ArrayList<MissionTrigger>();
        Set<SectorEntityToken> exactPatrolPoints = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var trigger : mission.getTriggers()) {
            if (!trigger.getStages().equals(Set.of(Stage.GO_TO_OUTPOST))) continue;
            if (CoopKallichorePatrol.uniqueAction(trigger, HubMissionWithTriggers.SpawnFleetAtPickedLocationAction.class) < 0
                    || CoopKallichorePatrol.uniqueAction(trigger, HubMissionWithTriggers.OrderFleetPatrolPointsAction.class) < 0)
                return null;
            if (stockRange(trigger, target) == null) {
                var point = originalJumpPoint(trigger, points);
                if (point == null || !exactPatrolPoints.add(point)) return null;
            }
            pending.add(trigger);
        }
        // The stock spawn action records its fleet's exact memory in this mission's cleanup list.
        Set<MemoryAPI> spent = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var change : mission.getChanges()) {
            if (change instanceof BaseHubMission.VariableSet flag && MERC.equals(flag.key)
                    && (!flag.removeOnMissionOver || flag.memory == null || !spent.add(flag.memory))) return null;
        }
        if (!legacyConfirmed && pending.size() + spent.size() != points.size() || pending.size() > points.size()) return null;
        if (!legacyConfirmed && spent.isEmpty()) return new Patrols(pending, List.of());
        var present = new ArrayList<CampaignFleetAPI>();
        var presentIds = new HashSet<String>();
        var duplicatedIds = new HashSet<String>();
        Set<MemoryAPI> found = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var fleet : system.getFleets()) {
            if (!presentIds.add(fleet.getId())) duplicatedIds.add(fleet.getId());
            var memory = fleet.getMemoryWithoutUpdate();
            if (memory == null) continue;
            boolean reasonMatches = Misc.flagHasReason(memory, MemFlags.MEMORY_KEY_LOW_REP_IMPACT, mission.getReason())
                    && Misc.flagHasReason(memory, MemFlags.MEMORY_KEY_NO_REP_IMPACT, mission.getReason());
            if (!spent.contains(memory) && !(legacyConfirmed && memory.getBoolean(MERC) && reasonMatches)) continue;
            if (!found.add(memory) || fleet.getId() == null || fleet.getId().isBlank() || !memory.getBoolean(MERC)
                    || !reasonMatches
                    || memory.contains(OWNER) || memory.contains(NATIVE_MISSION)) return null;
            present.add(fleet);
        }
        if (present.stream().anyMatch(fleet -> duplicatedIds.contains(fleet.getId()))) return null;
        return new Patrols(pending, present);
    }

    private static BaseHubMission.InHyperRangeOfEntityChecker stockRange(MissionTrigger trigger, PlanetAPI target) {
        return trigger.getCondition() instanceof BaseHubMission.InHyperRangeOfEntityChecker range
                && range.getClass() == BaseHubMission.InHyperRangeOfEntityChecker.class && range.entity == target
                && range.rangeLY == 3f && !range.requirePlayerInHyperspace ? range : null;
    }

    private static SectorEntityToken originalJumpPoint(MissionTrigger trigger, List<SectorEntityToken> points) {
        if (CoopTransverseTarget.SPAWN_POINT == null || CoopTransverseTarget.PATROL_POINTS == null
                || CoopTransverseTarget.FLEET_FLAG == null) return null;
        var spawn = onlyAction(trigger, HubMissionWithTriggers.PickLocationAroundEntityAction.class);
        var order = onlyAction(trigger, HubMissionWithTriggers.OrderFleetPatrolPointsAction.class);
        var create = onlyAction(trigger, HubMissionWithTriggers.CreateFleetAction.class);
        if (spawn == null || order == null || create == null || create.params == null
                || !Factions.MERCENARY.equals(create.params.factionId) || !Factions.INDEPENDENT.equals(create.faction)
                || !FleetTypes.PATROL_LARGE.equals(create.params.fleetType)
                || create.fSize != HubMissionWithTriggers.FleetSize.LARGE || create.fQuality != HubMissionWithTriggers.FleetQuality.VERY_HIGH)
            return null;
        long flags = trigger.getActions().stream().filter(action -> action.getClass() == HubMissionWithTriggers.SetFleetFlagAction.class
                && MERC.equals(CoopTransverseTarget.FLEET_FLAG.get(action))).count();
        var point = (SectorEntityToken) CoopTransverseTarget.SPAWN_POINT.get(spawn);
        var patrol = (List<?>) CoopTransverseTarget.PATROL_POINTS.get(order);
        return flags == 1 && points.stream().anyMatch(jump -> jump == point) && patrol.size() == 1 && patrol.get(0) == point ? point : null;
    }

    private static <T extends MissionTrigger.TriggerAction> T onlyAction(MissionTrigger trigger, Class<T> type) {
        int index = CoopKallichorePatrol.uniqueAction(trigger, type);
        return index < 0 ? null : type.cast(trigger.getActions().get(index));
    }

    private static boolean legacyConfirmed(SectorAPI sector, GATransverseJump mission, PlanetAPI target) {
        String id = NativeCareerMissions.savedIdentity(sector,mission);
        return id != null && target != null && target.getId().equals(CareerBoard.table(sector.getPersistentData(),"legacyTransverseTargets").get(id));
    }

    static boolean canConfirmOriginalRescue(SectorAPI sector, GATransverseJump mission, String id) {
        var original = target(sector,mission);
        return id.equals(NativeCareerMissions.savedIdentity(sector,mission)) && !bound(sector,id) && original != null
                && originalPatrols(mission,original,true) != null && !canBind(sector,mission);
    }

    static boolean confirmOriginalRescue(SectorAPI sector, GATransverseJump mission, String id) {
        if (!canConfirmOriginalRescue(sector,mission,id)) return false;
        var original = target(sector,mission);
        restoreMarker(mission,original);
        CareerBoard.table(sector.getPersistentData(),"legacyTransverseTargets").put(id,original.getId());
        return true;
    }

    static PlanetAPI savedObjective(GATransverseJump mission) { return CoopTransverseTarget.saved(mission); }

    static boolean canBind(SectorAPI sector, GATransverseJump mission) {
        var planet = target(sector,mission);
        return bindingPatrols(sector, mission, planet) != null;
    }

    private static Patrols bindingPatrols(SectorAPI sector, GATransverseJump mission, PlanetAPI planet) {
        boolean reviewed = legacyConfirmed(sector, mission, planet);
        var stock = originalPatrols(mission, planet, reviewed);
        if (stock != null || reviewed || planet == null) return stock;
        var remaining = originalPatrols(mission, planet, true);
        // An old cleanup list may be missing a receipt although every native patrol is still identifiable.
        return remaining != null && !remaining.present().isEmpty()
                && remaining.pending().size() + remaining.present().size() == planet.getStarSystem().getJumpPoints().size()
                ? remaining : null;
    }

    static boolean bind(SectorAPI sector, GATransverseJump mission, String id, String owner) {
        if (bound(sector, id) || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))
                || CoopKallichorePatrol.mirror(owner) == null) return false;
        var planet = target(sector, mission);
        var patrols = bindingPatrols(sector, mission, planet);
        if (patrols == null || planet.getMemoryWithoutUpdate() == null) return false;
        restoreMarker(mission, planet);
        routes(sector).put(id, new Route(owner, planet.getId(),
                patrols.present().size() + patrols.pending().size(), false, false).saved());
        int index = 0;
        for (var fleet : patrols.present()) {
            registerPatrol(sector, id, index++, owner, mission, fleet);
        }
        for (var trigger : patrols.pending()) {
            var range = stockRange(trigger, planet);
            if (range == null) range = new BaseHubMission.InHyperRangeOfEntityChecker(planet, 3f, false);
            trigger.setCondition(new RescuerRange(owner, range));
            trigger.getActions().add(new RegisterNativePatrol(id, index++, owner));
        }
        return true;
    }

    private static void restoreMarker(GATransverseJump mission, PlanetAPI planet) {
        var marker = mission.getData(Stage.GO_TO_OUTPOST).important.stream()
                .anyMatch(row -> row.entity == planet && PLANET.equals(row.flag));
        if (!marker) mission.makeImportant(planet, PLANET, Stage.GO_TO_OUTPOST);
        else if (!planet.getMemoryWithoutUpdate().getBoolean(PLANET)) planet.getMemoryWithoutUpdate().set(PLANET, true);
    }

    private static void registerPatrol(SectorAPI sector, String id, int index, String owner,
                                       HubMission mission, CampaignFleetAPI fleet) {
        String previous = spawned(sector).putIfAbsent(id + "." + index, fleet.getId());
        if (previous != null && !previous.equals(fleet.getId())) return;
        var memory = fleet.getMemoryWithoutUpdate();
        memory.set(OWNER, owner);
        memory.set(NATIVE_MISSION, mission);
    }

    private static final class RescuerRange implements BaseHubMission.ConditionChecker {
        private final String owner;
        private final BaseHubMission.InHyperRangeOfEntityChecker stock;

        RescuerRange(String owner, BaseHubMission.InHyperRangeOfEntityChecker stock) {
            this.owner = owner;
            this.stock = stock;
        }

        @Override public boolean conditionsMet() {
            var actor = CoopKallichorePatrol.mirror(owner);
            return actor != null && Misc.getDistanceLY(actor, stock.entity) < stock.rangeLY;
        }
    }

    private static final class RegisterNativePatrol implements MissionTrigger.TriggerAction {
        private final String id;
        private final int index;
        private final String owner;

        RegisterNativePatrol(String id, int index, String owner) {
            this.id = id;
            this.index = index;
            this.owner = owner;
        }

        @Override public void doAction(MissionTrigger.TriggerActionContext context) {
            var sector = Global.getSector();
            var fleet = context.fleet;
            if (sector == null || fleet == null || fleet.getId() == null
                    || !id.equals(NativeCareerMissions.savedIdentity(sector, context.mission))) return;
            var route = route(sector, id);
            var memory = fleet.getMemoryWithoutUpdate();
            if (route == null || !route.owner().equals(owner) || memory == null || !memory.getBoolean(MERC)
                    || CoopKallichorePatrol.mirror(owner) == null) return;
            registerPatrol(sector, id, index, owner, context.mission, fleet);
        }
    }

    private static Set<String> captured(SectorAPI sector, String id, Route route) {
        var registered = spawned(sector);
        var found = new HashSet<String>();
        for (int i = 0; i < route.patrols(); i++) {
            String fleet = registered.get(id + "." + i);
            if (fleet == null || !found.add(fleet)) return null;
        }
        return found;
    }

    static boolean canExtract(SectorAPI sector, GATransverseJump mission, String id, String owner) {
        var route = route(sector, id);
        var actor = CoopKallichorePatrol.mirror(owner);
        var planet = target(sector, mission);
        return route != null && route.owner().equals(owner) && !route.requested() && actor != null
                && actor.getBattle() == null && !actor.isDespawning()
                && mission.getCurrentStage() == Stage.GO_TO_OUTPOST && planet != null && planet.getId().equals(route.target())
                && planet.getMemoryWithoutUpdate() != null && planet.getMemoryWithoutUpdate().getBoolean(PLANET)
                && !sector.getMemoryWithoutUpdate().getBoolean(RETURN) && NativeCareerMissions.near(actor, planet)
                && captured(sector, id, route) != null && !CoopAcademyRuinsMission.adjacentThreat(actor);
    }

    static boolean extract(SectorAPI sector, GATransverseJump mission, String id, String owner, CareerEntitlements entitlements) {
        if (!canExtract(sector, mission, id, owner)) return false;
        var route = route(sector, id);
        routes(sector).put(id, new Route(owner, route.target(), route.patrols(), true, false).saved());
        advance(sector, mission, id, entitlements);
        var advanced = route(sector, id);
        return advanced != null && advanced.awarded();
    }

    static void advance(SectorAPI sector, GATransverseJump mission, String id, CareerEntitlements entitlements) {
        var route = route(sector, id);
        if (route == null || !route.requested()) return;
        if (route.awarded() && mission.getCurrentStage() != Stage.RETURN_TO_ACADEMY) return;
        var actor = CoopKallichorePatrol.mirror(route.owner());
        var planet = target(sector, mission);
        var fleets = captured(sector, id, route);
        if (actor == null || planet == null || !planet.getId().equals(route.target()) || fleets == null
                || actor.getBattle() != null || !route.awarded() && !NativeCareerMissions.near(actor, planet)) return;
        var candidates = new ArrayList<CampaignFleetAPI>();
        var seen = new HashSet<String>();
        for (var fleet : planet.getStarSystem().getFleets()) {
            if (!fleets.contains(fleet.getId())) continue;
            var flags = fleet.getMemoryWithoutUpdate();
            if (!seen.add(fleet.getId()) || flags == null || !flags.getBoolean(MERC) || flags.get(NATIVE_MISSION) != mission
                    || !route.owner().equals(flags.get(OWNER))) return;
            if (fleet.isAlive()) candidates.add(fleet);
        }
        if (route.awarded()) {
            candidates.forEach(fleet -> resumeIntercept(fleet, actor));
            return;
        }
        var memory = sector.getMemoryWithoutUpdate();
        if (mission.getCurrentStage() == Stage.GO_TO_OUTPOST) {
            memory.set(RETURN, true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (mission.getCurrentStage() != Stage.RETURN_TO_ACADEMY || !memory.getBoolean(RETURN)) return;
        candidates.forEach(fleet -> intercept(fleet, actor));
        entitlements.reserveAsset(id, AWARD, "银河学院的研究人员营救", "横轴跳跃",
                route.owner(), KIND, Abilities.TRANSVERSE_JUMP, "", 1, false);
        RoomStoryUnlocks.record(sector.getPersistentData(), Abilities.TRANSVERSE_JUMP);
        routes(sector).put(id, new Route(route.owner(), route.target(), route.patrols(), true, true).saved());
    }

    static boolean canDeliver(SectorAPI sector, GATransverseJump mission, String id, String owner, Predicate<String> docked) {
        var route = route(sector, id);
        var memory = sector.getMemoryWithoutUpdate();
        if (route == null || !route.awarded() || !owner.equals(route.owner()) || deliveryPending(sector, id)
                || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))
                || memory == null || memory.get(REFERENCE) != mission || !memory.getBoolean(RETURN)
                || mission.getCurrentStage() != Stage.RETURN_TO_ACADEMY || mission.isEnding() || mission.isEnded()) return false;
        var actor = CoopKallichorePatrol.mirror(owner);
        var station = sector.getEntityById(CoopKallichoreAction.ACADEMY);
        var market = station == null ? null : station.getMarket();
        var people = sector.getImportantPeople();
        var officer = people == null ? null : people.getPerson(People.SEBESTYEN);
        if (actor == null || actor.isDespawning() || actor.getBattle() != null || !NativeCareerMissions.near(actor, station)
                || market == null || market.getPrimaryEntity() != station || !CoopKallichoreAction.ACADEMY_MARKET.equals(market.getId())
                || !docked.test(market.getId()) || officer == null || officer != mission.getPerson()
                || !People.SEBESTYEN.equals(officer.getId()) || officer.getMarket() != market || officer.getFaction() == null
                || !Factions.INDEPENDENT.equals(officer.getFaction().getId())
                || officer.getMemoryWithoutUpdate() == null || !officer.getMemoryWithoutUpdate().getBoolean(RETURN)) return false;
        var directory = market.getCommDirectory();
        var contact = directory == null ? null : directory.getEntryForPerson(officer);
        return contact != null && !contact.isHidden() && mission.getData(Stage.RETURN_TO_ACADEMY).important.stream()
                .anyMatch(mark -> mark.person == officer && RETURN.equals(mark.flag))
                && mission.getCreditsReward() > 0 && mission.getCreditsReward() <= 100_000_000 && mission.getXPReward() == 0
                && mission.getRewardLimitPerson() == RepLevel.COOPERATIVE && mission.getRewardLimitFaction() == RepLevel.COOPERATIVE
                && mission.getRepRewardSuccessPerson() == RepRewards.HIGH && mission.getRepRewardSuccessFaction() == RepRewards.MEDIUM;
    }

    static boolean deliver(SectorAPI sector, GATransverseJump mission, String id, String owner, Predicate<String> docked,
                           CareerTransfers transfers) {
        if (!canDeliver(sector, mission, id, owner, docked)) return false;
        deliveries(sector).put(id, new Delivery(owner, mission.getCreditsReward()).saved());
        advanceDelivery(sector, mission, id, transfers);
        return mission.getCurrentStage() == Stage.COMPLETED;
    }

    static void advanceDelivery(SectorAPI sector, GATransverseJump mission, String id, CareerTransfers transfers) {
        String raw = deliveries(sector).get(id);
        if (raw == null || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))) return;
        var route = route(sector, id);
        var delivery = Delivery.parse(raw);
        var memory = sector.getMemoryWithoutUpdate();
        if (route == null || !route.awarded() || !delivery.owner().equals(route.owner()) || memory == null) return;
        if (mission.getCurrentStage() == Stage.RETURN_TO_ACADEMY && !mission.isEnding() && !mission.isEnded()
                && memory.get(REFERENCE) == mission && memory.getBoolean(RETURN)) {
            mission.setCreditReward(0);
            mission.setRepRewardPerson(0f);
            mission.setRepRewardFaction(0f);
            memory.set(COMPLETE, true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        var result = mission.getResult();
        if (mission.getCurrentStage() != Stage.COMPLETED || result == null || !result.success || result.reward != 0 || result.xp != 0
                || !(mission.isEnding() || mission.isEnded()) || !memory.getBoolean(BAIRD_FOLLOW_UP)) return;
        transfers.queue(new CareerTransfers.Effect(id + ".gaTJ.credits", delivery.owner(), "CREDITS", "", "", delivery.credits()));
        transfers.queue(new CareerTransfers.Effect(id + ".gaTJ.sebestyen", delivery.owner(), REPUTATION_EFFECT, People.SEBESTYEN, "", 1));
        transfers.queue(new CareerTransfers.Effect(id + ".gaTJ.faction", delivery.owner(), REPUTATION_EFFECT, Factions.INDEPENDENT, "", 1));
        deliveries(sector).remove(id, raw);
    }

    private static void intercept(CampaignFleetAPI fleet, CampaignFleetAPI actor) {
        var memory = fleet.getMemoryWithoutUpdate();
        if (memory.getBoolean(PURSUING)) return;
        if (fleet.getAI() == null) {
            fleet.setAI(Global.getFactory().createFleetAI(fleet));
            fleet.setLocation(fleet.getLocation().x, fleet.getLocation().y);
        }
        float expires = Math.max(memory.getExpire(MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE), INTERCEPT_DAYS);
        memory.set(MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE, true, expires);
        memory.set(MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE_ONE_BATTLE_ONLY, true, expires);
        memory.unset(MemFlags.MEMORY_KEY_MAKE_ALLOW_DISENGAGE);
        memory.set(MemFlags.MEMORY_KEY_MAKE_HOSTILE, true, INTERCEPT_DAYS);
        memory.set(FleetAIFlags.PLACE_TO_LOOK_FOR_TARGET, new Vector2f(actor.getLocation()), INTERCEPT_DAYS);
        if (fleet.getAI() instanceof ModularFleetAIAPI ai) ai.getTacticalModule().setTarget(actor);
        var assigned = fleet.getCurrentAssignment();
        if (assigned == null || assigned.getAssignment() != FleetAssignment.INTERCEPT || assigned.getTarget() != actor) {
            fleet.addAssignmentAtStart(FleetAssignment.INTERCEPT, actor, INTERCEPT_DAYS, null);
        }
        memory.set(PURSUING, true);
    }

    private static void resumeIntercept(CampaignFleetAPI fleet, CampaignFleetAPI actor) {
        var memory = fleet.getMemoryWithoutUpdate();
        if (!memory.getBoolean(PURSUING) || !memory.getBoolean(MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE)
                || !memory.getBoolean(MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE_ONE_BATTLE_ONLY) || fleet.getBattle() != null
                || fleet.isDespawning() || actor.getLocation() == null) return;
        var assignment = fleet.getCurrentAssignment();
        if (assignment == null || assignment.getAssignment() != FleetAssignment.INTERCEPT || assignment.getTarget() == actor) return;
        float remaining = assignment.getMaxDurationInDays() - assignment.getElapsedDays();
        if (!Float.isFinite(remaining) || remaining <= 0f) return;
        fleet.removeFirstAssignment();
        memory.set(FleetAIFlags.PLACE_TO_LOOK_FOR_TARGET, new Vector2f(actor.getLocation()), remaining);
        if (fleet.getAI() instanceof ModularFleetAIAPI ai && ai.getTacticalModule() != null) ai.getTacticalModule().setTarget(actor);
        fleet.addAssignmentAtStart(FleetAssignment.INTERCEPT, actor, remaining, null);
    }

    static boolean valid(String item, String payload, int quantity) {
        return Abilities.TRANSVERSE_JUMP.equals(item) && payload.isEmpty() && quantity == 1;
    }

    static String apply(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || fleet != sector.getPlayerFleet()) return "WAIT";
        String previous = receipts.get(effect.id());
        if (previous != null) return hash.equals(CoopJson.parseObject(previous).get("hash")) ? "APPLIED" : "REVIEW";
        var character = sector.getCharacterData();
        if (character == null || character.getAbilities() == null) return "WAIT";
        if (!character.getAbilities().contains(Abilities.TRANSVERSE_JUMP)) {
            var ui = sector.getUIData();
            if (ui == null || ui.getAbilitySlotsAPI() == null) return "WAIT";
            new AddAbility().execute(null, null, Misc.tokenize(Abilities.TRANSVERSE_JUMP), Map.of());
            if (!character.getAbilities().contains(Abilities.TRANSVERSE_JUMP)) return "WAIT";
        }
        receipts.put(effect.id(), CoopNexCommandLedger.json(Map.of("hash", hash, "state", "APPLIED")));
        return "APPLIED";
    }

    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params, Map<String, MemoryAPI> memoryMap) {
        if (!params.isEmpty()) {
            String option = params.get(0).getString(memoryMap);
            if (option == null || !NATIVE_CHOICES.contains(option)) return false;
        }
        var sector = Global.getSector();
        var memory = sector == null ? null : sector.getMemoryWithoutUpdate();
        if (memory == null || !(memory.get(REFERENCE) instanceof GATransverseJump mission)) return false;
        if (memory.getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)) return true;
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        var path = id == null ? null : route(sector, id);
        return path != null && !path.owner().equals(sector.getPersistentData().get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID));
    }
}
