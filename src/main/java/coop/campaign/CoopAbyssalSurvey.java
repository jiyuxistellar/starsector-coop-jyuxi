package coop.campaign;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.enc.AbyssalLocationDespawner;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator.StarSystemType;
import coop.seed.CoopWorldIdentity.Index;
import java.util.*;

/**
 * A native unvisited rogue planet can expire on one client before the first campaign tick
 * on another. For a shared progress comparison only, a verified untouched transient body
 * and its absence both represent zero progress. Keep the complete native record for the
 * seat's own cold-load check. In particular, a temporary tag does not prove zero progress.
 */
final class CoopAbyssalSurvey {
    private CoopAbyssalSurvey() {}

    static String witness(LocationAPI location, Index index, Map<String,String> surveys,
                        Map<String,String> ruins, Set<String> empty) {
        if (index==null || !(location instanceof StarSystemAPI sys)
                || !sys.hasTag(Tags.TEMPORARY_LOCATION) || !sys.hasTag(Tags.SYSTEM_ABYSSAL)
                || !sys.hasTag(Tags.THEME_HIDDEN) || !sys.hasTag(Tags.THEME_SPECIAL)
                || sys.getType()!=StarSystemType.DEEP_SPACE || !sys.isProcgen()
                || sys.hasTag(Tags.MISSION_ITEM) || sys.hasTag(Tags.MISSION_LOCATION)
                || sys.isCurrentLocation() || sys.getLastPlayerVisitTimestamp()!=0L) return "system";

        var planets=sys.getPlanets();
        if (planets==null || planets.size()!=1) return "planets";
        PlanetAPI planet=planets.get(0);
        if (planet==null || planet.isStar() || planet.getContainingLocation()!=sys
                || planet.hasTag(Tags.MISSION_ITEM) || planet.hasTag(Tags.MISSION_LOCATION)
                // AbyssalRogueStellarObjectEPEC sets the planet override, not the base entity field.
                || !"barren_deep_space".equals(planet.getDescriptionIdOverride())
                || planet.getCustomDescriptionId()!=null) return "body";
        var market=planet.getMarket();
        if (market==null || market.getPrimaryEntity()!=planet || !market.isPlanetConditionMarketOnly()
                || market.isPlayerOwned() || market.isInEconomy()
                || !("market_"+planet.getId()).equals(market.getId())
                || market.getSurveyLevel()!=MarketAPI.SurveyLevel.NONE) return "market";
        String key=index.entityKey(planet);
        if (index.entity(key)!=planet || !"NONE".equals(surveys.get(key)) || ruins.containsKey(key)) return "mapping";
        var scripts=sys.getScripts();
        if (scripts==null || scripts.size()!=1 || scripts.get(0)==null
                || scripts.get(0).getClass()!=AbyssalLocationDespawner.class) return "expiry";
        var fleets=sys.getFleets();
        var stubs=sys.getFleetStubs();
        if (fleets==null || !fleets.isEmpty() || stubs==null || !stubs.isEmpty()) return "fleet";
        var site=checkSite(sys,planet);
        if (site!=null) return site;
        if (!empty.add(key)) throw new IllegalStateException("临时深空调查证明重复");
        return "empty";
    }

    // RC8 stores a non-star ambient light token as the centre of the deep-space pocket.
    // Match both native objects by identity. Neither a loose tag nor a count proves this.
    private static String checkSite(StarSystemAPI sys, PlanetAPI body) {
        var entities=sys.getAllEntities();
        var center=sys.getCenter();
        if (entities==null) return "missing-entities";
        if (center==null)
            return entities.size()==1 && entities.get(0)==body ? null : "unbound-entity";
        if (entities.size()!=2 || center==body
                || !(entities.get(0)==center && entities.get(1)==body
                    || entities.get(1)==center && entities.get(0)==body)) return "membership";
        if (center instanceof PlanetAPI || center instanceof CampaignFleetAPI
                || center.getContainingLocation()!=sys || center.getMarket()!=null
                || center.getOrbit()!=null || center.getCustomEntityType()!=null
                || center.getCustomDescriptionId()!=null) return "occupied-center";
        String id=center.getId();
        if (id==null || id.isBlank() || !(id+":planet_0").equals(body.getId())) return "center-id";
        var tags=center.getTags();
        var scripts=center.getScripts();
        var pos=center.getLocation();
        if (tags==null || tags.size()!=1 || !tags.contains(Tags.AMBIENT_LS)
                || scripts==null || !scripts.isEmpty() || pos==null
                || pos.x!=0f || pos.y!=0f) return "modified-center";
        return null;
    }

    static Map<String,String> progress(Map<String,String> full, Set<String> empty) {
        if (empty.isEmpty()) return full;
        var comparison=new TreeMap<>(full);
        for (String id:empty)
            if (!comparison.remove(id,"NONE")) throw new IllegalStateException("临时深空调查证明与切点不一致");
        return comparison;
    }
}
