package coop.career;

import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.campaign.fleet.FleetData;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

/** Captures losses on the stock callback and reads survivors after the same stock engagement returns. */
final class NativeDiktatRoundReadback {
    final String target;
    final NativeDiktatEncounter.Order order;
    final CampaignFleetAPI fleet;
    private final NativeDiktatPatrolState baseline;
    private final IdentityHashMap<FleetMemberAPI,String> members = new IdentityHashMap<>();
    private com.fs.starfarer.api.campaign.SectorEntityToken victorySource;
    private BattleAPI battle;

    boolean sameScene(NativeDiktatEncounter.Order expected, CampaignFleetAPI recipient, NativeDiktatPatrolState state) {
        return order.equals(expected) && fleet == recipient && baseline.equals(state);
    }
    void watchVictory(com.fs.starfarer.api.campaign.SectorEntityToken source) { victorySource = source; }

    NativeDiktatVictory.Menu victoryMenu(BattleAPI current, com.fs.starfarer.api.campaign.InteractionDialogAPI dialog) {
        if (current != battle || result == null || !result.didPlayerWin() || observed == null || victorySource == null) return null;
        var menu = NativeDiktatVictory.observe(fleet, victorySource, dialog);
        if (menu == NativeDiktatVictory.Menu.PURSUE) NativeDiktatVictory.markPursuit(fleet, target, order.round());
        if (menu == NativeDiktatVictory.Menu.WITHDRAW) NativeDiktatVictory.observedWithdrawal(fleet, order);
        return menu;
    }
    private EngagementResultAPI result;
    private Set<String> casualties;
    private NativeDiktatBattleProof.Damage observed;

    boolean belongsTo(BattleAPI current) {
        return current != null && current == battle;
    }

    NativeDiktatBattleProof.Defeat destroyed(BattleAPI current, EngagementResultAPI report) {
        if (!belongsTo(current) || report == null || report != result || !report.didPlayerWin()
                || casualties == null || !casualties.equals(baseline.roster())
                || !((FleetData) fleet.getFleetData()).getMembersNoSync().isEmpty()) return null;
        return new NativeDiktatBattleProof.Defeat(order.round(), order.authority(), casualties);
    }

    NativeDiktatBattleProof.Damage observed() { return observed; }

    /** A continuing stock engagement owns these objects until the pursuit menu closes. */
    boolean stillMatchesNative(CampaignFleetAPI targetFleet, NativeDiktatBattleProof.Damage damage) {
        if (damage == null || !damage.equals(observed) || fleet != targetFleet
                || !belongsTo(coop.compat.CoopEncounterBattleIdentity.original(fleet.getBattle()))) return false;
        var survivors = new HashSet<String>();
        for (var member : ((FleetData) fleet.getFleetData()).getMembersNoSync()) {
            String id = members.get(member);
            if (id == null || !survivors.add(id) || member.getFleetData() != fleet.getFleetData()) return false;
            var injury = damage.remaining().get(id);
            if (injury == null || !member.getHullSpec().getHullId().equals(baseline.ships().get(id).hull())
                    || Math.abs(member.getStatus().getHullFraction() - injury.hull()) > .001f
                    || Math.abs(member.getRepairTracker().getCR() - injury.readiness()) > .001f) return false;
        }
        return survivors.equals(damage.remaining().keySet());
    }

    coop.combat.CoopBattleResult.SurvivingFleet observedFleet() {
        if (observed == null) return null;
        var roster = new java.util.ArrayList<coop.fleet.CoopFleetSnapshot.Member>();
        for (var row : new TreeMap<>(observed.remaining()).entrySet()) {
            String id = row.getKey();
            roster.add(new coop.fleet.CoopFleetSnapshot.Member(id, baseline.ships().get(id).hull(), "", "", "",
                    row.getValue().readiness(), row.getValue().hull()));
        }
        return new coop.combat.CoopBattleResult.SurvivingFleet(target, roster, true);
    }

    NativeDiktatRoundReadback(String target, NativeDiktatEncounter.Order order, CampaignFleetAPI fleet,
                              NativeDiktatPatrolState baseline, Function<FleetMemberAPI,String> ids) {
        this.target = target;
        this.order = order;
        this.fleet = fleet;
        this.baseline = baseline;
        for (var member : ((FleetData)fleet.getFleetData()).getMembersNoSync()) members.put(member, ids.apply(member));
        if (members.size() != baseline.roster().size() || !new HashSet<>(members.values()).equals(baseline.roster()))
            throw new IllegalArgumentException("prepared patrol changed before binding its original members");
    }

    boolean witness(BattleAPI current, EngagementResultAPI report) {
        if (current == null || report == null || !current.isPlayerInvolved() || current.getNonPlayerSideSnapshot() == null
                || current.getNonPlayerSideSnapshot().stream().noneMatch(f -> f == fleet)) return false;
        var side = report.didPlayerWin() ? report.getLoserResult() : report.getWinnerResult();
        if (side == null || side.getDestroyed() == null || side.getDisabled() == null) return false;
        var lost = new HashSet<String>();
        for (var group : java.util.List.of(side.getDestroyed(), side.getDisabled())) for (var member : group) {
            if (current.getSourceFleet(member) != fleet) continue;
            var id = members.get(member);
            if (id == null) return false;
            lost.add(id);
        }
        if (result != null) return current == battle && result == report && casualties.equals(lost);
        battle = current;
        result = report;
        casualties = Set.copyOf(lost);
        return true;
    }

    NativeDiktatBattleProof.Damage surviving(BattleAPI current, EngagementResultAPI report) {
        if (result == null || report != result || current != battle || casualties == null) return null;
        if (observed != null) return observed;
        var remaining = new TreeMap<String, NativeDiktatBattleProof.Injury>();
        for (var member : ((FleetData)fleet.getFleetData()).getMembersNoSync()) {
            String id = members.get(member);
            if (id == null || casualties.contains(id) || member.getFleetData() != fleet.getFleetData()
                    || !baseline.ships().get(id).hull().equals(member.getHullSpec().getHullId())) return null;
            if (remaining.put(id, new NativeDiktatBattleProof.Injury(member.getStatus().getHullFraction(),
                    member.getRepairTracker().getCR())) != null) return null;
        }
        if (remaining.isEmpty() || remaining.size() + casualties.size() != baseline.roster().size()) return null;
        observed = new NativeDiktatBattleProof.Damage(order.round(),order.authority(),casualties,remaining);
        return observed;
    }
}
