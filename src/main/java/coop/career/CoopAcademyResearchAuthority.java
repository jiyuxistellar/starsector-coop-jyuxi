package coop.career;

import java.util.Map;

import com.fs.starfarer.api.campaign.SectorAPI;
import coop.campaign.CoopStoryChainGate;
import coop.seed.CoopSeedSync;

/** Stock native callbacks may act only for the mission's local execution right. */
public final class CoopAcademyResearchAuthority {
    private CoopAcademyResearchAuthority() {}

    public static boolean blocksRuinsLocalOperation(SectorAPI sector) {
        if (sector == null || sector.getMemoryWithoutUpdate() == null) return false;
        return blocksLocalOperation(sector, sector.getMemoryWithoutUpdate().get(CoopAcademyRuinsMission.REFERENCE));
    }

    public static boolean blocksCoureuseLocalOperation(SectorAPI sector) {
        if (sector == null || sector.getMemoryWithoutUpdate() == null) return false;
        return blocksLocalOperation(sector, sector.getMemoryWithoutUpdate().get("$gaFC_ref"));
    }

    public static boolean blocksPurchaseLocalOperation(SectorAPI sector) {
        if (sector == null || sector.getMemoryWithoutUpdate() == null) return false;
        return blocksLocalOperation(sector, sector.getMemoryWithoutUpdate().get("$gaBA_ref"));
    }

    public static boolean blocksRansomLocalOperation(SectorAPI sector) {
        if (sector == null || sector.getMemoryWithoutUpdate() == null) return false;
        return blocksLocalOperation(sector, sector.getMemoryWithoutUpdate().get("$gaRR_ref"));
    }

    static boolean blocksLocalOperation(SectorAPI sector, Object mission) {
        if (sector.getMemoryWithoutUpdate().getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)) return true;
        var data = sector.getPersistentData();
        if (mission == null || data == null || !(data.get(NativeCareerMissions.REFERENCES) instanceof Map<?, ?> refs)) return false;
        String local = data.get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID) instanceof String id ? id : "";
        for (var ref : refs.entrySet()) {
            if (ref.getValue() != mission) continue;
            Object key = ref.getKey();
            if (data.get(ResearchCustody.KEY) instanceof Map<?, ?> custody && custody.get(key) instanceof String row) {
                var entry = ResearchCustody.Entry.from(row);
                if (entry.deliveryPending()) return true;
                if (entry.state().equals("HELD") || entry.state().equals("ESCROW")) return !entry.executor().equals(local);
                if (entry.state().equals("DELIVERED")) return true;
            }
            if (data.get(NativeCareerMissions.OWNERS) instanceof Map<?, ?> owners && owners.get(key) instanceof String owner) {
                return !owner.equals(local);
            }
            return false;
        }
        return false;
    }
}
