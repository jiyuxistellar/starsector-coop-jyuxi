package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import coop.colony.CoopColonyProvenance;

import java.util.Comparator;
import java.util.List;

/** Resolves D's remote settlement directories against the current player's colony ownership. */
public final class NexRemoteContacts {
    private NexRemoteContacts() { }

    public static List<MarketAPI> available(SectorAPI sector, String player) {
        if (player == null || !player.equals(CoopCareerIntel.activeLocalPlayer(sector)) || !NexInvasionReceipts.enabled(sector)
                || sector.getEconomy() == null || sector.getPlayerFleet() == null || sector.getPlayerFleet().getBattle() != null)
            return List.of();
        boolean guest = CoopCareerIntel.replicaSector(sector);
        return sector.getEconomy().getMarketsCopy().stream()
                .filter(market -> permitted(market, player, guest) && sector.getEconomy().getMarket(market.getId()) == market)
                .sorted(Comparator.comparing(MarketAPI::getName).thenComparing(MarketAPI::getId)).toList();
    }

    private static boolean permitted(MarketAPI market, String player, boolean guest) {
        return market != null && market.isInEconomy() && market.getPrimaryEntity() != null && market.getPrimaryEntity().isAlive()
                && market.isPlayerOwned() && Factions.PLAYER.equals(market.getFactionId()) && market.getCommDirectory() != null
                && mayOpen(player, guest, CoopColonyProvenance.owner(market));
    }

    static boolean mayOpen(String player, boolean guest, String owner) {
        return player != null && !player.isBlank() && (player.equals(owner) || !guest && owner == null);
    }
}
