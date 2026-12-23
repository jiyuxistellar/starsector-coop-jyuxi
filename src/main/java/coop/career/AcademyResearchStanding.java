package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GACelestialObject;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAOutpost;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import coop.net.CoopJson;

import java.util.List;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;

/** Keeps the original Academy reputation terms with the registered executor across saves. */
final class AcademyResearchStanding {
    private AcademyResearchStanding() { }

    private record Terms(String player, String nativeTerms, float personReward, float factionReward,
                         float personPenalty, float factionPenalty) {
        static Terms read(String wire) {
            var row = (List<?>) CoopJson.parse(wire);
            return new Terms((String) row.get(0), (String) row.get(1), Float.parseFloat((String) row.get(2)),
                    Float.parseFloat((String) row.get(3)), Float.parseFloat((String) row.get(4)),
                    Float.parseFloat((String) row.get(5)));
        }

        String wire() {
            return json(List.of(player, nativeTerms, Float.toHexString(personReward), Float.toHexString(factionReward),
                    Float.toHexString(personPenalty), Float.toHexString(factionPenalty)));
        }

        Terms forPlayer(String actor) {
            return new Terms(actor, nativeTerms, personReward, factionReward, personPenalty, factionPenalty);
        }
    }

    private static Map<String, String> orders(SectorAPI sector, BaseHubMission mission) {
        return CareerBoard.table(sector.getPersistentData(), mission instanceof GACelestialObject
                ? "celestialStanding" : "outpostStanding");
    }

    static boolean registered(SectorAPI sector, BaseHubMission mission, String id, String player) {
        String saved = orders(sector, mission).get(id);
        return saved != null && player.equals(Terms.read(saved).player());
    }

    static boolean handles(Object intel) {
        return intel != null && (intel.getClass() == GACelestialObject.class || intel.getClass() == GAOutpost.class);
    }

    static void reconcile(SectorAPI sector, String id, BaseHubMission mission, String host, String owner) {
        var orders = orders(sector, mission);
        String saved = orders.get(id);
        Terms terms = saved == null ? null : Terms.read(saved);
        if (active(mission) && !mission.isEnding() && !mission.isEnded()) {
            if (owner == null || host.equals(owner)) {
                if (terms == null) return;
                mission.setRepRewardPerson(terms.personReward());
                mission.setRepRewardFaction(terms.factionReward());
                mission.setRepPenaltyPerson(terms.personPenalty());
                mission.setRepPenaltyFaction(terms.factionPenalty());
                orders.remove(id);
                return;
            }
            if (terms == null) {
                String original = CoopGuestMilitaryBountyStanding.nativeTerms(mission);
                if (original == null) return;
                terms = new Terms(owner, original, mission.getRepRewardSuccessPerson(), mission.getRepRewardSuccessFaction(),
                        mission.getRepPenaltyFailurePerson(), mission.getRepPenaltyFailureFaction());
                orders.put(id, terms.wire());
            } else if (!owner.equals(terms.player())) {
                orders.put(id, terms.forPlayer(owner).wire());
            }
            mission.setRepRewardPerson(0f);
            mission.setRepRewardFaction(0f);
            mission.setRepPenaltyPerson(0f);
            mission.setRepPenaltyFaction(0f);
            return;
        }
        finish(sector, id, mission);
    }

    private static boolean active(BaseHubMission mission) {
        var stage = mission.getCurrentStage();
        return stage == GACelestialObject.Stage.GO_TO_OBJECT || stage == GAOutpost.Stage.GO_TO_OUTPOST
                || stage == GAOutpost.Stage.RETURN_TO_ACADEMY;
    }

    static void finish(SectorAPI sector, String id, BaseHubMission mission) {
        var orders = orders(sector, mission);
        var result = mission.getResult();
        String saved = orders.get(id);
        if (saved == null || result == null || !mission.isEnding() && !mission.isEnded()) return;
        boolean celestial = mission instanceof GACelestialObject;
        var expected = celestial ? (result.success ? GACelestialObject.Stage.COMPLETED : GACelestialObject.Stage.FAILED)
                : (result.success ? GAOutpost.Stage.COMPLETED : GAOutpost.Stage.FAILED);
        if (mission.getCurrentStage() == expected && result.repPerson == null && result.repFaction == null) {
            Terms terms = Terms.read(saved);
            String operation = (celestial ? "celestial-standing|" : "outpost-standing|") + id;
            CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(), CareerBoard.hash(operation),
                    terms.player(), terms.nativeTerms(), result.success);
        }
        orders.remove(id);
    }
}
