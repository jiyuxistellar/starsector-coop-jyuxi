package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.Nex_MarketCMD.TempDataInvasion;
import coop.util.CoopLog;
import exerelin.campaign.InvasionRound.InvasionRoundResult;
import exerelin.campaign.intel.groundbattle.GroundBattleCampaignListener;
import exerelin.campaign.intel.groundbattle.GroundBattleIntel;
import exerelin.campaign.intel.invasion.InvasionIntel;
import exerelin.utilities.InvasionListener;

import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Optional stock Nex occupation callbacks. Records actual ownership after the linked ground victory. */
final class NexGuestInvasionCapture implements GroundBattleCampaignListener, InvasionListener {
    private final NexGuestInvasions orders;
    private final Map<GroundBattleIntel, Set<Capture>> reported = new IdentityHashMap<>();

    private record Capture(NexGuestInvasions.CaptureSubject subject, MarketAPI market, FactionAPI oldOwner,
                           FactionAPI newOwner) {}

    private NexGuestInvasionCapture(NexGuestInvasions orders) {
        this.orders = orders;
    }

    static Object create(NexGuestInvasions orders) {
        return new NexGuestInvasionCapture(orders);
    }

    @Override
    public void reportMarketTransfered(MarketAPI market, FactionAPI newOwner, FactionAPI oldOwner,
                                       boolean playerInvolved, boolean isCapture, List<String> notified, float reputation) {
        if (!isCapture || playerInvolved || market == null || newOwner == null || oldOwner == null
                || newOwner == oldOwner || market.getFaction() != newOwner) return;
        try {
            for (var subject : orders.captureSubjects(market)) {
                if (!(subject.intel() instanceof InvasionIntel invasion) || invasion.getFaction() != newOwner
                        || invasion.getTargetFaction() != oldOwner || invasion.getTarget() != market) continue;
                var ground = invasion.getGroundBattle();
                if (!wins(ground, market, newOwner, oldOwner) || !contributed(invasion, ground, newOwner)) continue;
                if (!reported.containsKey(ground) && reported.size() >= 512) continue;
                reported.computeIfAbsent(ground, ignored -> new LinkedHashSet<>())
                        .add(new Capture(subject, market, oldOwner, newOwner));
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(getClass(), "Could not verify guest invasion transfer callback", ex);
        }
    }

    @Override
    public void reportBattleEnded(GroundBattleIntel battle) {
        var captures = reported.remove(battle);
        if (captures == null) return;
        try {
            for (var capture : captures) {
                if (wins(battle, capture.market(), capture.newOwner(), capture.oldOwner())
                        && capture.market().getFaction() == capture.newOwner()) {
                    orders.recordCapture(capture.subject(), capture.market(), capture.oldOwner().getId(),
                            capture.newOwner().getId(), battle.getTurnNum());
                }
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(getClass(), "Could not save guest invasion occupation callback", ex);
        }
    }

    private static boolean wins(GroundBattleIntel ground, MarketAPI market, FactionAPI attacker, FactionAPI defender) {
        return ground != null && ground.getMarket() == market && !ground.isNoTransfer() && !ground.isPlayerInitiated()
                && ground.getOutcome() == GroundBattleIntel.BattleOutcome.ATTACKER_VICTORY
                && ground.getSide(true).getFaction() == attacker && ground.getSide(false).getFaction() == defender;
    }

    private static boolean contributed(InvasionIntel invasion, GroundBattleIntel ground, FactionAPI attacker) {
        return ground.getSide(true).getUnits().stream().anyMatch(unit -> unit.isDeployed() && unit.getSize() > 0
                && unit.getFaction() == attacker && unit.getRoute() != null && unit.getRoute().getSpawner() == invasion
                && invasion.getRouteSourceId().equals(unit.getRoute().getSource()));
    }

    @Override public void reportBattleBeforeTurn(GroundBattleIntel battle, int turn) { }
    @Override public void reportBattleAfterTurn(GroundBattleIntel battle, int turn) { }
    @Override public void reportBattleStarted(GroundBattleIntel battle) { }
    @Override public void reportPlayerJoinedBattle(GroundBattleIntel battle) { }
    @Override public void reportInvadeLoot(InteractionDialogAPI dialog, MarketAPI market, TempDataInvasion action, CargoAPI cargo) { }
    @Override public void reportInvasionRound(InvasionRoundResult result, CampaignFleetAPI fleet, MarketAPI market,
                                               float attacker, float defender) { }
    @Override public void reportInvasionFinished(CampaignFleetAPI fleet, FactionAPI attacker, MarketAPI target,
                                                  float rounds, boolean won) { }
}
