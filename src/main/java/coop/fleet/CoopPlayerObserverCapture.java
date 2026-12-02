package coop.fleet;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;

/** Engine boundary for one observation. Registry cleanup remains outside the selection rule. */
public final class CoopPlayerObserverCapture {
    private final Supplier<Map<String, CampaignFleetAPI>> liveMirrors;
    private final Supplier<CampaignFleetAPI> legacyMirror;
    private final Function<com.fs.starfarer.api.campaign.LocationAPI, String> locationKey;

    public CoopPlayerObserverCapture(Supplier<Map<String, CampaignFleetAPI>> liveMirrors,
                                     Supplier<CampaignFleetAPI> legacyMirror,
                                     Function<com.fs.starfarer.api.campaign.LocationAPI, String> locationKey) {
        this.liveMirrors = Objects.requireNonNull(liveMirrors, "liveMirrors");
        this.legacyMirror = Objects.requireNonNull(legacyMirror, "legacyMirror");
        this.locationKey = Objects.requireNonNull(locationKey, "locationKey");
    }

    public CoopPlayerObserverSnapshot capture(SectorAPI sector) {
        CoopPlayerObserverSnapshot.Entry host = null;
        try { if (sector != null) host = entry("", sector.getPlayerFleet()); }
        catch (RuntimeException | LinkageError unavailable) { /* retain remote observers */ }
        var remotes = new ArrayList<CoopPlayerObserverSnapshot.Entry>();
        var live = liveMirrors.get();
        for (var remote : live.entrySet()) remotes.add(entry(remote.getKey(), remote.getValue()));
        // Legacy two-player saves can publish an unkeyed mirror; never add it twice.
        if (live.isEmpty()) remotes.add(entry("", legacyMirror.get()));
        return CoopPlayerObserverSnapshot.select(host, remotes);
    }

    private CoopPlayerObserverSnapshot.Entry entry(String playerId, CampaignFleetAPI fleet) {
        if (fleet == null) return null;
        try {
            var location = fleet.getContainingLocation();
            String key = location == null ? null : locationKey.apply(location);
            boolean hyperspace = true;
            try { if (location != null) hyperspace = location.isHyperspace(); }
            catch (RuntimeException | LinkageError unavailable) { /* exclude orbit, retain motion */ }
            return new CoopPlayerObserverSnapshot.Entry(playerId, fleet, location,
                    key, hyperspace);
        } catch (RuntimeException | LinkageError unavailable) {
            return new CoopPlayerObserverSnapshot.Entry(playerId, fleet, null, null, false);
        }
    }
}
