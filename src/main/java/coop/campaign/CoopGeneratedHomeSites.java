package coop.campaign;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import coop.util.CoopLog;
import java.util.List;

/**
 * A new D homeworld can finish its pre-game simulation with the same two native
 * structures assigned to opposite stable points. Order that generated pair before
 * the player gets control. No live or restored campaign calls this generator.
 */
public final class CoopGeneratedHomeSites {
    private CoopGeneratedHomeSites() {}
    private static final String ORIGINAL="$originalStableLocation";
    private static final String RELAY="comm_relay_makeshift", NAV="nav_buoy_makeshift";

    public static void finishNewHomeworld(SectorAPI sector) {
        var homes=sector.getEconomy().getMarketsCopy().stream()
                .filter(m -> m.isPlayerOwned() && "player".equals(m.getFactionId()) && m.isInEconomy()
                        && !m.isPlanetConditionMarketOnly() && m.getPrimaryEntity() instanceof PlanetAPI
                        && m.getPrimaryEntity().getMarket()==m).toList();
        if (homes.size()!=1) return;
        var home=homes.get(0);
        var system=home.getPrimaryEntity().getContainingLocation();
        if (system!=null && order(system))
            CoopLog.info(CoopGeneratedHomeSites.class,"Coop ordered generated home pair market="+home.getId());
    }

    private record Placement(SectorEntityToken anchor, OrbitAPI orbit, float x, float y) {
        void apply(SectorEntityToken site,boolean rollback) {
            var next=rollback ? orbit : orbit.makeCopy();
            if (next==null || (!rollback && next==orbit)) throw new IllegalStateException("No independent initial orbit");
            site.setOrbit(next);
            site.setLocation(x,y);
            site.getMemoryWithoutUpdate().set(ORIGINAL,anchor);
            if (site.getMemoryWithoutUpdate().get(ORIGINAL)!=anchor || site.getOrbit()==null
                    || site.getOrbit().getFocus()!=orbit.getFocus()
                    || site.getOrbit().getOrbitalPeriod()!=orbit.getOrbitalPeriod()
                    || site.getLocation().x!=x || site.getLocation().y!=y)
                throw new IllegalStateException("Generated home installation placement mismatch");
        }
    }

    private static boolean plain(SectorEntityToken t) {
        var mem=t.getMemoryWithoutUpdate();
        return t.getId()!=null && !t.getId().isBlank() && t.getMarket()==null
                && !t.hasTag(Tags.MISSION_ITEM) && !t.hasTag(Tags.MISSION_LOCATION)
                && !t.hasTag(Tags.NON_CLICKABLE) && !t.hasTag(Tags.FADING_OUT_AND_EXPIRING)
                && mem!=null && mem.get(CoopWorldEntitySpawn.COOP_ENTITY_TAG)==null
                && CoopObjectiveCondition.flags(t,mem)==0;
    }

    private static Placement placed(LocationAPI loc,SectorEntityToken site) {
        if (!plain(site) || site.getContainingLocation()!=loc || !site.isAlive()
                || !site.hasTag(Tags.OBJECTIVE) || !site.hasTag(Tags.MAKESHIFT)
                || loc.getEntityById(site.getId())!=site
                || !(site.getMemoryWithoutUpdate().get(ORIGINAL) instanceof SectorEntityToken anchor)
                || !plain(anchor) || !anchor.hasTag(Tags.STABLE_LOCATION)
                || !"stable_location".equals(anchor.getCustomEntityType())
                || anchor.getFaction()==null || !"neutral".equals(anchor.getFaction().getId())
                || anchor.getContainingLocation()!=null && anchor.getContainingLocation()!=loc
                || loc.getEntityById(anchor.getId())!=null) return null;
        var o=site.getOrbit();var a=anchor.getOrbit();var p=site.getLocation();
        if(o==null || a==null || o.getFocus()==null || o.getFocus()!=a.getFocus()
                || o.getOrbitalPeriod()!=a.getOrbitalPeriod() || !(o.getOrbitalPeriod()>0)
                || !Float.isFinite(o.getOrbitalPeriod()) || p==null || !Float.isFinite(p.x) || !Float.isFinite(p.y))
            return null;
        return new Placement(anchor,o,p.x,p.y);
    }

    static boolean order(LocationAPI system) {
        List<SectorEntityToken> pair=system.getEntitiesWithTag(Tags.OBJECTIVE).stream()
                .filter(t->t.getFaction()!=null && "player".equals(t.getFaction().getId())).toList();
        if(pair.size()!=2) return false;
        var nav=pair.get(0);var relay=pair.get(1);
        if(RELAY.equals(nav.getCustomEntityType())) {nav=pair.get(1);relay=pair.get(0);}
        if(!NAV.equals(nav.getCustomEntityType()) || !RELAY.equals(relay.getCustomEntityType())) return false;
        var first=placed(system,nav);var last=placed(system,relay);
        if (first==null || last==null || first.orbit.getFocus()!=last.orbit.getFocus()
                || first.anchor.getId().compareTo(last.anchor.getId())>=0) return false;
        // No orbiting station, quest token, ship, or child may change position with the pair.
        for (var t:system.getAllEntities()) {
            var o=t.getOrbit();
            if(o!=null && (o.getFocus()==nav || o.getFocus()==relay)) return false;
        }
        try {
            last.apply(nav,false);
            first.apply(relay,false);
        } catch (RuntimeException | LinkageError failure) {
            try {first.apply(nav,true);} catch(RuntimeException | LinkageError restore){failure.addSuppressed(restore);}
            try {last.apply(relay,true);} catch(RuntimeException | LinkageError restore){failure.addSuppressed(restore);}
            throw failure;
        }
        return true;
    }
}
