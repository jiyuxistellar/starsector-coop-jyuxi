package coop.time;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import coop.campaign.CoopWorldEntitySpawn;

/** Shared-clock and docked-fleet policy for audited market screens. Unknown dialogs fail closed. */
public final class CoopMarketTradePolicy {
    private CoopMarketTradePolicy() {}

    public static boolean nativeMarketPlugin(InteractionDialogPlugin plugin) {
        if(plugin instanceof CoopMarketDialogOverlay overlay)plugin=overlay.marketDialogDelegate();
        if(plugin instanceof coop.compat.CoopFleetInteractionDialogWrapper wrapped)plugin=wrapped.nativeDelegate();
        return plugin instanceof com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
    }

    public static boolean isTrading(CampaignUIAPI ui) {
        try {
            if (ui == null || ui.isShowingMenu()) return false;
            var dialog = ui.getCurrentInteractionDialog();
            if (dialog == null || dialog.getPlugin() == null) return false;
            var target = dialog.getInteractionTarget();
            if (!isMarket(target)) return false;
            // Fleet encounters can also carry a market; never release those.
            if (!(nativeMarketPlugin(dialog.getPlugin()))) return false;
            var options = dialog.getOptionPanel();
            if (options == null || options.getOptionDataBeingConfirmed() != null) return false;
            var tab = ui.getCurrentCoreTab();
            if (tab != null) return tab == CoreUITabId.CARGO || tab == CoreUITabId.FLEET || tab == CoreUITabId.REFIT;
            // Stock market main menu only. Military, story and communication branches lack this option.
            return options.hasOption("marketOpenCoreUI");
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    /** The stock commission conversation uses the same private native input phase as a docked market. */
    public static boolean continuesWorldForCommission(CampaignUIAPI ui) {
        try {
            if (ui == null || ui.isShowingMenu() || ui.getCurrentCoreTab() != null) return false;
            var dialog = ui.getCurrentInteractionDialog();
            if (dialog == null || !(dialog.getPlugin() instanceof com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl)
                    || !coop.career.PersonalCommissions.isIssuerContact(dialog)) return false;
            var panel = dialog.getOptionPanel();
            return panel != null && panel.getOptionDataBeingConfirmed() == null
                    && coop.campaign.CoopCommissionSync.isCommissionPage(panel);
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    /** The stock post-task acknowledgement does not request a shared screen pause. */
    public static boolean continuesWorldAfterBarTask(CampaignUIAPI ui) {
        try {
            return ui != null && !ui.isShowingMenu() && ui.getCurrentCoreTab() == null
                    && nativeBarAcknowledgement(ui.getCurrentInteractionDialog());
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static boolean nativeBarAcknowledgement(InteractionDialogAPI dialog) {
        if (dialog == null || !(dialog.getPlugin() instanceof BarCMD bar) || bar.getClass() != BarCMD.class
                || !isMarket(dialog.getInteractionTarget())) return false;
        var options = dialog.getOptionPanel();
        return options != null && options.getOptionDataBeingConfirmed() == null
                && options.hasOption("barContinue") && !options.hasOption("barLeave")
                && !options.optionHasConfirmDelegate("barContinue");
    }

    /** Docked market interactions are unavailable for invitations, including confirmations/menus. */
    public static boolean declinesBattleInvitation(CampaignUIAPI ui) {
        try {
            var d=ui==null?null:ui.getCurrentInteractionDialog();
            return coop.compat.CoopRewardUiGuard.active(d) || nativeBarAcknowledgement(d)
                    || d!=null && isMarket(d.getInteractionTarget())
                && nativeMarketPlugin(d.getPlugin());
        } catch(RuntimeException | LinkageError ex){return false;}
    }
    public static boolean localDeclinesBattleInvitation() {
        try {var s=com.fs.starfarer.api.Global.getSector();return s!=null && declinesBattleInvitation(s.getCampaignUI());}
        catch(RuntimeException | LinkageError ex){return false;}
    }

    public static boolean isMarket(SectorEntityToken target) {
        return target != null && !(target instanceof CampaignFleetAPI) && target.getMarket() != null;
    }

    /** Refresh the live facts that ReturnFromBar reads from its existing rule scopes. */
    public static void refreshBarMarketFacts(SectorEntityToken target, MemoryAPI entityMemory, MemoryAPI marketMemory) {
        if (!isMarket(target) || entityMemory == null || marketMemory == null) return;
        var market = target.getMarket();
        if (market.isPlanetConditionMarketOnly() || entityMemory != target.getMemoryWithoutUpdate()
                || marketMemory != market.getMemoryWithoutUpdate()) return;
        target.getMemory();
        market.getMemory();
    }

    /** All entrances to one market claim its primary entity, never independent shop locks. */
    public static String interactionEntityId(SectorEntityToken target) {
        if (target == null) return null;
        if (isMarket(target)) return marketInteractionId(target.getMarket());
        if (Entities.CARGO_PODS.equals(target.getCustomEntityType())) {
            var memory = target.getMemoryWithoutUpdate();
            if (memory != null && memory.get(CoopWorldEntitySpawn.COOP_ENTITY_TAG) instanceof String id
                    && !id.isBlank()) return id;
        }
        return coop.seed.CoopWorldIdentityRegistry.entityKey(target);
    }

    public static String marketInteractionId(com.fs.starfarer.api.campaign.econ.MarketAPI market) {
        if(market==null)return null;
            var primary = market.getPrimaryEntity();
            if (primary != null && primary.getId() != null) return coop.seed.CoopWorldIdentityRegistry.entityKey(primary);
            String marketId = market.getId();
            if (marketId != null && !marketId.isBlank()) {
                var index=coop.seed.CoopWorldIdentityRegistry.currentOrNull(com.fs.starfarer.api.Global.getSector());
                return "coop:market:" + (index==null?marketId:index.toWireMarket(marketId));
            }
        return null;
    }

    public static SectorEntityToken marketEntity(SectorAPI sector, String id) {
        try {
            if (id != null && id.startsWith("coop:market:") && sector != null) {
                String marketId=id.substring("coop:market:".length());
                var index=coop.seed.CoopWorldIdentityRegistry.currentOrNull(sector);
                if(coop.seed.CoopWorldIdentity.reserved(marketId)) {
                    if(index==null)return null;
                    marketId=index.toLocalMarket(marketId);
                }
                var market = coop.campaign.CoopMarketLookup.find(sector,marketId);
                return market == null ? null : market.getPrimaryEntity();
            }
            var target = coop.seed.CoopWorldIdentityRegistry.resolveEntity(sector,id);
            return isMarket(target) ? target : null;
        } catch (RuntimeException | LinkageError ex) { return null; }
    }
}
