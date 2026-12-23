package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepRewards;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAFindingCoureuse;
import coop.net.CoopJson;

import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;

import static com.fs.starfarer.api.impl.campaign.missions.academy.GAFindingCoureuse.Stage;
import static coop.compat.CoopNexCommandLedger.json;

/** Keeps the original safehouse evacuation and its Academy hand-in on the guest's saved identity. */
record AcademyCoureuseReturn(SectorAPI sector, CareerTransfers transfers, BiPredicate<String, String> docked) {
    static final String EMBARK = "EMBARK";
    static final String REPORT = "REPORT";
    static final String REPUTATION = "COUREUSE_RETURN_REP";
    private static final String REF = "$gaFC_ref";

    private record Delivery(String actor, int credits) {
        static Delivery read(String raw) {
            var parts = (List<?>) CoopJson.parse(raw);
            return new Delivery((String) parts.get(0), ((Number) parts.get(1)).intValue());
        }

        String write() { return json(List.of(actor, credits)); }
    }

    List<CareerBoard.Choice> choices(String id, GAFindingCoureuse mission, String actor, CampaignFleetAPI fleet) {
        var global = sector.getMemoryWithoutUpdate();
        var academy = academy();
        if (academy == null || !coureuseAtAcademy(academy)) return List.of();
        if (mission.getCurrentStage() == Stage.VISIT_COUREUSE && !carriers().containsKey(id)
                && global.getBoolean("$gaFC_visitCoureuse") && atMarkedPort(mission, Stage.VISIT_COUREUSE,
                "$gaFC_safehouse", "laicaille_habitat", actor, fleet))
            return List.of(new CareerBoard.Choice(AcademyCoureuseLeads.PREFIX + EMBARK, "进入原安全屋，接库鲁兹与研究器材登舰"));
        if (mission.getCurrentStage() != Stage.RETURN_TO_ACADEMY || !actor.equals(carriers().get(id))
                || deliveries().containsKey(id) || global.getBoolean("$foundCoureuse") || !global.getBoolean("$gaFC_returnToAcademy")
                || !atMarkedPort(mission, Stage.RETURN_TO_ACADEMY, "$gaFC_returnHere", academy.getId(), actor, fleet)) return List.of();
        var baird = sector.getImportantPeople().getPerson(People.BAIRD);
        if (baird == null || baird != mission.getPerson() || baird.getMarket() != academy || baird.getFaction() == null
                || !Factions.INDEPENDENT.equals(baird.getFaction().getId()) || mission.getCreditsReward() != 0
                || mission.getXPReward() != 0 || mission.getRepRewardSuccessPerson() != RepRewards.HIGH
                || mission.getRepRewardSuccessFaction() != RepRewards.MEDIUM || mission.getRewardLimitFaction() != RepLevel.COOPERATIVE
                || mission.getRewardLimitPerson() != RepLevel.COOPERATIVE) return List.of();
        return List.of(new CareerBoard.Choice(AcademyCoureuseLeads.PREFIX + REPORT, "把库鲁兹与研究器材交给拜尔德"));
    }

    boolean choose(String id, GAFindingCoureuse mission, String actor, String action) {
        if (EMBARK.equals(action)) {
            carriers().putIfAbsent(id, actor);
            advance(id, mission);
            return mission.getCurrentStage() == Stage.RETURN_TO_ACADEMY;
        }
        if (REPORT.equals(action)) {
            int credits = sector.getMemoryWithoutUpdate().getBoolean("$foundGargoyle") ? 65_000 : 100_000;
            deliveries().putIfAbsent(id, new Delivery(actor, credits).write());
            advance(id, mission);
            return mission.getCurrentStage() == Stage.COMPLETED;
        }
        return false;
    }

    void advance(String id, GAFindingCoureuse mission) {
        if (!carriers().containsKey(id) || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))) return;
        var global = sector.getMemoryWithoutUpdate();
        var academy = academy();
        if (academy == null || !coureuseAtAcademy(academy)) return;
        if (mission.getCurrentStage() == Stage.VISIT_COUREUSE && global.get(REF) == mission
                && global.getBoolean("$gaFC_visitCoureuse")) {
            global.set("$gaFC_returnToAcademy", true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (mission.getCurrentStage() == Stage.RETURN_TO_ACADEMY && global.get(REF) == mission)
            global.unset("$gaFC_visitCoureuse");
        String raw = deliveries().get(id);
        if (raw == null) return;
        var delivery = Delivery.read(raw);
        if (!delivery.actor.equals(carriers().get(id))) return;
        if (mission.getCurrentStage() == Stage.RETURN_TO_ACADEMY && global.get(REF) == mission && !mission.isEnding()) {
            mission.setRepRewardPerson(0f);
            mission.setRepRewardFaction(0f);
            global.set("$foundCoureuse", true);
            AcademyCoureuseSearch.setHidden(sector.getImportantPeople().getPerson(People.COUREUSE), false);
            global.set("$gaFC_completed", true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (mission.getCurrentStage() != Stage.COMPLETED || mission.getResult() == null || !mission.getResult().success
                || !global.getBoolean("$gaFC_missionCompleted") || !global.getBoolean("$foundCoureuse")) return;
        String receipt = id + ".coureuse.return";
        transfers.queue(new CareerTransfers.Effect(receipt + ".credits", delivery.actor, "CREDITS", "", "", delivery.credits));
        transfers.queue(new CareerTransfers.Effect(receipt + ".baird", delivery.actor, REPUTATION, People.BAIRD, "", 1));
        transfers.queue(new CareerTransfers.Effect(receipt + ".faction", delivery.actor, REPUTATION, Factions.INDEPENDENT, "", 1));
        deliveries().remove(id);
        carriers().remove(id);
    }

    boolean pending(String id) { return carriers().containsKey(id); }

    private Map<String, String> carriers() { return CareerBoard.table(sector.getPersistentData(), "coureuseEvacuation"); }

    private Map<String, String> deliveries() { return CareerBoard.table(sector.getPersistentData(), "coureuseDelivery"); }

    private MarketAPI academy() {
        var station = sector.getEntityById(AcademyMainStory.STATION);
        var port = station == null ? null : station.getMarket();
        return port == null || station != port.getPrimaryEntity() ? null : port;
    }

    private boolean coureuseAtAcademy(MarketAPI academy) {
        var people = sector.getImportantPeople();
        var contact = people == null ? null : people.getPerson(People.COUREUSE);
        return contact != null && contact.getMarket() == academy;
    }

    private boolean atMarkedPort(GAFindingCoureuse mission, Stage stage, String marker, String port,
                                 String actor, CampaignFleetAPI fleet) {
        return mission.getData(stage).important.stream().anyMatch(mark -> marker.equals(mark.flag) && mark.market != null
                && port.equals(mark.market.getId()) && mark.market.getMemoryWithoutUpdate().getBoolean(marker)
                && AcademyGateJourney.atPort(sector, docked, actor, fleet, mark.market));
    }
}
