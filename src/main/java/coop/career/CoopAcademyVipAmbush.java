package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.ai.FleetAIFlags;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers.OrderFleetInterceptPlayerAction;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers.PickLocationTowardsPlayerAction;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers.SpawnFleetAtPickedLocationAction;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger.TriggerAction;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger.TriggerActionContext;
import com.fs.starfarer.api.util.Misc;
import org.lwjgl.util.vector.Vector2f;
import java.util.Set;

/** Retargets either native VIP interception before its existing fleet trigger can run. */
final class CoopAcademyVipAmbush {
    static final String OWNER = "$coopAcademyVipAmbushOwner";

    private CoopAcademyVipAmbush() { }

    static void prepare(GADeliverVIP mission, String player) {
        if (mission.getClass() == GADeliverVIP.class) bindTrigger(mission, player, false);
    }

    static void follow(GADeliverVIP mission, String player, String host, CampaignFleetAPI actor) {
        if (mission.getClass() != GADeliverVIP.class || mission.getCurrentStage() != GADeliverVIP.Stage.DELIVER_VIP) return;
        bindTrigger(mission, player, player.equals(host));
        if (actor != null && actor.isAlive()) {
            for (var marker : mission.getData(GADeliverVIP.Stage.DELIVER_VIP).important) {
                if (marker.entity instanceof CampaignFleetAPI patrol) retarget(patrol, player, actor);
            }
        }
    }

    private static void bindTrigger(GADeliverVIP mission, String player, boolean nativePlayer) {
        var destination = CoopAcademyVipDelivery.destination(mission);
        var target = destination == null ? null : destination.getPrimaryEntity();
        var system = destination == null ? null : destination.getStarSystem();
        var anchor = system == null ? null : system.getHyperspaceAnchor();
        if (anchor == null || target == null) return;
        MissionTrigger ambush = null;
        BaseHubMission.InHyperRangeOfEntityChecker original = null;
        int pick = -1;
        int order = -1;
        for (var trigger : mission.getTriggers()) {
            if (!trigger.getStages().equals(Set.of(GADeliverVIP.Stage.DELIVER_VIP))) continue;
            var condition = trigger.getCondition();
            var wrapped = condition instanceof CoopKallichorePatrol.GuestRange guest ? guest : null;
            var candidate = wrapped == null ? condition : wrapped.original();
            if (!(candidate instanceof BaseHubMission.InHyperRangeOfEntityChecker range)
                    || range.getClass() != BaseHubMission.InHyperRangeOfEntityChecker.class
                    || range.entity != target || range.rangeLY != 3f) continue;
            if ((wrapped == null && nativePlayer) || (wrapped != null && wrapped.follows(player))) return;
            int location = CoopKallichorePatrol.uniqueAction(trigger,
                    wrapped == null ? PickLocationTowardsPlayerAction.class : GuestPosition.class);
            int intercept = CoopKallichorePatrol.uniqueAction(trigger,
                    wrapped == null ? OrderFleetInterceptPlayerAction.class : CoopKallichorePatrol.GuestIntercept.class);
            if (location < 0 || intercept < 0
                    || CoopKallichorePatrol.uniqueAction(trigger, SpawnFleetAtPickedLocationAction.class) < 0) return;
            if (ambush != null) return;
            ambush = trigger;
            original = range;
            pick = location;
            order = intercept;
        }
        if (ambush == null) return;
        var actions = ambush.getActions();
        var nativePick = actions.get(pick) instanceof GuestPosition wrapped ? wrapped.original : actions.get(pick);
        var nativeOrder = actions.get(order) instanceof CoopKallichorePatrol.GuestIntercept wrapped
                ? wrapped.original(OWNER) : actions.get(order);
        if (nativeOrder == null) return;
        actions.set(pick, nativePlayer ? nativePick : new GuestPosition(player, anchor, nativePick));
        actions.set(order, nativePlayer ? nativeOrder : new CoopKallichorePatrol.GuestIntercept(player, nativeOrder, OWNER));
        ambush.setCondition(nativePlayer ? original : new CoopKallichorePatrol.GuestRange(player, original));
    }

    private static void retarget(CampaignFleetAPI patrol, String player, CampaignFleetAPI actor) {
        if (!patrol.isAlive() || patrol.isDespawning() || patrol.getBattle() != null) return;
        var memory = patrol.getMemoryWithoutUpdate();
        var order = patrol.getCurrentAssignment();
        if (memory == null || !(memory.getBoolean("$gaVIP_pirate") || memory.getBoolean("$gaVIP_merc"))
                || !(memory.get(OWNER) instanceof String) || memory.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN)
                || order == null || order.getAssignment() != FleetAssignment.INTERCEPT) return;
        if (order.getTarget() == actor) {
            if (!player.equals(memory.get(OWNER))) memory.set(OWNER, player);
            return;
        }
        float remaining = order.getMaxDurationInDays() - order.getElapsedDays();
        if (!Float.isFinite(remaining) || remaining <= 0f || actor.getLocation() == null || order.getOnCompletion() != null) return;
        patrol.removeFirstAssignment();
        patrol.addAssignmentAtStart(FleetAssignment.INTERCEPT, actor, remaining, null);
        memory.set(OWNER, player);
        memory.set(FleetAIFlags.PLACE_TO_LOOK_FOR_TARGET, new Vector2f(actor.getLocation()), remaining);
        if (patrol.getAI() instanceof ModularFleetAIAPI ai) ai.getTacticalModule().setTarget(actor);
    }

    private static final class GuestPosition implements TriggerAction {
        private final String player;
        private final SectorEntityToken anchor;
        private final TriggerAction original;

        GuestPosition(String player, SectorEntityToken anchor, TriggerAction original) {
            this.player = player;
            this.anchor = anchor;
            this.original = original;
        }

        @Override public void doAction(TriggerActionContext context) {
            var actor = CoopKallichorePatrol.mirror(player);
            if (actor == null) {
                if (CoopKallichorePatrol.standalone()) original.doAction(context);
                else throw new IllegalStateException("VIP carrier disappeared before the native fleet spawn");
                return;
            }
            var random = ((BaseHubMission) context.mission).getGenRandom();
            float direction = actor.getContainingLocation() == anchor.getContainingLocation()
                    ? Misc.getAngleInDegrees(actor.getLocation(), anchor.getLocation()) + 180f : random.nextFloat() * 360f;
            float distance = BaseHubMission.getUnits(1.5f);
            context.coordinates = HubMissionWithTriggers.pickLocationWithinArc(random, anchor, direction, 90f,
                    HubMissionWithTriggers.DEFAULT_MIN_DIST_FROM_PLAYER, distance, distance);
            context.containingLocation = anchor.getContainingLocation();
        }
    }
}
