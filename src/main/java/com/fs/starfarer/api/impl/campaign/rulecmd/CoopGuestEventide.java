package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc;
import coop.career.CoopCareerIntel;
import coop.util.CoopLog;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Intercepts the stock selections and the real SOEDuelFinished event from the native delegate. */
public final class CoopGuestEventide extends BaseCommandPlugin {
    private static final String SELECTED = "DialogOptionSelected";
    private static final String DUEL_FINISHED = "SOEDuelFinished";
    private static final String START = "soe_duelStart";
    private static final Map<String, Set<String>> STOCK = Map.of(
            START, Set.of("soeDuelStart", "soeDuelStartSkilled"),
            "soe_deleteInvite", Set.of("soeDeleteInvite"),
            "soe_arriveAttendNever", Set.of("soeDeleteInviteNever"),
            "soe_danceEscapeEnd", Set.of("soeDanceEscapeEnd"),
            "soe_duelPrepLeaveEnd", Set.of("soeDuelPrepLeaveEnd"),
            "soe_fightWinPrevail", Set.of("soeFightWinPrevail"),
            "soe_fightLoseLeave", Set.of("soeFightLoseLeave"));
    private static final ThreadLocal<InteractionDialogAPI> active = new ThreadLocal<>();

    public static boolean runsStock(InteractionDialogAPI dialog) { return dialog != null && active.get() == dialog; }

    @Override public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Misc.Token> params,
                                     Map<String, MemoryAPI> scopes) {
        if (dialog == null || ruleId == null || params.isEmpty() || scopes == null) return false;
        String action = params.get(0).getString(scopes);
        String option = params.size() > 1 ? params.get(1).getString(scopes) : null;
        if ("acceptBar".equals(action)) {
            if (!CoopCareerIntel.acceptGuestEventideBar(Global.getSector(), dialog, scopes)) {
                dialog.getTextPanel().addPara("暂时无法登记邀请，请确认联机和本人委任后再试。");
                return false;
            }
            new EndConversation().execute(ruleId, dialog, Misc.tokenize("DO_NOT_FIRE"), scopes);
            new RestoreSavedVisual().execute(ruleId, dialog, List.of(), scopes);
            dialog.getOptionPanel().clearOptions();
            dialog.getOptionPanel().addOption("返回酒馆", "soe_meetCaspianEnd");
            return true;
        }
        if ("intercept".equals(action)) return option != null && STOCK.containsKey(option) && !runsStock(dialog);
        if ("interceptResult".equals(action)) return !runsStock(dialog);
        boolean result = "result".equals(action);
        if (active.get() != null || !result && (!"select".equals(action) || option == null || !STOCK.containsKey(option))) return false;
        var sector = Global.getSector();
        if (sector == null || sector.getRules() == null) return false;
        String trigger = result ? DUEL_FINISHED : SELECTED;
        Set<String> expected;
        if (result) {
            String original = CoopCareerIntel.guestEventideDuelResult(sector, dialog, scopes);
            if (original.isEmpty()) return false;
            expected = Set.of(original);
        } else {
            if (CoopCareerIntel.blocksNativeStoryChoice(sector, dialog, scopes, option)) return false;
            expected = STOCK.get(option);
        }
        active.set(dialog);
        try {
            var stock = sector.getRules().getBestMatching(ruleId, trigger, dialog, scopes);
            if (stock == null || !expected.contains(stock.getId())) return false;
            BooleanSupplier runStock = () -> FireBest.fire(ruleId, dialog, scopes, trigger);
            return result ? CoopCareerIntel.runGuestEventideResult(sector, dialog, scopes, runStock)
                    : CoopCareerIntel.runGuestEventideSelection(sector, dialog, scopes, option, runStock);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(getClass(), "Could not verify the original Eventide dialog transition", ex);
            return false;
        } finally {
            active.remove();
        }
    }
}
