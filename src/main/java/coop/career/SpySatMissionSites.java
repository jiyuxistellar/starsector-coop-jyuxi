package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.missions.SpySatDeployment;
import coop.seed.CoopWorldIdentityRegistry;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class SpySatMissionSites {
    static final String STATE="SPY_SATELLITE_SITES";
    static final String DEPLOY="coopDeploySpySatellite";
    private static final String VISIT="spySatelliteVisit";
    private static final String PROJECTIONS="coop.career.spySatelliteSites.v1";
    private static final String SITE_QUEST="$coop_spySatQuest";
    private static final String SITE_SOURCE="$coop_spySatSource";
    private static final String PREFIX="coop_spy_sat_";
    private static final int MAX_SITES=32;

    private SpySatMissionSites() {}

    static Map<String,Object> snapshot(SectorAPI sector,String actor,Map<String,?> missions) {
        var sites=new ArrayList<List<?>>();
        var owners=CareerBoard.table(sector.getPersistentData(),"owners");
        for (var entry:missions.entrySet()) {
            if (sites.size()>=MAX_SITES) break;
            if (!questId(entry.getKey()) || !actor.equals(owners.get(entry.getKey()))
                    || !(entry.getValue() instanceof SpySatDeployment mission)) continue;
            var node=NativeSpySatDeployment.target(sector,mission);
            if (node==null) continue;
            String system;
            try { system=CoopWorldIdentityRegistry.locationKey(node.getContainingLocation()); }
            catch (IllegalArgumentException unavailable) { continue; }
            var point=node.getLocation();
            if (key(system) && key(node.getId()) && coordinate(point.x) && coordinate(point.y))
                sites.add(List.of(entry.getKey(),node.getId(),system,Float.toHexString(point.x),Float.toHexString(point.y)));
        }
        return Map.of("sites",sites);
    }

    @SuppressWarnings("unchecked")
    private static Map<String,SectorEntityToken> projections(SectorAPI sector) {
        return (Map<String,SectorEntityToken>)sector.getPersistentData().computeIfAbsent(PROJECTIONS,k->new LinkedHashMap<>());
    }

    static void mirror(SectorAPI sector,Map<String,Object> body) {
        if (!(body.get("sites") instanceof List<?> sites) || sites.size()>MAX_SITES) return;
        var seen=new HashSet<String>();
        var current=projections(sector);
        for (var item:sites) {
            if (!(item instanceof List<?> row) || row.size()!=5 || !(row.get(0) instanceof String quest)
                    || !(row.get(1) instanceof String source) || !(row.get(2) instanceof String system)
                    || !(row.get(3) instanceof String xText) || !(row.get(4) instanceof String yText)
                    || !questId(quest) || !key(source) || !key(system)) continue;
            float x,y;
            try { x=Float.parseFloat(xText);y=Float.parseFloat(yText); }
            catch (IllegalArgumentException invalid) { continue; }
            if (!coordinate(x) || !coordinate(y) || !seen.add(quest)) continue;
            var where=CoopWorldIdentityRegistry.resolveLocation(sector,system);
            if (where==null) continue;
            var node=current.get(quest);
            if (node!=null && (!node.isAlive() || where!=node.getContainingLocation())) {
                remove(current,quest);
                node=null;
            }
            if (node==null) {
                String id=PREFIX+quest;
                if (sector.getEntityById(id)!=null) continue;
                node=where.addCustomEntity(id,"间谍卫星部署点",Entities.MISSION_LOCATION,Factions.NEUTRAL);
                if (node==null) continue;
                current.put(quest,node);
            }
            node.setLocation(x,y);
            var flags=node.getMemoryWithoutUpdate();
            flags.set(SITE_QUEST,quest);
            flags.set(SITE_SOURCE,source);
        }
        for (var quest:List.copyOf(current.keySet())) if (!seen.contains(quest)) remove(current,quest);
    }

    static void clear(SectorAPI sector) {
        if (!(sector.getPersistentData().get(PROJECTIONS) instanceof Map<?,?>)) return;
        var current=projections(sector);
        for (var quest:List.copyOf(current.keySet())) remove(current,quest);
        sector.getPersistentData().remove(PROJECTIONS);
    }

    private static void remove(Map<String,SectorEntityToken> current,String quest) {
        var node=current.remove(quest);
        if (node!=null && node.getContainingLocation()!=null
                && node.getMemoryWithoutUpdate()!=null && quest.equals(node.getMemoryWithoutUpdate().getString(SITE_QUEST)))
            node.getContainingLocation().removeEntity(node);
    }

    static String quest(SectorAPI sector,SectorEntityToken node) {
        if (node==null || !node.isAlive() || node.getMemoryWithoutUpdate()==null
                || !(sector.getPersistentData().get(PROJECTIONS) instanceof Map<?,?> current)) return null;
        String id=node.getMemoryWithoutUpdate().getString(SITE_QUEST);
        return questId(id) && current.get(id)==node?id:null;
    }

    static void writeVisit(SectorAPI sector,Map<String,Object> message) {
        var ui=sector.getCampaignUI();
        var dialog=ui==null?null:ui.getCurrentInteractionDialog();
        var node=dialog==null?null:dialog.getInteractionTarget();
        String quest=quest(sector,node);
        if (quest==null) return;
        String source=node.getMemoryWithoutUpdate().getString(SITE_SOURCE);
        if (key(source)) message.put(VISIT,List.of(quest,source));
    }

    static Visit readVisit(Map<String,Object> message) {
        if (!(message.get(VISIT) instanceof List<?> row) || row.size()!=2
                || !(row.get(0) instanceof String quest) || !(row.get(1) instanceof String source)
                || !questId(quest) || !key(source)) return null;
        return new Visit(quest,source);
    }

    record Visit(String quest,String source) {}

    private static boolean questId(String id) { return id!=null && id.matches("[a-f0-9-]{36}"); }
    private static boolean key(String id) { return id!=null && !id.isBlank() && id.length()<=240; }
    private static boolean coordinate(float value) { return Float.isFinite(value) && Math.abs(value)<=10_000_000f; }
}
