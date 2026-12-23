package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProbePackage;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;

import java.util.List;

/** Owns the Academy research board operations and recovery of their in-flight native missions. */
final class AcademyResearchFlow {
    enum Operation { REFRESH, ACCEPT }

    interface NativeMissions {
        String assign(BaseHubMission mission, String player);
        boolean owns(String missionId, String player);
        void refreshAccepted(BaseHubMission mission, String player);
    }

    private final SectorAPI sector;
    private final CareerEntitlements entitlements;
    private final ResearchCustody custody;
    private final CareerTransfers transfers;
    private final AcademyResearchOffers offers;
    final AcademyAdvances advances;
    private final NativeMissions missions;

    AcademyResearchFlow(SectorAPI sector, CareerEntitlements entitlements, ResearchCustody custody,
            CareerTransfers transfers, NativeMissions missions) {
        this.sector = sector;
        this.entitlements = entitlements;
        this.custody = custody;
        this.transfers = transfers;
        this.missions = missions;
        this.advances = new AcademyAdvances(sector,transfers);
        this.offers = new AcademyResearchOffers(sector,advances::owes);
    }

    List<CareerBoard.Card> cards(String player, CampaignFleetAPI actor) {
        var result=new java.util.ArrayList<>(offers.cards(player,actor));
        result.addAll(advances.cards(player,actor));return result;
    }

    static Operation operation(CareerBoard.Card card, String choice) {
        if (AcademyResearchOffers.REQUEST.equals(card.id()) && AcademyResearchOffers.REFRESH.equals(choice)) {
            return Operation.REFRESH;
        }
        if (card.id().startsWith(AcademyResearchOffers.OFFER) && AcademyResearchOffers.ACCEPT.equals(choice)) {
            return Operation.ACCEPT;
        }
        return null;
    }

    String execute(Operation operation, String host, String player, CareerBoard.Card card, CampaignFleetAPI actor) {
        if (operation == Operation.REFRESH) {
            return offers.refresh(actor) ? "委托列表已更新" : "接取地点或委托状态已变化";
        }
        var mission = offers.accept(card, actor, player);
        if (mission == null) return "这份委托已变化";
        String id = missions.assign(mission, player);
        if (!missions.owns(id, player)) return "这份委托已登记给另一位玩家";
        if (!player.equals(host)) {
            advances.accepted(id,player,mission);
            NativeAcademyDetector.reserve(sector, entitlements, mission, id, player, actor);
        }
        missions.refreshAccepted(mission, player);
        return "原生研究委托已接取";
    }

    void reconcileRuins(String id, String host, String owner, GADataFromRuins mission) {
        LegacyRuinsRelay.rebindPlanet(sector, mission);
        if (owner != null && !host.equals(owner)) CoopAcademyRuinsMission.bindPirateRange(mission, owner);
        CoopAcademyRuinsDistraction.advance(sector, mission, id, custody, transfers);
        CoopAcademyRuinsParley.reconcile(sector, mission, id, custody.get(id), transfers);
        CoopAcademyRuinsGroundRaid.advance(sector, mission, id, custody, transfers);
    }

    void reconcileDelivery(String id, String host, String owner, IntelInfoPlugin intel) {
        if (intel instanceof GAProbePackage probe) {
            CoopAcademyProbe.bindScavengerRange(sector, probe, id, host);
            if (owner != null && !host.equals(owner)) CoopAcademyProbePather.bind(probe, owner);
            CoopAcademyProbe.advance(sector, probe, id, custody, transfers);
            if (CoopAcademyProbe.pending(sector, id)) return;
        } else if (intel instanceof GADeliverVIP vip) {
            var current = custody.get(id);
            CoopAcademyVipDelivery.routeFailureStanding(sector, vip, id, host,
                    current != null && ResearchCustody.carries(current) ? current.executor() : owner);
            CoopAcademyVipDelivery.resumeGuest(sector, vip, id, host, custody, transfers);
            custody.confirmNativeVipFailure(id, vip);
            CoopAcademyVipSurrender.advance(sector, vip, id, custody, transfers);
            CoopAcademyVipMercSurrender.advance(sector, vip, id, custody, transfers);
            CoopAcademyVipMercDecoy.advance(sector, vip, id, custody, transfers);
            CoopAcademyVipParley.advance(sector, vip, id, custody, transfers);
        } else if (!(intel instanceof GADerelictArtifact)) {
            String family = AcademyAdvances.family(intel);
            if (family.isEmpty()) return;
            AcademyAdvances.resumeTurnIn(sector, id, host, (BaseHubMission) intel, custody);
            return;
        }
        custody.confirmNativeDelivery(id, host, (BaseHubMission) intel);
    }
}
