package coop.compat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import coop.time.CoopMarketTradePolicy;
import coop.util.CoopLog;

import java.util.Set;

/** Recovery for explicit native return options owned by the current market dialog. */
final class CoopStationMarketReturn {
    // RC8 story choices that directly execute BarCMD leaveBar from the market rule plugin.
    private static final Set<String> SCRIPTED_BAR_LEAVE_OPTIONS = Set.of(
            "barHighRepEvent0leave", "barLREend", "gaKA_hegJustLeave", "gaKA_ttLeaveCont",
            "lke_barEndGetOut", "lke_barEndOut", "lke_barMammoniteDrink3", "lke_chalcedonBarNextday2",
            "lpba_eventEnd", "lpp_hesperusShrineSneakBribe", "motr_declineDrink",
            "motr_playerColonyDrink", "motr_playerColonyLeave", "sdbr_end2");

    record BarVisit(BarCMD command, MarketAPI market) {}

    static boolean isAcademyMarketReturn(InteractionDialogAPI dialog, Object selected) {
        if (!(selected instanceof String id)) return false;
        // These RC8 terminals only return to the main market menu. Earlier choices
        // grant a story point or reveal a contact and must run exactly once.
        String marketId = switch (id) {
            case "gaKA_visitStorage6" -> "new_maxios";
            case "gaFC_fikenhildLeaveEarly", "gaFC_fikenhildLeaveDone" -> "fikenhild";
            default -> null;
        };
        if (marketId == null) return false;
        var target = dialog.getInteractionTarget();
        return target != null && target.getMarket() != null && marketId.equals(target.getMarket().getId());
    }

    static void finishAcademyMarketReturn(InteractionDialogAPI dialog, RuleBasedInteractionDialogPluginImpl nativeMarket) {
        var panel = dialog.getOptionPanel();
        if (panel == null || panel.hasOption("marketLeave") || panel.getOptionDataBeingConfirmed() != null) return;
        var target = dialog.getInteractionTarget();
        // A stock choice is removed as it is consumed. Check the page it actually
        // returned to, then rebuild the native market scopes on this same dialog.
        if (target.getActivePerson() != null) target.setActivePerson(null);
        nativeMarket.updateMemory();
        ensureMain(dialog, nativeMarket, "Academy market return");
    }

    static void refreshBeforePersonOption(InteractionDialogAPI dialog, RuleBasedInteractionDialogPluginImpl nativeMarket,
                                          SectorEntityToken target, Object option) {
        if (!(option instanceof String) || target == null || target != dialog.getInteractionTarget()) return;
        try {
            var person = target.getActivePerson();
            var panel = dialog.getOptionPanel();
            if (person == null || panel == null || !panel.hasOption(option)) return;
            var map = nativeMarket.getMemoryMap();
            if (map == null || map.get(MemKeys.LOCAL) == null || map.get(MemKeys.ENTITY) == null
                    || map.get(MemKeys.LOCAL) != person.getMemoryWithoutUpdate()
                    || map.get(MemKeys.ENTITY) != target.getMemoryWithoutUpdate()) return;

            // Stock PopulateOptions needs current person facts such as $isPerson. They expire on an
            // unpaused world step. Refresh through the existing native scopes before the rule runs.
            nativeMarket.notifyActivePersonChanged();
            refreshContactMarketFacts(dialog, nativeMarket, target);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopStationMarketReturn.class, "Coop could not refresh native contact facts", ex);
        }
    }

    static void refreshContactMarketFacts(InteractionDialogAPI dialog, RuleBasedInteractionDialogPluginImpl nativeMarket,
                                          SectorEntityToken target) {
        if (target == null || target != dialog.getInteractionTarget()) return;
        try {
            var person = target.getActivePerson();
            var market = target.getMarket();
            var scopes = nativeMarket.getMemoryMap();
            if (person == null || market == null || scopes == null) return;
            if (scopes.get(MemKeys.LOCAL) != person.getMemoryWithoutUpdate()
                    || scopes.get(MemKeys.ENTITY) != target.getMemoryWithoutUpdate()
                    || scopes.get(MemKeys.MARKET) != market.getMemoryWithoutUpdate()) return;
            // The original comm directory refreshes person and entity before OpenCDE.
            // World time can expire market facts during the directory visit itself.
            market.getMemory();
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopStationMarketReturn.class, "Coop could not refresh native market facts for this contact", ex);
        }
    }

    static void refreshBeforeScriptedBarLeave(InteractionDialogAPI dialog, RuleBasedInteractionDialogPluginImpl nativeMarket,
                                              SectorEntityToken target, Object option) {
        if (!(option instanceof String id) || !SCRIPTED_BAR_LEAVE_OPTIONS.contains(id)
                || target == null || target != dialog.getInteractionTarget()) return;
        var panel = dialog.getOptionPanel();
        if (panel == null || !panel.hasOption(id)) return;
        try {
            var map = nativeMarket.getMemoryMap();
            if (map == null) return;
            var entityMemory = map.getOrDefault(MemKeys.ENTITY, map.get(MemKeys.LOCAL));
            CoopMarketTradePolicy.refreshBarMarketFacts(target, entityMemory, map.get(MemKeys.MARKET));
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopStationMarketReturn.class, "Coop could not refresh facts for scripted bar exit " + id, ex);
        }
    }

    static boolean leaveDetachedBar(InteractionDialogAPI dialog, RuleBasedInteractionDialogPluginImpl nativeMarket,
                                    SectorEntityToken target, BarVisit barVisit, String text, Object option) {
        if (!"barLeave".equals(option) || target == null || target != dialog.getInteractionTarget()) return false;
        var market = target.getMarket();
        if (market == null) return false;
        var panel = dialog.getOptionPanel();
        if (panel == null || !panel.hasOption(option) || panel.hasOption("marketLeave") || panel.hasOption("marketVisitBar")
                || panel.getOptionDataBeingConfirmed() != null || panel.optionHasConfirmDelegate(option)) return false;
        var map = nativeMarket.getMemoryMap();
        var scope = map == null ? null : map.get(map.containsKey(MemKeys.ENTITY) ? MemKeys.ENTITY : MemKeys.LOCAL);
        if (scope == null || scope != target.getMemoryWithoutUpdate()) return false;
        Object handle = scope.get("$BarCMD");
        if (handle == null) {
            // A completed native leave can have switched plugins without replacing all its buttons.
            // Use only the native bar observed during this visit, and only rebuild the market page.
            if (barVisit == null || barVisit.market() != market || barVisit.command().getMemoryMap() != map
                    || target.getActivePerson() != null || panel.hasOption("marketOpenCoreUI")) return false;
            if (text != null) dialog.addOptionSelectedText(option);
            panel.removeOption(option);
            ensureMain(dialog, nativeMarket, "stale Leave Bar");
            return true;
        }
        if (!(handle instanceof BarCMD bar) || bar.getMemoryMap() != map) return false;

        // BarCMD swaps to the rule plugin before firing an offer's rule. If no rule matches,
        // the native bar options are still visible but their original callback is detached.
        scope.unset("$BarCMD");
        target.setActivePerson(null);
        nativeMarket.updateMemory();
        bar.optionSelected(text, option);
        CoopLog.info(CoopStationMarketReturn.class, "Coop restored the native Leave Bar callback");
        return true;
    }

    static void ensureMain(InteractionDialogAPI dialog,RuleBasedInteractionDialogPluginImpl nativeMarket){
        ensureMain(dialog,nativeMarket,"military Back");
    }

    private static void ensureMain(InteractionDialogAPI dialog,RuleBasedInteractionDialogPluginImpl nativeMarket,String action){
        if(dialog==null||dialog.getInteractionTarget()==null||dialog.getInteractionTarget().getMarket()==null)return;
        var panel=dialog.getOptionPanel();if(panel==null)return;
        var target=dialog.getInteractionTarget();
        boolean missingMarketOptions=target.getActivePerson()==null && !panel.hasOption("marketOpenCoreUI")
                && !panel.hasOption("marketCommDir") && !panel.hasOption("marketVisitBar");
        boolean redraw=panel.hasOption("mktGoBack") || missingMarketOptions
                || !panel.hasOption("marketLeave")&&!panel.hasOption("marketOpenCoreUI");
        if(redraw){
            try{
                var map=nativeMarket.getMemoryMap();var local=map==null?null:map.get(MemKeys.LOCAL);
                if (map != null && target.getActivePerson()==null) {
                    // A running campaign can expire $hasMarket and faction facts before Back is selected.
                    CoopMarketTradePolicy.refreshBarMarketFacts(target,local,map.get(MemKeys.MARKET));
                    var faction=target.getFaction();
                    if (faction!=null && map.get(MemKeys.FACTION)==faction.getMemoryWithoutUpdate()) faction.getMemory();
                }
                // This is an explicit Back to main, never a periodic rewrite of story/menu state.
                if(local!=null)local.set("$menuState","main",0f);
                panel.clearOptions();
                nativeMarket.fireAll("PopulateOptions");
            }catch(RuntimeException|LinkageError ex){
                CoopLog.warn(CoopStationMarketReturn.class,"Coop market main-menu regeneration failed; explicit native Leave remains available",ex);
            }
        }
        // A missing main-menu condition must not trap the player in a Back-only loop.
        // This is the stock Leave action; no victory, reward or market destruction is synthesized.
        panel.removeOption("mktGoBack");
        if(!panel.hasOption("marketLeave"))panel.addOption("离开","marketLeave");
        if(!panel.optionHasConfirmDelegate("marketLeave")){
            panel.setEnabled("marketLeave",true);
            panel.setShortcut("marketLeave",1,false,false,false,true);
        }
        CoopLog.info(CoopStationMarketReturn.class,"Coop "+action+" completed redraw="+redraw
                +" marketLeave="+panel.hasOption("marketLeave")+" mainTrade="+panel.hasOption("marketOpenCoreUI"));
    }
}
