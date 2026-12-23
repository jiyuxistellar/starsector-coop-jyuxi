package coop.combat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Exact surviving stock enemy group with independently attributed damage for each fleet. */
record CoopPursuitPair(List<CoopEncounterTargetHolds.PursuitWing> wings, Set<String> primaryRoster,
                       CoopPursuitDamage primaryDamage, Map<String, CoopPursuitDamage> supportingDamage,
                       Map<String, String> allies, String singletonState) {
    private static final int MAX_WIRE = CoopDelegatedBattleCoordinator.ROUND_CASUALTY_CHARS;
    private static final String ALLIES_PREFIX = "a:";
    private static final String SINGLETON_PREFIX = "s:";

    CoopPursuitPair(CoopEncounterTargetHolds.PursuitWing wing, Set<String> primaryRoster, CoopPursuitDamage primaryDamage) {
        this(wing, primaryRoster, primaryDamage, null);
    }

    CoopPursuitPair(CoopEncounterTargetHolds.PursuitWing wing, Set<String> primaryRoster,
                    CoopPursuitDamage primaryDamage, CoopPursuitDamage wingDamage) {
        this(List.of(wing), primaryRoster, primaryDamage, wingDamage == null ? Map.of() : Map.of(wing.target(), wingDamage));
    }

    CoopPursuitPair(List<CoopEncounterTargetHolds.PursuitWing> wings, Set<String> primaryRoster,
                    CoopPursuitDamage primaryDamage, Map<String, CoopPursuitDamage> supportingDamage) {
        this(wings, primaryRoster, primaryDamage, supportingDamage, Map.of());
    }

    CoopPursuitPair(List<CoopEncounterTargetHolds.PursuitWing> wings, Set<String> primaryRoster,
                    CoopPursuitDamage primaryDamage, Map<String, CoopPursuitDamage> supportingDamage,
                    Map<String, String> allies) {
        this(wings, primaryRoster, primaryDamage, supportingDamage, allies, "");
    }

    CoopPursuitPair {
        wings = wings.isEmpty() ? List.of() : CoopEncounterTargetHolds.canonicalWings(wings);
        allies = CoopEncounterTargetHolds.decodeAllies(allies, "", wings);
        String primaryState = wings.isEmpty() ? singletonState : wings.get(0).primaryState();
        if (!CoopEncounterTargetHolds.validSingletonState(wings, allies, singletonState)
                || wings.isEmpty() && singletonState.isEmpty())
            throw new IllegalArgumentException("invalid singleton pursuit state");
        primaryRoster = Set.copyOf(primaryRoster);
        supportingDamage = Map.copyOf(supportingDamage);
        var targets = new TreeSet<String>();
        for (var wing : wings) {
            targets.add(wing.target());
            var hit = supportingDamage.get(wing.target());
            if (hit != null && !wing.state().equals(CoopPursuitDamage.fingerprint(hit.survivors())))
                throw new IllegalArgumentException("invalid supporting pursuit damage");
        }
        if (!targets.containsAll(supportingDamage.keySet()) || primaryRoster.isEmpty() || primaryRoster.size() > CoopPursuitDamage.MAX_SHIPS
                || primaryRoster.stream().anyMatch(id -> !CoopPursuitDamage.validId(id))
                || primaryDamage != null && (!primaryRoster.equals(primaryDamage.survivors().keySet())
                || !primaryState.equals(CoopPursuitDamage.fingerprint(primaryDamage.survivors()))))
            throw new IllegalArgumentException("invalid restored pursuit group");
    }

    CoopEncounterTargetHolds.PursuitWing wing() { return wings.get(0); }

    String wire() {
        var parts = new ArrayList<String>();
        if (!allies.isEmpty()) parts.add(ALLIES_PREFIX + coop.compat.CoopNexCommandLedger.json(new java.util.TreeMap<>(allies)));
        if (!singletonState.isEmpty()) parts.add(SINGLETON_PREFIX + singletonState);
        parts.add(Integer.toString(wings.size()));
        for (var wing : wings) {
            parts.add(wing.target());
            parts.add(wing.primaryState());
            parts.add(wing.state());
            var hit = supportingDamage.get(wing.target());
            parts.add(hit == null ? "" : hit.wire());
        }
        parts.add(primaryDamage == null ? "" : primaryDamage.wire());
        if (primaryDamage == null) parts.addAll(new TreeSet<>(primaryRoster));
        String encoded = CoopCombatStringListCodec.pack(parts);
        if (encoded.length() > MAX_WIRE) throw new IllegalArgumentException("restored pursuit group too large");
        return encoded;
    }

    static CoopPursuitPair parse(String wire) {
        if (wire.isEmpty() || wire.length() > MAX_WIRE) throw new IllegalArgumentException("restored pursuit group size");
        var parts = CoopCombatStringListCodec.unpack(wire);
        if (parts.isEmpty()) throw new IllegalArgumentException("empty restored pursuit group");
        Map<String, Object> allies = Map.of();
        if (parts.get(0).startsWith(ALLIES_PREFIX)) {
            allies = coop.net.CoopJson.parseObject(parts.remove(0).substring(ALLIES_PREFIX.length()));
            if (allies.isEmpty() || parts.isEmpty()) throw new IllegalArgumentException("empty allied pursuit");
        }
        String singletonState = "";
        if (parts.get(0).startsWith(SINGLETON_PREFIX)) {
            singletonState = parts.remove(0).substring(SINGLETON_PREFIX.length());
            if (singletonState.isEmpty() || parts.isEmpty()) throw new IllegalArgumentException("empty singleton pursuit");
        }
        int count = Integer.parseInt(parts.get(0));
        int primaryIndex = count * 4 + 1;
        if (count < 0 || count > CoopEncounterTargetHolds.MAX_SUPPORTING || parts.size() <= primaryIndex
                || parts.size() > primaryIndex + 1 + CoopPursuitDamage.MAX_SHIPS) throw new IllegalArgumentException("restored pursuit group size");
        var wings = new ArrayList<CoopEncounterTargetHolds.PursuitWing>(count);
        var supporting = new LinkedHashMap<String, CoopPursuitDamage>();
        for (int i = 1; i < primaryIndex; i += 4) {
            var wing = new CoopEncounterTargetHolds.PursuitWing(parts.get(i), parts.get(i + 1), parts.get(i + 2));
            wings.add(wing);
            String damage = parts.get(i + 3);
            if (!damage.isEmpty()) supporting.put(wing.target(), CoopPursuitDamage.parse(damage));
        }
        if (parts.get(primaryIndex).isEmpty()) {
            var roster = Set.copyOf(parts.subList(primaryIndex + 1, parts.size()));
            if (roster.size() != parts.size() - primaryIndex - 1) throw new IllegalArgumentException("duplicate restored ship");
            return new CoopPursuitPair(wings, roster, null, supporting,
                    CoopEncounterTargetHolds.decodeAllies(allies, "", wings), singletonState);
        }
        if (parts.size() != primaryIndex + 1) throw new IllegalArgumentException("duplicate damaged pursuit roster");
        var damage = CoopPursuitDamage.parse(parts.get(primaryIndex));
        return new CoopPursuitPair(wings, damage.survivors().keySet(), damage, supporting,
                CoopEncounterTargetHolds.decodeAllies(allies, "", wings), singletonState);
    }
}
