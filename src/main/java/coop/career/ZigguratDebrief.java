package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepRewards;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat;
import coop.net.CoopJson;

import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;

import static com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat.Stage;
import static coop.compat.CoopNexCommandLedger.json;

/** Delivers the original Academy report and its personal rewards to the guest investigator. */
record ZigguratDebrief(SectorAPI sector, CareerTransfers transfers, BiPredicate<String, String> docked) {
    static final String REPORT = "ZIGGURAT_REPORT";
    static final String LABEL = "向拜尔德交付黑站扫描并领取酬劳";
    private static final String COMPLETE = "$gaPZ_completed";
    private static final String FINISHED = "$gaPZ_missionCompleted";

    private record Return(String player, String keep, String baird, String independent, String coureuse) {
        String encode() { return json(List.of(player, keep, baird, independent, coureuse)); }

        static Return read(String encoded) {
            var row = (List<?>) CoopJson.parse(encoded);
            return new Return((String) row.get(0), (String) row.get(1), (String) row.get(2),
                    (String) row.get(3), (String) row.get(4));
        }
    }

    boolean available(String id, GAProjectZiggurat mission, String player, CampaignFleetAPI fleet) {
        if (pending(id) || mission.getCurrentStage() != Stage.RETURN_TO_ACADEMY || mission.isEnding() || mission.isEnded()
                || mission.getResult() != null || sector.getMemoryWithoutUpdate().get(ZigguratInvestigation.REF) != mission
                || mission.getCreditsReward() != 0 || mission.getXPReward() != 0
                || mission.getRepRewardSuccessPerson() != RepRewards.HIGH || mission.getRepRewardSuccessFaction() != RepRewards.MEDIUM
                || mission.getRewardLimitPerson() != RepLevel.COOPERATIVE || mission.getRewardLimitFaction() != RepLevel.COOPERATIVE
                || fleet == null || !fleet.isAlive() || fleet.isDespawning() || fleet.getBattle() != null) return false;
        var station = sector.getEntityById(AcademyMainStory.STATION);
        var market = station == null ? null : station.getMarket();
        if (!AcademyGateJourney.atPort(sector, docked, player, fleet, market)) return false;
        var people = sector.getImportantPeople();
        var baird = people == null ? null : people.getPerson(People.BAIRD);
        var coureuse = people == null ? null : people.getPerson(People.COUREUSE);
        return baird != null && coureuse != null && baird.getFaction() != null && coureuse.getFaction() != null
                && Factions.INDEPENDENT.equals(baird.getFaction().getId()) && baird == mission.getPerson()
                && baird.getMarket() == market && coureuse.getMarket() == market
                && mission.getData(Stage.RETURN_TO_ACADEMY).important.stream()
                .anyMatch(marker -> "$gaPZ_returnHere".equals(marker.flag) && marker.person == baird);
    }

    boolean begin(String id, GAProjectZiggurat mission, String actor, CampaignFleetAPI fleet) {
        if (!available(id, mission, actor, fleet)) return false;
        var people = sector.getImportantPeople();
        var coureuse = people.getPerson(People.COUREUSE);
        String bairdRep = PersonalStoryStanding.payload(people.getPerson(People.BAIRD), Factions.INDEPENDENT,
                RepRewards.HIGH, RepLevel.COOPERATIVE);
        String independentRep = PersonalStoryStanding.payload(null, Factions.INDEPENDENT, RepRewards.MEDIUM, RepLevel.COOPERATIVE);
        String coureuseRep = PersonalStoryStanding.payload(coureuse, coureuse.getFaction().getId(), .05f, RepLevel.COOPERATIVE);
        if (bairdRep == null || independentRep == null || coureuseRep == null) return false;
        String keep = CoopZigguratVictory.holdsRecoveredHull(sector, actor, fleet) ? "KEEP" : "";
        orders().put(id, new Return(actor, keep, bairdRep, independentRep, coureuseRep).encode());
        finish(id, mission, actor);
        return true;
    }

    void finish(String id, GAProjectZiggurat mission, String owner) {
        String pending = orders().get(id);
        if (pending == null) return;
        var report = Return.read(pending);
        if (!report.player().equals(owner) || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))) return;
        var global = sector.getMemoryWithoutUpdate();
        if (mission.getCurrentStage() == Stage.RETURN_TO_ACADEMY && !mission.isEnding()
                && global.get(ZigguratInvestigation.REF) == mission) {
            mission.setRepRewardPerson(0f);
            mission.setRepRewardFaction(0f);
            if ("KEEP".equals(report.keep())) global.set("$bairdToldPlayerToKeepZig", true);
            global.set(COMPLETE, true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (mission.getCurrentStage() != Stage.COMPLETED || mission.getResult() == null || !mission.getResult().success
                || !global.getBoolean(FINISHED)) return;
        global.set(GAProjectZiggurat.SCANNED_ZIGGURAT, true);
        transfers.queue(new CareerTransfers.Effect(id + ".ziggurat.credits", owner, "CREDITS", "", "", 150_000));
        transfers.queue(new CareerTransfers.Effect(id + ".ziggurat.story", owner, "STORY", "", "", 1));
        var standing = List.of(report.baird(), report.independent(), report.coureuse());
        for (int i = 0; i < standing.size(); i++) {
            transfers.queue(new CareerTransfers.Effect(id + ".storyrep." + i, owner, PersonalStoryStanding.KIND, "", standing.get(i), 1));
        }
        orders().remove(id);
    }

    boolean pending(String id) { return orders().containsKey(id); }

    private Map<String, String> orders() { return CareerBoard.table(sector.getPersistentData(), "zigguratDebrief"); }
}
