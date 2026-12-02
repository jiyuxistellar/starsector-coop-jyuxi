package coop.combat;

import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.EngagementResultForFleetAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoopRoundDefeatProofTest {
    @Test
    void onlyExactMappableLossesCanOpenPursuitAndAmbiguousShipsCannotEarnKillCredit() {
        var first = api(FleetMemberAPI.class, (method, args) -> null);
        var duplicate = api(FleetMemberAPI.class, (method, args) -> null);
        var other = api(FleetMemberAPI.class, (method, args) -> null);
        var source = new CoopBattleEntityId("a", "ship-a");
        var claims = Map.of(first, source, duplicate, source, other, source);
        var losses = CoopRoundDefeatProof.mapDelegatedLosses(claims.keySet(),
                ship -> ship == other ? "other" : "ambiguous", claims);
        assertEquals(Set.of("ambiguous", "other"), losses.members());
        assertEquals(Map.of("other", source), losses.claims());
        assertFalse(losses.exact());
        assertEquals(CoopRoundDefeatProof.Pursuit.NONE, CoopRoundDefeatProof.pursuit(false, 3, losses.exact(), 2, false));
        assertEquals(CoopRoundDefeatProof.Pursuit.NONE, CoopRoundDefeatProof.pursuit(true, 3, true, 1, false));
        assertEquals(CoopRoundDefeatProof.Pursuit.GROUP, CoopRoundDefeatProof.pursuit(false, 1, true, 1, true));
        assertEquals(CoopRoundDefeatProof.Pursuit.PARTIAL, CoopRoundDefeatProof.pursuit(false, 1, true, 1, false));
        assertEquals(CoopRoundDefeatProof.Pursuit.UNCHANGED, CoopRoundDefeatProof.pursuit(false, 0, true, 1, false));
    }

    @Test
    void unchangedRetreatRequiresTheOriginalNativeLoserAndAPhysicalRetreaterWithoutAnyReportedLosses() {
        var first=api(FleetMemberAPI.class,(method,args)->null);
        var reserve=api(FleetMemberAPI.class,(method,args)->null);
        var target=fleet(first,reserve);
        var replacement=fleet(first,reserve);
        var battle=api(BattleAPI.class,(method,args)->switch(method){
            case "getNonPlayerSideSnapshot" -> List.of(target);
            case "getCombinedFor" -> target;
            case "getSourceFleet" -> args[0]==first?target:null;
            default -> null;
        });
        assertEquals(List.of(first,reserve),CoopRoundDefeatProof.unchangedRetreat(battle,retreat(target,List.of(first),List.of()),target));
        assertTrue(CoopRoundDefeatProof.unchangedRetreat(battle,retreat(replacement,List.of(first),List.of()),target).isEmpty());
        assertTrue(CoopRoundDefeatProof.unchangedRetreat(battle,retreat(target,List.of(reserve),List.of()),target).isEmpty());
        assertTrue(CoopRoundDefeatProof.unchangedRetreat(battle,retreat(target,List.of(first),List.of(reserve)),target).isEmpty());
    }

    @Test
    void partialProofRequiresPhysicalRetreaterAndNoOtherNativeFleet() {
        var survivor = api(FleetMemberAPI.class, (method, args) -> null);
        var lost = api(FleetMemberAPI.class, (method, args) -> null);
        var other = api(FleetMemberAPI.class, (method, args) -> null);
        var target = fleet(survivor, lost);
        var player = fleet(other);
        var additional = fleet();
        var opponents = new java.util.ArrayList<>(List.of(target));
        var battle = api(BattleAPI.class, (method, args) -> switch (method) {
            case "getNonPlayerSide", "getNonPlayerSideSnapshot" -> opponents;
            case "getPlayerSide", "getPlayerSideSnapshot" -> List.of(player);
            case "getCombinedFor" -> target;
            case "getSourceFleet" -> args[0] == other ? player : target;
            default -> null;
        });
        assertTrue(CoopRoundDefeatProof.partialRetreat(battle, retreat(target, List.of(survivor), List.of(lost)),
                player, target, Set.of(lost)));
        assertFalse(CoopRoundDefeatProof.partialRetreat(battle, retreat(target, List.of(other), List.of(lost)),
                player, target, Set.of(lost)));
        opponents.add(additional);
        assertFalse(CoopRoundDefeatProof.partialRetreat(battle, retreat(target, List.of(survivor), List.of(lost)),
                player, target, Set.of(lost)));
    }

    @Test
    void aNativePairRequiresExactTopologyAndPerFleetLosses() {
        var survivor = api(FleetMemberAPI.class, (method, args) -> null);
        var lost = api(FleetMemberAPI.class, (method, args) -> null);
        var escort = api(FleetMemberAPI.class, (method, args) -> null);
        var escortLost = api(FleetMemberAPI.class, (method, args) -> null);
        var target = fleet(survivor, lost);
        var wing = fleet(escort, escortLost);
        var combined = fleet(survivor, lost, escort, escortLost);
        var player = fleet();
        var ally = fleet();
        var playerLoss = api(FleetMemberAPI.class, (method, args) -> null);
        var allyLoss = api(FleetMemberAPI.class, (method, args) -> null);
        var friendly = new java.util.ArrayList<>(List.of(player));
        var opposing = new java.util.ArrayList<>(List.of(target, wing));
        var battle = api(BattleAPI.class, (method, args) -> switch (method) {
            case "getNonPlayerSideSnapshot" -> opposing;
            case "getPlayerSideSnapshot" -> friendly;
            case "getCombinedFor" -> combined;
            case "getSourceFleet" -> {
                if (args[0] == playerLoss) yield player;
                if (args[0] == allyLoss) yield ally;
                yield args[0] == escort || args[0] == escortLost ? wing : target;
            }
            default -> null;
        });
        assertTrue(CoopRoundDefeatProof.originalPairRetreat(battle, retreat(combined, List.of(escort), List.of(lost)),
                player, target, wing, Set.of(lost), Set.of()));
        var actual = retreat(combined, List.of(survivor), List.of(lost, escortLost));
        assertTrue(CoopRoundDefeatProof.originalPairRetreat(battle, actual, player, target, wing, Set.of(lost), Set.of(escortLost)));
        assertFalse(CoopRoundDefeatProof.originalPairRetreat(battle, actual, player, target, wing, Set.of(lost), Set.of()));
        friendly.add(ally);
        assertFalse(CoopRoundDefeatProof.originalPairRetreat(battle, actual, player, target, wing, Set.of(lost), Set.of(escortLost)));
        var losses = Map.of(target, Set.of(lost), wing, Set.of(escortLost));
        assertTrue(CoopRoundDefeatProof.originalGroupRetreat(battle, withFriendlyLoss(actual, playerLoss),
                player, Set.of(player, ally), target, losses));
        assertFalse(CoopRoundDefeatProof.originalGroupRetreat(battle, withFriendlyLoss(actual, allyLoss),
                player, Set.of(player, ally), target, losses));
        assertFalse(CoopRoundDefeatProof.originalGroupRetreat(battle, withFriendlyLoss(actual, playerLoss),
                player, Set.of(player, fleet()), target, losses));
        var singleton = withFriendlyLoss(retreat(target, List.of(survivor), List.of(lost)), playerLoss);
        assertFalse(CoopRoundDefeatProof.originalGroupRetreat(battle, singleton, player, Set.of(player, ally),
                target, Map.of(target, Set.of(lost))));
        opposing.remove(wing);
        assertTrue(CoopRoundDefeatProof.originalGroupRetreat(battle, singleton, player, Set.of(player, ally),
                target, Map.of(target, Set.of(lost))));
        assertFalse(CoopRoundDefeatProof.originalGroupRetreat(battle, withFriendlyLoss(singleton, allyLoss),
                player, Set.of(player, ally), target, Map.of(target, Set.of(lost))));
        assertTrue(CoopRoundDefeatProof.originalGroupRetreat(battle, withFriendlyLoss(singleton, allyLoss),
                player, Set.of(player, ally), target, Map.of(target, Set.of(lost)), Set.of(ally)));
        assertFalse(CoopRoundDefeatProof.originalGroupRetreat(battle, withFriendlyLoss(singleton, allyLoss),
                player, Set.of(player, ally), target, Map.of(target, Set.of(lost)), Set.of(fleet())));
    }

    private static EngagementResultAPI withFriendlyLoss(EngagementResultAPI actual, FleetMemberAPI casualty) {
        var winner = api(EngagementResultForFleetAPI.class, (method, args) -> switch (method) {
            case "getDestroyed" -> List.of();
            case "getDisabled" -> List.of(casualty);
            default -> null;
        });
        return api(EngagementResultAPI.class, (method, args) -> switch (method) {
            case "getWinnerResult" -> winner;
            case "getLoserResult" -> actual.getLoserResult();
            case "didPlayerWin" -> actual.didPlayerWin();
            default -> null;
        });
    }

    private static EngagementResultAPI retreat(CampaignFleetAPI loserFleet,List<FleetMemberAPI> retreated,
                                                List<FleetMemberAPI> destroyed){
        var loser=api(EngagementResultForFleetAPI.class,(method,args)->switch(method){
            case "getFleet" -> loserFleet;
            case "getDestroyed" -> destroyed;
            case "getDisabled" -> List.of();
            case "getRetreated" -> retreated;
            default -> null;
        });
        return api(EngagementResultAPI.class,(method,args)->switch(method){
            case "didPlayerWin" -> true;
            case "getLoserResult" -> loser;
            default -> null;
        });
    }
    @Test
    void reserveAndUnknownSourceDoNotProveCompleteDefeat() {
        var first = api(FleetMemberAPI.class, (method, args) -> null);
        var reserve = api(FleetMemberAPI.class, (method, args) -> null);
        var unrelated = api(FleetMemberAPI.class, (method, args) -> null);
        var target = fleet(first, reserve);
        var other = fleet(unrelated);
        var battle = api(BattleAPI.class, (method, args) -> switch (method) {
            case "getNonPlayerSideSnapshot" -> List.of(target, other);
            case "getSourceFleet" -> args[0] == first ? target : args[0] == unrelated ? other : null;
            default -> null;
        });

        var result = result(List.of(first), List.of(unrelated), false);
        assertTrue(CoopRoundDefeatProof.shipLost(battle, result, target, first));
        assertFalse(CoopRoundDefeatProof.shipLost(battle, result, target, unrelated));
        assertFalse(CoopRoundDefeatProof.fleetLost(battle, result, target));
        assertFalse(CoopRoundDefeatProof.fleetLost(battle, result(List.of(first, reserve), List.of(), false), target));
    }

    @Test
    void nativeDestroyedAndDisabledSourcesProveALossEvenWhenAuthorityWasOutFirst() {
        var first = api(FleetMemberAPI.class, (method, args) -> null);
        var second = api(FleetMemberAPI.class, (method, args) -> null);
        var target = fleet(first, second);
        var battle = api(BattleAPI.class, (method, args) -> switch (method) {
            case "getNonPlayerSideSnapshot" -> List.of(target);
            case "getSourceFleet" -> target;
            default -> null;
        });
        assertTrue(CoopRoundDefeatProof.fleetLost(battle, result(List.of(first), List.of(second), false), target));
        assertTrue(CoopRoundDefeatProof.fleetLost(battle, result(List.of(first), List.of(second), true), target));
        assertFalse(CoopRoundDefeatProof.fleetLost(battle, result(List.of(first), List.of(second), false), fleet(first, second)));
    }

    private static CampaignFleetAPI fleet(FleetMemberAPI... members) {
        var data = api(FleetDataAPI.class, (method, args) ->
                method.equals("getMembersListCopy") ? List.of(members) : null);
        return api(CampaignFleetAPI.class, (method, args) -> method.equals("getFleetData") ? data : null);
    }

    private static EngagementResultAPI result(List<FleetMemberAPI> destroyed, List<FleetMemberAPI> disabled,
                                              boolean leftEarly) {
        var loser = api(EngagementResultForFleetAPI.class, (method, args) -> switch (method) {
            case "getDestroyed" -> destroyed;
            case "getDisabled" -> disabled;
            default -> null;
        });
        return api(EngagementResultAPI.class, (method, args) -> switch (method) {
            case "didPlayerWin" -> true;
            case "isPlayerOutBeforeEnd" -> leftEarly;
            case "getLoserResult" -> loser;
            default -> null;
        });
    }
}
