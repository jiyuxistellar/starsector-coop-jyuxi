package coop.career;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.fleets.FleetFactoryV3;
import com.fs.starfarer.api.impl.campaign.ids.*;
import com.fs.starfarer.api.impl.campaign.procgen.themes.RemnantSeededFleetManager;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.TransmitterTrapSpecial.TransmitterTrapSpecialData;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopMirrorTags;
import coop.seed.CoopWorldIdentityRegistry;
import coop.seed.CoopWorldIdentity;
import coop.net.CoopJson;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/** RC8 generated remnant transmitter only. Triggering is separate from promising
 * any cargo. Both the site and all combat actors are chosen by the authority. */
public final class DebrisTransmitter {
    private DebrisTransmitter(){}
    static final String ASK="DEBRIS_TRANSMITTER", DONE="DEBRIS_TRANSMITTER_DONE";
    static final String TABLE="debrisTransmitters";
    public static final class MissingReceipt extends IllegalStateException {
        private MissingReceipt(){super("B16 consumed transmitter lacks its original receipt");}
    }
    // Diagnostic edge history is process-local. Do not install a world index,
    // create a missing seed, or touch the receipt table on this path.
    private static java.lang.ref.WeakReference<SectorAPI> observed=new java.lang.ref.WeakReference<>(null);
    private record Sample(String state,String seed,String trap) {}
    private static final Map<String,Sample> last=new LinkedHashMap<>();
    private static long serial;
    private static final long began=System.nanoTime();

    public static synchronized void observe(SectorAPI sector,String phase) {
        if(!Boolean.getBoolean("coop.cutAudit") || sector==null)return;
        try {
            if(observed.get()!=sector){
                observed=new java.lang.ref.WeakReference<>(sector);
                last.clear();
            }
            var locations=sector.getAllLocations();
            if(locations==null)return;
            var present=new LinkedHashSet<String>();
            boolean complete=true;
            for(var loc:locations){
                if(loc==null){complete=false;continue;}
                var terrain=loc.getTerrainCopy();
                if(terrain==null){complete=false;continue;}
                for(var site:terrain){
                    if(site==null){complete=false;continue;}
                    if(!(site.getPlugin() instanceof DebrisFieldTerrainPlugin field))continue;
                    String name=site.getId();
                    if(name==null || name.isBlank()){complete=false;continue;}
                    String key=loc.getId()+"/"+name;
                    present.add(key);
                    var m=site.getMemoryWithoutUpdate();
                    if(m==null)continue;
                    Object special=m.get(MemFlags.SALVAGE_SPECIAL_DATA);
                    String state=!site.isAlive()?"EXPIRED":field.isScavenged()?"SCAVENGED":
                            m.contains(FLAG)?"MARKED":special==null?"ABSENT":
                            trap(field)!=null?"ARMED":"OTHER";
                    String seed=m.contains(MemFlags.SALVAGE_SEED)?Long.toString(m.getLong(MemFlags.SALVAGE_SEED)):"";
                    String detail="-";
                    if(special instanceof TransmitterTrapSpecialData t && t.params!=null)
                        detail=coop.util.CoopCutTrace.tag(t.prob+"/"+t.nearbyFleetFaction+"/"+t.minRange+"/"+t.maxRange
                                +"/"+t.params.factionId+"/"+t.params.fleetType+"/"+t.params.combatPts);
                    edge(key,name,new Sample(state,seed,detail),phase);
                }
            }
            if(complete)for(String key:new ArrayList<>(last.keySet()))if(!present.contains(key))
                edge(key,key.substring(key.lastIndexOf('/')+1),new Sample("MISSING","","-"),phase);
            if(phase.equals("BEFORE_PROCGEN") || phase.equals("AFTER_PROCGEN") || phase.equals("ECONOMY"))
                coop.util.CoopLog.info(DebrisTransmitter.class,"Coop transmitter scan phase="+phase
                        +" sites="+present.size()+" complete="+complete);
        } catch(RuntimeException | LinkageError ex) {
            coop.util.CoopCutTrace.change("TRANSMITTER_READ",phase,()->"unreadable="+ex.getClass().getSimpleName());
        }
    }
    private static void edge(String key,String name,Sample sample,String phase) {
        Sample previous=last.get(key);
        if(sample.equals(previous))return;
        String before=previous==null?"UNKNOWN":previous.state();
        if(last.size()>=8192 && !last.containsKey(key))last.remove(last.keySet().iterator().next());
        last.put(key,sample);
        coop.util.CoopLog.info(DebrisTransmitter.class,"Coop transmitter edge #"+(++serial)
                +" us="+((System.nanoTime()-began)/1000)+" site="+name.replaceAll("[^a-zA-Z0-9_.-]","_")
                +" "+before+"->"+sample.state()+" phase="+phase+" seed="+coop.util.CoopCutTrace.tag(sample.seed())
                +" params="+sample.trap()
                +" location="+coop.util.CoopCutTrace.tag(key));
    }

    private static final String RUNNING="DISPATCHING";
    private static final String FLAG="$coopTransmitter033";
    private static void check(boolean ok){if(!ok)throw new IllegalStateException("B16 transmitter evidence mismatch");}

    static DebrisFieldTerrainPlugin target(InteractionDialogAPI d) {
        var t=d==null?null:d.getInteractionTarget();
        if(t==null || !Entities.DEBRIS_FIELD_SHARED.equals(t.getCustomEntityType()))return null;
        var m=t.getMemoryWithoutUpdate();
        if(m==null || !(m.get(MemFlags.SALVAGE_DEBRIS_FIELD) instanceof DebrisFieldTerrainPlugin f)
                || f.getEntity()==null || f.getEntity().getMemoryWithoutUpdate()!=m)return null;
        return trap(f)==null?null:f;
    }

    private static TransmitterTrapSpecialData trap(DebrisFieldTerrainPlugin f){
        if (f==null || f.getEntity()==null || f.getEntity().getMemoryWithoutUpdate()==null) return null;
        var raw=f.getEntity().getMemoryWithoutUpdate().get(MemFlags.SALVAGE_SPECIAL_DATA);
        if(!(raw instanceof TransmitterTrapSpecialData t) || t.getClass()!=TransmitterTrapSpecialData.class
                || t.fleetId!=null || !Factions.REMNANTS.equals(t.nearbyFleetFaction)
                || !Boolean.TRUE.equals(t.useAllFleetsInRange) || Boolean.TRUE.equals(t.useClosestFleetInRange)
                || !Float.isFinite(t.prob) || t.prob<0 || t.prob>1 || !(t.minRange>=0 && t.maxRange>=t.minRange && t.maxRange<=10000)
                || t.params==null || !Factions.REMNANTS.equals(t.params.factionId))return null;
        return t;
    }
    static Map<String,Object> request(DebrisFieldTerrainPlugin f){
        return request(f,CoopWorldIdentityRegistry.currentOrNull(com.fs.starfarer.api.Global.getSector()));
    }

    private static Map<String,Object> request(DebrisFieldTerrainPlugin f,CoopWorldIdentity.Index index){
        var t=Objects.requireNonNull(trap(f));var site=f.getEntity();
        long seed=site.getMemoryWithoutUpdate().getLong(MemFlags.SALVAGE_SEED);
        check(seed!=0);
        return Map.of("place",index==null ? CoopWorldIdentityRegistry.locationKey(site.getContainingLocation()) : index.locationKey(site.getContainingLocation()),
                "field",index==null ? CoopWorldIdentityRegistry.entityKey(site) : index.entityKey(site),
                "seal",coop.handshake.CoopChecksum.sha256Text(json(List.of(Long.toString(seed),t.nearbyFleetFaction,
                        Float.toHexString(t.prob),Float.toHexString(t.minRange),Float.toHexString(t.maxRange),
                        Objects.toString(t.params.fleetType,""),Float.toHexString(t.params.combatPts)))));
    }
    static String key(Map<String,Object> q){
        return coop.handshake.CoopChecksum.sha256Text(json(List.of(q.get("place"),q.get("field"),q.get("seal"))));
    }
    static boolean triggered(long seed,float chance){
        check(seed!=0 && chance>=0 && chance<=1);
        return Misc.getRandom(seed,50).nextFloat()<=chance;
    }

    private static Map<String,Object> terminal(String raw) {
        check(raw!=null && !RUNNING.equals(raw));
        var row=CoopJson.parseObject(raw);
        check(row.get("owner") instanceof String owner && !owner.isBlank()
                && row.get("field") instanceof String field && !field.isBlank()
                && row.get("place") instanceof String place && !place.isBlank()
                && row.get("seal") instanceof String seal && !seal.isBlank()
                && ("SIGNAL".equals(row.get("result")) || "INERT".equals(row.get("result"))));
        return row;
    }
    static String dispatch(Map<String,String> rows,String id,Map<String,Object> request,String owner,
                           boolean active,Runnable nativeEvent){
        return dispatchPrepared(rows,id,request,owner,active,()->Objects.requireNonNull(nativeEvent));
    }
    // A null result cannot establish that the native factory had no side effects.
    static String dispatchPrepared(Map<String,String> rows,String id,Map<String,Object> request,String owner,
                                   boolean active,java.util.function.Supplier<Runnable> prepare) {
        String prior=rows.get(id);
        check(id.equals(key(request)) && owner!=null && !owner.isBlank());
        if(prior!=null){check(id.equals(key(terminal(prior))));return prior;}
        check(rows.size()<256 && !rows.containsKey(id));
        var record=json(Map.of("place",request.get("place"),"field",request.get("field"),
                "seal",request.get("seal"),"owner",owner,"result",active?"SIGNAL":"INERT"));
        check(id.equals(key(terminal(record))));
        rows.put(id,RUNNING);
        check(RUNNING.equals(rows.get(id)));
        if(active) {
            Runnable event=prepare.get();
            check(RUNNING.equals(rows.get(id)));
            if(event==null) {
                throw new IllegalStateException("B16 transmitter factory returned no fleet before dispatch");
            }
            event.run();
        }
        check(RUNNING.equals(rows.get(id)));
        rows.put(id,record);
        check(record.equals(rows.get(id)));
        return record;
    }

    static String resolve(SectorAPI sector,String owner,CampaignFleetAPI actor,Map<String,Object> body) {
        var rows=CareerBoard.table(sector.getPersistentData(),TABLE);
        var id=key(body);
        coop.util.CoopCutTrace.change("TRAP_HOST_INTENT",id,()->"owner="+coop.util.CoopCutTrace.tag(owner)+" replay="+rows.containsKey(id));
        var prev=rows.get(id);
        if(prev!=null) {check(id.equals(key(terminal(prev))));apply(sector,prev);return prev;}
        var location=CoopWorldIdentityRegistry.resolveLocation(sector,(String)body.get("place"));
        check(actor!=null && actor.isAlive() && !actor.isDespawning() && actor.getBattle()==null
                && !actor.isInHyperspaceTransition() && location!=null && actor.getContainingLocation()==location);
        var field=DebrisFirstVisit.resolve(location,(String)body.get("field"));
        check(!field.isScavenged() && field.getParams().density>0 && SharedDebrisSalvage.contains(actor,field));
        var input=request(field); check(key(input).equals(id));
        var site=field.getEntity();var data=trap(field);
        var seed=site.getMemoryWithoutUpdate().getLong(MemFlags.SALVAGE_SEED);
        observe(sector,"BEFORE_TRIGGER");
        var record=dispatchPrepared(rows,id,input,owner,triggered(seed,data.prob),()->{
            var siteLocation=site.getContainingLocation();
            var fleet=FleetFactoryV3.createFleet(data.params);
            if(fleet==null)return null;
            return ()->activate(actor,site,owner,data,seed,siteLocation,fleet);
        });
        apply(sector,record);
        return record;
    }

    private static void activate(CampaignFleetAPI actor,SectorEntityToken site,String owner,
                                 TransmitterTrapSpecialData t,long seed,LocationAPI location,CampaignFleetAPI reinforcements) {
        check(reinforcements!=null && !reinforcements.isEmpty() && Factions.REMNANTS.equals(reinforcements.getFaction().getId()));
        var rng=Misc.getRandom(seed,50);rng.nextFloat();
        RemnantSeededFleetManager.initRemnantFleetProperties(rng,reinforcements,false);
        var nearby=List.copyOf(location.getFleets());
        float radius=t.minRange+(t.maxRange-t.minRange)*rng.nextFloat();
        var position=Misc.getPointAtRadius(site.getLocation(),radius);
        location.addEntity(reinforcements);
        reinforcements.setLocation(position.x,position.y);
        for(var fleet:nearby) {
            if(fleet==actor||!fleet.isAlive()||fleet.isPlayerFleet()||fleet.isStationMode()||fleet.isDespawning()
                    ||fleet.getBattle()!=null || !Factions.REMNANTS.equals(fleet.getFaction().getId())
                    ||fleet.getMemoryWithoutUpdate().contains(CoopMirrorTags.PLAYER_MIRROR_TAG)
                    ||fleet.getMemoryWithoutUpdate().is(MemFlags.MEMORY_KEY_TRADE_FLEET,true)
                    ||Misc.getDistance(site.getLocation(),fleet.getLocation())>=t.maxRange
                    ||!CoopKallichorePatrol.canFollow(fleet,actor))continue;
            CoopDistressDecoys.startIntercept(fleet,owner,actor);
        }
        CoopDistressDecoys.startIntercept(reinforcements,owner,actor);
        Misc.giveStandardReturnToSourceAssignments(reinforcements,false);
    }
    // The sender is checked by CareerChannel. Never unset an unrelated plugin,
    // even if the native site id was reused after a reload.
    static void apply(SectorAPI sector,String record) {
        var row=terminal(record);String id=key(row);
        observe(sector,"BEFORE_RECEIPT");
        var table=CareerBoard.table(sector.getPersistentData(),TABLE);
        var prior=table.get(id);check(prior==null||prior.equals(record));
        var location=CoopWorldIdentityRegistry.resolveLocation(sector,(String)row.get("place"));
        var field=DebrisFirstVisit.resolve(location,(String)row.get("field"));
        var mem=field.getEntity().getMemoryWithoutUpdate();
        if(!id.equals(mem.get(FLAG))){
            check(!mem.contains(FLAG) && trap(field)!=null && key(request(field)).equals(id));
            mem.set(FLAG,id);
            check(id.equals(mem.get(FLAG)));
        }
        if(mem.contains(MemFlags.SALVAGE_SPECIAL_DATA)) {
            check(id.equals(key(request(field))));
            mem.unset(MemFlags.SALVAGE_SPECIAL_DATA);
        }
        check(!mem.contains(MemFlags.SALVAGE_SPECIAL_DATA));
        table.put(id,record);
        check(record.equals(table.get(id)));
        observe(sector,"APPLIED_"+row.get("result"));
    }

    public static String stamp(SectorAPI sector) {
        return stamp(sector,null);
    }

    public static String stamp(SectorAPI sector,String auditRequest) {
        observe(sector,"WORLD_STAMP");
        var rows=sector.getPersistentData()==null || !sector.getPersistentData().containsKey("coop.career."+TABLE+".v1")
                ? Map.<String,String>of() : CareerBoard.table(sector.getPersistentData(),TABLE);
        // N01: the save cut was sealed using generated system addresses. Game load
        // invalidates the live index before room verification. Reconstruct the same
        // physical namespace without publishing it or mutating the sector.
        var index=CoopWorldIdentityRegistry.currentOrNull(sector);
        var nativeRows=new TreeMap<String,String>();
        if(sector.getAllLocations()!=null)for(var loc:sector.getAllLocations()){
            if(loc==null || loc.getTerrainCopy()==null)continue;
            for(var token:loc.getTerrainCopy()){
                if(token==null || !(token.getPlugin() instanceof DebrisFieldTerrainPlugin f)
                        || f.getEntity()!=token || !token.isAlive())continue;
                var memory=token.getMemoryWithoutUpdate();
                if(memory!=null && memory.contains(FLAG)) {
                    var marker=memory.get(FLAG);
                    if(marker instanceof String && !rows.containsKey(marker))throw new MissingReceipt();
                    check(marker instanceof String && !memory.contains(MemFlags.SALVAGE_SPECIAL_DATA));
                    if(index==null)index=CoopWorldIdentity.capture(sector);
                    var completed=terminal(rows.get(marker));
                    check(index.entityKey(token).equals(completed.get("field"))
                            && index.locationKey(token.getContainingLocation()).equals(completed.get("place")));
                }
                // A spent field no longer offers a trap. Its consumed marker
                // must still be backed by the same terminal receipt above.
                if(f.isScavenged() || trap(f)==null)continue;
                if(index==null)index=CoopWorldIdentity.capture(sector);
                var body=request(f,index);
                String id=key(body);
                if (auditRequest!=null) coop.util.CoopLog.info(DebrisTransmitter.class,
                        "Coop transmitter request="+auditRequest+" site="+token.getId()
                        +" field="+body.get("field")+" phase=ARMED evidence="+id);
                check(!rows.containsKey(id) && nativeRows.putIfAbsent(id,"ARMED")==null);
            }
        }
        for(var entry:rows.entrySet()){
            check(entry.getKey().equals(key(terminal(entry.getValue()))));
            if(auditRequest!=null) coop.util.CoopLog.info(DebrisTransmitter.class,
                    "Coop transmitter request="+auditRequest+" phase="+CoopJson.parseObject(entry.getValue()).get("result")
                    +" evidence="+entry.getKey());
            nativeRows.put(entry.getKey(),entry.getValue());
        }
        return coop.handshake.CoopChecksum.sha256Text(json(nativeRows));
    }
}
