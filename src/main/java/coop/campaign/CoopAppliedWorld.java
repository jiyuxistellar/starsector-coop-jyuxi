package coop.campaign;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import coop.handshake.CoopChecksum;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import coop.colony.CoopColonyProvenance;
import java.util.*;
import coop.seed.CoopWorldIdentity.Index;
import java.util.function.Supplier;
import static coop.compat.CoopNexCommandLedger.json;

/** Sample the native projections independently at each endpoint. No personal reputation or local UI state. */
public final class CoopAppliedWorld {
    private CoopAppliedWorld() {}
    static String capture(SectorAPI sector,Supplier<String> applied) {
        return capture(sector,applied,true,null);
    }
    static String capture(SectorAPI sector,Supplier<String> applied,Index index) {
        return capture(sector,applied,true,index);
    }
    private static String capture(SectorAPI sector,Supplier<String> applied,boolean expanded,Index index){
        return capture(sector,applied,expanded,index,null);
    }
    static String capture(SectorAPI sector,Supplier<String> applied,boolean expanded,Index index,String request){
        if (sector==null || sector.getPlayerFaction()==null || sector.getEconomy()==null)
            throw new IllegalStateException("世界事件尚未就绪");
        var player=Objects.requireNonNull(sector.getPlayerFaction().getId());
        var factions=new TreeMap<String,FactionAPI>();
        for (var f:sector.getAllFactions()) {
            if (f==null || f.getId()==null || f.getId().isEmpty() || factions.putIfAbsent(f.getId(),f)!=null)
                throw new IllegalStateException("无法唯一识别势力");
        }
        factions.remove(player);
        var ties=new ArrayList<Object>();
        for (var a:factions.entrySet()) {
            for (var b:factions.tailMap(a.getKey(),false).keySet()) {
                float standing=a.getValue().getRelationship(b);
                if (!CoopFactionRelations.validStanding(standing)) throw new IllegalStateException("外交状态不可读");
                ties.add(List.of(a.getKey(),b,Float.toHexString(standing==0f?0f:standing)));
            }
        }
        var ownership=new TreeMap<String,String>();
        for (var market:sector.getEconomy().getMarketsCopy()) {
            if (market.isHidden()) continue;
            String id=index==null?market.getId():index.marketKey(market),owner=market.getFactionId();
            if (id==null || id.isEmpty() || owner==null || owner.isEmpty() || ownership.putIfAbsent(id,owner)!=null)
                throw new IllegalStateException("市场归属不可读");
        }
        String cursor=ties.isEmpty()?"empty/0":applied.get();
        var result=new TreeMap<String,String>();
        result.put("relations",CoopChecksum.sha256Text(json(ties)));
        result.put("cursor",cursor);
        result.put("owners",CoopChecksum.sha256Text(json(ownership)));
        boolean trace=expanded && request!=null && !request.isBlank() && Boolean.getBoolean("coop.cutAudit");
        if(trace) {
            audit(request,"relations",ties);
            audit(request,"owners",ownership.entrySet().stream().map(e->List.of(e.getKey(),e.getValue())).toList());
        }
        if(expanded)result.put("transmitters33",coop.career.DebrisTransmitter.stamp(sector,trace?request:null));
        if(expanded)result.put("colonies33",colonyDigest(sector,index,trace?request:null));
        if(expanded)result.put("events",events(sector,index,index==null?null:result,trace?request:null,request));
        return json(result);
    }

    /** Only applied native state counts. The market transition id survives a full resync,
     * so a missed A to B to A cannot masquerade as no change. */
    static String events(SectorAPI sector){ return events(sector,null); }
    static String events(SectorAPI sector, Index index){return events(sector,index,null,null,null);}
    // Optional local evidence, taken inside the hash traversal. Never sent or accepted as authority.
    private static void audit(String request,String domain,List<?> rows) {
        for(int i=0;i<rows.size();i+=16)
            coop.util.CoopLog.info(CoopAppliedWorld.class,"Coop cut ROWS request="+request+" field="+domain+
                    " offset="+i+" total="+rows.size()+" rows="+json(rows.subList(i,Math.min(i+16,rows.size()))));
    }
    private static String events(SectorAPI sector, Index index,Map<String,String> details,String request,String cut){
        var sitesByKey=request==null?null:new TreeMap<String,Object>();
        var markets=new TreeMap<String,Object>();
        for(var m:sector.getEconomy().getMarketsCopy()){
            if(m.isHidden())continue;
            String owner=Objects.toString(CoopColonyProvenance.owner(m),"");
            var state=List.of(m.getFactionId(),m.isPlayerOwned()?1:0,owner,CoopMarketGovernment.change(sector,m.getId()));
            if(markets.put(index==null?m.getId():index.marketKey(m),state)!=null)throw new IllegalStateException("市场标识重复");
        }
        var nativeSurveys=new TreeMap<String,String>();
        var emptyAbyssal=new TreeSet<String>();
        var ruins=new TreeMap<String,String>();
        var gates=new TreeMap<String,Integer>();
        var objectives=new TreeMap<String,Object>();
        var locations=sector.getAllLocations();
        if(locations!=null)for(var location:locations){
            if(location==null)continue;
            CoopCampaignReplicator.collectSurveyState(location,nativeSurveys,ruins,index);
            String witness=CoopAbyssalSurvey.witness(location,index,nativeSurveys,ruins,emptyAbyssal);
            if (cut!=null && !cut.isBlank() && index!=null
                    && location instanceof com.fs.starfarer.api.campaign.StarSystemAPI system
                    && system.hasTag(Tags.TEMPORARY_LOCATION) && system.getPlanets()!=null)
                for (var body:system.getPlanets()) {
                    if(body==null || body.isStar() || body.getId()==null || body.getMarket()==null)continue;
                    var key=index.entityKey(body);
                    coop.util.CoopLog.info(CoopAppliedWorld.class,"Coop cut TEMP_BODY request="+cut
                            +" body="+body.getId()+" key="+key+" survey="+nativeSurveys.get(key)
                            +" zero="+emptyAbyssal.contains(key)+" visited="+system.getLastPlayerVisitTimestamp()
                            +" witness="+witness);
                }
            var rings=location.getEntitiesWithTag(Tags.GATE);
            if(rings!=null)for(var gate:rings){
                if(gate==null||gate.getId()==null)continue;
                if(gates.put(index==null?gate.getId():index.entityKey(gate),GateEntityPlugin.isScanned(gate)?1:0)!=null)
                    throw new IllegalStateException("星门标识重复");
            }
            var sites=location.getEntitiesWithTag(Tags.OBJECTIVE);
            if(sites!=null)for(var site:sites){
                if(site==null||site.getId()==null||site.getFaction()==null)continue;
                String id=CoopSiteBaseline.key(location,site,index);
                if(index!=null && id.equals(site.getId())) id=index.entityKey(site);
                int flags=CoopObjectiveCondition.flags(site,site.getMemoryWithoutUpdate());
                // A stable address identifies the slot, never the equipment installed there.
                // Preserve the local (non-network) cold-read stamp format used by old saves.
                var state=index!=null && CoopSiteBaseline.address(id)
                        ?List.of(site.getCustomEntityType(),site.getFaction().getId(),flags)
                        :List.of(site.getFaction().getId(),flags);
                if(sitesByKey!=null)sitesByKey.put(id,List.of(id,state,Objects.toString(location.getId(),""),site.getId()));
                if(objectives.put(id,state)!=null)
                    throw new IllegalStateException("设施标识重复");
            }
            if(index!=null){
                var empty=location.getEntitiesWithTag(Tags.STABLE_LOCATION);
                if(empty!=null)for(var point:empty){
                    if(point==null || !"stable_location".equals(point.getCustomEntityType()))continue;
                    String key=CoopSiteBaseline.key(location,point,index);
                    if(key==null || point.getFaction()==null || objectives.put(key,List.of("stable_location",point.getFaction().getId(),0))!=null)
                        throw new IllegalStateException("稳定点标识缺失或重复");
                    if(sitesByKey!=null)sitesByKey.put(key,List.of(key,objectives.get(key),Objects.toString(location.getId(),""),point.getId()));
                }
            }
        }
        var surveys=CoopAbyssalSurvey.progress(nativeSurveys,emptyAbyssal);
        if (request!=null) audit(request,"events.nativeSurveys",nativeSurveys.entrySet().stream()
                .map(e -> List.of(e.getKey(),e.getValue())).toList());
        if (!emptyAbyssal.isEmpty() && cut!=null && !cut.isBlank())
            coop.util.CoopLog.info(CoopAppliedWorld.class,"Coop cut ABYSSAL request="+cut
                    +" native="+CoopChecksum.sha256Text(json(nativeSurveys))+" zero="+json(List.copyOf(emptyAbyssal))
                    +" progress="+CoopChecksum.sha256Text(json(surveys)));
        if(sitesByKey!=null)audit(request,"events.sites",new ArrayList<>(sitesByKey.values()));
        var memory=sector.getMemoryWithoutUpdate();
        boolean active=memory!=null&&memory.getBoolean(GateEntityPlugin.GATES_ACTIVE);
        boolean scan=memory!=null&&memory.getBoolean(GateEntityPlugin.CAN_SCAN_GATES);
        if(details!=null){
            details.put("events.market",CoopChecksum.sha256Text(json(markets)));
            details.put("events.sites",CoopChecksum.sha256Text(json(objectives)));
            details.put("events.surveys",CoopChecksum.sha256Text(json(surveys)));
            details.put("events.ruins",CoopChecksum.sha256Text(json(ruins)));
            details.put("events.gates",CoopChecksum.sha256Text(json(List.of(gates,active?1:0,scan?1:0))));
        }
        return CoopChecksum.sha256Text(json(List.of(markets,objectives,surveys,ruins,gates,active?1:0,scan?1:0)));
    }
    // Independent native state, not the last acknowledged management packet.
    // Queue order matters. Industry plugin iteration order and live timer ticks do not.
    static String colonyDigest(SectorAPI sector,Index index,String request) {
        var rows=new TreeMap<String,Object>();
        for(var m:sector.getEconomy().getMarketsCopy()) {
            if(!m.isPlayerOwned() || !m.isInEconomy() || m.isPlanetConditionMarketOnly())continue;
            var key=index==null?m.getId():index.marketKey(m);
            if(key==null||key.isBlank()||m.getIndustries()==null)throw new IllegalStateException("殖民地设施不可读");
            var s=coop.colony.CoopColonyManagement.capture("cut","local",m);
            var industry=new TreeMap<String,Object>();
            for(var i:s.industries()) {
                if(industry.put(i.industryId(),List.of(i.aiCoreId(),i.improved()?1:0,i.buildState().name(),
                        i.upgradeId(),i.specialItemId(),i.specialItemData()))!=null)
                    throw new IllegalStateException("重复的殖民地设施编号");
            }
            var q=s.queue().stream().map(i->List.of(i.industryId(),i.cost())).toList();
            if(rows.put(key,List.of(m.getSize(),industry,q,s.freePort()?1:0,s.immigrationClosed()?1:0,
                    s.immigrationIncentives()?1:0,s.useStockpilesForShortages()?1:0))!=null)
                throw new IllegalStateException("重复的殖民地标识");
        }
        if(request!=null)audit(request,"colonies33",rows.entrySet().stream().map(e->List.of(e.getKey(),e.getValue())).toList());
        return CoopChecksum.sha256Text(json(rows));
    }

    public static boolean matchesLoaded(SectorAPI sector,String recorded) {
        return matchesLoaded(sector,recorded,null);
    }
    public static boolean matchesLoaded(SectorAPI sector,String recorded,coop.presence.Flight.Cold cold) {
        var cursor=(String)coop.net.CoopJson.parseObject(recorded).get("cursor");
        // The live transport term is never restored. Recompute both native images from the actual loaded sector.
        var keys=coop.net.CoopJson.parseObject(recorded);
        final String actual;
        try { actual=capture(sector,()->cursor,keys.containsKey("events"),null); }
        catch(coop.career.DebrisTransmitter.MissingReceipt lost) {
            coop.util.CoopLog.warn(CoopAppliedWorld.class,"Refusing loaded world without the signal receipt",lost);
            if(cold!=null)cold.skipped("MISSING_RECEIPT");
            return false;
        }
        if (keys.containsKey("events") && !keys.containsKey("colonies33")) {
            // Prior saved generations predate the colony fingerprint.
            var legacy=new TreeMap<>(coop.net.CoopJson.parseObject(actual));
            legacy.remove("colonies33");
            legacy.remove("transmitters33");
            String compatible=json(legacy);
            boolean same=recorded.equals(compatible);
            if(cold!=null)cold.compared(recorded,compatible,same,"LEGACY_PROJECTION");
            return same;
        }
        boolean same=recorded.equals(actual);
        if(cold!=null)cold.compared(recorded,actual,same,"LOADED_WORLD");
        return same;
    }
}
