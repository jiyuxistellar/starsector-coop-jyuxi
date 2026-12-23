package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager.RouteData;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.util.Misc;
import exerelin.campaign.intel.groundbattle.GroundBattleIntel;
import exerelin.campaign.intel.invasion.InvasionIntel;

/** Uses D's invitation, travel and deployment stages for one expressly authorized neutral target. */
public final class NexAuthorizedInvasion extends InvasionIntel {
    static final String GROUND_BATTLE_TYPE = "coop.career.NexAuthorizedInvasion$AuthorizedGroundBattle";

    public NexAuthorizedInvasion(FactionAPI sponsor, MarketAPI source, MarketAPI target, float fp, float days) {
        super(sponsor, source, target, fp, days);
    }

    private boolean targetValid() {
        return NexAuthorizedRaid.matchesTarget(target, target, targetFaction,
                Global.getSector().getEconomy().getMarket(target.getId()));
    }

    @Override public boolean checkNonHostileAbort() { return !targetValid(); }

    @Override public void checkForTermination() {
        if (getOutcome() != null) return;
        if (!targetValid() && !(groundBattle != null && groundBattle.getMarket() == target
                && groundBattle.getOutcome() == GroundBattleIntel.BattleOutcome.ATTACKER_VICTORY && target.getFaction() == faction)) {
            terminateEvent(OffensiveOutcome.MARKET_NO_LONGER_EXISTS);
            return;
        }
        super.checkForTermination();
    }

    @Override public GroundBattleIntel initGroundBattle() {
        if (groundBattle != null) return groundBattle;
        if (!targetValid()) return null;
        if (GroundBattleIntel.getOngoing(target) != null) return super.initGroundBattle();
        var battle = new AuthorizedGroundBattle(target, faction, targetFaction);
        battle.setInvasionIntel(this);
        battle.setEndIfPeace(false);
        battle.init();
        battle.start();
        groundBattle = battle;
        return battle;
    }

    @Override protected void applyRelationshipEffect() {
        // The payer's confirmation handles the personal relationship. World fleets outside the order retain their diplomacy.
    }

    @Override public CampaignFleetAPI spawnFleet(RouteData route) {
        var fleet = super.spawnFleet(route);
        if (fleet != null && route.getSpawner() == this && getOutcome() == null && targetValid()) {
            Misc.setFlagWithReason(fleet.getMemoryWithoutUpdate(), hostilityFlag(), getRouteSourceId(), true, -1f);
        }
        return fleet;
    }

    @Override public void reportOutcome(OffensiveOutcome outcome) {
        super.reportOutcome(outcome);
        for (var route : RouteManager.getInstance().getRoutesForSource(getRouteSourceId())) {
            if (route.getSpawner() == this && route.getActiveFleet() != null) {
                Misc.setFlagWithReason(route.getActiveFleet().getMemoryWithoutUpdate(), hostilityFlag(), getRouteSourceId(), false, -1f);
            }
        }
    }

    private String hostilityFlag() { return MemFlags.MEMORY_KEY_MAKE_HOSTILE + "_" + targetFaction.getId(); }

    public static final class AuthorizedGroundBattle extends GroundBattleIntel {
        private final FactionAPI sponsor;
        private final FactionAPI originalDefender;

        private AuthorizedGroundBattle(MarketAPI market, FactionAPI sponsor, FactionAPI defender) {
            super(market, sponsor, defender);
            this.sponsor = sponsor;
            originalDefender = defender;
        }

        @Override public Boolean getSideToSupport(FactionAPI faction, boolean fleetSupportOnly) {
            if (faction == sponsor) return true;
            if (faction == originalDefender) return false;
            return super.getSideToSupport(faction, fleetSupportOnly);
        }
    }
}
