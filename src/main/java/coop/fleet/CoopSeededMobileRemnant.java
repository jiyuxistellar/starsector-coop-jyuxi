package coop.fleet;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.procgen.themes.RemnantSeededFleetManager;
import com.fs.starfarer.api.impl.campaign.procgen.themes.RemnantSeededFleetManager.RemnantFleetInteractionConfigGen;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial;
import com.fs.starfarer.api.util.Misc;
import java.util.Objects;

/** Native seeded mobile Remnant encounters carry their original salvage seed. */
final class CoopSeededMobileRemnant {
    private static final String CONFIG = MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN;
    private static final String SEED = MemFlags.SALVAGE_SEED;
    private MemoryAPI attached;
    private RemnantFleetInteractionConfigGen generator;
    private Long installedSeed;

    static Long capture(CampaignFleetAPI fleet, String faction) {
        if (!"remnant".equals(faction) || fleet.isStationMode() || fleet.isPlayerFleet()) return null;
        try {
            var memory = fleet.getMemoryWithoutUpdate();
            if (memory == null || !(memory.get(SEED) instanceof Long seed)) return null;
            var config = memory.get(CONFIG);
            if (config == null || config.getClass() != RemnantFleetInteractionConfigGen.class) return null;
            var listeners = fleet.getEventListeners();
            if (listeners == null || listeners.stream().noneMatch(listener -> listener != null
                    && listener.getClass() == RemnantSeededFleetManager.class)) return null;
            return emptyContributions(fleet) ? seed : null;
        } catch (RuntimeException | LinkageError unreadable) {
            return null;
        }
    }

    static boolean emptyContributions(CampaignFleetAPI fleet) {
        var triggers = Misc.getDefeatTriggers(fleet, false);
        return (triggers == null || triggers.isEmpty()) && fleet.getDropRandom().isEmpty() && fleet.getDropValue().isEmpty()
                && BaseSalvageSpecial.getExtraSalvage(fleet) == null && BaseSalvageSpecial.getTempExtraSalvage(fleet) == null;
    }

    void apply(MemoryAPI memory, Long seed) {
        if (memory != attached) {
            release();
            attached = memory;
        }
        if (memory == null) return;
        Object currentConfig = memory.get(CONFIG);
        Object currentSeed = memory.get(SEED);
        if (seed == null || generator != null && (currentConfig != generator || !Objects.equals(currentSeed, installedSeed))) {
            release();
            return;
        }
        if (generator == null) {
            if (currentConfig != null || currentSeed != null) return;
            generator = new RemnantFleetInteractionConfigGen();
            memory.set(CONFIG, generator);
        }
        if (!seed.equals(installedSeed)) {
            memory.set(SEED, seed);
            installedSeed = seed;
        }
    }

    private void release() {
        if (attached != null && generator != null) {
            if (attached.get(CONFIG) == generator) attached.unset(CONFIG);
            if (Objects.equals(attached.get(SEED), installedSeed)) attached.unset(SEED);
        }
        generator = null;
        installedSeed = null;
    }
}
