package coop.combat;

import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.EngagementResultForFleetAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

/** Reads exact native engagement casualties before campaign fleet removal. */
public final class CoopRoundDefeatProof {
    private CoopRoundDefeatProof() {}

    public static boolean fleetLost(BattleAPI battle, EngagementResultAPI result, CampaignFleetAPI fleet) {
        var members = fleetMembers(fleet);
        return members != null && fleetLost(members, casualties(battle, result, fleet));
    }

    static List<FleetMemberAPI> fleetMembers(CampaignFleetAPI fleet) {
        var data = fleet == null ? null : fleet.getFleetData();
        return data == null ? null : data.getMembersListCopy();
    }

    static boolean fleetLost(List<FleetMemberAPI> members, Set<FleetMemberAPI> casualties) {
        return members != null && !members.isEmpty() && members.stream().allMatch(casualties::contains);
    }

    enum Pursuit { NONE, UNCHANGED, PARTIAL, GROUP }

    static Pursuit pursuit(boolean fleetLost, int nativeLosses, boolean exactLosses,
                           int opponents, boolean nativeAllies) {
        if (fleetLost || !exactLosses || opponents == 0) return Pursuit.NONE;
        if (opponents > 1 || nativeAllies) return Pursuit.GROUP;
        return nativeLosses == 0 ? Pursuit.UNCHANGED : Pursuit.PARTIAL;
    }

    /** Maps the native casualties once. Ambiguous member IDs cannot carry a kill claim. */
    record DelegatedLosses(Set<String> members, Map<String, CoopBattleEntityId> claims, boolean exact) {}

    static DelegatedLosses mapDelegatedLosses(Set<FleetMemberAPI> casualties,
                                             Function<FleetMemberAPI, String> memberId,
                                             Map<FleetMemberAPI, CoopBattleEntityId> nativeKills) {
        var members = new LinkedHashSet<String>();
        var repeated = new LinkedHashSet<String>();
        var claims = new TreeMap<String, CoopBattleEntityId>();
        for (var casualty : casualties) {
            String id = memberId.apply(casualty);
            if (!CoopPursuitDamage.validId(id)) continue;
            if (!members.add(id)) repeated.add(id);
            var source = nativeKills.get(casualty);
            if (source != null) claims.put(id, source);
        }
        repeated.forEach(claims::remove);
        return new DelegatedLosses(Collections.unmodifiableSet(members),
                Collections.unmodifiableMap(claims), members.size() == casualties.size());
    }

    public static boolean shipLost(BattleAPI battle, EngagementResultAPI result, CampaignFleetAPI fleet,
                                   FleetMemberAPI ship) {
        return ship != null && casualties(battle, result, fleet).contains(ship);
    }

    static List<FleetMemberAPI> unchangedRetreat(BattleAPI battle, EngagementResultAPI result, CampaignFleetAPI fleet) {
        if(battle==null||result==null||fleet==null||fleet.getFleetData()==null||!result.didPlayerWin())return List.of();
        var enemies=battle.getNonPlayerSideSnapshot();
        if(enemies==null||enemies.stream().noneMatch(enemy->enemy==fleet))return List.of();
        var loser=result.getLoserResult();
        var original=fleet.getFleetData().getMembersListCopy();
        if(original==null||original.isEmpty()||original.size()>256||loser==null||loser.getFleet()==null
                ||loser.getFleet()!=battle.getCombinedFor(fleet)&&loser.getFleet()!=fleet
                ||loser.getDestroyed()==null||!loser.getDestroyed().isEmpty()
                ||loser.getDisabled()==null||!loser.getDisabled().isEmpty()||loser.getRetreated()==null
                ||loser.getRetreated().stream().noneMatch(member->member!=null&&battle.getSourceFleet(member)==fleet
                    &&original.stream().anyMatch(prior->prior==member)))return List.of();
        return original;
    }

    static boolean partialRetreat(BattleAPI battle, EngagementResultAPI result, CampaignFleetAPI player,
                                  CampaignFleetAPI fleet, Set<FleetMemberAPI> losses) {
        if (player == null || fleet == null || losses.isEmpty() || !List.of(player).equals(battle.getPlayerSide())
                || !List.of(player).equals(battle.getPlayerSideSnapshot())
                || !List.of(fleet).equals(battle.getNonPlayerSide())
                || !List.of(fleet).equals(battle.getNonPlayerSideSnapshot())) return false;
        var loser = result.getLoserResult();
        var original = fleet.getFleetData().getMembersListCopy();
        if (original == null || original.size() <= losses.size() || loser == null
                || loser.getFleet() == null || loser.getFleet() != battle.getCombinedFor(fleet) && loser.getFleet() != fleet
                || loser.getDestroyed() == null || loser.getDisabled() == null || loser.getRetreated() == null
                || !original.containsAll(losses)) return false;
        return loser.getRetreated().stream().anyMatch(member -> member != null && battle.getSourceFleet(member) == fleet
                && !losses.contains(member) && original.stream().anyMatch(prior -> prior == member));
    }

    static boolean originalPairRetreat(BattleAPI battle, EngagementResultAPI result, CampaignFleetAPI player,
                                       CampaignFleetAPI primary, CampaignFleetAPI wing, Set<FleetMemberAPI> primaryLosses,
                                       Set<FleetMemberAPI> supportingLosses) {
        if (primary == null || wing == null || primary == wing || primaryLosses == null || supportingLosses == null) return false;
        return originalGroupRetreat(battle, result, player, primary, java.util.Map.of(primary, primaryLosses, wing, supportingLosses));
    }

    static boolean originalGroupRetreat(BattleAPI battle, EngagementResultAPI result, CampaignFleetAPI player,
                                        CampaignFleetAPI primary, java.util.Map<CampaignFleetAPI, Set<FleetMemberAPI>> losses) {
        return player != null && originalGroupRetreat(battle, result, player, Set.of(player), primary, losses);
    }

    static boolean originalGroupRetreat(BattleAPI battle, EngagementResultAPI result, CampaignFleetAPI player,
                                        Set<CampaignFleetAPI> friends, CampaignFleetAPI primary,
                                        java.util.Map<CampaignFleetAPI, Set<FleetMemberAPI>> losses) {
        return originalGroupRetreat(battle, result, player, friends, primary, losses, Set.of());
    }

    static boolean originalGroupRetreat(BattleAPI battle, EngagementResultAPI result, CampaignFleetAPI player,
                                        Set<CampaignFleetAPI> friends, CampaignFleetAPI primary,
                                        java.util.Map<CampaignFleetAPI, Set<FleetMemberAPI>> losses,
                                        Set<CampaignFleetAPI> verifiedAllyLosses) {
        if (battle == null || player == null || !friends.contains(player) || primary == null || losses.isEmpty()
                || losses.size() == 1 && friends.size() == 1
                || !friends.containsAll(verifiedAllyLosses)
                || losses.size() > CoopEncounterTargetHolds.MAX_SUPPORTING + 1 || !losses.containsKey(primary)
                || result == null || !result.didPlayerWin() || !sameSide(battle.getPlayerSideSnapshot(), friends)
                || !sameSide(battle.getNonPlayerSideSnapshot(), losses.keySet())
                || friends.size() > 1 && !onlyKnownFriendlyLosses(battle, result.getWinnerResult(), player, verifiedAllyLosses))
            return false;
        var loser = result.getLoserResult();
        if (loser == null || loser.getFleet() == null || loser.getFleet() != battle.getCombinedFor(primary)
                && (losses.size() != 1 || loser.getFleet() != primary)
                || loser.getDestroyed() == null || loser.getDisabled() == null || loser.getRetreated() == null) return false;
        var originals = new IdentityHashMap<CampaignFleetAPI, List<FleetMemberAPI>>();
        for (var entry : losses.entrySet()) {
            var fleet = entry.getKey();
            var members = fleet.getFleetData().getMembersListCopy();
            if (members == null || members.size() <= entry.getValue().size() || !members.containsAll(entry.getValue()))
                return false;
            originals.put(fleet, members);
        }
        var nativeLosses = Collections.newSetFromMap(new IdentityHashMap<FleetMemberAPI, Boolean>());
        nativeLosses.addAll(loser.getDestroyed());
        nativeLosses.addAll(loser.getDisabled());
        if (nativeLosses.size() != losses.values().stream().mapToInt(Set::size).sum()) return false;
        for (var lost : nativeLosses) {
            var source = lost == null ? null : battle.getSourceFleet(lost);
            if (source == null || !losses.getOrDefault(source, Set.of()).contains(lost)) return false;
        }
        return loser.getRetreated().stream().anyMatch(member -> {
            if (member == null || nativeLosses.contains(member)) return false;
            var source = battle.getSourceFleet(member);
            return originals.getOrDefault(source, List.of()).stream().anyMatch(candidate -> candidate == member);
        });
    }

    private static boolean onlyKnownFriendlyLosses(BattleAPI battle, EngagementResultForFleetAPI winner,
                                                   CampaignFleetAPI player, Set<CampaignFleetAPI> verifiedAllies) {
        return winner != null && winner.getDestroyed() != null && winner.getDisabled() != null
                && java.util.stream.Stream.concat(winner.getDestroyed().stream(), winner.getDisabled().stream()).allMatch(ship -> {
                    var source = ship == null ? null : battle.getSourceFleet(ship);
                    return source == player || source != null && verifiedAllies.contains(source);
                });
    }

    static boolean sameSide(List<CampaignFleetAPI> actual, Set<CampaignFleetAPI> expected) {
        return actual != null && actual.size() == expected.size()
                && expected.stream().allMatch(fleet -> actual.stream().anyMatch(original -> original == fleet));
    }

    static Set<FleetMemberAPI> casualties(BattleAPI battle, EngagementResultAPI result,
                                                   CampaignFleetAPI fleet) {
        if (result == null || !result.didPlayerWin()) return Set.of();
        return opponentCasualties(battle,result,fleet);
    }

    static Set<FleetMemberAPI> opponentCasualties(BattleAPI battle,EngagementResultAPI result,CampaignFleetAPI fleet) {
        if (battle == null || result == null || fleet == null) return Set.of();
        List<CampaignFleetAPI> enemies = battle.getNonPlayerSideSnapshot();
        if (enemies == null || enemies.stream().noneMatch(candidate -> candidate == fleet)) return Set.of();
        var opposition = result.didPlayerWin() ? result.getLoserResult() : result.getWinnerResult();
        if (opposition == null) return Set.of();
        Set<FleetMemberAPI> casualties = Collections.newSetFromMap(new IdentityHashMap<>());
        addCasualties(casualties, opposition.getDestroyed(), battle, fleet);
        addCasualties(casualties, opposition.getDisabled(), battle, fleet);
        return casualties;
    }

    private static void addCasualties(Set<FleetMemberAPI> selection, List<FleetMemberAPI> candidates,
                                      BattleAPI battle, CampaignFleetAPI fleet) {
        if (candidates == null) return;
        for (FleetMemberAPI member : candidates) {
            if (member != null && battle.getSourceFleet(member) == fleet) selection.add(member);
        }
    }
}
