package coop.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.PluginPick;
import com.fs.starfarer.api.campaign.BaseCampaignPlugin;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignPlugin;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import java.util.Map;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import coop.combat.CoopBattleBridge;
import coop.util.CoopLog;

/**
 * Optional live-session interceptor for normal hostile fleet interactions.
 * It wraps host hostile encounters to stage a pre-battle offer, and only the guest's exact fleet
 * mirror while that offer is pending. Unrelated interactions continue through the ordinary picker.
 */
public final class CoopFleetInteractionCampaignPlugin extends BaseCampaignPlugin {
    public static final String PLUGIN_ID = "coop.fleetInteractionPreBattle";

    public static void install(SectorAPI sector) {
        if (sector == null) return;
        try {
            sector.unregisterPlugin(PLUGIN_ID);
            sector.registerPlugin(new CoopFleetInteractionCampaignPlugin());
            CoopLog.info(CoopFleetInteractionCampaignPlugin.class,
                    "Coop pre-battle fleet interaction hook registered (conditional; host/co-op/hostile fleets only)");
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopFleetInteractionCampaignPlugin.class,
                    "Could not register the optional pre-battle fleet interaction hook", ex);
        }
    }

    @Override
    public String getId() {
        return PLUGIN_ID;
    }

    @Override
    public boolean isTransient() {
        return true;
    }

    @Override
    public PluginPick<InteractionDialogPlugin> pickInteractionDialogPlugin(SectorEntityToken target) {
        return pick(target);
    }

    @Override
    public PluginPick<InteractionDialogPlugin> pickInteractionDialogPlugin(Object param, SectorEntityToken target) {
        return pick(target);
    }

    private PluginPick<InteractionDialogPlugin> pick(SectorEntityToken target) {
        if (!(target instanceof CampaignFleetAPI fleet)) return null;
        CoopBattleBridge bridge = CoopBattleBridge.active();
        if (bridge == null) return null;
        if (bridge.blocksPostBattleOverlap(fleet))
            return new PluginPick<>(new PostBattleOverlapDialog(), CampaignPlugin.PickPriority.HIGHEST);
        if (!bridge.shouldInterceptFleetInteraction(fleet)) return null;

        InteractionDialogPlugin nativePlugin;
        try {
            nativePlugin = CoopNexerelinCompat.createNativeFleetInteractionPlugin(
                    Global.getSettings().getModManager(), target);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopFleetInteractionCampaignPlugin.class,
                    "Could not create the native fleet interaction delegate; leaving engine plugin selection unchanged", ex);
            return null;
        }
        if (nativePlugin == null) return null;
        return new PluginPick<>(wrap(bridge,nativePlugin), CampaignPlugin.PickPriority.HIGHEST);
    }

    private static final class PostBattleOverlapDialog implements InteractionDialogPlugin {
        @Override public void init(InteractionDialogAPI dialog) { dialog.dismiss(); }
        @Override public void optionSelected(String text, Object optionData) {}
        @Override public void optionMousedOver(String text, Object optionData) {}
        @Override public void advance(float amount) {}
        @Override public void backFromEngagement(EngagementResultAPI result) {}
        @Override public Object getContext() { return null; }
        @Override public Map<String, MemoryAPI> getMemoryMap() { return Map.of(); }
    }

    /** Reuse the same hook when repairing a native picker path that bypassed plugin selection. */
    public static CoopFleetInteractionDialogWrapper wrap(CoopBattleBridge bridge,InteractionDialogPlugin nativePlugin) {
        if(bridge==null)return new CoopFleetInteractionDialogWrapper(nativePlugin,null);
        return new CoopFleetInteractionDialogWrapper(nativePlugin,
                new CoopFleetInteractionDialogWrapper.EngageOptionListener() {
                    @Override
                    public boolean onEngage(com.fs.starfarer.api.campaign.InteractionDialogAPI dialog,
                                             String optionId, Object optionData, String pluginClassName) {
                        if (bridge.onHostFleetEngageSelected(dialog, optionId, optionData, pluginClassName)) {
                            return true;
                        }
                        return bridge.onGuestFleetEngageSelected(dialog, optionId, optionData, pluginClassName);
                    }

                    @Override public CoopStoryConfirmation.Observer paidChoice(InteractionDialogAPI dialog) {
                        return bridge.observeForceChoice(dialog);
                    }
                    @Override public boolean dispatchForce(InteractionDialogAPI dialog,Runnable nativeCall) {
                        return bridge.dispatchForce(dialog,nativeCall);
                    }
                    @Override
                    public boolean dispatchPursuit(InteractionDialogAPI dialog,Runnable nativeCall) {
                        return bridge.dispatchPursuit(dialog,nativeCall);
                    }
                    @Override public boolean shouldDeferNativeEngage(
                            com.fs.starfarer.api.campaign.InteractionDialogAPI dialog,
                            String optionId, Object optionData, String pluginClassName) {
                        return bridge.shouldDeferNativeEngage(dialog);
                    }

                    @Override
                    public CoopFleetInteractionDialogWrapper.DeferredEngageState deferredEngageState(
                            com.fs.starfarer.api.campaign.InteractionDialogAPI dialog,
                            String optionId, Object optionData, String pluginClassName) {
                        return bridge.nativeEngageGateState(dialog);
                    }

                    @Override
                    public boolean shouldBlockNativeEngage(
                            com.fs.starfarer.api.campaign.InteractionDialogAPI dialog,
                            String optionId, Object optionData, String pluginClassName) {
                        return bridge.shouldBlockStaleGuestEngage(dialog, optionData);
                    }

                    @Override public boolean guaranteedCampaignEscape(){return bridge.guaranteedCampaignEscape();}
                    @Override public boolean requiresBattleCoordination(com.fs.starfarer.api.campaign.InteractionDialogAPI dialog){return bridge.requiresBattleCoordination(dialog);}
                    @Override public coop.rewards.CoopSharedRewardService sharedRewards(com.fs.starfarer.api.campaign.InteractionDialogAPI dialog){return bridge.sharedRewards(dialog);}
                    @Override public String rewardPermit(com.fs.starfarer.api.campaign.InteractionDialogAPI dialog){return bridge.rewardPermit(dialog);}
                    @Override public java.util.Set<String> rewardPlayers(com.fs.starfarer.api.campaign.InteractionDialogAPI dialog){return bridge.rewardPlayers(dialog);}
                    @Override public boolean onBackFromEngagement(com.fs.starfarer.api.campaign.InteractionDialogAPI dialog,
                            com.fs.starfarer.api.combat.EngagementResultAPI result) {
                        return bridge.onSharedGuestSettlement(dialog,result);
                    }
                    @Override public void afterNativeEngagement(com.fs.starfarer.api.campaign.InteractionDialogAPI dialog,
                            com.fs.starfarer.api.combat.EngagementResultAPI result) {
                        bridge.reportNativeStationReadback(dialog, result);
                        bridge.reportNativeAllyReadback(dialog, result);
                    }
                    @Override public void onUnavailableMarketTarget(com.fs.starfarer.api.campaign.InteractionDialogAPI dialog){bridge.onUnavailableMarketTarget(dialog);}
                    @Override public void afterNativeOption(com.fs.starfarer.api.campaign.InteractionDialogAPI dialog){bridge.retainNativeEncounterWrapper(dialog);bridge.observeNativePatrolMenu(dialog);}
                    @Override public CoopFleetInteractionDialogWrapper.DeferredEngageState prepareEncounterInitialization(InteractionDialogAPI dialog) {
                        return bridge.preparePatrolContact(dialog);
                    }
                    @Override public void abandonEncounterInitialization(InteractionDialogAPI dialog) { bridge.abandonPatrolContact(dialog); }
                    @Override public boolean allowsNativeBattleEntry(com.fs.starfarer.api.campaign.InteractionDialogAPI dialog){return bridge.prepareNativeStation(dialog);}
                    @Override public void beforeNativeBattleEntry(com.fs.starfarer.api.campaign.InteractionDialogAPI dialog){bridge.applyPreparedNativeAllies(dialog);bridge.observeNativeDispatch(dialog);}
                    @Override public void runNativeCall(com.fs.starfarer.api.campaign.InteractionDialogAPI dialog,boolean rewardResume,Runnable call){bridge.runNativeEncounterCall(dialog,rewardResume,call);}
                    @Override public boolean relayContinuationChoice(com.fs.starfarer.api.campaign.InteractionDialogAPI dialog,Object option){return bridge.selectInitiatorEngage(dialog,option);}
                    @Override public void refreshContinuation(com.fs.starfarer.api.campaign.InteractionDialogAPI dialog){bridge.refreshEncounterContinuation(dialog);}
                    @Override public boolean blockPostBattleOption(com.fs.starfarer.api.campaign.InteractionDialogAPI dialog,Object option) {
                        return bridge.blockSharedGuestSettlementOption(dialog,option);
                    }

                    @Override
                    public void onPreBattleCancellation(com.fs.starfarer.api.campaign.InteractionDialogAPI dialog,
                                                        String optionId, Object optionData,
                                                        String pluginClassName) {
                        bridge.onHostPreBattleCancellationSelected(dialog, optionId, optionData, pluginClassName);
                        bridge.onGuestPreBattleCancellationSelected(dialog, optionId, optionData, pluginClassName);
                    }
                });
    }
}
