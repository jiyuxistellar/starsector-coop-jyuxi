package coop.newgame;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.tutorial.CampaignTutorialScript;
import com.fs.starfarer.api.impl.campaign.tutorial.TutorialMissionIntel;

/** The flight lesson supplies the original locations and Intel used by the shared Galatia mission. */
public final class CoopOpeningTutorial {
    private CoopOpeningTutorial() { }

    public static boolean openingInProgress(SectorAPI sector, MemoryAPI memory) {
        if (memory != null && memory.contains(CampaignTutorialScript.USE_TUTORIAL_RESPAWN)) return true;
        if (sector == null) return false;
        var galatia = sector.getStarSystem("galatia");
        return galatia != null && galatia.hasTag(Tags.SYSTEM_CUT_OFF_FROM_HYPER);
    }

    public static boolean waitsForLocalFlight(SectorAPI sector) {
        if (sector == null || !openingInProgress(sector, sector.getMemoryWithoutUpdate())) return false;
        var scripts = sector.getScripts();
        if (scripts != null && scripts.stream().anyMatch(script ->
                script instanceof CampaignTutorialScript flight && !flight.isDone())) return true;
        return !canShareMission(sector);
    }

    public static TutorialMissionIntel originalMission(SectorAPI sector) {
        if (sector == null || sector.getIntelManager() == null) return null;
        var matches = sector.getIntelManager().getIntel(TutorialMissionIntel.class);
        if (matches == null) return null;
        TutorialMissionIntel found = null;
        for (var candidate : matches) {
            if (!(candidate instanceof TutorialMissionIntel mission) || candidate.getClass() != TutorialMissionIntel.class
                    || mission.isEnding() || mission.isEnded()) continue;
            if (found != null) return null;
            found = mission;
        }
        return found;
    }

    public static boolean canShareMission(SectorAPI sector) {
        var mission = originalMission(sector);
        var system = mission == null ? null : sector.getStarSystem("galatia");
        if (system == null) return false;
        for (String id : new String[]{"ancyra", "derinkuyu_station", "tetra",
                "galatia_jump_point_alpha", "galatia_jump_point_fringe"}) {
            if (system.getEntityById(id) == null) return false;
        }
        return mission.getMainContact() != null;
    }
}
