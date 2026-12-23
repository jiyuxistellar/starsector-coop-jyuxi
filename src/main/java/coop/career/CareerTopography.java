package coop.career;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.ids.Terrain;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.intel.events.ht.*;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import coop.seed.CoopWorldIdentityRegistry;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.*;

/** Merge native one-off survey discoveries while research still unlocks shared abilities. */
final class CareerTopography {
    private static final VarHandle SCANNED=trackerField();
    private static final int LIMIT=96;
    private int scanPage;
    private String scanSystem="";
    private final Map<String,Integer> sharedPages=new java.util.HashMap<>();
    private final SectorAPI sector;
    private final Map<String,String> discoveries;
    private HTFactorTracker tracker;
    private final CareerBurnResearch highBurn;
    private record Scan(String wire,String nativeId,int points,boolean present) {}
    CareerTopography(SectorAPI sector) {
        this.sector=sector;discoveries=CareerBoard.table(sector.getPersistentData(),"topographyScanSources");
        highBurn = new CareerBurnResearch(sector);
    }
    private static VarHandle trackerField() {
        try {return MethodHandles.privateLookupIn(HTFactorTracker.class,MethodHandles.lookup()).findVarHandle(HTFactorTracker.class,"scanned",LinkedHashSet.class);}
        catch(ReflectiveOperationException|RuntimeException unavailable){return null;}
    }
    @SuppressWarnings("unchecked")
    private Set<String> scanned() {
        if(SCANNED==null)return null;
        if(tracker==null || !sector.getScripts().contains(tracker)) {
            tracker=null;
            for(var script:sector.getScripts())if(script instanceof HTFactorTracker nativeTracker){tracker=nativeTracker;break;}
        }
        return tracker==null?null:(Set<String>)SCANNED.get(tracker);
    }
    private static String address(SectorEntityToken body) {
        try {return body==null || body.getId()==null?"":CoopWorldIdentityRegistry.entityKey(body);}
        catch(IllegalArgumentException ambiguous){return "";}
    }
    private static String system(StarSystemAPI location) {
        if(location==null)return "";
        try {return CoopWorldIdentityRegistry.locationKey(location);}
        catch(IllegalArgumentException ambiguous){return "";}
    }
    private static void add(List<Scan> result,String kind,String address,String id,int points,boolean near) {
        if(address!=null && !address.isBlank() && id!=null && !id.isBlank() && points>0)
            result.add(new Scan(kind+"."+CareerBoard.hash(address),id,points,near));
    }
    private List<Scan> catalogue(CampaignFleetAPI fleet) {
        List<Scan> rows=new ArrayList<>();
        var system=fleet==null?null:fleet.getStarSystem();String systemKey=system(system);
        if(systemKey.isBlank())return rows;
        int nearbyStars=0;
        for(var p:system.getPlanets()) {
            if(p.getId()==null || p.getSpec()==null)continue;
            float distance=Misc.getDistance(fleet.getLocation(),p.getLocation());
            String key=address(p);
            if(p.isStar() && distance<2000+p.getRadius())nearbyStars++;
            if(!p.isGasGiant() && !p.getSpec().isBlackHole() && !p.getSpec().isPulsar())continue;
            var corona=Misc.getCoronaFor(p);
            if(p.isGasGiant()) {
                add(rows,"gas",key,p.getId(),HTPoints.SCAN_GAS_GIANT,distance<500+p.getRadius());
                if(corona!=null && corona.getEntity()!=null)
                    add(rows,"ion",key,corona.getEntity().getId(),HTPoints.SCAN_ION_STORM,corona.containsEntity(fleet));
            } else if(corona!=null && p.getSpec().isBlackHole()) {
                boolean close=distance<p.getRadius()+300f;
                add(rows,"bhShort",key,p.getId()+"_2",HTPoints.SCAN_BLACK_HOLE_SHORT_RANGE,close);
                add(rows,"bhLong",key,p.getId()+"_1",HTPoints.SCAN_BLACK_HOLE_LONG_RANGE,!close && corona.containsEntity(fleet));
            } else if(corona!=null && p.getSpec().isPulsar()) {
                var beam=Misc.getPulsarFor(p);if(beam==null)continue;
                add(rows,"neutron",key,p.getId()+"_2",HTPoints.SCAN_NEUTRON_STAR,corona.containsEntity(fleet));
                add(rows,"pulsar",key,p.getId()+"_1",HTPoints.SCAN_PULSAR_BEAM,beam.containsEntity(fleet));
            }
        }
        Map<String,Integer> fieldCounts=new HashMap<>();
        for(var t:system.getTerrainCopy()) if(Terrain.MAGNETIC_FIELD.equals(t.getType()) && t.getPlugin()!=null)
            fieldCounts.merge(address(t.getOrbitFocus()),1,Integer::sum);
        for(var t:system.getTerrainCopy()) {
            if(!Terrain.MAGNETIC_FIELD.equals(t.getType()) || t.getPlugin()==null)continue;
            var key=address(t.getOrbitFocus());
            if(fieldCounts.getOrDefault(key,0)==1)add(rows,"magnetic",key,t.getId(),HTPoints.SCAN_MAGNETIC_FIELD,t.getPlugin().containsEntity(fleet));
        }
        int points=switch(system.getType()){
            case BINARY_CLOSE,TRINARY_1CLOSE_1FAR -> HTPoints.SCAN_BINARY;
            case NEBULA -> HTPoints.SCAN_NEBULA;
            case TRINARY_2CLOSE -> HTPoints.SCAN_TRINARY;
            default -> nearbyStars<2?0:nearbyStars==2?HTPoints.SCAN_BINARY:HTPoints.SCAN_TRINARY;
        };
        add(rows,"centre",systemKey,"systemtypescan_"+system.getId(),points,fleet.getLocation().length()<2000);
        return rows;
    }
    private static int points() {
        var current=HyperspaceTopographyEventIntel.get();
        return current==null?0:Math.min(current.getProgress(),HyperspaceTopographyEventIntel.PROGRESS_5);
    }
    private static void lift(int requested) {
        int target=Math.min(requested,HyperspaceTopographyEventIntel.PROGRESS_5);
        if(target<=points() || target<1 || target>=HyperspaceTopographyEventIntel.PROGRESS_MAX)return;
        var current=HyperspaceTopographyEventIntel.get();
        if(current==null)current=new HyperspaceTopographyEventIntel(null,false);
        current.setProgress(target);
    }
    int chartResearchTarget(org.lwjgl.util.vector.Vector2f location, int amount) {
        var before = HyperspaceTopographyEventIntel.get();
        return before != null && before.hasRecentReadingsNear(location) ? 0
                : Math.min(HyperspaceTopographyEventIntel.PROGRESS_5, points() + amount);
    }
    void purchasedChart(org.lwjgl.util.vector.Vector2f location, int target) {
        if (target <= 0) return;
        var before = HyperspaceTopographyEventIntel.get();
        if (before != null && before.hasRecentReadingsNear(location)) return;
        lift(target);
        var after = HyperspaceTopographyEventIntel.get();
        if (after != null) after.addRecentReadings(location);
    }
    void write(Map<String,Object> body) {
        var fleet=sector.getPlayerFleet();if(fleet==null)return;
        var actual=scanned();if(actual==null)return;
        String where=system(fleet.getStarSystem());
        body.put("topoVersion",1);body.put("topoSystem",where);
        var memory = fleet.getMemoryWithoutUpdate();
        body.put("topoExcludedBurn", memory != null && memory.getBoolean(MemFlags.NO_HIGH_BURN_TOPOGRAPHY_READINGS) ? 1 : 0);
        var keys=catalogue(fleet).stream().filter(s->s.present() && actual.contains(s.nativeId()))
                .map(Scan::wire).distinct().sorted().toList();
        if (!where.equals(scanSystem)) {scanPage=0;scanSystem=where;}
        body.put("topoScans",page(keys,scanPage++));
    }
    Map<String,Object> authority(String actor,String lease,long now,Map<String,Object> body) {
        if(!(body.get("topoVersion") instanceof Number v) || v.intValue()!=1 || !(body.get("topoScans") instanceof List<?> reported)
                || reported.size()>LIMIT)return Map.of();
        var actual=scanned();var fleet=CoopGuestMirrorHandle.current(actor);
        if(actual==null || fleet==null)return Map.of();
        if (points() < HyperspaceTopographyEventIntel.PROGRESS_5 && body.get("topoExcludedBurn") instanceof Number excluded
                && (excluded.longValue() == 0 || excluded.longValue() == 1)) {
            int factor = highBurn.observe(actor, lease, now, fleet, excluded.longValue() == 1);
            if (factor > 0) lift(points() + factor);
        }
        String where=system(fleet.getStarSystem());var shared=new ArrayList<String>();
        if(!where.isBlank() && where.equals(body.get("topoSystem"))) {
            int cap=HyperspaceTopographyEventIntel.PROGRESS_5;
            for(var scan:catalogue(fleet)){
                if(actual.contains(scan.nativeId()) && points()<cap)discoveries.putIfAbsent(scan.wire(),"native");
                if(points()<cap && scan.present() && reported.contains(scan.wire())
                        && !actual.contains(scan.nativeId()) && discoveries.putIfAbsent(scan.wire(),actor)==null) {
                    actual.add(scan.nativeId());lift(points()+scan.points());
                }
                if(discoveries.containsKey(scan.wire()))shared.add(scan.wire());
            }
        }
        shared.sort(String::compareTo);
        return Map.of("research",points(),"system",where,"scans",page(shared,sharedPages.merge(actor,1,Integer::sum)-1));
    }

    static List<String> page(List<String> rows,int page) {
        int pages=Math.max(1,(rows.size()+LIMIT-1)/LIMIT);
        int first=Math.floorMod(page,pages)*LIMIT;
        return rows.subList(first,Math.min(rows.size(),first+LIMIT));
    }
    void apply(Map<String,Object> body) {
        if(!(body.get("research") instanceof Number amount) || amount.longValue()<0 || amount.longValue()>HyperspaceTopographyEventIntel.PROGRESS_5
                || !(body.get("scans") instanceof List<?> keys) || keys.size()>LIMIT)return;
        var local=scanned();var fleet=sector.getPlayerFleet();
        if(local==null || fleet==null)return;
        if(system(fleet.getStarSystem()).equals(body.get("system")))
            for(var scan:catalogue(fleet))if(keys.contains(scan.wire()))local.add(scan.nativeId());
        lift(amount.intValue());
    }
}
