package coop.career;

import coop.campaign.CoopNativeHullCaptain;

import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.TreeMap;
import java.util.ArrayList;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import java.util.TreeSet;

/** Read directly from the retained recipient after its stock roster has changed. */
record NativeDiktatPatrolState(String location, float x, float y, Set<String> roster,
                             NativeDiktatHullProof surrenderedHull, Map<String,Ship> ships) {
    NativeDiktatPatrolState(String location, float x, float y, Set<String> roster, NativeDiktatHullProof surrenderedHull) {
        this(location, x, y, roster, surrenderedHull, Map.of());
    }

    record Ship(String hull, float integrity, float readiness, float crew, float marines) {
        Ship {
            CareerBoard.word(hull, 256);
            if (!Float.isFinite(integrity) || integrity <= 0 || integrity > 1
                    || !Float.isFinite(readiness) || readiness < 0 || readiness > 1
                    || !Float.isFinite(crew) || crew < 0 || crew > Integer.MAX_VALUE
                    || !Float.isFinite(marines) || marines < 0 || marines > Integer.MAX_VALUE)
                throw new IllegalArgumentException("invalid combat member state");
        }
        static Ship capture(FleetMemberAPI m) {
            return new Ship(m.getHullSpec().getHullId(), m.getStatus().getHullFraction(), m.getRepairTracker().getCR(),
                    m.getCrewComposition().getCrew(), m.getCrewComposition().getMarines());
        }
        List<String> wire(String member) {
            return List.of(member, hull, Float.toHexString(integrity), Float.toHexString(readiness),
                    Float.toHexString(crew), Float.toHexString(marines));
        }
        void apply(FleetMemberAPI member) {
            member.getStatus().setHullFraction(integrity);
            var repair = member.getRepairTracker();
            if (repair instanceof com.fs.starfarer.campaign.fleet.RepairTracker stock && stock.getCROverride() != null)
                stock.setCROverride(readiness);
            else repair.setCR(readiness);
            member.getCrewComposition().setCrew(crew);
            member.getCrewComposition().setMarines(marines);
        }
    }

    NativeDiktatPatrolState withShips(Map<String,? extends FleetMemberAPI> members) {
        var conditions = new TreeMap<String,Ship>();
        members.forEach((id, m) -> conditions.put(id, Ship.capture(m)));
        return new NativeDiktatPatrolState(location, x, y, roster, surrenderedHull, conditions);
    }

    NativeDiktatPatrolState {
        CareerBoard.word(location, 200);
        if (!Float.isFinite(x) || !Float.isFinite(y)) throw new IllegalArgumentException("invalid patrol position");
        roster = Set.copyOf(roster);
        ships = Map.copyOf(ships);
        if (!ships.isEmpty() && !ships.keySet().equals(roster)) throw new IllegalArgumentException("incomplete patrol baseline");
        if (roster.isEmpty() || roster.size() > 512) throw new IllegalArgumentException("invalid patrol roster size");
        roster.forEach(id -> CareerBoard.word(id, 256));
        if (surrenderedHull != null && !roster.contains(surrenderedHull.condition().memberId()))
            throw new IllegalArgumentException("patrol hull is outside its registered roster");
    }

    List<Object> wire() {
        var wire = new ArrayList<Object>(List.of(location, Float.toHexString(x), Float.toHexString(y), List.copyOf(new TreeSet<>(roster)),
                surrenderedHull == null ? "" : surrenderedHull.encode()));
        if (!ships.isEmpty()) wire.add(new TreeMap<>(ships).entrySet().stream().map(e -> e.getValue().wire(e.getKey())).toList());
        return wire;
    }

    static NativeDiktatPatrolState read(Object raw) {
        if (!(raw instanceof List<?> row) || (row.size() != 5 && row.size() != 6) || !(row.get(3) instanceof List<?> members)
                || members.size() > 512) throw new IllegalArgumentException("invalid patrol readback");
        var roster = new TreeSet<String>();
        for (Object member : members) {
            if (!(member instanceof String id) || !roster.add(id))
                throw new IllegalArgumentException("ambiguous patrol member");
        }
        String hull = (String) row.get(4);
        var ships = new TreeMap<String,Ship>();
        if (row.size() == 6) {
            if (!(row.get(5) instanceof List<?> rows) || rows.size() != roster.size())
                throw new IllegalArgumentException("incomplete patrol states");
            for (Object item : rows) {
                if (!(item instanceof List<?> fields) || fields.size() != 6) throw new IllegalArgumentException("invalid patrol member");
                var ship = new Ship((String)fields.get(1), number(fields.get(2)), number(fields.get(3)),
                        number(fields.get(4)), number(fields.get(5)));
                if (ships.put((String)fields.get(0), ship) != null) throw new IllegalArgumentException("ambiguous patrol member");
            }
        }
        var state = new NativeDiktatPatrolState((String) row.get(0), Float.parseFloat((String) row.get(1)),
                Float.parseFloat((String) row.get(2)), roster, hull.isEmpty() ? null : NativeDiktatHullProof.decode(hull), ships);
        if (!state.wire().equals(row)) throw new IllegalArgumentException("noncanonical patrol readback");
        return state;
    }

    private static float number(Object field) { return Float.parseFloat((String) field); }

    boolean matchesRecipient(NativeDiktatHandoverLedger.Escrow escrow, Set<String> originalRoster, boolean hullLost) {
        String surrendered = escrow.offer().member();
        var expected = new TreeSet<>(originalRoster);
        if (hullLost) return surrenderedHull == null && !roster.contains(surrendered) && roster.equals(expected);
        expected.add(surrendered);
        if (!roster.equals(expected) || surrenderedHull == null || !surrendered.equals(surrenderedHull.condition().memberId()))
            return false;
        var original = NativeDiktatHullProof.decode(escrow.condition());
        if (original.battleCaptain() == null || !original.commander().equals(surrenderedHull.commander())) return false;
        var alias = CoopNativeHullCaptain.Snapshot.decode(original.commander()).orElseThrow();
        return surrenderedHull.materializeBattleCandidate(alias) != null;
    }
}
