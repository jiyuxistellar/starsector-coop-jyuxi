package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import coop.net.CoopJson;
import exerelin.campaign.intel.missions.remnant.RemnantQuestUtils;
import exerelin.campaign.intel.missions.remnant.RemnantSalvation;
import exerelin.campaign.intel.missions.remnant.RemnantSalvation.Stage;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;

/** The native finale changes the world. Its automatic rewards and penalties follow the acting player. */
final class NexSalvationOutcomes {
    private static final String PREFIX = NexMissionWork.PREFIX + "salvation-outcome.";
    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Map<String, String> records, battles, planetMissions;
    private final Map<String, MarketAPI> targets;

    @SuppressWarnings("unchecked")
    NexSalvationOutcomes(SectorAPI sector, CareerTransfers transfers) {
        this.sector = sector;
        this.transfers = transfers;
        var data = sector.getPersistentData();
        records = CareerBoard.table(data, "salvationOwnerOutcome");
        battles = CareerBoard.table(data, "salvationNativeFlagships");
        planetMissions = CareerBoard.table(data, "salvationNativePlanetMissions");
        targets = (Map<String, MarketAPI>) data.computeIfAbsent("coop.career.salvationNativeTargets.v1", key -> new HashMap<>());
    }

    record Terms(String actor, String market, String planet, int credits, int xp, String rep, String phase) {
        String wire() {
            return json(Map.of("actor", actor, "market", market, "planet", planet, "credits", credits,
                    "xp", xp, "rep", rep, "phase", phase));
        }
        static Terms read(String raw) {
            if (raw == null) return null;
            var row = CoopJson.parseObject(raw);
            return new Terms((String) row.get("actor"), (String) row.get("market"), (String) row.get("planet"),
                    ((Number) row.get("credits")).intValue(), ((Number) row.get("xp")).intValue(),
                    (String) row.get("rep"), (String) row.get("phase"));
        }
        Terms finish(String result) { return new Terms(actor, market, planet, credits, xp, rep, result); }
    }

    private record Flagship(String fleet, String member, long timestamp) {
        String wire() { return json(Map.of("fleet", fleet, "member", member, "timestamp", timestamp)); }
        static Flagship read(String raw) {
            var data = CoopJson.parseObject(raw);
            return new Flagship((String) data.get("fleet"), (String) data.get("member"), ((Number) data.get("timestamp")).longValue());
        }
    }

    Terms terms(String id) { return Terms.read(records.get(id)); }

    void observe(String id, RemnantSalvation mission, String owner, boolean manualEnding) {
        var terms = terms(id);
        var market = mission.getTarget();
        if (terms == null) {
            if (owner == null || owner.isBlank() || manualEnding || mission.isEnding() || mission.isEnded() || mission.getResult() != null
                    || sector.getMemoryWithoutUpdate().get("$nex_remSalvation_ref") != mission || market == null
                    || market.getPlanetEntity() == null || !NexMissionSite.current(market, sector)) return;
            String reputation = CoopGuestMilitaryBountyStanding.nativeTerms(mission);
            String planet = market.getPlanetEntity().getId();
            if (reputation == null || planet == null || planet.isBlank() || !reservePlanet(planetMissions, planet, id)) return;
            terms = new Terms(owner, market.getId(), planet, mission.getCreditsReward(),
                    mission.getXPReward(), reputation, "ACTIVE");
            targets.put(id, market);
            records.put(id, terms.wire());
        }
        if (!"ACTIVE".equals(terms.phase()) || !terms.actor().equals(owner) || targets.get(id) != market
                || market == null || market.getPlanetEntity() == null || !terms.planet().equals(market.getPlanetEntity().getId())) return;
        if (mission.getResult() == null && !manualEnding) {
            mission.setCreditReward(0);
            mission.setXPReward(0);
            mission.setRepPersonChangesNone();
            mission.setRepFactionChangesNone();
            mission.setDoNotAutoAddPotentialContactsOnSuccess();
            if (!mission.getDefeatedFleet1()) report(id + ".first", mission, mission.getFleet1(), terms);
            if (!mission.getDefeatedFleet2()) report(id + ".final", mission, mission.getFleet2(), terms);
        }
        var nativeResult = mission.getResult();
        var stage = mission.getCurrentStage();
        boolean abandoned=stage==BaseHubMission.Abandon.ABANDON;
        if (nativeResult == null || !abandoned && stage != Stage.COMPLETED && stage != Stage.BAD_END && stage != Stage.FAILED) return;
        if (!manualEnding && nativeResult.reward == 0 && nativeResult.xp == 0) {
            if (stage == Stage.COMPLETED && nativeResult.success) {
                if (terms.credits() > 0) transfers.queue(new CareerTransfers.Effect(id + ".remnant.credits", owner,
                        "CREDITS", "", "", terms.credits()));
                if (terms.xp() > 0) transfers.queue(new CareerTransfers.Effect(id + ".remnant.xp", owner,
                        "XP", "", "", terms.xp()));
                NexActorMerits.queue(sector, owner, "nex_remnant3");
                CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(), id, owner, terms.rep(), true);
            } else if (!nativeResult.success && (stage == Stage.FAILED || abandoned && !mission.canAbandonWithoutPenalty())) {
                CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(), id, owner, terms.rep(), false);
            }
        }
        records.put(id, terms.finish(abandoned?"ABANDONED":((Stage)stage).name()).wire());
    }

    static boolean reservePlanet(Map<String, String> missions, String planet, String id) {
        String current = missions.putIfAbsent(planet, id);
        return current == null || current.equals(id);
    }

    private void report(String key, RemnantSalvation mission, CampaignFleetAPI fleet, Terms terms) {
        if (fleet == null || fleet.getId() == null || sector.getClock() == null) return;
        String saved = battles.get(key);
        var flagship = fleet.getFlagship();
        if (saved == null) {
            if (flagship == null || flagship.getId() == null || flagship.getCaptain() == null
                    || !RemnantQuestUtils.PERSON_TOWERING.equals(flagship.getCaptain().getId())) return;
            battles.put(key, new Flagship(fleet.getId(), flagship.getId(), sector.getClock().getTimestamp()).wire());
            return;
        }
        var original = Flagship.read(saved);
        if (!original.fleet().equals(fleet.getId()) || fleet.getFleetData() == null
                || fleet.getFleetData().getMembersListCopy().stream().anyMatch(member -> original.member().equals(member.getId()))) return;
        if (provenCasualty(sector.getPersistentData(), original.fleet(), original.member(), original.timestamp(), terms.actor()))
            mission.reportBattleOccurred(fleet, null, null);
    }

    static boolean provenCasualty(Map<String, Object> save, String fleet, String flagship, long before, String player) {
        for (var fact : CoopEncounterRounds.casualtiesForTarget(save, fleet)) {
            if (!fact.returnSettled() || fact.campaignTimestamp() < before || !fact.memberIds().contains(flagship)) continue;
            var round = CoopEncounterRounds.get(save, fact.round());
            if (round != null && round.authority().equals(fact.authority()) && round.targets().contains(fleet)
                    && round.players().contains(player)) return true;
        }
        return false;
    }

    List<CareerBoard.Card> cards(String player) {
        var result = new ArrayList<CareerBoard.Card>();
        records.forEach((id, raw) -> {
            var terms = Terms.read(raw);
            if (!player.equals(terms.actor()) || "ACTIVE".equals(terms.phase())) return;
            String phase = switch (terms.phase()) {
                case "COMPLETED" -> "已保住目标殖民地";
                case "BAD_END" -> "已打退敌舰，目标殖民地遭到毁灭";
                case "ABANDONED" -> "本人已放弃委托";
                default -> "防御失败";
            };
            result.add(CareerBoard.Card.of(PREFIX + id, 11, "伟大救赎 · 本人战后记录", phase, player,
                    terms.planet(), terms.phase(), terms.market(), List.of()));
        });
        return result;
    }
}
