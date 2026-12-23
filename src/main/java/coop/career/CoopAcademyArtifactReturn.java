package coop.career;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact.Stage;
import coop.campaign.CoopStoryChainGate;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;

/** Prevents the native Sebestyen greeting from bypassing the saved artifact delivery right. */
public final class CoopAcademyArtifactReturn {
    private CoopAcademyArtifactReturn() {}

    static boolean available(SectorAPI sector, GADerelictArtifact mission, ResearchCustody custody, String id,
                             String player, CampaignFleetAPI fleet) {
        var record = custody.get(id);
        if (!custody.deliverable(record, player) || !AcademyArtifactHandoff.held(sector, mission, record)) return false;
        var giver = mission.getPerson();
        var market = giver == null ? null : giver.getMarket();
        var stage = mission.getData(Stage.RETURN_TO_ACADEMY);
        return market != null && stage != null && giver.getMemoryWithoutUpdate() != null
                && giver.getMemoryWithoutUpdate().getBoolean("$gaDA_returnHere")
                && stage.important.stream().anyMatch(mark -> mark != null && mark.person == giver
                                                            && "$gaDA_returnHere".equals(mark.flag))
                && NativeCareerMissions.near(fleet, market.getPrimaryEntity());
    }

    static void resume(SectorAPI sector, GADerelictArtifact mission, ResearchCustody custody, String id, String host,
                       CareerTransfers transfers) {
        if (!id.equals(NativeCareerMissions.savedIdentity(sector, mission))) return;
        var memory = sector.getMemoryWithoutUpdate();
        var pending = pending(sector);
        var record = custody.get(id);
        String saved = pending.get(id);
        if (custody.deliveryPending(id) && mission.getCurrentStage() == Stage.RETURN_TO_ACADEMY
                && !mission.isEnding() && !mission.isEnded() && memory.get("$gaDA_ref") == mission
                && memory.getBoolean("$gaDA_gotWidget")) {
            if (!host.equals(record.executor())) {
                if (saved == null) {
                    var effects = standings(mission, id, record.executor());
                    if (effects == null || effects.stream().anyMatch(effect -> !transfers.canQueue(effect))) return;
                    saved = CoopNexCommandLedger.json(Map.of("actor", record.executor(),
                            "effects", effects.stream().map(CareerTransfers.Effect::wire).toList()));
                    pending.put(id, saved);
                } else if (!record.executor().equals(CoopJson.parseObject(saved).get("actor"))) return;
                mission.setRepRewardPerson(0f);
                mission.setRepRewardFaction(0f);
            }
            memory.set("$gaDA_returnedWidget", true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (saved != null && mission.getCurrentStage() == Stage.COMPLETED && mission.getResult() != null
                && mission.getResult().success && (mission.isEnding() || mission.isEnded())) {
            var row = CoopJson.parseObject(saved);
            if (record == null || !record.executor().equals(row.get("actor"))) return;
            for (Object effect : (List<?>) row.get("effects")) transfers.queue(CareerTransfers.Effect.parse(CoopNexCommandLedger.map(effect)));
            pending.remove(id);
        }
        custody.confirmNativeDelivery(id, host, mission);
    }

    static boolean standingPending(SectorAPI sector, String id) { return pending(sector).containsKey(id); }

    private static Map<String, String> pending(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "academyArtifactReturnStanding");
    }

    private static List<CareerTransfers.Effect> standings(GADerelictArtifact mission, String id, String actor) {
        float personReward = mission.getRepRewardSuccessPerson();
        float factionReward = mission.getRepRewardSuccessFaction();
        if (personReward == 0f && factionReward == 0f) return List.of();
        var issuer = mission.getPerson();
        if (issuer == null || issuer.getFaction() == null) return null;
        String faction = issuer.getFaction().getId();
        String token = CareerBoard.hash(id + ".artifact-standing");
        var effects = new ArrayList<CareerTransfers.Effect>(2);
        if (personReward != 0f) {
            var personRep = PersonalStoryStanding.payload(issuer, faction, personReward, mission.getRewardLimitPerson());
            if (personRep == null) return null;
            effects.add(new CareerTransfers.Effect(token + ".storyrep.0", actor, PersonalStoryStanding.KIND, "", personRep, 1));
        }
        if (factionReward != 0f) {
            var factionRep = PersonalStoryStanding.payload(null, faction, factionReward, mission.getRewardLimitFaction());
            if (factionRep == null) return null;
            effects.add(new CareerTransfers.Effect(token + ".storyrep.1", actor, PersonalStoryStanding.KIND, "", factionRep, 1));
        }
        return effects;
    }

    public static boolean blocksLocalGreeting(SectorAPI sector) {
        if (sector == null || sector.getMemoryWithoutUpdate() == null) return false;
        var memory = sector.getMemoryWithoutUpdate();
        if (memory.getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)) return true;
        if (!(memory.get("$gaDA_ref") instanceof GADerelictArtifact artifact)) return false;
        var save = sector.getPersistentData();
        if (save == null || !(save.get(NativeCareerMissions.REFERENCES) instanceof Map<?, ?> references)
                || !(save.get(ResearchCustody.KEY) instanceof Map<?, ?> custody)) return false;
        String localPlayer = save.get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID) instanceof String id ? id : "";
        for (var reference : references.entrySet()) {
            if (reference.getValue() != artifact) continue;
            if (!(custody.get(reference.getKey()) instanceof String row)) return false;
            var entry = ResearchCustody.Entry.from(row);
            if (entry.deliveryPending()) return true;
            return switch (entry.state()) {
                case "HELD", "ESCROW" -> !entry.executor().equals(localPlayer);
                case "DELIVERED" -> true;
                case "UNKNOWN" -> save.get(NativeCareerMissions.OWNERS) instanceof Map<?, ?> owners
                        && owners.containsKey(reference.getKey());
                default -> false;
            };
        }
        return false;
    }
}
