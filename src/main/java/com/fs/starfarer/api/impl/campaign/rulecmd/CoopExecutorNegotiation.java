package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopStoryChainGate;
import coop.career.CoopCareerIntel;
import coop.compat.CoopNativeOptionConfirmation;
import coop.time.CoopMarketTradePolicy;
import coop.util.CoopLog;

import java.util.List;
import java.util.Map;

/** Preserves the exact native Executor negotiation and journals its shared truce after local success. */
public final class CoopExecutorNegotiation extends BaseCommandPlugin {
    private static final String TRIGGER = "DialogOptionSelected";
    private static final String PREPARING = "$preparingExecutor";
    private static final String DEMANDED = "$demandedExecutor";
    private static final String REMOVE_MODS = "$removeSpecialModifications";
    private static final ThreadLocal<InteractionDialogAPI> active = new ThreadLocal<>();

    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Misc.Token> params, Map<String, MemoryAPI> scopes) {
        if (ruleId == null || dialog == null || params.isEmpty() || scopes == null) return false;
        boolean stripped = "coopGuestExecutorNegotiateClean".equals(ruleId);
        if (!stripped && !"coopGuestExecutorNegotiateStock".equals(ruleId)) return false;
        String action = params.get(0).getString(scopes);
        if ("enter".equals(action)) return active.get() != dialog;
        if (!"negotiate".equals(action) || active.get() != null) return false;
        var sector = Global.getSector();
        String option = stripped ? "pk_executorSpecial" : "pk_executorInsist2";
        String original = stripped ? "pk_executorSpecialSel" : "pk_executorInsistSel2";
        if (sector == null || sector.getMemoryWithoutUpdate() == null || sector.getCampaignUI() == null
                || sector.getCampaignUI().getCurrentInteractionDialog() != dialog
                || !sector.getMemoryWithoutUpdate().getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)
                || !CoopMarketTradePolicy.nativeMarketPlugin(dialog.getPlugin()) || dialog.getPlugin().getMemoryMap() != scopes
                || dialog.getOptionPanel() == null || !dialog.getOptionPanel().hasOption(option)
                || !CoopNativeOptionConfirmation.canRelay(dialog.getOptionPanel(), option)) return false;
        var target = dialog.getInteractionTarget();
        if (!CoopMarketTradePolicy.isMarket(target)) return false;
        var officer = target.getActivePerson();
        var global = scopes.get(MemKeys.GLOBAL);
        var local = scopes.get(MemKeys.LOCAL);
        var player = scopes.get(MemKeys.PLAYER);
        if (officer == null || local == null || local != officer.getMemoryWithoutUpdate() || !option.equals(local.getString("$option"))
                || scopes.get(MemKeys.ENTITY) != target.getMemoryWithoutUpdate()
                || global != sector.getMemoryWithoutUpdate() || global.getBoolean(PREPARING) || local.getBoolean(DEMANDED)
                || player == null || player != sector.getPlayerMemoryWithoutUpdate() || player.getBoolean("$turnedInPlanetkiller")) return false;

        active.set(dialog);
        try {
            var stock = sector.getRules().getBestMatching(ruleId, TRIGGER, dialog, scopes);
            if (stock != null && original.equals(stock.getId())
                    && CoopCareerIntel.negotiateRecoveredPlanetkillerExecutor(sector, target, officer, stripped,
                    () -> FireBest.fire(ruleId, dialog, scopes, TRIGGER),
                    () -> global.getBoolean(PREPARING) && global.getExpire(PREPARING) >= 6.9f
                            && global.getExpire(PREPARING) <= 7.01f && local.getBoolean(DEMANDED)
                            && Boolean.toString(stripped).equals(local.getString(REMOVE_MODS)))) return true;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(getClass(), "Could not verify the original Executor negotiation", ex);
        } finally {
            active.remove();
        }
        dialog.getTextPanel().addPara("请等待房主核对原件和会谈地点，收到确认后再次选择谈判。");
        return false;
    }
}
