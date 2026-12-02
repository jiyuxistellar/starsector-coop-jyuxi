package coop.net;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.career.CareerChannel;
import coop.fleet.CoopFleetMirrorRegistry;
import java.util.Set;

/** Connects mission custody to the NPC fleet registry belonging to this pump. */
record CoopDiktatRecipientFleets(CoopFleetMirrorRegistry fleets) implements CareerChannel.DiktatRecipient {
    @Override public CampaignFleetAPI tracked(String id) { return fleets.trackedNpcFleet(id); }
    @Override public CampaignFleetAPI retained(String id) { return fleets.diktatRecipient(id); }

    @Override public String battleMemberId(String id, CampaignFleetAPI target, FleetMemberAPI member) {
        return fleets.hostMemberId(id, target, member.getId());
    }

    @Override public boolean retain(String id, CampaignFleetAPI target) {
        return fleets.retainDiktatRecipient(id, target);
    }

    @Override public boolean rebind(String id, CampaignFleetAPI target, FleetMemberAPI alreadyAttached) {
        return fleets.rebindDiktatRecipient(id, target, alreadyAttached);
    }

    @Override public boolean member(String id, CampaignFleetAPI target, FleetMemberAPI member, String original) {
        return fleets.recordDiktatRecipientMember(id, target, member, original);
    }

    @Override public boolean finish(String id, CampaignFleetAPI target) {
        return fleets.finishDiktatRecipient(id, target);
    }

    @Override public boolean ownsSavedBattleRecipient(String id, CampaignFleetAPI target) {
        return fleets.ownsSavedDiktatBattleRecipient(id, target);
    }

    @Override public String savedBattleMemberId(String id, CampaignFleetAPI target, FleetMemberAPI member) {
        return fleets.savedDiktatBattleMemberId(id, target, member);
    }

    @Override public boolean reserveCombatPatrol(String id, CampaignFleetAPI target, String encounter,
                                                  String round, long revision) {
        return fleets.reserveCombatPatrol(id, target, encounter, round, revision);
    }

    @Override public boolean continueCombatPatrol(String id, CampaignFleetAPI target, String encounter,
                                                  String round, long revision, String priorRound) {
        return fleets.reserveCombatPatrol(id, target, encounter, round, revision, priorRound);
    }

    @Override public void releaseCombatPatrol(String round) { fleets.releaseCombatPatrol(round); }

    @Override public boolean recordBattleSurvivors(String id, CampaignFleetAPI target, Set<String> survivors) {
        return fleets.recordDiktatBattleSurvivors(id, target, survivors);
    }
}
