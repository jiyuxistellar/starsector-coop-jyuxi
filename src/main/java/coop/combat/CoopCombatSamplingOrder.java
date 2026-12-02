package coop.combat;

import com.fs.starfarer.api.combat.DamagingProjectileAPI;
import com.fs.starfarer.api.combat.MissileAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import coop.util.CoopPerformanceDiagnostics;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.ToIntFunction;

/** Game-thread selection state, owned by one battle capture. */
final class CoopCombatSamplingOrder {
    private static final int WEAPONS = CoopCombatAuthorityFrame.MAX_WEAPONS;
    private static final int MAIN_WEAPON_SHARE = 384;

    private final Lane<ShipAPI> mainShips = new Lane<>();
    private final Lane<ShipAPI> fighters = new Lane<>();
    private final Lane<DamagingProjectileAPI> mines = new Lane<>();
    private final Lane<DamagingProjectileAPI> missiles = new Lane<>();
    private final Lane<DamagingProjectileAPI> ballistics = new Lane<>();
    private ShipAPI deferred;
    private boolean ownSkippedLast;
    private boolean deferFighter;

    List<ShipAPI> ships(List<ShipAPI> roster, ShipAPI player, int capacity,
                       ToIntFunction<ShipAPI> weaponCounts) {
        reconcileShips(roster, player);
        var page = new ShipPage(weaponCounts);
        int ownCount = player == null ? WEAPONS + 1 : page.count(player);
        int deferredWeapons = serveDeferred(player, ownCount, page);
        boolean ownSelected = ownCount <= WEAPONS - page.weapons() && page.size() < capacity;
        if (ownSelected) page.add(player);
        ownSkippedLast = ownCount <= WEAPONS && !ownSelected;

        int mainBudget = WEAPONS - page.weapons();
        if (fighters.size() > 0) {
            int reservedMain = (ownSelected ? ownCount : 0) + deferredWeapons;
            mainBudget = Math.min(mainBudget, Math.max(0, MAIN_WEAPON_SHARE - reservedMain));
        }
        int mainSlots = capacity - Math.min(fighters.size(), Math.max(1, capacity / 4));
        ShipAPI blockedMain = serve(mainShips, page, mainBudget, mainSlots);
        ShipAPI blockedFighter = serve(fighters, page, WEAPONS - page.weapons(), capacity);
        rememberBlocked(blockedMain, blockedFighter);
        page.reportOmitted(roster);
        return page.selected;
    }

    private void reconcileShips(List<ShipAPI> roster, ShipAPI player) {
        var main = new ArrayList<ShipAPI>();
        var small = new ArrayList<ShipAPI>();
        for (ShipAPI ship : roster) {
            if (ship == null) continue;
            boolean fighter = ship.isFighter() || ship.isDrone();
            if (ship == player) continue;
            (fighter ? small : main).add(ship);
        }
        mainShips.reconcile(main);
        fighters.reconcile(small);
    }

    private int serveDeferred(ShipAPI player, int ownCount, ShipPage page) {
        if (deferred == null || deferred == player || page.count(deferred) > WEAPONS) {
            deferred = null;
            return 0;
        }
        int count = page.count(deferred);
        // Two hulls that each fit a page but cannot share it get alternating full pages.
        if (ownSkippedLast && ownCount <= WEAPONS && count + ownCount > WEAPONS) return 0;
        page.add(deferred);
        int mainWeapons = mainShips.contains(deferred) ? count : 0;
        mainShips.served(deferred);
        fighters.served(deferred);
        deferred = null;
        return mainWeapons;
    }

    private static ShipAPI serve(Lane<ShipAPI> lane, ShipPage page, int budget, int slots) {
        int available = lane.size();
        for (int visited = 0; visited < available && page.size() < slots; visited++) {
            ShipAPI ship = lane.first();
            int count = page.count(ship);
            if (!page.includes(ship) && count <= WEAPONS) {
                if (count > budget) return ship;
                page.add(ship);
                budget -= count;
            }
            lane.rotate();
        }
        return null;
    }

    private void rememberBlocked(ShipAPI main, ShipAPI fighter) {
        if (deferred != null) return;
        if (main == null || fighter == null) {
            deferred = main == null ? fighter : main;
            return;
        }
        deferred = deferFighter ? fighter : main;
        deferFighter = !deferFighter;
    }

    List<DamagingProjectileAPI> projectiles(List<MissileAPI> nativeMissiles,
                                             List<DamagingProjectileAPI> projectiles, int capacity) {
        reconcileProjectiles(nativeMissiles, projectiles);
        var mineShare = new Share(mines, 32);
        var missileShare = new Share(missiles, 32);
        var ballisticShare = new Share(ballistics, 64);
        int spare = capacity - mineShare.limit - missileShare.limit - ballisticShare.limit;
        while (spare > 0) {
            int before = spare;
            spare = missileShare.grow(spare);
            spare = ballisticShare.grow(spare);
            spare = mineShare.grow(spare);
            if (spare == before) break;
        }
        var selected = new ArrayList<DamagingProjectileAPI>();
        mineShare.take(selected);
        missileShare.take(selected);
        ballisticShare.take(selected);
        CoopPerformanceDiagnostics.capacity(1, mineShare.omitted() + missileShare.omitted());
        CoopPerformanceDiagnostics.capacity(2, ballisticShare.omitted());
        return selected;
    }

    private void reconcileProjectiles(List<MissileAPI> nativeMissiles, List<DamagingProjectileAPI> projectiles) {
        var mineRows = new ArrayList<DamagingProjectileAPI>();
        var missileRows = new ArrayList<DamagingProjectileAPI>();
        var otherRows = new ArrayList<DamagingProjectileAPI>();
        Set<DamagingProjectileAPI> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var rows : List.<List<? extends DamagingProjectileAPI>>of(nativeMissiles, projectiles)) {
            for (var shot : rows) {
                if (shot == null || !seen.add(shot) || shot.isExpired()) continue;
                if (shot instanceof MissileAPI missile) {
                    (missile.isMine() ? mineRows : missileRows).add(shot);
                } else {
                    otherRows.add(shot);
                }
            }
        }
        mines.reconcile(mineRows);
        missiles.reconcile(missileRows);
        ballistics.reconcile(otherRows);
    }

    void clear() {
        mainShips.clear();
        fighters.clear();
        mines.clear();
        missiles.clear();
        ballistics.clear();
        deferred = null;
        ownSkippedLast = false;
        deferFighter = false;
    }

    private static final class ShipPage {
        private final ToIntFunction<ShipAPI> counts;
        private final Set<ShipAPI> included = Collections.newSetFromMap(new IdentityHashMap<>());
        private final List<ShipAPI> selected = new ArrayList<>();
        private int weapons;

        ShipPage(ToIntFunction<ShipAPI> counts) { this.counts = counts; }
        boolean includes(ShipAPI ship) { return included.contains(ship); }
        int count(ShipAPI ship) { return counts.applyAsInt(ship); }
        int size() { return selected.size(); }
        int weapons() { return weapons; }

        void add(ShipAPI ship) {
            included.add(ship);
            selected.add(ship);
            weapons += count(ship);
        }

        void reportOmitted(List<ShipAPI> roster) {
            for (ShipAPI ship : roster) {
                if (ship == null || includes(ship)) continue;
                CoopPerformanceDiagnostics.capacity(0, 1);
                CoopPerformanceDiagnostics.capacity(3, count(ship));
            }
        }
    }

    private static final class Share {
        private final Lane<DamagingProjectileAPI> lane;
        private int limit;

        Share(Lane<DamagingProjectileAPI> lane, int minimum) {
            this.lane = lane;
            limit = Math.min(lane.size(), minimum);
        }

        int grow(int spare) {
            if (spare == 0 || limit == lane.size()) return spare;
            limit++;
            return spare - 1;
        }

        void take(List<DamagingProjectileAPI> selected) {
            for (int index = 0; index < limit; index++) {
                selected.add(lane.first());
                lane.rotate();
            }
        }

        int omitted() { return lane.size() - limit; }
    }

    /** An identity FIFO keeps its place through native roster reordering. */
    private static final class Lane<T> {
        private final ArrayDeque<T> queue = new ArrayDeque<>();
        private final Set<T> known = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Set<T> present = Collections.newSetFromMap(new IdentityHashMap<>());

        void reconcile(List<T> live) {
            present.addAll(live);
            queue.removeIf(item -> !present.contains(item));
            known.retainAll(present);
            for (T item : live) if (known.add(item)) queue.addLast(item);
            present.clear();
        }

        int size() { return queue.size(); }
        T first() { return queue.getFirst(); }
        boolean contains(T item) { return known.contains(item); }
        void rotate() { queue.addLast(queue.removeFirst()); }

        void served(T item) {
            if (!known.contains(item)) return;
            queue.removeIf(other -> other == item);
            queue.addLast(item);
        }

        void clear() {
            queue.clear();
            known.clear();
            present.clear();
        }
    }
}
