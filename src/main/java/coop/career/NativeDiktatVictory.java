package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.util.Misc;
import coop.compat.CoopNativeOptionConfirmation;
import java.util.List;

/** The first Lion's Guard patrol has one stock victory rule with two campaign effects. */
public final class NativeDiktatVictory {
    static final String TRIGGER = "GAPZGoAwayTrigger";
    private static final String RECEIPT = "$coopDiktatVictoryWithdrawalV1";
    private static final String SCENE = "$coopDiktatVictorySceneV1";
    private static final String PURSUIT = "$coopDiktatVictoryPursuitV1";
    enum Menu { PURSUE, WITHDRAW }

    static void markScene(CampaignFleetAPI fleet, String target, String round) {
        fleet.getMemoryWithoutUpdate().set(SCENE, scene(target, round));
    }
    static void markPursuit(CampaignFleetAPI fleet, String target, String round) {
        fleet.getMemoryWithoutUpdate().set(PURSUIT, scene(target, round));
    }
    private static String scene(String target, String round) {
        return coop.compat.CoopNexCommandLedger.json(List.of(target, round));
    }

    /** Keeps stock rules on unrelated NPCs closed. Only this exact prepared primary may have the live trigger. */
    public static boolean pursuitContext(CampaignFleetAPI fleet, String target, String round, boolean requireOffer) {
        var memory = fleet.getMemoryWithoutUpdate();
        if (memory == null) return false;
        int state = triggerState(fleet);
        if (!memory.contains(SCENE)) return state == 0;
        String expected = scene(target, round);
        if (!expected.equals(memory.get(SCENE))) return state == 0;
        return state == 1 && !memory.contains(RECEIPT) && (!requireOffer || expected.equals(memory.get(PURSUIT)));
    }

    private static String receipt(NativeDiktatEncounter.Order order) {
        return coop.compat.CoopNexCommandLedger.json(order.wire());
    }

    static void observedWithdrawal(CampaignFleetAPI fleet, NativeDiktatEncounter.Order order) {
        fleet.getMemoryWithoutUpdate().set(RECEIPT, receipt(order));
    }

    static boolean stockRule(org.json.JSONArray rules) throws org.json.JSONException {
        boolean found = false;
        for (int i = 0; i < rules.length(); i++) {
            var row = rules.getJSONObject(i);
            if (!TRIGGER.equals(row.optString("trigger"))) continue;
            if (found || !TRIGGER.equals(row.optString("id"))
                    || !row.optString("conditions").isBlank() || !row.optString("options").isBlank()
                    || !row.optString("script").lines().map(String::strip).filter(line -> !line.isEmpty()).toList()
                            .equals(List.of("MakeOtherFleetImportant gaPZ false", "MakeOtherFleetGoAway true"))) return false;
            found = true;
        }
        return found;
    }

    static boolean loadedRule() {
        try {
            return stockRule(Global.getSettings().getMergedSpreadsheetData("id", "data/campaign/rules.csv"));
        } catch (java.io.IOException | org.json.JSONException | RuntimeException failure) {
            return false;
        }
    }

    /** -1 indicates a different interaction or additional defeat scripts. */
    static int triggerState(CampaignFleetAPI fleet) {
        var memory = fleet.getMemoryWithoutUpdate();
        if (memory == null || memory.contains(MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN)) return -1;
        var triggers = Misc.getDefeatTriggers(fleet, false);
        if (triggers == null || triggers.isEmpty()) return 0;
        return triggers.equals(List.of(TRIGGER)) ? 1 : -1;
    }

    static boolean install(CampaignFleetAPI fleet, String sourceMarket) {
        int state = triggerState(fleet);
        if (state < 0 || fleet.getAI() == null) return false;
        var memory = fleet.getMemoryWithoutUpdate();
        String source = memory.getString(MemFlags.MEMORY_KEY_SOURCE_MARKET);
        if (fleet.getBattle() != null && !coop.compat.CoopFleetInteractionDialogWrapper.unstartedContact(Global.getSector(), fleet))
            return state == 1 && sourceMarket.equals(source);
        if (source != null && !sourceMarket.equals(source)) return false;
        if (source == null) memory.set(MemFlags.MEMORY_KEY_SOURCE_MARKET, sourceMarket);
        if (state == 0) Misc.addDefeatTrigger(fleet, TRIGGER);
        return triggerState(fleet) == 1;
    }

    static Menu observe(CampaignFleetAPI fleet, SectorEntityToken source, InteractionDialogAPI dialog) {
        if (dialog == null || dialog.getInteractionTarget() != fleet || dialog.getOptionPanel() == null) return null;
        var options = dialog.getOptionPanel();
        if (triggerState(fleet) == 1 && options.hasOption(OptionId.PURSUE) && CoopNativeOptionConfirmation.canRelay(options, OptionId.PURSUE))
            return Menu.PURSUE;
        return triggerState(fleet) == 0 && options.hasOption(OptionId.CONTINUE_FROM_VICTORY_TRIGGERS)
                && returning(fleet, source) ? Menu.WITHDRAW : null;
    }

    static boolean returning(CampaignFleetAPI fleet, SectorEntityToken source) {
        var assignment = fleet.getCurrentAssignment();
        return source != null && assignment != null && assignment.getTarget() == source
                && Misc.isFleetReturningToDespawn(fleet);
    }

    /** Replays only the two effects of the checked rule on the other campaign's exact recipient. */
    static boolean apply(CampaignFleetAPI fleet, SectorEntityToken source, NativeDiktatEncounter.Order order, boolean ownerCopy) {
        var memory = fleet.getMemoryWithoutUpdate();
        Object previous = memory.get(RECEIPT);
        if (previous != null) return previous.equals(receipt(order)) && finishWithdrawal(fleet);
        if (source == null || !fleet.isAlive() || fleet.isDespawning() || fleet.getBattle() != null
                || fleet.isInHyperspaceTransition() || Misc.getSourceMarket(fleet) == null
                || Misc.getSourceMarket(fleet).getPrimaryEntity() != source) return false;
        int state = triggerState(fleet);
        if (state < 0 || state == 0 && !ownerCopy) return false;
        Misc.makeUnimportant(fleet, "gaPZ");
        if (fleet.getAI() != null) fleet.getAI().setActionTextOverride(null);
        if (fleet.getAI() instanceof ModularFleetAIAPI ai && ai.getTacticalModule() != null)
            ai.getTacticalModule().forceTargetReEval();
        Misc.giveStandardReturnToSourceAssignments(fleet, true);
        if (!returning(fleet, source)) return false;
        observedWithdrawal(fleet, order);
        return finishWithdrawal(fleet);
    }

    private static boolean finishWithdrawal(CampaignFleetAPI fleet) {
        int state = triggerState(fleet);
        if (state != 1) return state == 0;
        Misc.removeDefeatTrigger(fleet, TRIGGER);
        return triggerState(fleet) == 0;
    }

    private NativeDiktatVictory() {}
}
