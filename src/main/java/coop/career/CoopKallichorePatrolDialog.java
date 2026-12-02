package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAKallichore;
import com.fs.starfarer.api.impl.campaign.rulecmd.BaseCommandPlugin;
import com.fs.starfarer.api.util.Misc.Token;
import coop.campaign.CoopStoryChainGate;
import coop.combat.CoopBattleBridge;
import coop.compat.CoopFleetInteractionDialogWrapper;
import coop.seed.CoopSeedSync;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Restricts the stock patrol conversation before the native story-point option is installed. */
public final class CoopKallichorePatrolDialog extends BaseCommandPlugin {
    private static final String NATIVE_PATROL = "$gaKA_patrol";
    private static final Set<String> PATROL_OPTIONS = Set.of(
            "gaKA_patrol1", "gaKA_patrolWarrant", "gaKA_patrolRefuse", "gaKA_patrolRefuse2",
            "gaKA_patrolCut", "gaKA_patrolWeapons", "gaKA_patrolLie",
            "gaKA_patrolLie2", "gaKA_patrolLie3", "gaKA_patrolLie4", "gaKA_patrolLie5");

    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params, Map<String, MemoryAPI> memoryMap) {
        if (params.size() != 1) return false;
        return blocks(Global.getSector(), dialog, params.get(0).getString(memoryMap));
    }

    static boolean blocks(SectorAPI sector, InteractionDialogAPI dialog, String entry) {
        if (entry == null) return false;
        boolean hail = "HAIL".equals(entry);
        if (!hail && !"OPEN".equals(entry) && !PATROL_OPTIONS.contains(entry)) return false;
        if (dialog == null || !(dialog.getInteractionTarget() instanceof CampaignFleetAPI patrol)) return true;
        var fleetMemory = patrol.getMemoryWithoutUpdate();
        if (fleetMemory == null || !fleetMemory.getBoolean(NATIVE_PATROL)) return false;
        var memory = sector == null ? null : sector.getMemoryWithoutUpdate();
        if (memory == null || memory.getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)
                || !(memory.get("$gaKA_ref") instanceof GAKallichore mission)
                || mission.getCurrentStage() != GAKallichore.Stage.RETURN_TO_ACADEMY
                || mission.isEnding() || mission.isEnded() || !patrol.isAlive() || patrol.isDespawning()
                || mission.getData(GAKallichore.Stage.RETURN_TO_ACADEMY).important.stream()
                    .noneMatch(mark -> mark.entity == patrol)) return true;
        var data = sector.getPersistentData();
        String local = data != null && data.get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID) instanceof String id ? id : "";
        var patrolOwner = fleetMemory.get(CoopKallichorePatrol.OWNER);
        if (patrolOwner != null && !local.equals(patrolOwner)) return true;
        String missionId = NativeCareerMissions.savedIdentity(sector, mission);
        if (missionId != null && data.get(NativeCareerMissions.OWNERS) instanceof Map<?, ?> owners
                && owners.get(missionId) instanceof String owner && !owner.isEmpty() && !local.equals(owner)) return true;
        // BeginFleetEncounter runs as the native dialog is being built. The user-facing choices require the displayed dialog.
        if (hail) return false;
        var ui = sector.getCampaignUI();
        if (ui == null || !CoopFleetInteractionDialogWrapper.matchesNativeCallback(ui.getCurrentInteractionDialog(), dialog)
                || !NativeCareerMissions.near(sector.getPlayerFleet(), patrol)) return true;
        var bridge = CoopBattleBridge.active();
        return bridge != null && bridge.holdsEncounterTarget(patrol);
    }
}
