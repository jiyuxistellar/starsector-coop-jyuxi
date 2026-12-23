package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import exerelin.campaign.intel.missions.BuildStation;

import java.lang.invoke.VarHandle;
import java.util.LinkedHashMap;
import java.util.Map;

/** Saves the original builder and cargo balances before moving a guest's materials. */
final class NexStationDelivery {
    private static final VarHandle TARGET = NexMissionSite.field(BuildStation.class, "target", SectorEntityToken.class);
    private static final String PREFIX = "$coop_nexStationDelivery_v1_";

    private NexStationDelivery() {}

    static boolean prepare(SectorAPI sector, BuildStation mission, String transaction, Map<String,Integer> costs) {
        if (!(NexMissionSite.BUILDER.get(mission) instanceof CampaignFleetAPI builder)
                || !(TARGET.get(mission) instanceof SectorEntityToken target) || builder.getCargo() == null
                || ordered(builder, target)) return false;
        var before = new LinkedHashMap<String,Float>();
        costs.forEach((item, ignored) -> before.put(item, builder.getCargo().getCommodityQuantity(item)));
        if (before.values().stream().anyMatch(quantity -> !Float.isFinite(quantity) || quantity < 0)) return false;
        var receipt = new LinkedHashMap<String,Object>();
        receipt.put("mission", mission);
        receipt.put("builder", builder);
        receipt.put("target", target);
        receipt.put("before", before);
        receipt.put("costs", new LinkedHashMap<>(costs));
        sector.getMemoryWithoutUpdate().set(PREFIX + transaction, receipt);
        return true;
    }

    @SuppressWarnings("unchecked")
    static boolean resume(SectorAPI sector, BuildStation mission, String transaction) {
        if (mission.getCurrentStage() != BuildStation.Stage.DELIVER
                || !(NexMissionSite.BUILDER.get(mission) instanceof CampaignFleetAPI builder)
                || !(TARGET.get(mission) instanceof SectorEntityToken target) || !builder.isAlive()
                || builder.getMemoryWithoutUpdate().get("$nex_buildStation_ref") != mission || builder.getBattle() != null)
            return false;
        if (ordered(builder, target)) return true;
        if (!(sector.getMemoryWithoutUpdate().get(PREFIX + transaction) instanceof Map<?,?> saved)
                || saved.get("mission") != mission || saved.get("builder") != builder || saved.get("target") != target)
            return false;
        var receipt = (Map<String,Object>) saved;
        var cargo = builder.getCargo();
        var before = (Map<String,Float>) receipt.get("before");
        var costs = (Map<String,Integer>) receipt.get("costs");
        if (cargo == null || !costs.equals(NexMissionSite.materials(mission))) return false;
        boolean supplied = Boolean.TRUE.equals(receipt.get("supplied"));
        for (var entry : costs.entrySet()) {
            var item = entry.getKey();
            float baseline = before.get(item);
            float current = cargo.getCommodityQuantity(item);
            if (current != baseline + entry.getValue() && (supplied || current != baseline)) return false;
        }
        for (var entry : costs.entrySet()) {
            var item = entry.getKey();
            float baseline = before.get(item);
            if (cargo.getCommodityQuantity(item) == baseline) cargo.addCommodity(item, entry.getValue());
            if (cargo.getCommodityQuantity(item) != baseline + entry.getValue()) return false;
        }
        receipt.put("supplied", true);
        mission.orderBuild();
        return ordered(builder, target);
    }

    private static boolean ordered(CampaignFleetAPI builder, SectorEntityToken target) {
        var assignment = builder.getCurrentAssignment();
        if (assignment == null || assignment.getAssignment() != FleetAssignment.HOLD
                || assignment.getTarget() != target) return false;
        var completion = assignment.getOnCompletion();
        return completion != null && completion.getClass().getEnclosingClass() == BuildStation.class;
    }

    static void clear(SectorAPI sector, String transaction) {
        sector.getMemoryWithoutUpdate().unset(PREFIX + transaction);
    }
}
