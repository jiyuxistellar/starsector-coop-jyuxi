package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import coop.seed.CoopWorldIdentityRegistry;

import java.util.List;

/** The genuine original recipient's source and current location in the accepted campaign namespace. */
record NativeDiktatRecipientRoute(String sourceMarket, String destination, String departureLocation,
                                  NativeKantaParley.Contact commander) {
    NativeDiktatRecipientRoute {
        CareerBoard.word(sourceMarket, 150);
        CareerBoard.word(destination, 200);
        CareerBoard.word(departureLocation, 200);
        java.util.Objects.requireNonNull(commander);
    }

    static NativeDiktatRecipientRoute capture(SectorAPI sector, CampaignFleetAPI patrol) {
        if (sector == null || sector != Global.getSector() || sector.getEconomy() == null || patrol == null
                || NativeZigguratPostPatrol.branch(patrol) != NativeZigguratPostPatrol.Branch.DIKTAT
                || !patrol.isAlive() || patrol.isDespawning() || patrol.getBattle() != null
                || patrol.isInHyperspaceTransition() || patrol.getContainingLocation() == null) return null;
        var commander = NativeKantaParley.Contact.capture(patrol.getCommander());
        var memory = patrol.getMemoryWithoutUpdate();
        String localMarket = memory.getString(MemFlags.MEMORY_KEY_SOURCE_MARKET);
        if (commander == null || localMarket == null) return null;
        var market = sector.getEconomy().getMarket(localMarket);
        var primary = market == null ? null : market.getPrimaryEntity();
        if (primary == null || primary.getContainingLocation() == null) return null;
        var index = CoopWorldIdentityRegistry.wireIndexOrNull();
        String wireMarket = index == null ? localMarket : index.toWireMarket(localMarket);
        return new NativeDiktatRecipientRoute(wireMarket, CoopWorldIdentityRegistry.entityKey(primary),
                CoopWorldIdentityRegistry.locationKey(patrol.getContainingLocation()), commander);
    }

    List<Object> wire() { return List.of(sourceMarket, destination, departureLocation, commander.wire()); }

    static NativeDiktatRecipientRoute read(List<?> values) {
        if (values.size() != 4) throw new IllegalArgumentException("invalid recipient patrol route");
        return new NativeDiktatRecipientRoute((String) values.get(0), (String) values.get(1), (String) values.get(2),
                NativeKantaParley.Contact.read((List<?>) values.get(3)));
    }

    MarketAPI resolveSource(SectorAPI sector) {
        if (sector == null || sector != Global.getSector() || sector.getEconomy() == null) return null;
        var index = CoopWorldIdentityRegistry.wireIndexOrNull();
        String localMarket = index == null ? sourceMarket : index.toLocalMarket(sourceMarket);
        var market = sector.getEconomy().getMarket(localMarket);
        if (market == null || !localMarket.equals(market.getId())) return null;
        SectorEntityToken primary = CoopWorldIdentityRegistry.resolveEntity(sector, destination);
        return primary != null && market.getPrimaryEntity() == primary && primary.getContainingLocation() != null ? market : null;
    }

    boolean accepts(NativeDiktatHandoverLedger.OwnerTerminal terminal) {
        return terminal != null && (!"REACHED_DESTINATION".equals(terminal.reason()) || destination.equals(terminal.destination()));
    }
}
