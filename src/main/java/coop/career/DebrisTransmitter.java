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

    static String dispatch(Map<String,String> rows,String id,Map<String,Object> request,String owner,
                           boolean active,Runnable nativeEvent){
        String prior=rows.get(id);
        if(prior!=null){check(!RUNNING.equals(prior));return prior;}
        check(rows.size()<256 && id.equals(key(request)));
        var record=json(Map.of("place",request.get("place"),"field",request.get("field"),
                "seal",request.get("seal"),"owner",owner,"result",active?"SIGNAL":"INERT"));
        rows.put(id,RUNNING);
        if(active)nativeEvent.run();
        rows.put(id,record);
        return record;
    }

    static String resolve(SectorAPI sector,String owner,CampaignFleetAPI actor,Map<String,Object> body) {
        var rows=CareerBoard.table(sector.getPersistentData(),TABLE);
        var id=key(body);
        var prev=rows.get(id);
        if(prev!=null && !RUNNING.equals(prev)) {apply(sector,prev);return prev;}
        var location=CoopWorldIdentityRegistry.resolveLocation(sector,(String)body.get("place"));
        check(actor!=null && actor.isAlive() && !actor.isDespawning() && actor.getBattle()==null
                && !actor.isInHyperspaceTransition() && location!=null && actor.getContainingLocation()==location);
        var field=DebrisFirstVisit.resolve(location,(String)body.get("field"));
        check(!field.isScavenged() && field.getParams().density>0 && SharedDebrisSalvage.contains(actor,field));
        var input=request(field); check(key(input).equals(id));
        var site=field.getEntity();var data=trap(field);
        var seed=site.getMemoryWithoutUpdate().getLong(MemFlags.SALVAGE_SEED);
        var record=dispatch(rows,id,input,owner,triggered(seed,data.prob),()->activate(actor,site,owner,data,seed));
        apply(sector,record);
        return record;
    }

    private static void activate(CampaignFleetAPI actor,SectorEntityToken site,String owner,TransmitterTrapSpecialData t,long seed) {
        var location=site.getContainingLocation();
        var reinforcements=FleetFactoryV3.createFleet(t.params);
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
        var row=CoopJson.parseObject(record);String id=key(row);
        check(Set.of("SIGNAL","INERT").contains(row.get("result")));
        var table=CareerBoard.table(sector.getPersistentData(),TABLE);
        var prior=table.get(id);check(prior==null||prior.equals(record));
        var location=CoopWorldIdentityRegistry.resolveLocation(sector,(String)row.get("place"));
        var field=DebrisFirstVisit.resolve(location,(String)row.get("field"));
        var mem=field.getEntity().getMemoryWithoutUpdate();
        if(!id.equals(mem.get(FLAG))){
            check(key(request(field)).equals(id));
            mem.set(FLAG,id);
        }
        if(mem.contains(MemFlags.SALVAGE_SPECIAL_DATA)) {
            check(id.equals(key(request(field))));
            mem.unset(MemFlags.SALVAGE_SPECIAL_DATA);
        }
        check(!mem.contains(MemFlags.SALVAGE_SPECIAL_DATA));
        table.put(id,record);
    }

    public static String stamp(SectorAPI sector) {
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
                        || f.getEntity()!=token || !token.isAlive() || f.isScavenged() || trap(f)==null)continue;
                if(index==null)index=CoopWorldIdentity.capture(sector);
                String id=key(request(f,index));
                check(!rows.containsKey(id) && nativeRows.putIfAbsent(id,"ARMED")==null);
            }
        }
        for(var entry:rows.entrySet()){
            check(!RUNNING.equals(entry.getValue()) && entry.getKey().equals(key(CoopJson.parseObject(entry.getValue()))));
            nativeRows.put(entry.getKey(),entry.getValue());
        }
        return coop.handshake.CoopChecksum.sha256Text(json(nativeRows));
    }
}
