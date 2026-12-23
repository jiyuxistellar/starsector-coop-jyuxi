package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.intel.AnalyzeEntityMissionIntel;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.DeliveryMissionIntel;
import com.fs.starfarer.api.impl.campaign.missions.ProcurementMission;
import coop.career.CareerBoard.Choice;
import coop.career.CareerBoard.Card;
import coop.career.NativeMissionChoice.NativeReply;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Function;

/** Routes offers and operations through the native contract that owns the assignment and its receipts. */
record NativeContractMissions(NativeSensorTask sensor, NativeProcurementHandoff procurement, NativeLegacyFreight freight,
                           Function<String, CampaignFleetAPI> fleet, BiPredicate<String, String> docked) {
    enum Kind { NONE, SENSOR, PROCUREMENT, FREIGHT }

    static Kind kind(IntelInfoPlugin intel) {
        if (NativeSensorTask.exact(intel)) return Kind.SENSOR;
        if (NativeProcurementHandoff.exact(intel)) return Kind.PROCUREMENT;
        if (NativeLegacyFreight.exact(intel)) return Kind.FREIGHT;
        return Kind.NONE;
    }

    void addChoices(Kind kind, IntelInfoPlugin intel, String id, String player, List<Choice> choices) {
        switch (kind) {
            case SENSOR -> {
                var mission = (AnalyzeEntityMissionIntel) intel;
                var actor = fleet.apply(player);
                if (sensor.canAccept(player, actor, mission, id)) choices.add(new Choice(NativeSensorTask.ACCEPT, "接取原生传感器分析委托"));
                choices.addAll(sensor.choices(mission, id, player, actor));
            }
            case PROCUREMENT -> choices.addAll(procurement.choices((ProcurementMission) intel, id, player,
                    fleet.apply(player), market -> docked.test(player, market)));
            case FREIGHT -> choices.addAll(freight.choices((DeliveryMissionIntel) intel, id, player,
                    fleet.apply(player), market -> docked.test(player, market)));
            case NONE -> { }
        }
    }

    String version(Kind kind, String id) {
        return switch (kind) {
            case SENSOR -> sensor.version(id);
            case PROCUREMENT -> procurement.version(id);
            case FREIGHT -> freight.version(id);
            case NONE -> "";
        };
    }

    String note(Kind kind, String id) {
        return switch (kind) {
            case SENSOR -> sensor.note(id);
            case PROCUREMENT -> procurement.note(id);
            case FREIGHT -> freight.note(id);
            case NONE -> "";
        };
    }
    NativeReply execute(String player, Card card, String choice, IntelInfoPlugin intel) {
        if (NativeSensorTask.ACCEPT.equals(choice)) {
            return new NativeReply(NativeSensorTask.exact(intel) && sensor.accept(player, fleet.apply(player), (AnalyzeEntityMissionIntel) intel, card.id())
                    ? "原生传感器分析委托已接取" : "原生传感器分析委托不可接取");
        }
        if (sensor.handles(choice)) {
            return new NativeReply(NativeSensorTask.exact(intel)
                    ? sensor.execute((AnalyzeEntityMissionIntel) intel, card.id(), player, fleet.apply(player), choice)
                    : "委托已结束");
        }
        if (procurement.handles(choice)) {
            return new NativeReply(NativeProcurementHandoff.exact(intel)
                    ? procurement.act((ProcurementMission) intel, card.id(), player, fleet.apply(player),
                            market -> docked.test(player, market), choice)
                    : "采购委托已结束");
        }
        if (freight.handles(choice)) {
            return new NativeReply(NativeLegacyFreight.exact(intel)
                    ? freight.act((DeliveryMissionIntel) intel, card.id(), player, fleet.apply(player),
                            market -> docked.test(player, market), choice)
                    : "货运合同已结束");
        }
        if (!"TAKE".equals(choice) && !"RELEASE".equals(choice)) return null;
        return switch (kind(intel)) {
            case PROCUREMENT -> new NativeReply("该原版采购必须通过采购转交结算");
            case FREIGHT -> new NativeReply("该原版货运必须通过封存货物转交");
            case SENSOR -> new NativeReply("该原生委托的归属以接取记录为准");
            case NONE -> null;
        };
    }
}
