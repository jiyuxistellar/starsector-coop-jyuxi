package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.missions.AFavorForKanta;
import coop.colony.CoopRaidOutcomeSync;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;

import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;

/** Converts the owner's authenticated tactical bombardment into Kanta's native completion. */
public final class NativeKantaOutcome {
    private static final String BOMBARDMENT = "$affk_bombardedColony";
    private static final String COMPLETED = "$affk_completed";
    private static final String TARGET = "$affk_target";
    private static final String OUTCOMES = "kantaBombardment";

    private NativeKantaOutcome() { }

    public static boolean reconcile(SectorAPI sector, String sender, CoopRaidOutcomeSync.Outcome outcome) {
        if (sender == null || sender.isBlank() || !sender.equals(outcome.actingPlayerId())
                || outcome.kind() != CoopRaidOutcomeSync.Kind.BOMBARD_TACTICAL || outcome.decivilized()) return false;
        if (NativeKantaFavor.confirmedBombardment(sector, sender, outcome)) return true;
        var mission = activeMission(sector);
        if (mission == null || mission.getCurrentStage() != AFavorForKanta.Stage.BOMBARD
                || mission.isEnding() || mission.isEnded()) return false;
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        if (!ownedBy(sector, id, sender)) return false;
        var target = exactTarget(sector, mission, outcome.marketId());
        if (target == null || !NativeCareerMissions.near(CoopGuestMirrorHandle.current(sender),
                target.getPrimaryEntity())) return false;

        var sealed = CareerBoard.table(sector.getPersistentData(), OUTCOMES);
        sealed.putIfAbsent(id, json(Map.of("actor", sender, "outcome", outcome.outcomeId(),
                "market", outcome.marketId(), "state", "CONFIRMED")));
        return resume(sector, mission, id, sealed);
    }

    public static void resume(SectorAPI sector) {
        var mission = activeMission(sector);
        if (mission == null || !sector.getPersistentData().containsKey("coop.career." + OUTCOMES + ".v1")) return;
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        if (id != null) resume(sector, mission, id, CareerBoard.table(sector.getPersistentData(), OUTCOMES));
    }

    private static boolean resume(SectorAPI sector, AFavorForKanta mission, String id, Map<String, String> sealed) {
        String raw = sealed.get(id);
        if (raw == null) return false;
        var row = CoopJson.parseObject(raw);
        if ("APPLIED".equals(row.get("state"))) return true;
        if (mission.getCurrentStage() != AFavorForKanta.Stage.COMPLETED) {
            if (mission.getCurrentStage() != AFavorForKanta.Stage.BOMBARD || mission.isEnding() || mission.isEnded())
                return false;
            var market = exactTarget(sector, mission, (String) row.get("market"));
            if (market == null) return false;
            if (!finish(mission, market)) return false;
        }
        row.put("state", "APPLIED");
        sealed.put(id, json(row));
        return true;
    }

    private static boolean finish(AFavorForKanta mission, MarketAPI target) {
        var marketMemory = target.getMemoryWithoutUpdate();
        // The native callback records the valid attack and removes its listener. A remote action
        // has no local bombardment dialogue to execute affkBombardmentFinished's next option.
        if (!marketMemory.getBoolean(COMPLETED)) {
            mission.reportTacticalBombardmentFinished(null, target, null);
            if (!marketMemory.getBoolean(BOMBARDMENT)) return false;
            marketMemory.unset(BOMBARDMENT);
            marketMemory.set(COMPLETED, true, 0f);
        }
        mission.checkStageChangesAndTriggers(null, null);
        return mission.getCurrentStage() == AFavorForKanta.Stage.COMPLETED;
    }

    private static AFavorForKanta activeMission(SectorAPI sector) {
        if (sector == null || sector.getMemoryWithoutUpdate() == null || sector.getPersistentData() == null) return null;
        var intel = sector.getMemoryWithoutUpdate().get("$affk_ref");
        return intel instanceof AFavorForKanta mission ? mission : null;
    }

    private static MarketAPI exactTarget(SectorAPI sector, AFavorForKanta mission, String marketId) {
        var economy = sector.getEconomy();
        var market = economy == null ? null : economy.getMarket(marketId);
        if (market == null || market.getMemoryWithoutUpdate() == null) return null;
        return mission.getData(AFavorForKanta.Stage.BOMBARD).important.stream()
                .anyMatch(importance -> importance.market == market && TARGET.equals(importance.flag)) ? market : null;
    }

    private static boolean ownedBy(SectorAPI sector, String missionId, String player) {
        if (missionId == null) return false;
        var data = sector.getPersistentData();
        return data.get("coop.career.owners.v1") instanceof Map<?, ?> owners && player.equals(owners.get(missionId));
    }
}
