package coop.career;

import java.util.Map;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import coop.campaign.CoopStoryChainGate;
import coop.seed.CoopSeedSync;

/** Prevents the native Sebestyen greeting from bypassing the saved artifact delivery right. */
public final class CoopAcademyArtifactReturn {
    private CoopAcademyArtifactReturn() {}

    public static boolean blocksLocalGreeting(SectorAPI sector) {
        if (sector == null || sector.getMemoryWithoutUpdate() == null) return false;
        var memory = sector.getMemoryWithoutUpdate();
        if (memory.getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)) return true;
        if (!(memory.get("$gaDA_ref") instanceof GADerelictArtifact artifact)) return false;
        var save = sector.getPersistentData();
        if (save == null || !(save.get(NativeCareerMissions.REFERENCES) instanceof Map<?, ?> references)
                || !(save.get(ResearchCustody.KEY) instanceof Map<?, ?> custody)) return false;
        String localPlayer = save.get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID) instanceof String id ? id : "";
        for (var reference : references.entrySet()) {
            if (reference.getValue() != artifact) continue;
            if (!(custody.get(reference.getKey()) instanceof String row)) return false;
            var entry = ResearchCustody.Entry.from(row);
            if (entry.deliveryPending()) return true;
            return switch (entry.state()) {
                case "HELD", "ESCROW" -> !entry.executor().equals(localPlayer);
                case "DELIVERED" -> true;
                default -> false;
            };
        }
        return false;
    }
}
