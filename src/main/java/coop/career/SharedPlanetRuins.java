package coop.career;

import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopSkeletonMutationWatcher;
import coop.seed.CoopWorldIdentityRegistry;

/** Identifies the stock planet-condition salvage site without consuming the planet itself. */
final class SharedPlanetRuins {
    private static final String PREFIX = "planet-ruins:";
    private static final String EXPLORED = CoopSkeletonMutationWatcher.RUINS_EXPLORED_FLAG;

    private SharedPlanetRuins() {}

    static boolean isKey(String key) {
        return key != null && key.startsWith(PREFIX);
    }

    static String key(SectorAPI sector, SectorEntityToken target) {
        if (sector == null || !(target instanceof PlanetAPI planet) || !planet.isAlive() || planet.isStar()) return null;
        var market = planet.getMarket();
        if (market == null || !market.isPlanetConditionMarketOnly() || !Misc.hasRuins(market)) return null;
        String address = CoopWorldIdentityRegistry.entityKey(planet);
        return address != null && !address.isBlank() && address.length() <= 200 - PREFIX.length()
                && CoopWorldIdentityRegistry.resolveEntity(sector, address) == planet ? PREFIX + address : null;
    }

    static SectorEntityToken resolve(SectorAPI sector, String id) {
        if (!isKey(id)) return null;
        var site = CoopWorldIdentityRegistry.resolveEntity(sector, id.substring(PREFIX.length()));
        return id.equals(key(sector, site)) ? site : null;
    }

    static boolean open(SectorEntityToken target) {
        var market = target instanceof PlanetAPI planet ? planet.getMarket() : null;
        return market != null && market.getSurveyLevel() == MarketAPI.SurveyLevel.FULL && !explored(target);
    }

    static boolean explored(SectorEntityToken target) {
        var market = target instanceof PlanetAPI planet ? planet.getMarket() : null;
        return market != null && market.getMemoryWithoutUpdate() != null && market.getMemoryWithoutUpdate().getBoolean(EXPLORED);
    }

    static void finish(SectorAPI sector, String id) {
        var target = resolve(sector, id);
        var memory = target == null ? null : target.getMarket().getMemoryWithoutUpdate();
        if (memory != null && !memory.getBoolean(EXPLORED)) memory.set(EXPLORED, true);
    }
}
