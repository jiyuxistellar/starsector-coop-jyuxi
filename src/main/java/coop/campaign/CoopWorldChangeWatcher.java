package coop.campaign;

import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import coop.seed.CoopWorldIdentityRegistry;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** A session's observed local world objects and pending spawn/consume publications. */
final class CoopWorldChangeWatcher {
    static final long INTERVAL_MILLIS = 250L;

    interface Port {
        String consumeKey(SectorEntityToken entity);
        boolean isConstruction(SectorEntityToken entity);
        String publishConstruction(SectorEntityToken entity, LocationAPI location);
        void publishConsumption(String id);
        void enteredLocation(LocationAPI location);
    }

    private final Port port;
    private final Set<String> tracked = new HashSet<>();
    private final Set<String> observed = new HashSet<>();
    private final List<SectorEntityToken> constructions = new ArrayList<>();
    private final List<String> consumed = new ArrayList<>();
    private String location;
    private long lastScan;

    CoopWorldChangeWatcher(Port port) { this.port = port; }

    boolean beginScan(long now) {
        if (!shouldScan(lastScan, now)) return false;
        lastScan = now;
        return true;
    }

    static boolean shouldScan(long previous, long now) {
        long elapsed = now - previous;
        return previous == 0 || elapsed < 0 || elapsed >= INTERVAL_MILLIS;
    }

    void forget(String consumedRemotely) { tracked.remove(consumedRemotely); }

    /** A host image just replaced an object in our current system. Only migrate
     * that pair. Clearing the watcher would lose unrelated native changes. */
    void replacedByBaseline(SectorEntityToken before,SectorEntityToken after) {
        if(location==null || !location.equals(CoopWorldIdentityRegistry.locationKey(after.getContainingLocation())))return;
        String old=port.consumeKey(before), next=port.consumeKey(after);
        if(old!=null)tracked.remove(old);
        if(next!=null)tracked.add(next);
    }

    void clear() {
        tracked.clear();
        observed.clear();
        constructions.clear();
        consumed.clear();
        location = null;
        lastScan = 0;
    }

    void scan(LocationAPI current) {
        if (current == null || current.isHyperspace()) {
            tracked.clear();
            location = null;
            return;
        }

        collect(current);
        String key = CoopWorldIdentityRegistry.locationKey(current);
        if (!Objects.equals(key, location)) {
            // Moving between systems establishes a fresh baseline without emitting a delta.
            location = key;
            tracked.clear();
            tracked.addAll(observed);
            constructions.clear();
            port.enteredLocation(current);
            return;
        }

        // A construction can consume its source in the same pass. Publish SPAWN first.
        publishConstructions(current);
        publishConsumptions();
        tracked.addAll(observed);
    }

    private void collect(LocationAPI current) {
        observed.clear();
        constructions.clear();
        for (SectorEntityToken entity : current.getAllEntities()) {
            String key = port.consumeKey(entity);
            if (key == null) continue;
            observed.add(key);
            if (!tracked.contains(key) && port.isConstruction(entity)) constructions.add(entity);
        }
    }

    private void publishConstructions(LocationAPI current) {
        for (var entity : constructions) {
            String previous = port.consumeKey(entity);
            String tagged = port.publishConstruction(entity, current);
            if (tagged == null) continue;
            // Native tagging replaces the engine ID. Record the ID the next pass will observe.
            observed.remove(previous);
            observed.add(tagged);
        }
        constructions.clear();
    }

    private void publishConsumptions() {
        consumed.clear();
        for (String id : tracked) if (!observed.contains(id)) consumed.add(id);
        for (String id : consumed) {
            tracked.remove(id);
            port.publishConsumption(id);
        }
        consumed.clear();
    }
}
