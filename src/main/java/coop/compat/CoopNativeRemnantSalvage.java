package coop.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.combat.BattleCreationContext;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.BaseFIDDelegate;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.FIDConfigGen;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.procgen.themes.RemnantThemeGenerator.RemnantStationInteractionConfigGen;
import coop.fleet.CoopMirrorTags;
import coop.fleet.CoopNativeFleetLoot;
import coop.rewards.CoopSharedRewardService;
import coop.util.CoopLog;

/** Observe stock Remnant fleet and standalone station cargo before native allocation. */
final class CoopNativeRemnantSalvage {
    private CoopNativeRemnantSalvage() { }

    static void initialize(InteractionDialogAPI dialog, Runnable nativeInit) {
        var target = dialog == null ? null : dialog.getInteractionTarget();
        if (!(target instanceof CampaignFleetAPI fleet) || !CoopSharedRewardService.isStockRemnantSalvageTarget(fleet)) {
            nativeInit.run();
            return;
        }
        var key = MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN;
        var memory = fleet.getMemoryWithoutUpdate();
        var original = (FIDConfigGen) memory.get(key);
        var sector = Global.getSector();
        if (original.getClass() == RemnantStationInteractionConfigGen.class
                && (sector == null || sector.getEntityById(fleet.getId()) != fleet)) {
            nativeInit.run();
            return;
        }
        float expiration = memory.getExpire(key);
        FIDConfigGen observing = () -> {
            var config = original.createConfig();
            if (!config.withSalvage || config.delegate == null) return config;
            var delegate = config.delegate;
            config.delegate = new BaseFIDDelegate() {
                @Override public void battleContextCreated(InteractionDialogAPI callback, BattleCreationContext context) {
                    delegate.battleContextCreated(callback, context);
                }

                @Override public void notifyLeave(InteractionDialogAPI callback) {
                    delegate.notifyLeave(callback);
                }

                @Override public void postPlayerSalvageGeneration(InteractionDialogAPI callback, FleetEncounterContext context, CargoAPI cargo) {
                    delegate.postPlayerSalvageGeneration(callback, context, cargo);
                    if (callback.getInteractionTarget() != fleet || cargo == null || cargo != context.getLoot()
                            || !(callback instanceof CoopRewardDialog wrapped) || wrapped.scope == null || wrapped.solo()
                            || context.getLastEngagementOutcome() == null || !context.didPlayerWinLastEngagement()) return;
                    var currentSector = Global.getSector();
                    if (currentSector == null) return;
                    try {
                        wrapped.scope.rewards().observeNativeFixedFleetSalvage(context, fleet, cargo);
                        if (fleet.getMemoryWithoutUpdate().get(CoopMirrorTags.NPC_MIRROR_TAG) != null
                                && !exactMirroredOpponent(fleet, context)) return;
                        var scope = wrapped.scope;
                        scope.rewards().captureNativeRemnantSalvage(context.getBattle(), fleet, cargo, scope.players(),
                                () -> currentSector.reportEncounterLootGenerated(context, cargo));
                    } catch (RuntimeException | LinkageError failure) {
                        CoopLog.warn(CoopNativeRemnantSalvage.class, "Native Remnant salvage capture interrupted", failure);
                    }
                }
            };
            return config;
        };
        if (expiration < 0f) memory.set(key, observing);
        else memory.set(key, observing, expiration);
        try {
            nativeInit.run();
        } finally {
            if (memory.get(key) == observing) {
                if (expiration < 0f) memory.set(key, original);
                else memory.set(key, original, expiration);
            }
        }
    }

    static boolean exactMirroredOpponent(CampaignFleetAPI fleet, FleetEncounterContext context) {
        return CoopNativeFleetLoot.exactOpponentInputs(context.getBattle(), fleet);
    }
}
