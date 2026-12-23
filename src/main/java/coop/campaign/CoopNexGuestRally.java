package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.util.Misc;
import coop.career.PersonalCommissions;
import coop.fleet.CoopGuestMirrorHandle;
import exerelin.campaign.abilities.FollowMeAbility;
import exerelin.campaign.AllianceManager;
import exerelin.utilities.NexUtilsFleet;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** Nex D grants Follow Me to every campaign character. Resolve allegiance and destination from this guest. */
public final class CoopNexGuestRally extends FollowMeAbility {
    public static void apply(CampaignFleetAPI actor, String player) {
        var sector = Global.getSector();
        if (actor == null || actor.getContainingLocation() == null || actor.getBattle() != null || !actor.isAlive()
                || sector == null || CoopGuestMirrorHandle.current(player) != actor) return;
        String allegiance = PersonalCommissions.forPlayer(sector, player);
        if (allegiance.isEmpty()) allegiance = Factions.PLAYER;
        Set<CampaignFleetAPI> players = Collections.newSetFromMap(new IdentityHashMap<>());
        players.add(sector.getPlayerFleet());
        players.add(actor);
        players.addAll(CoopGuestMirrorHandle.allCurrent().values());
        var nativeRules = new CoopNexGuestRally();
        for (var target : actor.getContainingLocation().getFleets()) {
            if (players.contains(target) || !target.isAlive() || target.getBattle() != null || target.isStationMode()
                    || target.getAI() == null || target.getFaction() == null || !target.knowsWhoPlayerIs()
                    || Misc.getDistance(actor, target) > FOLLOW_FETCH_RANGE
                    || !FOLLOW_VALID_FLEET_TYPES.contains(NexUtilsFleet.getFleetType(target))) continue;
            String faction = target.getFaction().getId();
            if (!allegiance.equals(faction) && !Factions.PLAYER.equals(faction) && !AllianceManager.areFactionsAllied(allegiance, faction)) continue;
            var memory = target.getMemoryWithoutUpdate();
            if (memory.contains(MemFlags.FLEET_BUSY) && !nativeRules.isBusyForAllowedReason(target)) continue;
            var ai = target.getAI();
            var assignment = ai.getCurrentAssignment();
            if (assignment != null && assignment.getAssignment() == FLEET_ASSIGNMENT) {
                var currentLeader = assignment.getTarget();
                if (players.contains(currentLeader) && currentLeader != actor) continue;
                ai.removeFirstAssignmentIfItIs(FLEET_ASSIGNMENT);
            }
            ai.addAssignmentAtStart(FLEET_ASSIGNMENT, actor, FOLLOW_DURATION_PASSIVE, null);
            Misc.setFlagWithReason(memory, MemFlags.FLEET_BUSY, BUSY_REASON, true, FOLLOW_DURATION_PASSIVE);
            Misc.setFlagWithReason(memory, MemFlags.FLEET_IGNORES_OTHER_FLEETS, BUSY_REASON, true, FOLLOW_DURATION_PASSIVE);
            sector.addPing(target, "follow_me_receive");
        }
    }
}
