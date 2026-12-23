package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.missions.ANewHope;
import coop.net.CoopJson;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Function;

import static coop.compat.CoopNexCommandLedger.json;

/** Native Volturn passenger delivery. The patrol surrender is a different outcome and cannot earn this fee. */
final class VolturnPassage {
    private static final String DELIVER = "DELIVER_VOLTURN_PASSENGERS";
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Function<String, CampaignFleetAPI> fleets;
    private final BiPredicate<String, String> docked;
    private final Map<String, String> pending;
    private final VolturnInterception interception;

    VolturnPassage(SectorAPI sector, String host, CareerTransfers transfers,
                   Function<String, CampaignFleetAPI> fleets, BiPredicate<String, String> docked) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        this.fleets = fleets;
        this.docked = docked;
        pending = CareerBoard.table(sector.getPersistentData(), "volturnDelivery");
        interception = new VolturnInterception(sector,transfers);
    }

    boolean processing(String id) { return pending.containsKey(id); }
    boolean locked(String id) { return interception.locked(id); }
    boolean reservedForGuest(String id) { return interception.reservedForGuest(id, host); }
    boolean assignedTo(String id, String owner) { return interception.assignedTo(id, owner); }
    boolean assign(String id, ANewHope mission, String actor) { return interception.assign(id,mission,actor); }
    boolean release(String id, ANewHope mission, String actor) { return interception.release(id, mission, actor); }
    boolean reviewable(String id, String actor) { return interception.reviewable(id, actor); }
    void recheck(String id, ANewHope mission) { interception.recheck(id, mission); }

    List<CareerBoard.Choice> fieldChoices(String id,Object mission,String actor) { return interception.choices(id,mission,actor); }

    CareerBoard.Choice available(String id, IntelInfoPlugin intel, String owner, String player) {
        if (!(intel instanceof ANewHope mission) || !player.equals(owner) || player.equals(host) || processing(id) || interception.pending(id)
                || mission.getCurrentStage() != ANewHope.Stage.GO_TO_VOLTURN || mission.isEnding() || mission.isEnded()) return null;
        var mem = sector.getMemoryWithoutUpdate();
        if (mem.get("$anh_ref") != mission || mem.getBoolean("$anh_handedOverEveryone") || mem.getBoolean("$anh_completed")
                || mem.getBoolean("$anh_deliveredKid") || mem.getBoolean("$anh_deliveredBoth")) return null;
        var market = sector.getEconomy().getMarket("volturn");
        var fleet = fleets.apply(player);
        if (fleet == null || fleet.getBattle() != null || !fleet.isAlive() || market == null || !market.isInEconomy()
                || !market.getMemoryWithoutUpdate().getBoolean("$anh_tookTheJob") || !docked.test(player, market.getId())
                || !NativeCareerMissions.near(fleet, market.getPrimaryEntity()) || market.getFaction().isHostileTo(fleet.getFaction())) return null;
        return new CareerBoard.Choice(DELIVER, mem.getBoolean("$anh_handedOverRobedMan") ? "送孩子与机器人抵达伏尔图恩" : "送乘客抵达伏尔图恩");
    }

    NativeMissionChoice.NativeReply execute(String id, IntelInfoPlugin intel, String owner, String player, String action) {
        var patrolChoice=interception.choose(id,intel,player,action);
        if (patrolChoice!=null) return patrolChoice;
        if (!DELIVER.equals(action)) return null;
        if (available(id, intel, owner, player) == null)
            return new NativeMissionChoice.NativeReply("乘客、执行权或停靠状态已变化");
        var mem = sector.getMemoryWithoutUpdate();
        int fee = mem.getBoolean("$anh_chargeMore") ? 17000 : 10000;
        String delivered = mem.getBoolean("$anh_handedOverRobedMan") ? "$anh_deliveredKid" : "$anh_deliveredBoth";
        pending.put(id, json(Map.of("actor", player, "fee", fee, "delivered", delivered)));
        finish(id, (ANewHope) intel);
        return new NativeMissionChoice.NativeReply(pending.containsKey(id) ? "已登记交付，等待原生结局" : "乘客已送达，本人报酬已登记");
    }

    void reconcile(Map<String, IntelInfoPlugin> identities) {
        interception.advance(identities);
        for (String id : List.copyOf(pending.keySet())) {
            if (identities.get(id) instanceof ANewHope mission) finish(id, mission);
        }
    }

    private void finish(String id, ANewHope mission) {
        var data = CoopJson.parseObject(pending.get(id));
        String delivered = (String) data.get("delivered");
        var mem = sector.getMemoryWithoutUpdate();
        if (mem.getBoolean("$anh_handedOverEveryone")) return;
        if (mission.getCurrentStage() == ANewHope.Stage.GO_TO_VOLTURN && mem.get("$anh_ref") == mission) {
            mem.set(delivered, true);
            mem.set("$anh_completed", true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (mission.getCurrentStage() != ANewHope.Stage.COMPLETED || !mem.getBoolean(delivered)) return;
        transfers.queue(new CareerTransfers.Effect("volturn." + id, (String) data.get("actor"), "CREDITS", "", "",
                ((Number) data.get("fee")).intValue()));
        mem.unset("$anh_chargeMore");
        pending.remove(id);
    }
}
