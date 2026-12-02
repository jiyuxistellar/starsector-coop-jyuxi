package coop.combat;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignEventListener.FleetDespawnReason;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

/** Exact stock allied NPC personnel and surviving original ship state. */
final class CoopNativeAllyLoss {
    static final int MAX_WIRE_CHARS = 64_000;
    private static final int MAX_MEMBERS = 256;
    private static final String TERMINAL_PREFIX = "lost:";

    private CoopNativeAllyLoss() {}

    static boolean isFingerprint(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }

    static boolean isTerminalFingerprint(String state) {
        return state != null && state.startsWith(TERMINAL_PREFIX)
                && isFingerprint(state.substring(TERMINAL_PREFIX.length()));
    }

    static String terminalFingerprint(Fleet state) {
        if (!state.members().isEmpty()) throw new IllegalArgumentException("terminal ally has survivors");
        return TERMINAL_PREFIX + state.fingerprint();
    }

    static Set<String> terminalAllyIds(Map<String, String> allies) {
        var result = new TreeSet<String>();
        allies.forEach((id, state) -> {
            if (isTerminalFingerprint(state)) result.add(id);
        });
        return Set.copyOf(result);
    }

    static Map<String, String> survivingAllyStates(Map<String, String> allies) {
        var result = new LinkedHashMap<>(allies);
        result.keySet().removeAll(terminalAllyIds(allies));
        return Map.copyOf(result);
    }

    record Ship(float cr, float hull, float crew, float marines) {
        Ship {
            if (!Float.isFinite(cr) || cr < 0 || cr > 1 || !Float.isFinite(hull) || hull <= 0 || hull > 1
                    || !validPersonnel(crew) || !validPersonnel(marines))
                throw new IllegalArgumentException("invalid allied native ship state");
        }

        private static boolean validPersonnel(float value) {
            return Float.isFinite(value) && value >= 0 && value <= Integer.MAX_VALUE;
        }

        private boolean compatible(Ship before, Ship after) {
            return (cr == before.cr || cr == after.cr) && (hull == before.hull || hull == after.hull)
                    && (crew == before.crew || crew == after.crew) && (marines == before.marines || marines == after.marines);
        }
    }

    record Fleet(Map<String, Ship> members, int crew, int marines) {
        Fleet {
            members = Map.copyOf(members);
            if (members.size() > MAX_MEMBERS || crew < 0 || marines < 0
                    || members.keySet().stream().anyMatch(id -> !CoopPursuitDamage.validId(id)))
                throw new IllegalArgumentException("invalid allied native fleet state");
        }

        String fingerprint() {
            try {
                var hash = MessageDigest.getInstance("SHA-256");
                return HexFormat.of().formatHex(hash.digest(
                        CoopCombatStringListCodec.pack(fields()).getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException unavailable) {
                throw new IllegalStateException("SHA-256 unavailable", unavailable);
            }
        }

        private List<String> fields() {
            var rows = new ArrayList<String>();
            rows.add(Integer.toString(crew));
            rows.add(Integer.toString(marines));
            rows.add(Integer.toString(members.size()));
            for (String id : new TreeSet<>(members.keySet())) {
                var ship = members.get(id);
                rows.add(id);
                rows.add(Integer.toString(Float.floatToIntBits(ship.cr)));
                rows.add(Integer.toString(Float.floatToIntBits(ship.hull)));
                rows.add(Integer.toString(Float.floatToIntBits(ship.crew)));
                rows.add(Integer.toString(Float.floatToIntBits(ship.marines)));
            }
            return rows;
        }
    }

    record Outcome(Fleet survivors, Set<String> lost) {
        Outcome {
            lost = Set.copyOf(lost);
            if (lost.isEmpty() && survivors.members.isEmpty() || lost.size() + survivors.members.size() > MAX_MEMBERS
                    || lost.stream().anyMatch(id -> !CoopPursuitDamage.validId(id) || survivors.members.containsKey(id)))
                throw new IllegalArgumentException("invalid allied native losses");
        }

        boolean agreesWith(Fleet original) {
            if (original.members.isEmpty() || original.crew < survivors.crew || original.marines < survivors.marines
                    || original.members.size() != survivors.members.size() + lost.size()
                    || !original.members.keySet().containsAll(lost)) return false;
            for (var entry : survivors.members.entrySet()) {
                var prior = original.members.get(entry.getKey());
                if (prior == null || entry.getValue().crew > prior.crew || entry.getValue().marines > prior.marines) return false;
            }
            return true;
        }

        boolean destroyed() {
            return survivors.members.isEmpty();
        }

        String wire() {
            var rows = new ArrayList<>(survivors.fields());
            rows.addAll(new TreeSet<>(lost));
            String result = CoopCombatStringListCodec.pack(rows);
            if (result.length() > MAX_WIRE_CHARS) throw new IllegalArgumentException("allied result too large");
            return result;
        }

        static Outcome parse(String raw) {
            if (raw.isEmpty() || raw.length() > MAX_WIRE_CHARS) throw new IllegalArgumentException("allied result size");
            var fields = CoopCombatStringListCodec.unpack(raw);
            if (fields.size() < 4) throw new IllegalArgumentException("missing allied result");
            int crew = Integer.parseInt(fields.get(0));
            int marines = Integer.parseInt(fields.get(1));
            int size = Integer.parseInt(fields.get(2));
            if (size < 0 || size > MAX_MEMBERS || fields.size() < 3 + size * 5)
                throw new IllegalArgumentException("invalid allied member count");
            var members = new LinkedHashMap<String, Ship>();
            int offset = 3;
            for (int i = 0; i < size; i++, offset += 5) {
                var ship = new Ship(number(fields.get(offset + 1)), number(fields.get(offset + 2)),
                        number(fields.get(offset + 3)), number(fields.get(offset + 4)));
                if (members.putIfAbsent(fields.get(offset), ship) != null)
                    throw new IllegalArgumentException("duplicate allied member");
            }
            var destroyed = fields.subList(offset, fields.size());
            var lost = Set.copyOf(destroyed);
            if (lost.size() != destroyed.size()) throw new IllegalArgumentException("duplicate allied casualty");
            return new Outcome(new Fleet(members, crew, marines), lost);
        }

        private static float number(String wire) {
            return Float.intBitsToFloat(Integer.parseInt(wire));
        }
    }

    /** Only a real native terminal callback may retire an already verified empty fleet. */
    static final class TerminalDespawn {
        private Outcome attempted;
        private boolean confirmed;

        boolean apply(CampaignFleetAPI fleet, Fleet original, Outcome outcome) {
            if (attempted != null) return confirmed && attempted.equals(outcome);
            if (!outcome.destroyed() || !outcome.lost().equals(original.members().keySet())
                    || !fleet.isAlive() || fleet.isDespawning() || Boolean.TRUE.equals(fleet.getAbortDespawn())) return false;
            if (!reconcile(fleet, original, outcome) || fleet.isDespawning()) return false;
            attempted = outcome;
            // The native BattleAPI exists on the tactical authority only. Use the same stock
            // nonlocal-despawn contract as CoopBattleResultReconciler for this ordinary NPC.
            fleet.despawn(FleetDespawnReason.DESTROYED_BY_BATTLE, null);
            confirmed = (fleet.isDespawning() || !fleet.isAlive())
                    && fleet.getFleetData().getMembersListCopy().isEmpty();
            return confirmed;
        }
    }

    static Fleet read(CampaignFleetAPI fleet, Function<FleetMemberAPI, String> memberId) {
        var members = index(fleet, memberId);
        var rows = new LinkedHashMap<String, Ship>();
        members.forEach((id, member) -> rows.put(id, read(member)));
        var cargo = fleet.getCargo();
        return new Fleet(rows, cargo.getCrew(), cargo.getMarines());
    }

    private static Map<String, FleetMemberAPI> index(CampaignFleetAPI fleet, Function<FleetMemberAPI, String> memberId) {
        var members = new LinkedHashMap<String, FleetMemberAPI>();
        for (var member : fleet.getFleetData().getMembersListCopy()) {
            String id = memberId.apply(member);
            if (!CoopPursuitDamage.validId(id) || members.putIfAbsent(id, member) != null)
                throw new IllegalArgumentException("unproven native allied member");
        }
        return members;
    }

    private static Ship read(FleetMemberAPI member) {
        var personnel = member.getCrewComposition();
        return new Ship(member.getRepairTracker().getCR(), member.getStatus().getHullFraction(),
                personnel.getCrew(), personnel.getMarines());
    }

    /** Retain the engine originals. A retry can complete a write interrupted between fields or members. */
    static boolean reconcile(CampaignFleetAPI fleet, Fleet original, Outcome result) {
        if (!result.agreesWith(original)) return false;
        var current = read(fleet, FleetMemberAPI::getId);
        if (!current.members.keySet().containsAll(result.survivors.members.keySet())
                || !original.members.keySet().containsAll(current.members.keySet())
                || current.crew != original.crew && current.crew != result.survivors.crew
                || current.marines != original.marines && current.marines != result.survivors.marines) return false;
        for (var entry : current.members.entrySet()) {
            var before = original.members.get(entry.getKey());
            var after = result.survivors.members.getOrDefault(entry.getKey(), before);
            if (!entry.getValue().compatible(before, after)) return false;
        }
        var physical = index(fleet, FleetMemberAPI::getId);
        var cargo = fleet.getCargo();
        for (var entry : result.survivors.members.entrySet()) {
            var member = physical.get(entry.getKey());
            var before = current.members.get(entry.getKey());
            var after = entry.getValue();
            if (before.cr != after.cr) member.getRepairTracker().setCR(after.cr);
            if (before.hull != after.hull) member.getStatus().setHullFraction(after.hull);
            if (before.crew != after.crew) member.getCrewComposition().setCrew(after.crew);
            if (before.marines != after.marines) member.getCrewComposition().setMarines(after.marines);
        }
        if (current.crew != result.survivors.crew)
            cargo.removeItems(CargoAPI.CargoItemType.RESOURCES, Commodities.CREW, current.crew - result.survivors.crew);
        if (current.marines != result.survivors.marines) cargo.removeMarines(current.marines - result.survivors.marines);
        for (String id : result.lost) {
            var member = physical.get(id);
            if (member != null) fleet.removeFleetMemberWithDestructionFlash(member);
        }
        return result.survivors.equals(read(fleet, FleetMemberAPI::getId));
    }
}
