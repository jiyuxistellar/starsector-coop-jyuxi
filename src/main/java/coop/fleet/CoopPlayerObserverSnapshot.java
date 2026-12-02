package coop.fleet;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import java.util.*;

/** Immutable selection from already-captured engine values. No world or registry reads. */
public final class CoopPlayerObserverSnapshot {
    public record Entry(String playerId, CampaignFleetAPI fleet, LocationAPI location,
                        String locationId, boolean hyperspace) { }

    private final List<CampaignFleetAPI> fleets, remoteFleets;
    private final List<LocationAPI> locations, orbitLocations;
    private final Set<String> locationIds;

    private CoopPlayerObserverSnapshot(Entry host, List<Entry> remotes) {
        Set<CampaignFleetAPI> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<CampaignFleetAPI> all = new ArrayList<>(), remote = new ArrayList<>();
        Map<String, Entry> places = new LinkedHashMap<>();
        if (host != null) add(host, all, seen, places);
        for (Entry entry : remotes) {
            if (entry != null && add(entry, all, seen, places)) remote.add(entry.fleet());
        }
        fleets = List.copyOf(all);
        remoteFleets = List.copyOf(remote);
        locations = places.values().stream().map(Entry::location).toList();
        orbitLocations = places.values().stream().filter(e -> !e.hyperspace()).map(Entry::location).toList();
        locationIds = Collections.unmodifiableSet(new LinkedHashSet<>(places.keySet()));
    }

    public static CoopPlayerObserverSnapshot select(Entry host, List<Entry> remotes) {
        return new CoopPlayerObserverSnapshot(host, Objects.requireNonNull(remotes, "remotes"));
    }

    private static boolean add(Entry entry, List<CampaignFleetAPI> fleets,
                               Set<CampaignFleetAPI> seen, Map<String, Entry> places) {
        if (entry.fleet() == null || !seen.add(entry.fleet())) return false;
        fleets.add(entry.fleet());
        if (entry.location() != null && entry.locationId() != null)
            places.putIfAbsent(entry.locationId(), entry);
        return true;
    }

    public List<CampaignFleetAPI> fleets() { return fleets; }
    public List<CampaignFleetAPI> remoteFleets() { return remoteFleets; }
    public List<LocationAPI> locations() { return locations; }
    public List<LocationAPI> orbitLocations() { return orbitLocations; }
    public Set<String> locationIds() { return locationIds; }
}
