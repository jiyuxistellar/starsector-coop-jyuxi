package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact.Stage;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact.Variation;
import com.fs.starfarer.api.impl.campaign.rulecmd.BaseCommandPlugin;
import com.fs.starfarer.api.util.Misc.Token;
import coop.campaign.CoopStoryChainGate;
import coop.seed.CoopSeedSync;
import java.util.List;
import java.util.Map;

/** The stock basic and Remnant derelict branches acquire the mission object on the initial interaction. */
public final class CoopAcademyArtifactPickup extends BaseCommandPlugin {
    static final String CHOICE = "RECOVER_ARTIFACT";
    private static final String REF = "$gaDA_ref";
    private static final String TARGET = "$gaDA_entity";
    private static final String GOT = "$gaDA_gotWidget";

    static Variation nativeVariant(GADerelictArtifact mission) {
        // Use the same native field getter the wreck's rule reads, with private temporary memory.
        var factory = Global.getFactory();
        if (factory == null) return null;
        var temporary = factory.createMemory();
        if (temporary == null) return null;
        mission.updateInteractionData(null, Map.of(MemKeys.LOCAL, temporary, MemKeys.ENTITY, temporary));
        Object value = temporary.get("$gaDA_variation");
        if (value instanceof Variation variant) return variant;
        if (!(value instanceof String name)) return null;
        try {
            return Variation.valueOf(name);
        } catch (IllegalArgumentException unrecognized) {
            return null;
        }
    }

    static boolean direct(Variation variant) {
        return variant == Variation.BASIC || variant == Variation.REMNANTS;
    }

    static SectorEntityToken available(SectorAPI sector, GADerelictArtifact mission, CampaignFleetAPI actor) {
        var global = sector.getMemoryWithoutUpdate();
        if (global == null || global.get(REF) != mission || global.getBoolean(GOT) || mission.isEnding()
                || mission.isEnded() || mission.getCurrentStage() != Stage.GO_TO_DERELCIT) return null;
        var data = mission.getData(Stage.GO_TO_DERELCIT);
        if (data == null) return null;
        for (var marker : data.important) {
            var entity = marker.entity;
            if (TARGET.equals(marker.flag) && entity != null && entity.isAlive()
                    && entity.getMemoryWithoutUpdate() != null && entity.getMemoryWithoutUpdate().getBoolean(TARGET)
                    && NativeCareerMissions.near(actor, entity) && direct(nativeVariant(mission))) return entity;
        }
        return null;
    }

    static boolean take(SectorAPI sector, GADerelictArtifact mission, CampaignFleetAPI actor) {
        if (available(sector, mission, actor) == null || CoopAcademyRuinsMission.adjacentThreat(actor)) return false;
        sector.getMemoryWithoutUpdate().set(GOT, true);
        mission.checkStageChangesAndTriggers(null, null);
        return mission.getCurrentStage() == Stage.RETURN_TO_ACADEMY;
    }

    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params,
                           Map<String, MemoryAPI> memoryMap) {
        var sector = Global.getSector();
        if (sector == null || sector.getMemoryWithoutUpdate() == null) return false;
        var global = sector.getMemoryWithoutUpdate();
        if (global.getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)) return true;
        if (!(global.get(REF) instanceof GADerelictArtifact mission) || !direct(nativeVariant(mission))) return false;
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        var data = sector.getPersistentData();
        return id != null && data.get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID) instanceof String local
                && data.get(NativeCareerMissions.OWNERS) instanceof Map<?, ?> owners
                && owners.get(id) instanceof String owner && !owner.equals(local);
    }
}
