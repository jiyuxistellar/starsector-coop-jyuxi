package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProbePackage;
import com.fs.starfarer.api.impl.campaign.missions.academy.GATransverseJump;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;

import java.util.Collections;
import java.util.IdentityHashMap;

final class LegacyAcademyRecovery {
    static final String ASK = "ASK_LEGACY_ACADEMY";
    static final String REVIEW = "REVIEW_LEGACY_ACADEMY";
    static final String REISSUE = "REISSUE_LEGACY_ACADEMY";

    private LegacyAcademyRecovery() {}

    static boolean unresolved(SectorAPI sector, IntelInfoPlugin intel) {
        if (intel instanceof GADataFromRuins ruins)
            return ruins.getCurrentStage() == GADataFromRuins.Stage.GO_TO_RUINS && !LegacyRuinsRelay.assignable(ruins);
        if (intel instanceof GAProbePackage probe)
            return probe.getCurrentStage() == GAProbePackage.Stage.GO_TO_PROBE && !CoopAcademyProbe.assignmentSupported(sector, probe);
        if (intel instanceof GATransverseJump jump)
            return jump.getCurrentStage() == GATransverseJump.Stage.GO_TO_OUTPOST && !NativeTransverseJump.canBind(sector,jump);
        return false;
    }

    static String pending(SectorAPI sector, String id) {
        return CareerBoard.table(sector.getPersistentData(),"legacyAcademyReview").getOrDefault(id,"");
    }

    static void request(SectorAPI sector, String id, String actor) {
        CareerBoard.table(sector.getPersistentData(),"legacyAcademyReview").putIfAbsent(id,actor);
    }

    static boolean canReissue(SectorAPI sector, IntelInfoPlugin intel) {
        if (!(intel instanceof BaseHubMission mission) || !unresolved(sector,intel) || mission.isEnding() || mission.isEnded()) return false;
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null || memory.get("$" + mission.getMissionId() + "_ref") != mission) return false;
        String flag;
        SectorEntityToken saved;
        if (mission instanceof GADataFromRuins ruins) {
            if (memory.getBoolean("$gaData_gotData") || memory.getBoolean("$gaData_gaveCoordsToPirates")) return false;
            flag = "$gaData_targetPlanet";
            saved = LegacyRuinsRelay.originalPlanet(ruins);
        } else if (mission instanceof GATransverseJump jump) {
            if (memory.getBoolean("$gaTJ_needToReturn") || memory.getBoolean("$gaTJ_completed")) return false;
            flag = "$gaTJ_targetPlanet";
            saved = NativeTransverseJump.savedObjective(jump);
        } else if (mission instanceof GAProbePackage probe && CoopAcademyProbe.missingUnvisitedProbe(sector,probe)) {
            flag = "$gaProbe_targetProbe";
            saved = null;
        } else {
            return false;
        }
        if (live(sector,saved) || LegacyAcademyPlanet.fromMarker(sector,mission,flag) != null) return false;
        var data = mission.getData(mission.getCurrentStage());
        if (data == null || data.important.stream().anyMatch(marker -> marker != null && live(sector,marker.entity))) return false;
        var memories = Collections.newSetFromMap(new IdentityHashMap<MemoryAPI,Boolean>());
        for (var change : mission.getChanges()) if (change instanceof BaseHubMission.VariableSet value && value.removeOnMissionOver)
            memories.add(value.memory);
        if (sector.getAllLocations() == null) return false;
        for (var location : sector.getAllLocations()) {
            if (location.getFleets() != null && location.getFleets().stream().anyMatch(fleet -> fleet.isAlive()
                    && memories.contains(fleet.getMemoryWithoutUpdate()))) return false;
            if (location.getAllEntities() != null && location.getAllEntities().stream().anyMatch(entity -> entity.isAlive()
                    && entity.getMemoryWithoutUpdate() != null && memories.contains(entity.getMemoryWithoutUpdate())
                    && entity.getMemoryWithoutUpdate().getBoolean(flag))) return false;
        }
        return true;
    }

    static boolean reissue(SectorAPI sector, IntelInfoPlugin intel, String id) {
        if (!id.equals(NativeCareerMissions.savedIdentity(sector,intel)) || !canReissue(sector,intel)) return false;
        var mission = (BaseHubMission) intel;
        mission.abort();
        if (sector.getMemoryWithoutUpdate().get("$" + mission.getMissionId() + "_ref") == mission) return false;
        mission.setImportant(false);
        mission.endAfterDelay();
        CareerBoard.table(sector.getPersistentData(),"legacyAcademyReview").remove(id);
        return true;
    }

    private static boolean live(SectorAPI sector, SectorEntityToken entity) {
        return entity != null && entity.isAlive() && entity.getId() != null && sector.getEntityById(entity.getId()) != null;
    }
}
