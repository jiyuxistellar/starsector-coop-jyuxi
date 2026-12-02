package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.campaign.fleet.FleetData;
import coop.campaign.CoopNativeHullCaptain;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/** A combat copy for a specific native NPC. The original hull held by its owner never enters here. */
final class NativeDiktatPatrolProjection {
    private static final String PROJECTED_HULL = coop.fleet.CoopMirrorTags.DIKTAT_PROJECTED_MEMBER;

    /** A continuing native Battle already holds references to these members. Never replace one there. */
    static boolean matchesHostRoster(CampaignFleetAPI fleet, String memberId, NativeDiktatPatrolState state) {
        return matchesRoster(fleet, memberId, state, FleetMemberAPI::getId);
    }

    static boolean matchesRoster(CampaignFleetAPI fleet, String memberId, NativeDiktatPatrolState state,
                                 Function<FleetMemberAPI, String> ids) {
        if (!(fleet.getFleetData() instanceof FleetData data) || state.ships().isEmpty()) return false;
        var seen = new java.util.HashSet<String>();
        for (var member : data.getMembersNoSync()) {
            String id = ids.apply(member);
            if (id == null || id.isBlank() || member.getFleetData() != data || !seen.add(id) || !NativeDiktatPatrolState.Ship.capture(member).equals(state.ships().get(id))) return false;
            if (!memberId.equals(id)) continue;
            var hull = state.surrenderedHull();
            if (hull == null || member != fleet.getMemoryWithoutUpdate().get(PROJECTED_HULL)
                    || !hull.matches(member, (m, raw) -> CoopNativeHullCaptain.Snapshot.decode(raw)
                            .filter(alias -> CoopNativeHullCaptain.matchesBattleCaptain(m, alias, hull.battleCaptain())).isPresent())) return false;
        }
        return seen.equals(state.roster());
    }

    static boolean install(CampaignFleetAPI fleet, String memberId, NativeDiktatPatrolState baseline,
                           Function<FleetMemberAPI,String> ids) {
        if (fleet == null || !fleet.isAlive() || fleet.isDespawning()
                || !(fleet.getFleetData() instanceof FleetData data) || fleet.getMemoryWithoutUpdate() == null
                || baseline.ships().isEmpty()) return false;
        var memory = fleet.getMemoryWithoutUpdate();
        var previousProjection = memory.get(PROJECTED_HULL);
        var members = new LinkedHashMap<String,FleetMemberAPI>();
        for (var m : data.getMembersNoSync()) {
            String id = m == previousProjection && memberId.equals(m.getId()) ? memberId : ids.apply(m);
            if (id == null || id.isBlank() || m.getFleetData() != data || members.put(id,m) != null) return false;
        }
        var existing = members.remove(memberId);
        var expected = new java.util.HashSet<>(baseline.roster());
        expected.remove(memberId);
        if (!expected.equals(members.keySet())) return false;
        var before = new HashMap<String,NativeDiktatPatrolState.Ship>();
        for (var row : members.entrySet()) {
            var current = NativeDiktatPatrolState.Ship.capture(row.getValue());
            if (!current.hull().equals(baseline.ships().get(row.getKey()).hull())) return false;
            before.put(row.getKey(), current);
        }
        var descriptor = baseline.surrenderedHull();
        FleetMemberAPI wanted = null;
        if (descriptor == null) {
            if (existing != null || previousProjection != null && data.getMembersNoSync().contains(previousProjection)) return false;
        } else {
            if (!memberId.equals(descriptor.condition().memberId()) || existing != null
                    && !"ziggurat".equals(existing.getHullSpec().getBaseHullId())) return false;
            var alias = CoopNativeHullCaptain.Snapshot.decode(descriptor.commander()).orElseThrow();
            wanted = existing != null && previousProjection == existing && descriptor.matches(existing,
                    (m, ignored) -> CoopNativeHullCaptain.matchesBattleCaptain(m, alias, descriptor.battleCaptain()))
                    ? existing : descriptor.materializeBattleCandidate(alias);
            if (wanted == null || !baseline.ships().get(memberId).equals(NativeDiktatPatrolState.Ship.capture(wanted))) return false;
        }

        var flagship = data.getMembersNoSync().stream().filter(FleetMemberAPI::isFlagship).findFirst().orElse(null);
        boolean success = false;
        try {
            for (var row : members.entrySet()) {
                var needed = baseline.ships().get(row.getKey());
                if (!needed.equals(before.get(row.getKey()))) needed.apply(row.getValue());
                if (!needed.equals(NativeDiktatPatrolState.Ship.capture(row.getValue()))) return false;
            }
            if (wanted != existing) {
                // Add first so an otherwise empty stock fleet cannot despawn in the middle of the swap.
                data.addFleetMember(wanted);
                if (wanted.getFleetData() != data || !data.getMembersNoSync().contains(wanted)) return false;
                if (existing != null) data.removeFleetMember(existing);
            }
            if (data.getMembersNoSync().size() != baseline.roster().size()
                    || wanted != null && (!baseline.ships().get(memberId).equals(NativeDiktatPatrolState.Ship.capture(wanted))
                    || !descriptor.matches(wanted,(m, ignored) -> CoopNativeHullCaptain.matchesBattleCaptain(m,
                        CoopNativeHullCaptain.Snapshot.decode(descriptor.commander()).orElseThrow(), descriptor.battleCaptain()))))
                return false;
            if (wanted == null) memory.unset(PROJECTED_HULL);
            else memory.set(PROJECTED_HULL, wanted);
            success = true;
            return true;
        } finally {
            if (!success) {
                if (existing != null && existing.getFleetData() != data) data.addFleetMember(existing);
                if (wanted != existing && wanted != null && wanted.getFleetData() == data) data.removeFleetMember(wanted);
                if (flagship != null && flagship.getFleetData() == data && !flagship.isFlagship()) data.setFlagship(flagship);
                for (var row : before.entrySet()) {
                    var ship = members.get(row.getKey());
                    if (!row.getValue().equals(NativeDiktatPatrolState.Ship.capture(ship))) row.getValue().apply(ship);
                }
            }
        }
    }

    private NativeDiktatPatrolProjection() {}
}
