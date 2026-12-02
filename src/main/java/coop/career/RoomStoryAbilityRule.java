package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.rulecmd.BaseCommandPlugin;
import com.fs.starfarer.api.impl.campaign.rulecmd.FireBest;
import com.fs.starfarer.api.util.Misc.Token;
import coop.campaign.CoopStoryChainGate;

import java.util.List;
import java.util.Map;

/** Observe the actual stock grant, including the branch in which the player inspects the chip early. */
public final class RoomStoryAbilityRule extends BaseCommandPlugin {
    private static final String TRIGGER = "DialogOptionSelected";
    private static final ThreadLocal<Boolean> INSIDE_STOCK = new ThreadLocal<>();
    private static final Map<String, String> RULES = Map.of(
            "gaTJ_haveTJ", "gaTJPlanetContactHaveTJ",
            "gaTJ_investigateChip2", "gaTJinvestigateChip2",
            "aseb_accept", "asebGivePlayerNDetectorOnAccept");

    @Override public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params, Map<String, MemoryAPI> scopes) {
        if (Boolean.TRUE.equals(INSIDE_STOCK.get()) || dialog == null || scopes == null || params.size() != 1) return false;
        var local = scopes.get(MemKeys.LOCAL);
        String option = local == null ? null : local.getString("$option");
        if (option == null || !RULES.containsKey(option)) return false;
        var sector = Global.getSector();
        if (sector == null || sector.getRules() == null || sector.getMemoryWithoutUpdate() == null
                || sector.getMemoryWithoutUpdate().getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)
                || !(dialog.getPlugin() instanceof RuleBasedInteractionDialogPluginImpl plugin)
                || plugin.getMemoryMap() != scopes) return false;
        INSIDE_STOCK.set(true);
        try {
            var stock = sector.getRules().getBestMatching(null, TRIGGER, dialog, scopes);
            if (stock == null || !RULES.get(option).equals(stock.getId())) return false;
            String action = params.get(0).getString(scopes);
            if ("matches".equals(action)) return true;
            if (!"observe".equals(action) || !FireBest.fire(null, dialog, scopes, TRIGGER)) return false;
            var character = sector.getCharacterData();
            String granted = "aseb_accept".equals(option) ? Abilities.GRAVITIC_SCAN : Abilities.TRANSVERSE_JUMP;
            if (character != null && character.getAbilities() != null && character.getAbilities().contains(granted)) {
                RoomStoryUnlocks.record(sector.getPersistentData(), granted);
            }
            return true;
        } finally {
            INSIDE_STOCK.remove();
        }
    }
}
