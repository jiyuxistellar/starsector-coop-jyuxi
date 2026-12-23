package coop.colony;

import com.fs.starfarer.api.campaign.econ.MarketAPI;

/** The originating player is attested by a committed live founding or an actor-funded governorship. */
public final class CoopColonyProvenance {
    private static final String OWNER = "$coop_colony_proven_owner";
    private CoopColonyProvenance() {}
    public static void record(MarketAPI market, String actor) {
        if (market != null && actor != null && !actor.isBlank()) market.getMemoryWithoutUpdate().set(OWNER,actor);
    }
    public static void clear(MarketAPI market) {
        if (market != null && market.getMemoryWithoutUpdate() != null) market.getMemoryWithoutUpdate().unset(OWNER);
    }
    public static String owner(MarketAPI market) {
        return market == null || market.getMemoryWithoutUpdate() == null ? null : market.getMemoryWithoutUpdate().getString(OWNER);
    }
}
