package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.academy.GACelestialObject;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAFindingCoureuse;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Function;

/** The native scan and Baird's one permitted mid-mission change of route. */
record AcademyFieldActions(SectorAPI sector, String host, Function<String, CampaignFleetAPI> actorFleet,
                           BiPredicate<String, String> docked) {
    private static final String PROBES = "FIELD_SWITCH_PROBES";
    private static final String FIKENHILD = "FIELD_SWITCH_FIKENHILD";
    private static final String SCAN = "FIELD_SCAN_OBJECT";
    private static final String SWITCHED = "$gaFC_switchedPaths";
    private static final String PROBE_ROUTE = "$gaFC_pickedBranchProbes";
    private static final String DIPLOMATIC_ROUTE = "$gaFC_pickedBranchFikenhild";

    static final String CELESTIAL_REFERENCE = "$gaCO_ref";
    static final String NATIVE_SCAN = "gaCO_scan";

    CareerBoard.Choice available(IntelInfoPlugin intel, String owner, String player) {
        if (intel == null || !player.equals(owner) || player.equals(host) || intel.isEnding() || intel.isEnded()) return null;
        var fleet = actorFleet.apply(player);
        if (fleet == null || !fleet.isAlive() || fleet.getBattle() != null) return null;
        var memory = sector.getMemoryWithoutUpdate();
        if (intel instanceof GACelestialObject scan && memory.get(CELESTIAL_REFERENCE) == scan
                && scan.getCurrentStage() == GACelestialObject.Stage.GO_TO_OBJECT
                && !memory.getBoolean("$gaCO_scanCompleted") && !memory.getBoolean("$gaCO_gaveScannerToPathers")) {
            String scanId = NativeCareerMissions.savedIdentity(sector, scan);
            if (scanId == null || AcademyCelestialPatrol.awaitingPayment(sector, scanId)) return null;
            var data = scan.getData(scan.getCurrentStage());
            if (data == null || data.important == null) return null;
            for (var mark : data.important) {
                if (mark != null && "$gaCO_object".equals(mark.flag) && mark.entity != null && mark.entity.isAlive()
                        && mark.entity.getMemoryWithoutUpdate().getBoolean(mark.flag)
                        && NativeCareerMissions.near(fleet, mark.entity)
                        && !CoopAcademyRuinsMission.adjacentThreat(fleet)) {
                    return new CareerBoard.Choice(SCAN, "在任务标记处使用观测仪器");
                }
            }
        }
        if (!(intel instanceof GAFindingCoureuse mission) || memory.get("$gaFC_ref") != mission
                || memory.getBoolean(SWITCHED) || sector.getImportantPeople() == null) return null;
        var baird = sector.getImportantPeople().getPerson(People.BAIRD);
        var academy = sector.getEntityById("station_galatia_academy");
        if (baird == null || academy == null || academy.getMarket() == null || baird.getMarket() != academy.getMarket()
                || !docked.test(player, academy.getMarket().getId()) || !NativeCareerMissions.near(fleet, academy)) return null;
        if (mission.getCurrentStage() == GAFindingCoureuse.Stage.INVESTIGATE_FIKENHILD) {
            return new CareerBoard.Choice(PROBES, "请拜尔德改为调查实验探测器");
        }
        if (mission.getCurrentStage() == GAFindingCoureuse.Stage.FOLLOW_THE_EXPERIMENTS) {
            return new CareerBoard.Choice(FIKENHILD, "请拜尔德改为调查菲肯希尔德");
        }
        return null;
    }

    NativeMissionChoice.NativeReply execute(String player, IntelInfoPlugin intel, String owner, String action) {
        if (!List.of(PROBES, FIKENHILD, SCAN).contains(action)) return null;
        var current = available(intel, owner, player);
        if (current == null || !current.id().equals(action)) return new NativeMissionChoice.NativeReply("任务阶段、执行者或位置已变化");
        var memory = sector.getMemoryWithoutUpdate();
        if (SCAN.equals(action)) {
            var mission = (GACelestialObject) intel;
            String id = NativeCareerMissions.savedIdentity(sector, mission);
            if (id == null || !AcademyResearchStanding.registered(sector, mission, id, player))
                return new NativeMissionChoice.NativeReply("学院观测的原委托与本人声望尚待核对");
            memory.set("$gaCO_scanCompleted", true);
            mission.checkStageChangesAndTriggers(null, null);
            AcademyResearchStanding.finish(sector, id, mission);
            return new NativeMissionChoice.NativeReply(mission.getCurrentStage() == GACelestialObject.Stage.COMPLETED
                    ? "原生任务已确认此次操作" : "已提交操作，等待原生任务核对");
        }
        Object expected;
        boolean probes = PROBES.equals(action);
        memory.set(SWITCHED, true);
        memory.set(probes ? PROBE_ROUTE : DIPLOMATIC_ROUTE, true);
        memory.unset(probes ? DIPLOMATIC_ROUTE : PROBE_ROUTE);
        expected = probes ? GAFindingCoureuse.Stage.FOLLOW_THE_EXPERIMENTS : GAFindingCoureuse.Stage.INVESTIGATE_FIKENHILD;
        var mission = (BaseHubMission) intel;
        mission.checkStageChangesAndTriggers(null, null);
        return new NativeMissionChoice.NativeReply(mission.getCurrentStage() == expected
                ? "原生任务已确认此次操作" : "已提交操作，等待原生任务核对");
    }
}
