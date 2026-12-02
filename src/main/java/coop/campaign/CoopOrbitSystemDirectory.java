package coop.campaign;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import java.util.Objects;
import java.util.function.Function;

/** Campaign-thread cache of the stable address of each visited sweep slot, never of live orbits.
 * The caller supplies the engine's current list on every tick; matching only its size would miss
 * same-size replacements and reordering. Slots are bounded by that current list's cardinality.
 */
final class CoopOrbitSystemDirectory {
    private record Slot(StarSystemAPI system, String nativeId, boolean temporary, String key) { }
    private static final Slot[] NO_SLOTS = new Slot[0];

    private final Function<StarSystemAPI, String> resolver;
    private SectorAPI owner;
    private Object persistentData, addressIndex;
    private Slot[] slots = NO_SLOTS;
    private boolean cacheable;

    CoopOrbitSystemDirectory(Function<StarSystemAPI, String> resolver) {
        this.resolver = Objects.requireNonNull(resolver, "resolver");
    }

    /** The immutable world-address index is an identity token, installed by the assembler. */
    void prepare(SectorAPI sector, Object currentAddressIndex, int systemCount) {
        if (sector == null || systemCount <= 0) { clear(); return; }
        Object currentData;
        try { currentData = sector.getPersistentData(); }
        catch (RuntimeException | LinkageError unavailable) {
            // Caching must not add a prerequisite to the original location resolver.
            clear(); return;
        }
        if (owner != sector || persistentData != currentData || addressIndex != currentAddressIndex
                || slots.length != systemCount) {
            slots = new Slot[systemCount];
            owner = sector; persistentData = currentData; addressIndex = currentAddressIndex;
        }
        cacheable = true;
    }

    String keyAt(int index, StarSystemAPI system) {
        if (system == null) {
            if (cacheable) slots[index] = null;
            return null;
        }
        if (!cacheable) return resolver.apply(system);
        String nativeId;
        boolean temporary;
        try {
            nativeId = system.getId();
            // With no world index the resolver only uses getId; do not introduce a tag read.
            temporary = addressIndex != null && system.hasTag(Tags.TEMPORARY_LOCATION);
        } catch (RuntimeException | LinkageError unavailable) {
            // Indexed objects can still resolve when an optional native metadata accessor fails.
            slots[index] = null;
            return resolver.apply(system);
        }
        Slot previous = slots[index];
        if (previous != null && previous.system() == system
                && Objects.equals(previous.nativeId(), nativeId) && previous.temporary() == temporary)
            return previous.key();
        slots[index] = null;
        String key = resolver.apply(system);
        // Publish only after the authoritative resolver has accepted this exact live object.
        if (key != null && !key.isBlank()) slots[index] = new Slot(system, nativeId, temporary, key);
        return key;
    }

    void clear() {
        owner = null; persistentData = null; addressIndex = null;
        slots = NO_SLOTS; cacheable = false;
    }
}
