package coop.rewards;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.rewards.CoopRewardJson.ArrayValue;
import coop.rewards.CoopRewardJson.ObjectValue;
import coop.rewards.CoopSharedRewardService.RecoveryOwner;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Plans ship escrow for the sealed rounds before making the single native recovery call. */
final class CoopRewardShipCapture {
    private static final int MAX_POOLS = 256;

    interface Journal {
        RecoveryOwner recoveryOwner(FleetMemberAPI member);
        ObjectValue describe(FleetMemberAPI member, RecoveryOwner owner);
        CoopEncounterRecovery.Round originalRound(ObjectValue row);
        Collection<String> storedPools();
        ObjectValue preparePool(Set<String> players, ArrayValue items, String permit);
        void save(ObjectValue pool);
        void discard(String id);
        void publish(ObjectValue pool);
    }

    record Scope(String authority, String producer, String permit, Set<String> currentPlayers) {}

    private record Hull(FleetMemberAPI member, RecoveryOwner owner) {}

    private static final class ShipGroup {
        final List<Hull> hulls = new ArrayList<>();
        final ArrayValue items = new ArrayValue();
        Set<String> players;
        String permit;

        void add(Hull hull, ObjectValue row, CoopEncounterRecovery.Round origin, Scope scope) {
            hulls.add(hull);
            items.put(row);
            players = origin == null ? scope.currentPlayers() : origin.eligible();
            permit = origin == null ? scope.permit() : origin.permit;
        }
    }

    private record PreparedPool(ShipGroup group, ObjectValue pool) {}

    private final Journal journal;

    CoopRewardShipCapture(Journal journal) { this.journal = journal; }

    void capture(CampaignFleetAPI fleet, List<FleetMemberAPI> candidates, Scope scope,
                 Consumer<List<FleetMemberAPI>> recover, Runnable nativeCleanup) {
        Set<String> alreadyOwned = ownedBeforeEncounter(fleet);
        var shared = new ArrayList<Hull>();
        var sharedMembers = new ArrayList<FleetMemberAPI>();
        for (var member : candidates) {
            var owner = journal.recoveryOwner(member);
            if (owner == null && alreadyOwned.contains(member.getId())) continue;
            shared.add(new Hull(member, owner));
            sharedMembers.add(member);
        }
        if (shared.isEmpty()) {
            recover.accept(new ArrayList<>(candidates));
            return;
        }

        var prepared = new ArrayList<PreparedPool>();
        var existing = new LinkedHashMap<String,ObjectValue>();
        var newShared = new ArrayList<FleetMemberAPI>();
        for (var group : groupByRound(shared, scope)) {
            group = remaining(group, scope, existing);
            if (group.hulls.isEmpty()) continue;
            prepared.add(new PreparedPool(group, journal.preparePool(group.players, group.items, group.permit)));
            for (var hull : group.hulls) newShared.add(hull.member());
        }
        if (journal.storedPools().size() + prepared.size() > MAX_POOLS)
            throw new IllegalStateException("reward journal full; native picker retained");

        for (var pool : existing.values()) journal.publish(pool);
        if (prepared.isEmpty()) return;
        reserve(prepared);
        recover.accept(nativeSelection(candidates, sharedMembers, newShared));
        for (var pool : prepared) recordRecoveredShips(fleet, pool);
        removeEscrowedShips(fleet, newShared, "actual");
        var battle = fleet.getBattle();
        var combined = battle == null ? null : battle.getCombinedFor(fleet);
        if (combined != null && combined != fleet) removeEscrowedShips(combined, newShared, "combined");
        nativeCleanup.run();
        for (var pool : prepared) {
            pool.pool().put("escrow", "READY");
            journal.save(pool.pool());
            journal.publish(pool.pool());
        }
    }

    private static Set<String> ownedBeforeEncounter(CampaignFleetAPI fleet) {
        var ids = new HashSet<String>();
        var snapshot = fleet.getFleetData().getSnapshot();
        if (snapshot != null) for (var member : snapshot) ids.add(member.getId());
        return ids;
    }

    private Collection<ShipGroup> groupByRound(List<Hull> shared, Scope scope) {
        var groups = new LinkedHashMap<String, ShipGroup>();
        for (var hull : shared) {
            var row = journal.describe(hull.member(), hull.owner());
            var origin = journal.originalRound(row);
            String key = origin == null ? "current" : origin.id;
            groups.computeIfAbsent(key, unused -> new ShipGroup()).add(hull, row, origin, scope);
        }
        return groups.values();
    }

    // Native picker lists are cumulative and can shrink between callbacks. Reuse
    // the original sealed pool for each matching hull, including a partial replay.
    private ShipGroup remaining(ShipGroup group, Scope scope, Map<String,ObjectValue> existing) {
        var unseen = new LinkedHashMap<String,Integer>();
        for (int i = 0; i < group.items.length(); i++)
            if (unseen.put(itemKey(group.items.getJSONObject(i)), i) != null)
                throw new IllegalArgumentException("duplicate recovery candidate");
        var keys = Set.copyOf(unseen.keySet());
        for (var raw : journal.storedPools()) {
            var saved = new ObjectValue(raw);
            if (!scope.authority().equals(saved.getString("authority"))
                    || !scope.producer().equals(saved.getString("producer"))
                    || !group.permit.equals(saved.getString("permit"))) continue;
            var rows = saved.getJSONArray("items");
            for (int i = 0; i < rows.length(); i++) {
                var prior = rows.getJSONObject(i);
                if (!"SHIP".equals(prior.getString("kind"))) continue;
                String key = itemKey(prior);
                if (!keys.contains(key)) continue;
                Integer index = unseen.remove(key);
                if (index == null) throw new IllegalStateException("ambiguous original recovery pools");
                var candidate = group.items.getJSONObject(index);
                if (!"READY".equals(saved.getString("escrow"))
                        || !CoopRewardCampaignLedger.strings(saved.getJSONArray("players")).equals(group.players)
                        || !prior.getString("memberId").equals(candidate.getString("memberId"))
                        || prior.has("fixedOwner") != candidate.has("fixedOwner")
                        || prior.has("fixedOwner") && !prior.getString("fixedOwner").equals(candidate.getString("fixedOwner")))
                    throw new IllegalStateException("conflicting or unconfirmed original ship pool");
                existing.put(saved.getString("id"),saved);
            }
        }
        if (unseen.size() == group.hulls.size()) return group;
        var result = new ShipGroup();
        result.players = group.players;
        result.permit = group.permit;
        for (var i : unseen.values()) {
            result.hulls.add(group.hulls.get(i));
            result.items.put(group.items.getJSONObject(i));
        }
        return result;
    }

    static String itemKey(ObjectValue item) {
        String round = item.has("recoveryOrigin") ? item.getString("recoveryOrigin") : item.has("salvageRound") ? item.getString("salvageRound") : "";
        String loss = item.has("requiredLossLedger") ? item.getString("requiredLossLedger") : "";
        return item.getString("id") + "@" + round + "@" + loss;
    }

    private void reserve(List<PreparedPool> prepared) {
        try {
            for (var entry : prepared) journal.save(entry.pool());
        } catch (RuntimeException failure) {
            for (var entry : prepared) {
                try {
                    journal.discard(entry.pool().getString("id"));
                } catch (RuntimeException cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        }
    }

    private static List<FleetMemberAPI> nativeSelection(List<FleetMemberAPI> candidates, List<FleetMemberAPI> shared,
                                                       List<FleetMemberAPI> newlyEscrowed) {
        var result = new ArrayList<FleetMemberAPI>();
        for (var member : candidates) {
            if (!shared.contains(member) || newlyEscrowed.contains(member)) result.add(member);
        }
        return result;
    }

    private void recordRecoveredShips(CampaignFleetAPI fleet, PreparedPool prepared) {
        var verified = new ArrayValue();
        for (var hull : prepared.group().hulls) {
            if (!fleet.getFleetData().getMembersListCopy().contains(hull.member()))
                throw new IllegalStateException("native recovery did not produce escrow ship " + hull.member().getId());
            verified.put(journal.describe(hull.member(), hull.owner()));
        }
        prepared.pool().put("items", verified);
        journal.save(prepared.pool());
    }

    private static void removeEscrowedShips(CampaignFleetAPI fleet, List<FleetMemberAPI> ships, String area) {
        for (var member : ships) {
            fleet.getFleetData().removeFleetMember(member);
            if (fleet.getFleetData().getMembersListCopy().contains(member))
                throw new IllegalStateException("native recovery still in " + area + " fleet");
        }
    }
}
