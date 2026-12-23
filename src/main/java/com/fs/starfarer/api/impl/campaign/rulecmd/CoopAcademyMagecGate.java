package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.JumpPointAPI.JumpDestination;
import com.fs.starfarer.api.campaign.listeners.ListenerUtil;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.GateCMD;
import com.fs.starfarer.api.util.Misc;
import coop.career.CoopCareerIntel;
import coop.util.CoopLog;

import java.util.List;
import java.util.Map;

/** Temporary Janus transit uses the original gate fuel cost and the regular gate transition. */
public final class CoopAcademyMagecGate extends BaseCommandPlugin {
    @Override public boolean execute(String rule, InteractionDialogAPI dialog, List<Misc.Token> params,
                                     Map<String, MemoryAPI> scopes) {
        var sector = Global.getSector();
        if (sector == null || dialog == null || params.size() != 1) return false;
        var origin = dialog.getInteractionTarget();
        var mode = params.get(0).getString(scopes);
        if ("scanAvailable".equals(mode)) return CoopCareerIntel.magecScan(sector, origin, false);
        if ("scan".equals(mode)) {
            if (CoopCareerIntel.magecScan(sector, origin, true)) {
                dialog.getTextPanel().addPara("已提交原星门的扫描记录。确认后重新打开星门即可跃迁。");
                dialog.dismiss();
            } else dialog.getTextPanel().addPara("正在核对原星门和本人的扫描资格。");
            return true;
        }
        if ("reserved".equals(mode)) {
            var local = scopes.get(MemKeys.LOCAL);
            var option = local == null ? null : local.getString("$option");
            if (!"gaATG_MagecGateJanus".equals(option) && !"gaATG_magecGateUse2".equals(option)) return false;
            return sector.getMemoryWithoutUpdate().getBoolean("$coopIsGuest") || CoopCareerIntel.holdsGuestKantaNegotiation(sector);
        }
        var destination = CoopCareerIntel.magecDestination(sector, origin);
        if ("available".equals(mode)) return destination != null;
        if (!"select".equals(mode) || destination == null) {
            dialog.getTextPanel().addPara("雅努斯通行尚未核实。请重新接触原任务星门。");
            return false;
        }
        var fleet = sector.getPlayerFleet();
        var cargo = fleet.getCargo();
        if (cargo == null || fleet.isInHyperspaceTransition()) return false;
        int cost = GateCMD.computeFuelCost(destination);
        if (cost < 0 || (int) cargo.getFuel() < cost) {
            dialog.getTextPanel().addPara("本次跃迁需要 " + cost + " 单位燃料。");
            return false;
        }
        cargo.removeFuel(cost);
        dialog.dismiss();
        sector.setPaused(false);
        try {
            sector.doHyperspaceTransition(fleet, origin, new JumpDestination(destination, null), 2f);
        } catch (RuntimeException | LinkageError interrupted) {
            CoopLog.warn(getClass(), "Could not start the original Magec gate transition", interrupted);
            if (!fleet.isInHyperspaceTransition() && fleet.getContainingLocation() != destination.getContainingLocation()) {
                cargo.addFuel(cost);
                if (sector.getCampaignUI() != null) sector.getCampaignUI().addMessage("未能启动跃迁，已返还本次燃料。");
                return false;
            }
        }
        CoopCareerIntel.recordMagecDeparture(sector, origin, destination);
        float distance = Misc.getDistanceLY(destination, origin);
        ((GateEntityPlugin) origin.getCustomPlugin()).showBeingUsed(distance);
        ((GateEntityPlugin) destination.getCustomPlugin()).showBeingUsed(distance);
        ListenerUtil.reportFleetTransitingGate(fleet, origin, destination);
        return true;
    }
}
