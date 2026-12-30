package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.ai.FleetAIFlags;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAKallichore;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers.OrderFleetInterceptPlayerAction;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers.PickLocationAtClosestToEntityJumpPointAction;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers.PickLocationTowardsEntityAction;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers.SpawnFleetAtPickedLocationAction;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionFleetAutoDespawn;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger.TriggerAction;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger.TriggerActionContext;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopStoryChainGate;
import coop.combat.CoopBattleBridge;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopConnectionRole;
import coop.net.CoopNetStartupConfig;
import org.lwjgl.util.vector.Vector2f;

import java.util.HashSet;
import java.util.Set;

/** Keeps the two stock return-stage fleet triggers, binding only their player-dependent operations. */
public final class CoopKallichorePatrol {
    static final String OWNER = "$coopKallichorePatrolOwner";
    private static final float INTERCEPT_DAYS = 1000f;

    private CoopKallichorePatrol() { }

    record Plan(MissionTrigger localPatrol, MissionTrigger pursuit, SectorEntityToken academyAnchor,
                int localPick, int pursuitPick, int pursuitOrder) {
        void bind(String player) {
            if (pursuit.getCondition() instanceof GuestRange) return;
            var local = localPatrol.getActions();
            var intercept = pursuit.getActions();
            local.set(localPick, new GuestPosition(player, null, 30f, 5000f, local.get(localPick)));
            intercept.set(pursuitPick, new GuestPosition(player, academyAnchor, 90f,
                    BaseHubMission.getUnits(0.5f), intercept.get(pursuitPick)));
            intercept.set(pursuitOrder, new GuestIntercept(player, intercept.get(pursuitOrder)));
            localPatrol.setCondition(new GuestPresence(player));
            pursuit.setCondition(new GuestRange(player, (BaseHubMission.InHyperRangeOfEntityChecker) pursuit.getCondition()));
        }
    }

    static Plan plan(SectorAPI sector, GAKallichore mission, String player) {
        var economy = sector.getEconomy();
        var port = economy == null ? null : economy.getMarket("port_tse");
        var academy = sector.getEntityById("station_galatia_academy");
        var system = academy == null ? null : academy.getStarSystem();
        var anchor = system == null ? null : system.getHyperspaceAnchor();
        if (port == null || port.getPrimaryEntity() == null || anchor == null) return null;
        MissionTrigger local = null;
        MissionTrigger pursuit = null;
        for (var trigger : mission.getTriggers()) {
            if (!trigger.getStages().equals(Set.of(GAKallichore.Stage.RETURN_TO_ACADEMY))
                    || uniqueAction(trigger, SpawnFleetAtPickedLocationAction.class) < 0) continue;
            var condition = trigger.getCondition();
            if (condition == null) continue;
            if ((condition.getClass() == BaseHubMission.AlwaysTrueChecker.class
                    || condition instanceof GuestPresence presence && presence.player.equals(player))
                    && uniqueAction(trigger, PickLocationAtClosestToEntityJumpPointAction.class) >= 0) {
                if (local != null) return null;
                local = trigger;
            } else {
                if (condition instanceof GuestRange bound) {
                    if (!bound.player.equals(player)) return null;
                    condition = bound.original;
                }
                if (condition.getClass() != BaseHubMission.InHyperRangeOfEntityChecker.class) continue;
                var range = (BaseHubMission.InHyperRangeOfEntityChecker) condition;
                if (range.entity != port.getPrimaryEntity() || !range.requirePlayerInHyperspace || range.rangeLY != 1f) continue;
                if (pursuit != null) return null;
                pursuit = trigger;
            }
        }
        if (local == null || pursuit == null) return null;
        boolean bound = pursuit.getCondition() instanceof GuestRange;
        int localPick = uniqueAction(local, bound ? GuestPosition.class : PickLocationTowardsEntityAction.class);
        int pursuitPick = uniqueAction(pursuit, bound ? GuestPosition.class : PickLocationTowardsEntityAction.class);
        int pursuitOrder = uniqueAction(pursuit, bound ? GuestIntercept.class : OrderFleetInterceptPlayerAction.class);
        return localPick < 0 || pursuitPick < 0 || pursuitOrder < 0 ? null
                : new Plan(local, pursuit, anchor, localPick, pursuitPick, pursuitOrder);
    }

    static int uniqueAction(MissionTrigger trigger, Class<? extends TriggerAction> type) {
        int matched = -1;
        var actions = trigger.getActions();
        for (int i = 0; i < actions.size(); i++) {
            if (actions.get(i).getClass() != type) continue;
            if (matched >= 0) return -1;
            matched = i;
        }
        return matched;
    }

    /** Keeps actor-bound native mission fleets on their own carrier or archive runner. */
    public static boolean canFollow(CampaignFleetAPI patrol, CampaignFleetAPI actor) {
        var memory = patrol == null ? null : patrol.getMemoryWithoutUpdate();
        if (memory == null) return true;
        Object target = memory.get(OWNER);
        if (target == null) target = memory.get(CoopAcademyVipAmbush.OWNER);
        if (target == null) target = memory.get(CoopAcademyProbePather.OWNER);
        if (target == null) target = memory.get(NativeTransverseJump.OWNER);
        if (target == null) target = memory.get(NativeZigguratPostPatrol.OWNER);
        if (target == null) target = memory.get(HamatsuReturn.PURSUIT_OWNER);
        if (target == null) target = memory.get(CoopMissionPursuit.OWNER);
        if (target == null) target = memory.get(CoopDistressDecoys.OWNER);
        if (!(target instanceof String owner)) return true;
        return actor != null && NexMissionTravel.returnActor(Global.getSector(),owner) == actor;
    }

    // Older saves can identify the carrier from the pending native trigger or its native important fleet.
    static String boundRunner(GAKallichore mission) {
        var runners = new HashSet<String>();
        for (var trigger : mission.getTriggers()) {
            if (trigger.getStages().equals(Set.of(GAKallichore.Stage.RETURN_TO_ACADEMY))
                    && trigger.getCondition() instanceof GuestRange range) runners.add(range.player);
        }
        for (var marker : mission.getData(GAKallichore.Stage.RETURN_TO_ACADEMY).important) {
            if (!(marker.entity instanceof CampaignFleetAPI patrol)) continue;
            var memory = patrol.getMemoryWithoutUpdate();
            if (memory != null && memory.getBoolean("$gaKA_patrol") && memory.get(OWNER) instanceof String runner) {
                runners.add(runner);
            }
        }
        return runners.size() == 1 ? runners.iterator().next() : null;
    }

    static boolean encounterHeld(GAKallichore mission) {
        var bridge = CoopBattleBridge.active();
        for (var marker : mission.getData(GAKallichore.Stage.RETURN_TO_ACADEMY).important) {
            if (marker.entity instanceof CampaignFleetAPI fleet && isPursuit(fleet)
                    && (fleet.getBattle() != null || bridge != null && bridge.holdsEncounterTarget(fleet))) return true;
        }
        return false;
    }

    public static CampaignFleetAPI originalPursuit(SectorAPI sector, String id) {
        var global = sector == null ? null : sector.getMemoryWithoutUpdate();
        if (global == null || !(global.get("$gaKA_ref") instanceof GAKallichore mission)
                || mission.getCurrentStage() != GAKallichore.Stage.RETURN_TO_ACADEMY) return null;
        if (id == null || id.isBlank()) return null;
        CampaignFleetAPI original = null;
        for (var marker : mission.getData(GAKallichore.Stage.RETURN_TO_ACADEMY).important) {
            if (!(marker.entity instanceof CampaignFleetAPI fleet) || !id.equals(fleet.getId())) continue;
            if (!isPursuit(fleet) || original != null && original != fleet) return null;
            original = fleet;
        }
        if (original == null) return null;
        for (var trigger : mission.getTriggers()) {
            if (trigger.getCondition() instanceof GuestRange range && !belongsTo(original, range.player)) return null;
        }
        return original;
    }

    /** Link the exact mission reference to the original native patrol, never an actor-supplied id. */
    public static String delegatedIdentity(SectorAPI sector,String target,String actor,boolean arm) {
        var fleet=originalPursuit(sector,target);
        if (fleet==null || !belongsTo(fleet,actor) || !fleet.isAlive() || fleet.isDespawning()
                || fleet.getBattle()!=null || !(sector.getPersistentData().get(NativeCareerMissions.REFERENCES)
                instanceof java.util.Map<?,?> refs)) return "";
        var mission=sector.getMemoryWithoutUpdate().get("$gaKA_ref");
        String key=null;
        for (var e:refs.entrySet()) if (e.getValue()==mission) {
            if (key!=null || !(e.getKey() instanceof String k) || k.isBlank()) return "";
            key=k;
        }
        if (key==null) return "";
        var mem=fleet.getMemoryWithoutUpdate();
        String tag="$coopOriginalArchivePatrol";
        if (arm && mem.get(tag)==null) mem.set(tag,java.util.UUID.randomUUID().toString());
        if (!(mem.get(tag) instanceof String token) || token.isBlank()) return "";
        return coop.handshake.CoopChecksum.sha256Text(coop.compat.CoopNexCommandLedger.json(
                java.util.List.of("ARCHIVE",key,actor,target,token)));
    }

    public static boolean belongsTo(CampaignFleetAPI pursuit, String player) {
        return player.equals(pursuit.getMemoryWithoutUpdate().get(OWNER));
    }

    static void follow(GAKallichore mission, String player) {
        for (var trigger : mission.getTriggers()) {
            if (!trigger.getStages().equals(Set.of(GAKallichore.Stage.RETURN_TO_ACADEMY))) continue;
            var condition = trigger.getCondition();
            if (condition instanceof GuestRange previous && !previous.follows(player)) {
                var actions = trigger.getActions();
                int position = uniqueAction(trigger, GuestPosition.class);
                int order = uniqueAction(trigger, GuestIntercept.class);
                if (position < 0 || order < 0) continue;
                var original = ((GuestIntercept) actions.get(order)).original(OWNER);
                if (original == null) continue;
                actions.set(position, ((GuestPosition) actions.get(position)).forPlayer(player));
                actions.set(order, new GuestIntercept(player, original));
                trigger.setCondition(new GuestRange(player, previous.original()));
            } else if (condition instanceof GuestPresence previous && !player.equals(previous.player)) {
                int position = uniqueAction(trigger, GuestPosition.class);
                if (position < 0) continue;
                var actions = trigger.getActions();
                actions.set(position, ((GuestPosition) actions.get(position)).forPlayer(player));
                trigger.setCondition(new GuestPresence(player));
            }
        }
        var actor = mirror(player);
        if (actor == null || !actor.isAlive() || actor.getLocation() == null || encounterHeld(mission)) return;
        for (var marker : mission.getData(GAKallichore.Stage.RETURN_TO_ACADEMY).important) {
            if (marker.entity instanceof CampaignFleetAPI fleet && isPursuit(fleet)) retarget(fleet, actor, player);
        }
    }

    private static boolean isPursuit(CampaignFleetAPI fleet) {
        var memory = fleet.getMemoryWithoutUpdate();
        return memory != null && memory.getBoolean("$gaKA_patrol") && memory.get(OWNER) instanceof String;
    }

    private static void retarget(CampaignFleetAPI patrol, CampaignFleetAPI actor, String player) {
        if (!patrol.isAlive() || patrol.isDespawning() || Misc.isFleetReturningToDespawn(patrol)) return;
        var order = patrol.getCurrentAssignment();
        if (order == null || order.getAssignment() != FleetAssignment.INTERCEPT || order.getOnCompletion() != null) return;
        var memory = patrol.getMemoryWithoutUpdate();
        if (order.getTarget() != actor) {
            float remaining = order.getMaxDurationInDays() - order.getElapsedDays();
            if (!Float.isFinite(remaining) || remaining <= 0f) return;
            patrol.removeFirstAssignment();
            patrol.addAssignmentAtStart(FleetAssignment.INTERCEPT, actor, remaining, null);
            memory.set(FleetAIFlags.PLACE_TO_LOOK_FOR_TARGET, new Vector2f(actor.getLocation()), remaining);
            if (patrol.getAI() instanceof ModularFleetAIAPI ai && ai.getTacticalModule() != null) ai.getTacticalModule().setTarget(actor);
        }
        if (!player.equals(memory.get(OWNER))) memory.set(OWNER, player);
    }

    static CampaignFleetAPI mirror(String player) {
        var sector = Global.getSector();
        var memory = sector == null ? null : sector.getMemoryWithoutUpdate();
        if (memory == null || memory.getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)) return null;
        return CoopGuestMirrorHandle.current(player);
    }

    static boolean standalone() {
        var sector = Global.getSector();
        var memory = sector == null ? null : sector.getMemoryWithoutUpdate();
        return memory != null && !memory.getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)
                && CoopNetStartupConfig.fromSystemProperties().role() == CoopConnectionRole.NONE;
    }

    private static final class GuestPresence implements BaseHubMission.ConditionChecker {
        private final String player;

        GuestPresence(String player) { this.player = player; }

        @Override public boolean conditionsMet() { return mirror(player) != null || standalone(); }
    }

    static final class GuestRange implements BaseHubMission.ConditionChecker {
        private final String player;
        private final BaseHubMission.InHyperRangeOfEntityChecker original;

        GuestRange(String player, BaseHubMission.InHyperRangeOfEntityChecker original) {
            this.player = player;
            this.original = original;
        }

        BaseHubMission.InHyperRangeOfEntityChecker original() { return original; }

        boolean follows(String actor) { return player.equals(actor); }

        @Override public boolean conditionsMet() {
            var actor = mirror(player);
            if (actor == null) return standalone() && original.conditionsMet();
            return (!original.requirePlayerInHyperspace || actor.isInHyperspace())
                    && Misc.getDistanceLY(actor, original.entity) < original.rangeLY;
        }
    }

    private static final class GuestPosition implements TriggerAction {
        private final String player;
        private final SectorEntityToken anchor;
        private final float arc;
        private final float distance;
        private final TriggerAction original;

        GuestPosition(String player, SectorEntityToken anchor, float arc, float distance, TriggerAction original) {
            this.player = player;
            this.anchor = anchor;
            this.arc = arc;
            this.distance = distance;
            this.original = original;
        }

        GuestPosition forPlayer(String player) { return new GuestPosition(player, anchor, arc, distance, original); }

        @Override public void doAction(TriggerActionContext context) {
            var actor = mirror(player);
            if (actor == null) {
                if (standalone()) original.doAction(context);
                else throw new IllegalStateException("Kallichore archive actor disappeared before the native fleet spawn");
                return;
            }
            var destination = anchor;
            if (destination == null) destination = context.entity;
            if (destination == null) destination = context.jumpPoint;
            if (destination == null) throw new IllegalStateException("Kallichore patrol has no stock destination");
            var random = ((BaseHubMission) context.mission).getGenRandom();
            float direction = actor.getContainingLocation() == destination.getContainingLocation()
                    ? Misc.getAngleInDegrees(actor.getLocation(), destination.getLocation()) : random.nextFloat() * 360f;
            context.coordinates = HubMissionWithTriggers.pickLocationWithinArc(random, actor, direction, arc,
                    HubMissionWithTriggers.DEFAULT_MIN_DIST_FROM_PLAYER, distance, distance);
            context.containingLocation = destination.getContainingLocation();
        }
    }

    static final class GuestIntercept implements TriggerAction {
        private final String player;
        private final TriggerAction original;
        private final String ownerFlag;

        GuestIntercept(String player, TriggerAction original) {
            this(player, original, OWNER);
        }

        GuestIntercept(String player, TriggerAction original, String ownerFlag) {
            this.player = player;
            this.original = original;
            this.ownerFlag = ownerFlag;
        }

        TriggerAction original(String expectedFlag) { return expectedFlag.equals(ownerFlag) ? original : null; }

        @Override public void doAction(TriggerActionContext context) {
            String flag = ownerFlag == null ? OWNER : ownerFlag;
            boolean archive = OWNER.equals(flag) && context.mission instanceof GAKallichore;
            boolean postRecovery = NativeZigguratPostPatrol.OWNER.equals(flag);
            if (archive && ((GAKallichore) context.mission).getTriggers().stream().noneMatch(trigger ->
                    trigger.getCondition() instanceof GuestRange range && range.player.equals(player)
                            && trigger.getActions().contains(this))) return;
            if (postRecovery && (!(context.mission instanceof NativeZigguratPostPatrol mission)
                    || !mission.acceptsOrder(this, player))) return;
            var actor = mirror(player);
            if (actor == null) {
                if (standalone()) original.doAction(context);
                else throw new IllegalStateException("Mission actor disappeared before the native intercept");
                return;
            }
            var patrol = context.fleet;
            var memory = patrol.getMemoryWithoutUpdate();
            if ((archive || postRecovery) && memory.get(flag) != null && !player.equals(memory.get(flag))) return;
            if (patrol.getAI() == null) {
                patrol.setAI(Global.getFactory().createFleetAI(patrol));
                var location = patrol.getLocation();
                patrol.setLocation(location.x, location.y);
            }
            var current = archive || postRecovery ? patrol.getCurrentAssignment() : null;
            boolean assigned = player.equals(memory.get(flag)) && current != null
                    && current.getAssignment() == FleetAssignment.INTERCEPT && current.getTarget() == actor;
            memory.set(flag, player);
            memory.set(FleetAIFlags.PLACE_TO_LOOK_FOR_TARGET, new Vector2f(actor.getLocation()), INTERCEPT_DAYS);
            if (patrol.getAI() instanceof ModularFleetAIAPI ai) ai.getTacticalModule().setTarget(actor);
            if (!assigned) patrol.addAssignmentAtStart(FleetAssignment.INTERCEPT, actor, INTERCEPT_DAYS, null);
            if (!patrol.hasScriptOfClass(MissionFleetAutoDespawn.class)) {
                patrol.addScript(new MissionFleetAutoDespawn(context.mission, patrol));
            }
        }
    }
}
