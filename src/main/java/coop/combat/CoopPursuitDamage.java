package coop.combat;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.util.Misc;
import coop.debug.CoopOwnFleetProbe;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;

/** Exact original NPC losses and the native post-engagement state of the remaining ships. */
record CoopPursuitDamage(Set<String> lost, Map<String, Ship> survivors) {
    static final int MAX_SHIPS = coop.save.CoopGuestSnapshotRecoveryExecutor.MAX_SHIPS;
    // NPC set snapshots use the same 0.001 precision for CR and hull on the guest mirror.
    private static final int STATE_SCALE = 1000;
    private static final int MAX_WIRE = CoopDelegatedBattleCoordinator.ROUND_CASUALTY_CHARS;

    record Ship(int cr, int hull) {
        Ship {
            if (cr < 0 || cr > STATE_SCALE || hull <= 0 || hull > STATE_SCALE) {
                throw new IllegalArgumentException("invalid pursuit ship state");
            }
        }
    }

    CoopPursuitDamage {
        lost = Set.copyOf(lost);
        survivors = Map.copyOf(survivors);
        if (lost.isEmpty() || survivors.isEmpty() || lost.size() + survivors.size() > MAX_SHIPS
                || lost.stream().anyMatch(id -> !validId(id))
                || survivors.keySet().stream().anyMatch(id -> !validId(id))
                || !Collections.disjoint(lost, survivors.keySet())) {
            throw new IllegalArgumentException("invalid partial pursuit roster");
        }
    }

    static boolean hasOrdinaryNativeContext(CampaignFleetAPI fleet) {
        var memory = fleet.getMemoryWithoutUpdate();
        if (memory == null || memory.contains(MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN)) return false;
        var triggers = Misc.getDefeatTriggers(fleet, false);
        return triggers == null || triggers.isEmpty();
    }

    static Set<String> roster(CampaignFleetAPI fleet, Function<FleetMemberAPI, String> ids) {
        var roster = members(fleet, ids);
        return roster.isEmpty() ? Set.of() : Set.copyOf(roster.keySet());
    }

    static Map<String, Ship> read(CampaignFleetAPI fleet, Function<FleetMemberAPI, String> ids) {
        return states(members(fleet, ids));
    }

    private static Map<String, FleetMemberAPI> members(CampaignFleetAPI fleet, Function<FleetMemberAPI, String> ids) {
        var roster = fleet.getFleetData().getMembersListCopy();
        if (roster == null || roster.isEmpty() || roster.size() > MAX_SHIPS) return Map.of();
        var index = new LinkedHashMap<String, FleetMemberAPI>();
        for (var member : roster) {
            if (member == null) return Map.of();
            String id = ids.apply(member);
            if (!validId(id) || index.putIfAbsent(id, member) != null) return Map.of();
        }
        return index;
    }

    private static Map<String, Ship> states(Map<String, FleetMemberAPI> members) {
        var values = new LinkedHashMap<String, Ship>();
        for (var entry : members.entrySet()) {
            var ship = entry.getValue();
            values.put(entry.getKey(), new Ship(fraction(ship.getRepairTracker().getCR()),
                    fraction(ship.getStatus().getHullFraction())));
        }
        return values;
    }

    /** Retain the existing host NPC instance and its original surviving member objects. */
    boolean applyTo(CampaignFleetAPI fleet) {
        var current = members(fleet, FleetMemberAPI::getId);
        if (!current.keySet().containsAll(survivors.keySet())
                || current.keySet().stream().anyMatch(id -> !survivors.containsKey(id) && !lost.contains(id))) return false;
        var retained = new LinkedHashMap<String, FleetMemberAPI>(current);
        retained.keySet().retainAll(survivors.keySet());
        var originalStates = states(retained);
        for (var entry : survivors.entrySet()) {
            var member = current.get(entry.getKey());
            var state = entry.getValue();
            if (!state.equals(originalStates.get(entry.getKey()))) {
                CoopOwnFleetProbe.noteWrite(member, "partialPursuit.damage");
                member.getRepairTracker().setCR(state.cr() / (float) STATE_SCALE);
                member.getStatus().setHullFraction(state.hull() / (float) STATE_SCALE);
            }
        }
        if (!survivors.equals(states(retained))) return false;
        for (String id : lost) {
            var member = current.get(id);
            if (member != null) fleet.getFleetData().removeFleetMember(member);
        }
        fleet.getFleetData().setSyncNeeded();
        return survivors.equals(read(fleet, FleetMemberAPI::getId));
    }

    String wire() {
        var rows = new ArrayList<String>();
        rows.add(Integer.toString(lost.size()));
        rows.addAll(new TreeSet<>(lost));
        addSurvivors(rows, survivors);
        String encoded = CoopCombatStringListCodec.pack(rows);
        if (encoded.length() > MAX_WIRE) throw new IllegalArgumentException("partial pursuit wire too large");
        return encoded;
    }

    static CoopPursuitDamage parse(String encoded) {
        if (encoded.isEmpty() || encoded.length() > MAX_WIRE) throw new IllegalArgumentException("partial pursuit wire length");
        var rows = CoopCombatStringListCodec.unpack(encoded);
        int count = Integer.parseInt(rows.get(0));
        if (count <= 0 || count > MAX_SHIPS || rows.size() <= count + 1 || (rows.size() - count - 1) % 3 != 0) {
            throw new IllegalArgumentException("partial pursuit row count");
        }
        var lost = new HashSet<>(rows.subList(1, count + 1));
        var keep = new LinkedHashMap<String, Ship>();
        if (lost.size() != count || count + (rows.size() - count - 1) / 3 > MAX_SHIPS) {
            throw new IllegalArgumentException("partial pursuit duplicate loss or oversized roster");
        }
        for (int i = count + 1; i < rows.size(); i += 3) {
            if (keep.putIfAbsent(rows.get(i), new Ship(Integer.parseInt(rows.get(i + 1)),
                    Integer.parseInt(rows.get(i + 2)))) != null) {
                throw new IllegalArgumentException("partial pursuit duplicate survivor");
            }
        }
        return new CoopPursuitDamage(lost, keep);
    }

    static String fingerprint(Map<String, Ship> survivors) {
        var rows = new ArrayList<String>();
        addSurvivors(rows, survivors);
        return UUID.nameUUIDFromBytes(CoopCombatStringListCodec.pack(rows).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static void addSurvivors(ArrayList<String> rows, Map<String, Ship> survivors) {
        new TreeMap<>(survivors).forEach((id, state) -> {
            rows.add(id);
            rows.add(Integer.toString(state.cr()));
            rows.add(Integer.toString(state.hull()));
        });
    }

    private static int fraction(float value) {
        if (!Float.isFinite(value) || value < 0 || value > 1) throw new IllegalArgumentException("invalid ship fraction");
        return (int) Math.round((double) value / (1d / STATE_SCALE));
    }

    static boolean validId(String id) {
        return id != null && !id.isBlank() && id.length() <= 256;
    }
}
