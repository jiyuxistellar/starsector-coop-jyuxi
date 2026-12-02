package coop.career;

import com.fs.starfarer.api.campaign.SectorEntityToken;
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
import java.util.Set;

/** Retargets either native VIP interception before its existing fleet trigger can run. */
final class CoopAcademyVipAmbush {
    static final String OWNER = "$coopAcademyVipAmbushOwner";

    private CoopAcademyVipAmbush() { }

    static boolean bind(GADeliverVIP mission, String player) {
        if (mission.getClass() != GADeliverVIP.class) return false;
        var destination = CoopAcademyVipDelivery.destination(mission);
        var target = destination == null ? null : destination.getPrimaryEntity();
        var system = destination == null ? null : destination.getStarSystem();
        var anchor = system == null ? null : system.getHyperspaceAnchor();
        if (anchor == null || target == null) return false;
        MissionTrigger ambush = null;
        int pick = -1;
        int order = -1;
        for (var trigger : mission.getTriggers()) {
            if (!trigger.getStages().equals(Set.of(GADeliverVIP.Stage.DELIVER_VIP))
                    || !(trigger.getCondition() instanceof BaseHubMission.InHyperRangeOfEntityChecker range)
                    || range.getClass() != BaseHubMission.InHyperRangeOfEntityChecker.class
                    || range.entity != target || range.rangeLY != 3f) continue;
            int location = CoopKallichorePatrol.uniqueAction(trigger, PickLocationTowardsPlayerAction.class);
            int intercept = CoopKallichorePatrol.uniqueAction(trigger, OrderFleetInterceptPlayerAction.class);
            if (location < 0 || intercept < 0
                    || CoopKallichorePatrol.uniqueAction(trigger, SpawnFleetAtPickedLocationAction.class) < 0) return false;
            if (ambush != null) return false;
            ambush = trigger;
            pick = location;
            order = intercept;
        }
        if (ambush == null) return false;
        var actions = ambush.getActions();
        actions.set(pick, new GuestPosition(player, anchor, actions.get(pick)));
        actions.set(order, new CoopKallichorePatrol.GuestIntercept(player, actions.get(order), OWNER));
        ambush.setCondition(new CoopKallichorePatrol.GuestRange(player,
                (BaseHubMission.InHyperRangeOfEntityChecker) ambush.getCondition()));
        return true;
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
