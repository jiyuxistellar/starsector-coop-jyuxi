package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.util.Misc;
import coop.career.CoopCareerIntel;
import coop.career.CoopGuestRemnantBounty;
import coop.net.CoopConnectionRole;
import coop.net.CoopNetPump;
import coop.session.CoopSessionState;
import coop.time.CoopMarketTradePolicy;
import coop.util.CoopLog;

import java.util.List;
import java.util.Map;

/** Observes the original offered and accepted Nexerelin contract in the same native dialog. */
public final class CoopGuestRemnantAcceptance extends BaseCommandPlugin {
    @Override public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Misc.Token> params,
                                     Map<String, MemoryAPI> scopes) {
        try {
            var sector = Global.getSector();
            var session = liveSession(sector);
            var ui = sector == null ? null : sector.getCampaignUI();
            if (session == null || ui == null || ui.getCurrentInteractionDialog() != dialog || dialog == null
                    || scopes == null || !CoopMarketTradePolicy.nativeMarketPlugin(dialog.getPlugin())
                    || dialog.getPlugin().getMemoryMap() != scopes) return false;
            var target = dialog.getInteractionTarget();
            if (!CoopMarketTradePolicy.isMarket(target)) return false;
            var contact = target.getActivePerson();
            var local = scopes.get(MemKeys.LOCAL);
            if (contact == null || !"nex_dissonant".equals(contact.getId()) || local == null
                    || local != contact.getMemoryWithoutUpdate() || !"nex_remcb".equals(local.getString("$missionId"))
                    || scopes.get(MemKeys.ENTITY) != target.getMemoryWithoutUpdate()
                    || !(local.get(BaseMissionHub.KEY) instanceof BaseMissionHub hub) || hub.getPerson() != contact
                    || !(local.get("$nex_remcb_ref") instanceof BaseCustomBounty contract)
                    || !CoopGuestRemnantBounty.nativeContract(contract) || contract.getPerson() != contact) return false;
            if ("eligible".equals(params.get(0).getString(scopes))) {
                return contract.getCurrentStage() == null
                        && hub.getOfferedMissions().stream().anyMatch(mission -> mission == contract);
            }
            if (!"accepted".equals(params.get(0).getString(scopes)) || sector.getClock() == null
                    || sector.getIntelManager() == null || sector.getIntelManager().getIntel().stream().noneMatch(intel -> intel == contract))
                return false;
            if (session.role() == CoopConnectionRole.HOST) {
                CoopCareerIntel.recordNativeRemnantAcceptance(sector, contract);
            } else {
                CoopGuestRemnantBounty.accepted(sector.getPersistentData(), session.remotePlayerId(), session.localPlayerId(),
                        contract, sector.getClock().getTimestamp());
            }
            return true;
        } catch (RuntimeException | LinkageError failure) {
            CoopLog.warn(getClass(), "Coop could not observe an original Remnant bounty", failure);
            return false;
        }
    }

    private static CoopSessionState liveSession(SectorAPI sector) {
        var scripts = sector == null ? null : sector.getTransientScripts();
        if (scripts == null) return null;
        for (var script : scripts) {
            if (script instanceof CoopNetPump pump && pump.gameplaySessionActiveForBridge()) {
                var session = pump.sessionStateForBridge();
                if (session.role() != CoopConnectionRole.NONE && session.lobbyReleased()) return session;
            }
        }
        return null;
    }
}
