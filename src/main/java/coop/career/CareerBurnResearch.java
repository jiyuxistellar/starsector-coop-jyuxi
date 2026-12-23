package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.intel.events.ht.HTPoints;

import java.util.HashMap;
import java.util.Map;

/** Account for the high-burn factors of guest fleets using the room clock and their live mirrors. */
final class CareerBurnResearch {
    private static final float MAX_SAMPLE_DAYS = 0.30f;
    private static final long MAX_SAMPLE_AGE_MS = 5000;

    private final SectorAPI sector;
    private final Map<String, String> fractions;
    private final Map<String, Sample> observations = new HashMap<>();

    private record Sample(CampaignFleetAPI fleet, String lease, long timestamp, long received,
                          float burn, boolean excluded, float slowDays) { }

    CareerBurnResearch(SectorAPI sector) {
        this.sector = sector;
        fractions = CareerBoard.table(sector.getPersistentData(), "topographyBurnFractions");
    }

    int observe(String player, String lease, long now, CampaignFleetAPI fleet, boolean localExclusion) {
        var previous = observations.remove(player);
        var clock = sector.getClock();
        if (clock == null || fleet == null || !fleet.isAlive() || !fleet.isInHyperspace()
                || fleet.isInHyperspaceTransition() || fleet.getBattle() != null
                || fleet.getContainingLocation() != sector.getHyperspace()) return 0;
        var memory = fleet.getMemoryWithoutUpdate();
        boolean excluded = localExclusion || memory != null && memory.getBoolean(MemFlags.NO_HIGH_BURN_TOPOGRAPHY_READINGS);
        long time = clock.getTimestamp();
        float burn = fleet.getCurrBurnLevel();
        if (!Float.isFinite(burn) || burn < 0f) return 0;
        float elapsed = previous == null ? 0f : clock.getElapsedDaysSince(previous.timestamp());
        boolean continuous = previous != null && previous.fleet() == fleet && previous.lease().equals(lease)
                && time >= previous.timestamp() && now >= previous.received() && now - previous.received() <= MAX_SAMPLE_AGE_MS
                && Float.isFinite(elapsed) && elapsed >= 0f && elapsed <= MAX_SAMPLE_DAYS;
        float slow = !continuous ? 0f : burn <= 20 && previous.burn() <= 20
                ? Math.min(1f, previous.slowDays() + elapsed) : 0f;
        observations.put(player, new Sample(fleet, lease, time, now, burn, excluded, slow));
        if (!continuous || elapsed <= 0 || excluded || previous.excluded()) return 0;
        float pending = Float.parseFloat(fractions.getOrDefault(player, "0"));
        if (!Float.isFinite(pending) || pending < 0f || pending > 100000f) return 0;
        pending += rate(Math.min(previous.burn(), burn)) * elapsed;
        int chunk = HTPoints.BURN_POINT_CHUNK_SIZE;
        int awarded = chunk > 0 && slow > .3f ? ((int) pending / chunk) * chunk : 0;
        if (awarded > 0 || pending > 0f) fractions.put(player, Float.toString(pending - awarded));
        return awarded;
    }

    static float rate(float burn) {
        if (!Float.isFinite(burn) || burn <= 20) return 0f;
        if (burn <= 30) return interpolate(HTPoints.PER_DAY_AT_BURN_20, HTPoints.PER_DAY_AT_BURN_30, burn - 20);
        if (burn <= 40) return interpolate(HTPoints.PER_DAY_AT_BURN_30, HTPoints.PER_DAY_AT_BURN_40, burn - 30);
        return interpolate(HTPoints.PER_DAY_AT_BURN_40, HTPoints.PER_DAY_AT_BURN_50,
                Math.min(burn, HTPoints.MAX_BURN_FOR_POINT_GAIN) - 40);
    }

    private static float interpolate(int min, int max, float burn) { return min + (max - min) * burn / 10f; }
}
