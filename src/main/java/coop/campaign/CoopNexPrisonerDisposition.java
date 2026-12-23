package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.rulecmd.FireAll;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_PrisonerAction;
import com.fs.starfarer.api.util.Misc;
import coop.career.CoopCareerIntel;
import coop.compat.CoopNexerelinCompat;
import coop.config.CoopNexVersions;
import exerelin.utilities.NexConfig;
import exerelin.utilities.NexUtilsFaction;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Use the native local prisoner, wallet and stats, isolating standing earned by a guest. */
public final class CoopNexPrisonerDisposition {
    private static final Set<String> OPTIONS = Set.of("exerelinPrisonerRansom", "exerelinPrisonerRepatriate", "exerelinPrisonerSellSlave");

    private CoopNexPrisonerDisposition() { }

    public static boolean handles(SectorAPI sector, String input) {
        if (input == null || !OPTIONS.contains(input) || CoopCareerIntel.activeLocalPlayer(sector) == null
                || Global.getSettings() == null) return false;
        var nex = CoopNexerelinCompat.inspect(Global.getSettings().getModManager());
        return nex.enabled() && nex.dependenciesPresent() && "0.12.2d".equals(CoopNexVersions.identity(nex.nexerelin().version()));
    }

    public static boolean perform(SectorAPI sector, InteractionDialogAPI dialog, Map<String,MemoryAPI> scopes, String option) {
        if (!handles(sector, option) || dialog == null || scopes == null) return false;
        var local = scopes.get(MemKeys.LOCAL);
        var target = dialog.getInteractionTarget();
        var market = target == null ? null : target.getMarket();
        var faction = market == null ? null : market.getFaction();
        var fleet = sector.getPlayerFleet();
        if (local == null || !"prisoner".equals(local.getString("$menuState")) || sector.getCampaignUI() == null
                || sector.getCampaignUI().getCurrentInteractionDialog() != dialog || dialog.getOptionPanel() == null
                || !dialog.getOptionPanel().hasOption(option) || fleet == null || !fleet.isAlive() || fleet.getBattle() != null
                || fleet.getCargo() == null || fleet.getCargo().getCommodityQuantity("prisoner") < 1
                || market == null || !market.isInEconomy() || sector.getEconomy() == null || sector.getEconomy().getMarket(market.getId()) != market
                || target.getFaction() != faction || faction == null || Factions.NEUTRAL.equals(faction.getId())
                || faction.getMemoryWithoutUpdate().getBoolean("$nex_recentlyInvaded")) return refused(dialog);
        var config = NexConfig.getFactionConfig(faction.getId());
        if (config != null && !config.allowPrisonerActions) return refused(dialog);
        var action = new NativeAction();
        var cargo = fleet.getCargo();
        float before = cargo.getCommodityQuantity("prisoner");
        if ("exerelinPrisonerRepatriate".equals(option)) {
            if (faction.isPlayerFaction() || action.atMax(target)) return refused(dialog);
            String actor = CoopCareerIntel.activeLocalPlayer(sector);
            if (sector.getMemoryWithoutUpdate().getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)) {
                var person = target.getActivePerson();
                if (person != null && person.getMarket() != market) return refused(dialog);
                if (!CoopPersonalReputation.captureNativePair(sector, actor, "prisoner." + UUID.randomUUID(), person,
                        faction.getId(), () -> action.repatriate(dialog))) return refused(dialog);
            } else if (!action.repatriate(dialog)) return refused(dialog);
            dialog.getTextPanel().addPara("已遣返一名本人货舱中的战俘。");
        } else {
            boolean slave = "exerelinPrisonerSellSlave".equals(option);
            String trade = target.getMemoryWithoutUpdate().getString("$tradeMode");
            if (slave && !"OPEN".equals(trade) && !"SNEAK".equals(trade))
                return refused(dialog);
            if (!slave && faction.isAtBest(Factions.PLAYER, RepLevel.HOSTILE) && !NexUtilsFaction.isPirateFaction(faction.getId())
                    && (fleet.isTransponderOn() || !faction.getCustomBoolean(Factions.CUSTOM_ALLOWS_TRANSPONDER_OFF_TRADE)
                    && !market.hasCondition("free_market"))) return refused(dialog);
            if (!action.ransom(local,target,slave)) return refused(dialog);
            dialog.getTextPanel().addPara("已处置一名本人货舱中的战俘，收到 " + local.getString(slave ? "$slaveValue" : "$ransomValue") + " 星币。");
        }
        if (Float.compare(cargo.getCommodityQuantity("prisoner"),before - 1f) != 0) return refused(dialog);
        FireAll.fire(null,dialog,scopes,"ExerelinPrisonerPostTrade");
        return true;
    }

    private static boolean refused(InteractionDialogAPI dialog) {
        dialog.getTextPanel().addPara("本人货舱、交接地点或处置条件已变化。");
        return true;
    }

    private static final class NativeAction extends Nex_PrisonerAction {
        boolean atMax(com.fs.starfarer.api.campaign.SectorEntityToken target) { return isAtMaxRep(target); }
    }
}
