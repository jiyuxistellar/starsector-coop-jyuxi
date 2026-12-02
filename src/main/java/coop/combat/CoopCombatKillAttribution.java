package coop.combat;

import com.fs.starfarer.api.combat.BeamAPI;
import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.fs.starfarer.api.combat.DamagingProjectileAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;

import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** The campaign consumes exact native casualty objects after the tactical engine returns. */
final class CoopCombatKillAttribution {
    private static final int MAX_ROUNDS = 4;
    private static final int MAX_CASUALTIES = 512;

    private record Strike(Object cause, ShipAPI attacker, FleetMemberAPI victim, float hitpoints) {}

    private final Map<ShipAPI, ArrayDeque<Strike>> strikes = new IdentityHashMap<>();
    private final Map<String, Map<FleetMemberAPI, CoopBattleEntityId>> rounds = new LinkedHashMap<>();

    void before(Object cause, CombatEntityAPI target) {
        if (!(target instanceof ShipAPI ship) || !wholeShip(ship)) return;
        if (strikes.size() >= MAX_CASUALTIES && !strikes.containsKey(ship)) return;
        var pending = strikes.computeIfAbsent(ship, ignored -> new ArrayDeque<>());
        if (pending.size() >= 8) {
            // A nested stack that cannot be paired must not become evidence.
            pending.clear();
            pending.add(new Strike(null, null, null, 0f));
            return;
        }
        float hp = ship.getHitpoints();
        boolean living = Float.isFinite(hp) && hp > 0f && !ship.isHulk();
        pending.addLast(new Strike(cause, sourceShip(cause), living ? ship.getFleetMember() : null, living ? hp : 0f));
    }

    void after(String round, Object cause, CombatEntityAPI target, float hullDamage,
               Function<ShipAPI, String> sourceIdentity) {
        if (!(target instanceof ShipAPI ship)) return;
        var pending = strikes.get(ship);
        if (pending == null) return;
        var strike = pending.removeLast();
        if (pending.isEmpty()) strikes.remove(ship);
        if (strike.victim == null || strike.attacker == null || !Float.isFinite(hullDamage)
                || hullDamage < strike.hitpoints || round.isBlank()) return;
        float hp = ship.getHitpoints();
        if (!Float.isFinite(hp) || hp > 0f && !ship.isHulk()) return;
        var attacker = sourceShip(cause);
        if ((strike.cause != cause && strike.attacker != attacker) || strike.attacker == ship
                || !wholeShip(strike.attacker) || strike.attacker.getOwner() == ship.getOwner()) return;

        var victim = strike.victim;
        if (victim.getId() == null || victim.getId().isBlank()
                || !victim.getId().equals(ship.getFleetMemberId())) return;
        String source = sourceIdentity.apply(strike.attacker);
        if (source == null || source.isBlank()) return;
        var identity = CoopBattleEntityId.fromWireKey(source);
        if (!rounds.containsKey(round) && rounds.size() >= MAX_ROUNDS)
            rounds.remove(rounds.keySet().iterator().next());
        var kills = rounds.computeIfAbsent(round, ignored -> new IdentityHashMap<>());
        if (kills.size() < MAX_CASUALTIES) kills.putIfAbsent(victim, identity);
    }

    Map<FleetMemberAPI, CoopBattleEntityId> fromNativeCasualties(String round, Set<FleetMemberAPI> casualties) {
        var observed = rounds.get(round);
        if (observed == null) return Map.of();
        Map<FleetMemberAPI, CoopBattleEntityId> exact = new IdentityHashMap<>();
        for (var member : casualties) {
            var source = observed.get(member);
            if (source != null) exact.put(member, source);
        }
        return exact;
    }

    void clearPending() {
        strikes.clear();
    }

    void close() {
        clearPending();
        rounds.clear();
    }

    private static boolean wholeShip(ShipAPI ship) {
        return !ship.isFighter() && !ship.isDrone() && !ship.isStationModule() && !ship.isShuttlePod();
    }

    private static ShipAPI sourceShip(Object source) {
        if (source instanceof DamagingProjectileAPI projectile) return projectile.getSource();
        if (source instanceof BeamAPI beam) return beam.getSource();
        if (source instanceof WeaponAPI weapon) return weapon.getShip();
        return source instanceof ShipAPI ship ? ship : null;
    }
}
