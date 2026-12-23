package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.impl.campaign.missions.DeadDropMission;

import java.lang.invoke.VarHandle;

/** Both native dead drops use the same orbital node, visibility check and completion flag. */
final class NativeDeadDrops {
    static final String REMNANT_ID = "nex_ddroRem";
    static final String OPTION = "ddro_scan";
    static final String REFERENCE = "$ddro_ref";
    private static final String REMNANT = "exerelin.campaign.intel.missions.remnant.RemnantDeadDropMission";
    private static final VarHandle TARGET = NativeIndependentStory.field(DeadDropMission.class, "target", SectorEntityToken.class);

    private NativeDeadDrops() {}

    static boolean exact(Object mission) {
        return mission instanceof DeadDropMission && (mission.getClass() == DeadDropMission.class || remnant(mission));
    }

    static boolean remnant(Object mission) {
        return mission instanceof DeadDropMission drop && REMNANT.equals(drop.getClass().getName())
                && REMNANT_ID.equals(drop.getMissionId());
    }

    static boolean deadlineAndCover(DeadDropMission mission, CampaignFleetAPI actor) {
        return mission.getCurrentStage() == DeadDropMission.Stage.DROP_OFF && !mission.isEnding() && !mission.isEnded()
                && NativePassengerContracts.beforeDeadline(mission) && !CoopKallichoreAction.detected(actor);
    }

    static boolean originalTarget(DeadDropMission mission, SectorEntityToken node) {
        return TARGET != null && node != null && TARGET.get(mission) == node;
    }

    static boolean hasOriginalNode(DeadDropMission mission) {
        var node = TARGET == null ? null : (SectorEntityToken) TARGET.get(mission);
        if (node == null || !node.isAlive()) return false;
        var memory = node.getMemoryWithoutUpdate();
        return memory != null && memory.get(REFERENCE) == mission;
    }

    static boolean blocksStock(SectorAPI sector, SectorEntityToken node, String option) {
        if (sector == null || !OPTION.equals(option)) return false;
        String local = CoopCareerIntel.activeLocalPlayer(sector);
        if (local == null) return false;
        var memory = node == null ? null : node.getMemoryWithoutUpdate();
        Object original = memory == null ? null : memory.get(REFERENCE);
        if (!exact(original)) return true;
        var mission = (DeadDropMission) original;
        var playerFleet = sector.getPlayerFleet();
        if (!originalTarget(mission, node) || !node.isAlive() || !NativeCareerMissions.near(playerFleet, node)
                || !deadlineAndCover(mission, playerFleet)) return true;
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        String owner = id == null ? null : CareerBoard.table(sector.getPersistentData(), "owners").get(id);
        return owner != null && !local.equals(owner);
    }
}
