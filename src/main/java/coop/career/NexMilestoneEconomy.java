package coop.career;

import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignEventListener.FleetDespawnReason;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.PlayerMarketTransaction;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.listeners.ColonyInteractionListener;
import com.fs.starfarer.api.campaign.listeners.ColonyPlayerHostileActListener;
import com.fs.starfarer.api.campaign.listeners.EconomyTickListener;
import com.fs.starfarer.api.campaign.listeners.FleetEventListener;
import com.fs.starfarer.api.campaign.listeners.PlayerColonizationListener;
import com.fs.starfarer.api.campaign.listeners.SurveyPlanetListener;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD.TempData;
import coop.colony.CoopColonyProvenance;
import exerelin.campaign.intel.MilestoneTracker;

import java.util.List;

/** Keeps the stock tracker and its native callbacks while filtering the shared economy by colony owner. */
final class NexMilestoneEconomy implements ColonyInteractionListener, ColonyPlayerHostileActListener,
        EconomyTickListener, FleetEventListener, PlayerColonizationListener, SurveyPlanetListener {
    private final SectorAPI sector;
    private final String actor;
    private final boolean host;
    private MilestoneTracker tracker;

    NexMilestoneEconomy(SectorAPI sector,String actor,boolean host) {
        this.sector=sector;
        this.actor=actor;
        this.host=host;
    }

    void attach() {
        var manager=sector.getListenerManager();
        var memory=sector.getMemoryWithoutUpdate();
        if (manager==null || memory==null || !(memory.get(MilestoneTracker.MEMORY_KEY) instanceof MilestoneTracker nativeTracker))
            return;
        if (tracker==nativeTracker && manager.hasListener(this)) return;
        detach();
        if (!manager.hasListener(nativeTracker)) return;
        tracker=nativeTracker;
        manager.removeListener(tracker);
        try {
            manager.addListener(this,true);
        } catch (RuntimeException | LinkageError failure) {
            detach();
            throw failure;
        }
    }

    void detach() {
        if (tracker==null || sector.getListenerManager()==null) return;
        var manager=sector.getListenerManager();
        manager.removeListener(this);
        if (!manager.hasListener(tracker)) manager.addListener(tracker);
        tracker=null;
    }

    static void prepareSave(SectorAPI sector) {
        var manager=sector.getListenerManager();
        if (manager!=null) for (var filtered:List.copyOf(manager.getListeners(NexMilestoneEconomy.class))) filtered.detach();
    }

    @Override public void reportEconomyTick(int index) {
        if (tracker.wasMilestoneAwarded("colonySize5") || sector.getEconomy()==null) return;
        for (var market:sector.getEconomy().getMarketsCopy()) {
            if (!market.isInEconomy() || !market.isPlayerOwned() || market.isPlanetConditionMarketOnly()
                    || market.hasCondition(Conditions.DECIVILIZED) || market.getSize()<5) continue;
            String owner=CoopColonyProvenance.owner(market);
            if (actor.equals(owner) || owner==null && host) {
                tracker.awardMilestone("colonySize5");
                return;
            }
        }
    }

    @Override public void reportEconomyMonthEnd() {tracker.reportEconomyMonthEnd();}
    @Override public void reportPlayerColonizedPlanet(PlanetAPI planet) {tracker.reportPlayerColonizedPlanet(planet);}
    @Override public void reportPlayerAbandonedColony(MarketAPI market) {tracker.reportPlayerAbandonedColony(market);}
    @Override public void reportPlayerSurveyedPlanet(PlanetAPI planet) {tracker.reportPlayerSurveyedPlanet(planet);}
    @Override public void reportPlayerOpenedMarket(MarketAPI market) {tracker.reportPlayerOpenedMarket(market);}
    @Override public void reportPlayerClosedMarket(MarketAPI market) {tracker.reportPlayerClosedMarket(market);}
    @Override public void reportPlayerOpenedMarketAndCargoUpdated(MarketAPI market) {tracker.reportPlayerOpenedMarketAndCargoUpdated(market);}
    @Override public void reportPlayerMarketTransaction(PlayerMarketTransaction transaction) {tracker.reportPlayerMarketTransaction(transaction);}
    @Override public void reportBattleOccurred(CampaignFleetAPI fleet,CampaignFleetAPI winner,BattleAPI battle) {tracker.reportBattleOccurred(fleet,winner,battle);}
    @Override public void reportFleetDespawnedToListener(CampaignFleetAPI fleet,FleetDespawnReason reason,Object param) {
        tracker.reportFleetDespawnedToListener(fleet,reason,param);
    }
    @Override public void reportRaidForValuablesFinishedBeforeCargoShown(InteractionDialogAPI dialog,MarketAPI market,TempData data,CargoAPI cargo) {
        tracker.reportRaidForValuablesFinishedBeforeCargoShown(dialog,market,data,cargo);
    }
    @Override public void reportRaidToDisruptFinished(InteractionDialogAPI dialog,MarketAPI market,TempData data,Industry industry) {
        tracker.reportRaidToDisruptFinished(dialog,market,data,industry);
    }
    @Override public void reportTacticalBombardmentFinished(InteractionDialogAPI dialog,MarketAPI market,TempData data) {
        tracker.reportTacticalBombardmentFinished(dialog,market,data);
    }
    @Override public void reportSaturationBombardmentFinished(InteractionDialogAPI dialog,MarketAPI market,TempData data) {
        tracker.reportSaturationBombardmentFinished(dialog,market,data);
    }
}
