package coop.campaign;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import coop.handshake.CoopChecksum;
import coop.seed.CoopWorldIdentity;
import coop.seed.CoopWorldIdentityRegistry;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/** Generated base equipment is not part of the planet seed. A makeshift installation replaces
 * one physical stable point. Never treat another endpoint's generated entity id as that point. */
final class CoopSiteBaseline {
    private static final String ORIGINAL="$originalStableLocation", EMPTY="stable_location", PREFIX="site33.";
    private static final Set<String> TEMP=Set.of("nav_buoy_makeshift","comm_relay_makeshift","sensor_array_makeshift");
    private static final Set<String> FIXED=Set.of("nav_buoy","comm_relay","sensor_array");
    private static final Set<String> GENERATED=Set.of("pirates","luddic_path","neutral");
    private record Slot(LocationAPI location,SectorEntityToken site,SectorEntityToken anchor,String type,String owner) {}
    private record Row(String type,String owner,String condition) {}
    static boolean address(String id){return id!=null&&id.startsWith(PREFIX);}
    private static String slot(LocationAPI loc,SectorEntityToken token,CoopWorldIdentity.Index index) {
        if(index==null || token==null || loc==null || token.getId()==null)return null;
        var type=token.getCustomEntityType();
        if(type==null)return null;
        var memory=token.getMemoryWithoutUpdate();
        if(memory!=null && memory.get(CoopWorldEntitySpawn.COOP_ENTITY_TAG)!=null)return null;
        String point;
        if(EMPTY.equals(type))point="anchor/"+token.getId();
        else if(TEMP.contains(type)) {
            Object raw=memory==null?null:memory.get(ORIGINAL);
            if(raw==null)point="preset/"+token.getId();
            else if(raw instanceof SectorEntityToken original && original.getId()!=null && EMPTY.equals(original.getCustomEntityType()))
                point="anchor/"+original.getId();
            else return null;
        } else if(FIXED.contains(type)){
            // A unique permanent installation in a verified system, or its explicit id if ambiguous.
            long count=loc.getEntitiesWithTag(Tags.OBJECTIVE).stream().filter(e->e!=null&&type.equals(e.getCustomEntityType())).count();
            point="permanent/"+type+(count==1?"":"/"+token.getId());
        } else return null;
        return PREFIX+CoopChecksum.sha256Text(json(List.of(index.locationKey(loc),point)));
    }
    static String key(LocationAPI loc,SectorEntityToken token,CoopWorldIdentity.Index index) {
        var key=slot(loc,token,index);
        return key!=null?key:CoopCampaignReplicator.coopIdOrEngineId(token);
    }
    private static Map<String,Slot> scan(SectorAPI sector,CoopWorldIdentity.Index index) {
        var slots=new TreeMap<String,Slot>();
        if(index==null || sector.getAllLocations()==null)return slots;
        for(var loc:sector.getAllLocations()){
            if(loc==null)continue;
            for(var tag:List.of(Tags.OBJECTIVE,Tags.STABLE_LOCATION)){
                var list=loc.getEntitiesWithTag(tag);
                if(list==null)continue;
                for(var token:list){
                    String key=slot(loc,token,index);
                    if(key==null || token.getFaction()==null)continue;
                    String type=token.getCustomEntityType();
                    var anchor=TEMP.contains(type)?(token.getMemoryWithoutUpdate()==null?null:(SectorEntityToken)token.getMemoryWithoutUpdate().get(ORIGINAL)):token;
                    var row=new Slot(loc,token,anchor,type,token.getFaction().getId());
                    if(slots.putIfAbsent(key,row)!=null)throw new IllegalStateException("设施地址重复 "+key);
                }
            }
        }
        return slots;
    }
    static SectorEntityToken find(SectorAPI sector,String key){
        var s=scan(sector,CoopWorldIdentityRegistry.currentOrNull(sector)).get(key);
        return s==null||EMPTY.equals(s.type)?null:s.site;
    }
    static List<List<String>> image(SectorAPI sector,CoopWorldIdentity.Index index) {
        var rows=new ArrayList<List<String>>();
        scan(sector,index).forEach((k,s)->rows.add(List.of(k,s.type,s.owner,
                EMPTY.equals(s.type)?"":CoopObjectiveCondition.capture(s.site,sector.getClock()).encode())));
        return rows;
    }
    private static boolean replaceable(String type){return TEMP.contains(type)||EMPTY.equals(type);}
    static int apply(SectorAPI sector,CoopWorldIdentity.Index index,List<?> rows) {
        return apply(sector,index,rows,null);
    }
    static int apply(SectorAPI sector,CoopWorldIdentity.Index index,List<?> rows,CoopWorldChangeWatcher observer) {
        return apply(sector,index,rows,observer,false);
    }
    // Initial host bootstrap only. A generated faction buoy can hide the exact native stable point.
    // No inference from position, no takeover of preset objectives or later gameplay changes.
    private static boolean initialVacancy(Slot prev,Row row) {
        if(!EMPTY.equals(row.type) || !"neutral".equals(row.owner) || !TEMP.contains(prev.type)
                || !prev.site.hasTag(Tags.MAKESHIFT) || prev.anchor==null || prev.anchor==prev.site
                || !prev.anchor.hasTag(Tags.STABLE_LOCATION) || prev.anchor.getFaction()==null
                || !"neutral".equals(prev.anchor.getFaction().getId()) || prev.anchor.getMarket()!=null
                || prev.anchor.getContainingLocation()!=null && prev.anchor.getContainingLocation()!=prev.location
                || prev.site.hasTag(Tags.MISSION_LOCATION) || prev.anchor.hasTag(Tags.MISSION_LOCATION)
                || prev.site.hasTag(Tags.MISSION_ITEM) || prev.anchor.hasTag(Tags.MISSION_ITEM))return false;
        var original=prev.anchor.getMemoryWithoutUpdate();
        return original!=null && original.get(CoopWorldEntitySpawn.COOP_ENTITY_TAG)==null
                && CoopObjectiveCondition.flags(prev.anchor,original)==0;
    }
    // A native pirate or Path installation can appear *after* the last periodic image.
    // A save probe never tears down a facility, changes owners or creates an anchor.
    private static boolean nativeAnchor(SectorEntityToken site) {
        return site!=null && site.getId()!=null && EMPTY.equals(site.getCustomEntityType())
                && site.hasTag(Tags.STABLE_LOCATION) && site.getFaction()!=null
                && "neutral".equals(site.getFaction().getId()) && site.getMarket()==null
                && !site.hasTag(Tags.MISSION_LOCATION) && !site.hasTag(Tags.MISSION_ITEM)
                && site.getMemoryWithoutUpdate()!=null
                && site.getMemoryWithoutUpdate().get(CoopWorldEntitySpawn.COOP_ENTITY_TAG)==null
                && CoopObjectiveCondition.flags(site,site.getMemoryWithoutUpdate())==0;
    }
    private static boolean eligible(String type,String owner) {
        return TEMP.contains(type) && ("pirates".equals(owner) || "luddic_path".equals(owner));
    }
    static List<List<String>> commissions(SectorAPI sector,CoopWorldIdentity.Index index) {
        var rows=new ArrayList<List<String>>();
        scan(sector,index).forEach((key,s)->{
            if(!eligible(s.type,s.owner) || !s.site.hasTag(Tags.MAKESHIFT) || !nativeAnchor(s.anchor)
                    || s.site.getMarket()!=null || s.site.hasTag(Tags.MISSION_ITEM)
                    || s.site.hasTag(Tags.MISSION_LOCATION) || !s.site.isAlive()
                    || s.anchor.getContainingLocation()!=null && s.anchor.getContainingLocation()!=s.location)return;
            var state=CoopObjectiveCondition.capture(s.site,sector.getClock());
            if(state.mask()==0)rows.add(List.of(key,s.type,s.owner,state.encode()));
        });
        return List.copyOf(rows);
    }
    static int applyCommissions(SectorAPI sector,CoopWorldIdentity.Index index,List<?> rows,CoopWorldChangeWatcher observer) {
        return apply(sector,index,rows,observer,false,true);
    }
    static int apply(SectorAPI sector,CoopWorldIdentity.Index index,List<?> rows,CoopWorldChangeWatcher observer,boolean firstImage) {
        return apply(sector,index,rows,observer,firstImage,false);
    }
    private static int apply(SectorAPI sector,CoopWorldIdentity.Index index,List<?> rows,CoopWorldChangeWatcher observer,boolean firstImage,boolean cut) {
        if(rows.isEmpty() || index==null)return 0;
        var local=scan(sector,index);
        var incoming=new TreeMap<String,Row>();
        for(Object obj:rows) {
            if(!(obj instanceof List<?> r)||r.size()!=4||!(r.get(0) instanceof String key)||!address(key)
                    ||!(r.get(1) instanceof String type)||!replaceable(type)&&!FIXED.contains(type)
                    ||!(r.get(2) instanceof String owner)||owner.isBlank()||sector.getFaction(owner)==null
                    ||!(r.get(3) instanceof String condition)||EMPTY.equals(type)!=condition.isEmpty()
                    ||incoming.putIfAbsent(key,new Row(type,owner,condition))!=null)
                throw new IllegalArgumentException("Invalid facility snapshot");
            if(cut && (!eligible(type,owner)||CoopObjectiveCondition.decode(condition).mask()!=0))
                throw new IllegalArgumentException("Unexpected facility commission");
            if(!condition.isEmpty())CoopObjectiveCondition.decode(condition);
        }
        int changed=0;
        int reported=0;
        for(var e:incoming.entrySet()){
            var prev=local.get(e.getKey());var row=e.getValue();
            if (firstImage && reported<16 && (prev==null || !prev.type.equals(row.type) || !prev.owner.equals(row.owner))) {
                reported++;
                coop.util.CoopLog.info(CoopSiteBaseline.class,"Coop initial site delta key="+e.getKey()
                        +" local="+(prev==null ? "missing" : prev.type+"/"+prev.owner+"/"+prev.site.getId())
                        +" host="+row.type+"/"+row.owner);
            }
            if(prev==null)continue; // no local anchor: leave it unresolved, save digest will disagree
            if(cut && (prev.anchor!=prev.site || !nativeAnchor(prev.site)))continue;
            var target=prev.site;
            boolean swap=!prev.type.equals(row.type);
            if(swap || !prev.owner.equals(row.owner)){
                if(prev.owner.equals(sector.getPlayerFaction().getId())||row.owner.equals(sector.getPlayerFaction().getId()))continue;
                if(swap){
                    // On D06 Galatia the host built a faction buoy over a real empty anchor.
                    // A later patch must not erase an existing faction installation.
                    boolean commission=EMPTY.equals(prev.type) && "neutral".equals(prev.owner)
                            && prev.anchor==prev.site && TEMP.contains(row.type);
                    if(prev.anchor==null || !replaceable(prev.type)||!replaceable(row.type)
                            ||(!GENERATED.contains(prev.owner) && !(firstImage && initialVacancy(prev,row)))
                            ||(!commission && !GENERATED.contains(row.owner))||prev.site.getMarket()!=null
                            ||CoopObjectiveCondition.flags(prev.site,prev.site.getMemoryWithoutUpdate())!=0)continue;
                    target=replace(prev,row);
                    if(cut)coop.util.CoopLog.info(CoopSiteBaseline.class,
                            "Coop cut commissioned key="+e.getKey()+" location="+prev.location.getId()
                            +" original="+prev.site.getId()+" installed="+target.getId()+"/"+row.type+"/"+row.owner);
                    if(!GENERATED.contains(prev.owner))coop.util.CoopLog.info(CoopSiteBaseline.class,
                            "Coop native site restored key="+e.getKey()+" location="+prev.location.getId()
                            +" prior="+prev.site.getId()+"/"+prev.type+"/"+prev.owner+" original="+target.getId()
                            +"/"+row.type+"/"+row.owner);
                    if(observer!=null)observer.replacedByBaseline(prev.site,target);
                } else if(!EMPTY.equals(row.type))target.setFaction(row.owner);
                changed++;
            }
            if(!EMPTY.equals(row.type)){
                var condition=CoopObjectiveCondition.decode(row.condition);
                if(condition.mask()!=CoopObjectiveCondition.flags(target,target.getMemoryWithoutUpdate())) {
                    condition.apply(target,sector.getClock());changed++;
                }
            }
        }
        return changed;
    }
    private static SectorEntityToken replace(Slot prior, Row row) {
        var loc=prior.location;
        if(!prior.site.isAlive() || prior.site.getContainingLocation()!=loc)throw new IllegalStateException("Facility no longer present");
        // Keep the actual removed stable token, including the native id, script memory and orbit.
        SectorEntityToken next=null; boolean created=false;
        try {
            if(EMPTY.equals(row.type)){
                next=prior.anchor;
                if(next==null || next.isExpired() || loc.getEntityById(next.getId())!=null)
                    throw new IllegalStateException("Unavailable stable point");
                loc.addEntity(next);created=true;
            }else{
                next=Objects.requireNonNull(loc.addCustomEntity(null,null,row.type,row.owner));created=true;
                if(prior.site.getOrbit()!=null)next.setOrbit(prior.site.getOrbit().makeCopy());
                next.setLocation(prior.site.getLocation().x,prior.site.getLocation().y);
                next.getMemoryWithoutUpdate().set(ORIGINAL,prior.anchor);
            }
            if(next.getContainingLocation()!=loc || !row.type.equals(next.getCustomEntityType())
                    || !row.owner.equals(next.getFaction().getId()))throw new IllegalStateException("Facility readback failed");
            loc.removeEntity(prior.site);
            return next;
        } catch(RuntimeException | LinkageError failure) {
            if(created && next!=null && next.getContainingLocation()==loc && next!=prior.site
                    && loc.getEntityById(prior.site.getId())==prior.site && loc.getEntityById(next.getId())==next)
                loc.removeEntity(next);
            throw failure;
        }
    }
}
