package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.intel.AnalyzeEntityMissionIntel;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.DeliveryMissionIntel;
import com.fs.starfarer.api.impl.campaign.intel.events.BaseEventIntel;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import java.util.Map;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/** Native Intel fields captured before the scan reconciles custody and bounty ownership. */
record NativeMissionObservation(String stage, String state, String title, String detail, String target,
                                NativeStorySchema.Schema schema, AnalyzeEntityMissionIntel sensor, List<String> crisisPages) {
    static NativeMissionObservation read(SectorAPI sector, IntelInfoPlugin intel, String type, int group)
            throws ReflectiveOperationException {
        var schema = NativeStorySchema.schema(type);
        String stage = intel instanceof BaseHubMission mission && mission.getCurrentStage() instanceof Enum<?> nativeStage
                ? nativeStage.name() : "";
        var sensor = NativeSensorTask.exact(intel) ? (AnalyzeEntityMissionIntel) intel : null;
        if (sensor != null && sensor.getPlayerVisibleTimestamp() == null) return null;
        if (sensor != null) stage = sensor.getMissionState().name();
        if (NativeLegacyFreight.exact(intel)) stage = ((DeliveryMissionIntel) intel).getMissionState().name();
        String state = status(stage, intel.isEnded() || intel.isEnding());
        if (sensor != null && "POSTED".equals(stage) && !intel.isEnding() && !intel.isEnded()) state = "可接取";
        String title = schema == null ? intel.getSmallDescriptionTitle() : schema.name();
        if (title == null || title.isBlank()) title = type.substring(type.lastIndexOf('.') + 1);
        var site = intel.getMapLocation(null);
        String location = site == null ? "" : Objects.toString(site.getName(), "");
        String target = tokenId(site);
        if (NativeSmugglingShipment.exact(intel)) target=NativeSmugglingShipment.destination(
                (com.fs.starfarer.api.impl.campaign.missions.SmugglingMission)intel);
        String detail = stage + (location.isEmpty() ? "" : " · " + location);
        String exploration = NativeExplorationSites.detail(intel);
        if (!exploration.isEmpty()) detail += " · " + exploration;
        if (intel instanceof BaseEventIntel event) detail += " · " + event.getProgress() + " / " + event.getMaxProgress();
        List<String> pages = List.of();
        if (group == 8) {
            var danger = crisis(sector, intel);
            if (!danger.detail().isEmpty()) detail += " · " + danger.detail();
            if (!danger.market().isEmpty()) target = danger.market();
            pages = danger.pages();
        }
        return new NativeMissionObservation(stage, state, title, detail, target, schema, sensor, pages);
    }

    private static NativeCrisisStatus.Status crisis(SectorAPI sector, IntelInfoPlugin intel) throws ReflectiveOperationException {
        var memory = sector.getMemoryWithoutUpdate();
        Object manager = memory == null ? null : memory.get(RouteManager.KEY);
        return NativeCrisisStatus.inspect(intel, manager instanceof RouteManager routes ? routes : null);
    }

    String identity(IntelInfoPlugin intel, String id, Map<String, String> saved,
                    Function<NativeStorySchema.Scope, MemoryAPI> memory) {
        String fingerprint = sensor == null ? "" : CareerBoard.hash(stage + "|" + tokenId(sensor.getEntity()));
        if (schema == null) return fingerprint;
        return NativeStorySchema.rememberIdentity(saved, id, schema.identity(memory, intel));
    }

    private static String tokenId(SectorEntityToken token) {
        return token == null ? "" : Objects.toString(token.getId(), "");
    }

    static String status(String stage, boolean ending) {
        if (stage.contains("FAIL")) return "失败";
        if (stage.contains("ABANDON") || stage.contains("CANCEL")) return "已取消";
        if (stage.equals("COMPLETED") || stage.equals("SUCCESS") || stage.equals("SUCCEEDED")) return "完成";
        return ending ? "已结束" : "进行中";
    }
}
