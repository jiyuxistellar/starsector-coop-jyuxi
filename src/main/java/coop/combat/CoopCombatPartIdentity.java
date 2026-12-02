package coop.combat;

import com.fs.starfarer.api.combat.ShipAPI;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;

/** One capture's battle-owned part identities; native objects are never retained by this table. */
final class CoopCombatPartIdentity {
    static final int LIMIT = 8192;
    private static final class Key extends WeakReference<ShipAPI> {
        private final int hash;
        Key(ShipAPI ship, ReferenceQueue<ShipAPI> queue) {
            super(ship, queue);
            hash = System.identityHashCode(ship);
        }
        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object other) {
            if (this == other) return true;
            ShipAPI mine = get();
            return other instanceof Key key && mine != null && mine == key.get();
        }
    }
    private final ReferenceQueue<ShipAPI> retired = new ReferenceQueue<>();
    private final Map<Key, String> identities = new HashMap<>();
    private long sequence;

    String known(ShipAPI ship) {
        for (Key key; (key = (Key) retired.poll()) != null;) identities.remove(key);
        return identities.isEmpty() ? null : identities.get(new Key(ship, null));
    }

    String identity(ShipAPI ship, String authority, String nativeId) {
        String known = known(ship);
        if (known != null) return known;
        if (identities.size() >= LIMIT) throw new IllegalStateException("live combat part identity bound exceeded");
        String local = nativeId == null || nativeId.isBlank()
                ? "runtime-part:" + (++sequence) : "engine-part:" + nativeId;
        String id = new CoopBattleEntityId(authority, local).wireKey();
        identities.put(new Key(ship, retired), id);
        return id;
    }

    void clear() {
        identities.clear();
        while (retired.poll() != null) { }
        sequence = 0;
    }
}
