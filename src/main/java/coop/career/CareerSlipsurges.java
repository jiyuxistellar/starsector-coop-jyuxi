package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignTerrainAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.abilities.GenerateSlipsurgeAbility.SlipsurgeEffectScript;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.ids.Terrain;
import com.fs.starfarer.api.impl.campaign.velfield.SlipstreamTerrainPlugin2;
import com.fs.starfarer.api.impl.campaign.velfield.SlipstreamTerrainPlugin2.SlipstreamParams2;
import coop.fleet.CoopGuestMirrorHandle;
import org.lwjgl.util.vector.Vector2f;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.util.*;

/** Sends only the short-lived lanes linked by RC8's actual ability script. Persistent natural streams stay local. */
final class CareerSlipsurges {
    private static final String AUTH="$coop_slipsurge_id", OWNER="$coop_slipsurge_owner", COPY="$coop_slipsurge_copy";
    private static final String TRACKED="coop_native_slipsurge", REMOTE="coop_remote_slipsurge";
    private static final VarHandle SCRIPT=field(SlipsurgeEffectScript.class,"plugin",SlipstreamTerrainPlugin2.class);
    private static final VarHandle DELAY=field(SlipstreamTerrainPlugin2.class,"despawnDelay",float.class);
    private static final VarHandle DAYS=field(SlipstreamTerrainPlugin2.class,"despawnDays",float.class);
    private static final VarHandle ELAPSED=field(SlipstreamTerrainPlugin2.class,"despawnElapsed",float.class);
    private static final int MAX_SEGMENTS=2048, HEADER=40;
    private final SectorAPI sector;
    private final String local;
    private long sequence, last;
    private String lease="";
    CareerSlipsurges(SectorAPI sector,String local) { this.sector=sector;this.local=local; }

    private static VarHandle field(Class<?> type,String name,Class<?> value) {
        try { return MethodHandles.privateLookupIn(type,MethodHandles.lookup()).findVarHandle(type,name,value); }
        catch (ReflectiveOperationException ex) { return null; }
    }
    private boolean supported() {return SCRIPT!=null && DELAY!=null && DAYS!=null && ELAPSED!=null && sector.getHyperspace()!=null;}
    void advertise(Map<String,Object> message) {
        if (supported()) message.put("surgeVersion",sector.getHyperspace().getEntitiesWithTag(REMOTE).isEmpty()?1:2);
    }
    private static List<SlipstreamTerrainPlugin2> generated(CampaignFleetAPI fleet) {
        List<SlipstreamTerrainPlugin2> result=new ArrayList<>();
        if (fleet==null || fleet.getScripts()==null) return result;
        for (var script:fleet.getScripts()) if (script instanceof SlipsurgeEffectScript && SCRIPT.get(script) instanceof SlipstreamTerrainPlugin2 p
                && p.getEntity()!=null && p.getEntity().isAlive()) result.add(p);
        return result;
    }
    private void observe(String actor,CampaignFleetAPI fleet) {
        for (var p:generated(fleet)) {
            var e=p.getEntity();
            if (e.getContainingLocation()!=sector.getHyperspace() || e.hasTag(REMOTE)) continue;
            var mem=e.getMemoryWithoutUpdate();
            if (!mem.contains(AUTH)) {mem.set(AUTH,UUID.randomUUID().toString());mem.set(OWNER,actor);}
            e.addTag(TRACKED);
        }
    }
    Map<String,Object> snapshot(Map<String,Object> request) {
        if (!(request.get("surgeVersion") instanceof Number v) || v.intValue()<1 || !supported()) return Map.of();
        observe(local,sector.getPlayerFleet()); CoopGuestMirrorHandle.allCurrent().forEach(this::observe);
        List<List<String>> rows=new ArrayList<>();
        for (var e:sector.getHyperspace().getEntitiesWithTag(TRACKED)) {
            if (!(e instanceof CampaignTerrainAPI terrain) || !e.isAlive() || e.hasTag(Tags.FADING_OUT_AND_EXPIRING)
                    || !(terrain.getPlugin() instanceof SlipstreamTerrainPlugin2 p)) continue;
            String id=e.getMemoryWithoutUpdate().getString(AUTH), owner=e.getMemoryWithoutUpdate().getString(OWNER);
            if (id==null || owner==null || owner.isBlank() || rows.size()>=12) continue;
            String data=pack(p);
            if (data!=null) rows.add(List.of(id,owner,data));
        }
        return rows.isEmpty() && v.intValue()==1 ? Map.of() : Map.of("lanes",rows,"revision",++sequence);
    }
    private static String pack(SlipstreamTerrainPlugin2 p) {
        var parts=p.getSegments(); var cfg=p.getParams();
        if (parts.size()<2 || parts.size()>MAX_SEGMENTS || cfg==null) return null;
        ByteBuffer b=ByteBuffer.allocate(HEADER+parts.size()*20);
        b.putInt(cfg.burnLevel).putInt(cfg.maxBurnLevelForTextureScroll);
        b.putFloat(cfg.minSpeed).putFloat(cfg.maxSpeed).putFloat(cfg.accelerationMult).putFloat(cfg.lineLengthFractionOfSpeed);
        b.putFloat(Math.max(0,(float)DELAY.get(p))).putFloat((float)DAYS.get(p)).putFloat((float)ELAPSED.get(p)).putInt(parts.size());
        for (var s:parts) b.putFloat(s.loc.x).putFloat(s.loc.y).putFloat(s.width).putFloat(s.bMult).putFloat(s.fader.getBrightness());
        return Base64.getEncoder().encodeToString(b.array());
    }
    private record Piece(float x,float y,float width,float mult,float brightness) {}
    private record Lane(String id,String owner,SlipstreamParams2 params,float delay,float duration,float elapsed,List<Piece> parts) {}
    private static float finite(float x,float min,float max) {
        if (!Float.isFinite(x) || x<min || x>max) throw new IllegalArgumentException("invalid slipsurge field");
        return x;
    }
    private static Lane read(Object value) {
        if (!(value instanceof List<?> row) || row.size()!=3 || !(row.get(0) instanceof String id)
                || !UUID.fromString(id).toString().equals(id) || !(row.get(1) instanceof String owner)
                || owner.isBlank() || owner.length()>160 || !(row.get(2) instanceof String encoded) || encoded.length()>4*((HEADER+MAX_SEGMENTS*20+2)/3))
            throw new IllegalArgumentException("invalid slipsurge");
        ByteBuffer b=ByteBuffer.wrap(Base64.getDecoder().decode(encoded));
        if (b.remaining()<HEADER) throw new IllegalArgumentException("invalid slipsurge header");
        var cfg=new SlipstreamParams2();
        cfg.burnLevel=b.getInt();cfg.maxBurnLevelForTextureScroll=b.getInt();
        if (cfg.burnLevel<1 || cfg.burnLevel>10000 || cfg.maxBurnLevelForTextureScroll<1 || cfg.maxBurnLevelForTextureScroll>cfg.burnLevel)
            throw new IllegalArgumentException("invalid slipsurge speed");
        cfg.minSpeed=finite(b.getFloat(),0,1e7f);cfg.maxSpeed=finite(b.getFloat(),cfg.minSpeed,1e7f);
        cfg.accelerationMult=finite(b.getFloat(),0,1e5f);cfg.lineLengthFractionOfSpeed=finite(b.getFloat(),0,100f);
        cfg.baseWidth=600;cfg.widthForMaxSpeed=400;cfg.widthForMaxSpeedMinMult=0.34f;
        cfg.slowDownInWiderSections=true;cfg.forceNoWindVisualEffectOnFleets=true;cfg.particleFadeInTime=0.01f;cfg.areaPerParticle=1000f;
        cfg.enteringSlipstreamTextOverride="Entering slipsurge";cfg.enteringSlipstreamTextDurationOverride=0.1f;
        float delay=finite(b.getFloat(),0,2),dur=finite(b.getFloat(),0.001f,1),elapsed=finite(b.getFloat(),0,10);
        int count=b.getInt();
        if (count<2 || count>MAX_SEGMENTS || b.remaining()!=count*20) throw new IllegalArgumentException("invalid slipsurge segments");
        List<Piece> parts=new ArrayList<>();
        for (int i=0;i<count;i++) parts.add(new Piece(finite(b.getFloat(),-1e8f,1e8f),finite(b.getFloat(),-1e8f,1e8f),
                finite(b.getFloat(),1,2000),finite(b.getFloat(),0,1),finite(b.getFloat(),0,1)));
        return new Lane(id,owner,cfg,delay,dur,elapsed,parts);
    }
    void apply(String activeLease,Map<String,Object> msg) {
        if (!supported() || !(msg.get("revision") instanceof Number n) || !(msg.get("lanes") instanceof List<?> items) || items.size()>12) return;
        if (!activeLease.equals(lease)) {lease=activeLease;last=0;}
        if (n.longValue()<=last) return;
        Map<String,Lane> authoritative=new LinkedHashMap<>();
        for (var item:items) {var lane=read(item);if(authoritative.put(lane.id(),lane)!=null)return;}
        var location=sector.getHyperspace();
        Map<String,CampaignTerrainAPI> replicas=new HashMap<>();
        for (var e:List.copyOf(location.getEntitiesWithTag(REMOTE))) if (e instanceof CampaignTerrainAPI terrain)
            replicas.put(e.getMemoryWithoutUpdate().getString(AUTH),terrain);
        for (var lane:authoritative.values()) {
            var remote=replicas.remove(lane.id());
            var nativeLane=lane.owner().equals(local)?personalLane(lane):null;
            if (nativeLane!=null && nativeLane.getEntity()!=remote) {
                if(remote!=null && remote.getMemoryWithoutUpdate().getBoolean(COPY)) location.removeEntity(remote);
                remote=(CampaignTerrainAPI)nativeLane.getEntity();mark(remote,lane,false);
            }
            if (remote==null) remote=create(lane);
            if (remote!=null && remote.getMemoryWithoutUpdate().getBoolean(COPY)) syncFade((SlipstreamTerrainPlugin2)remote.getPlugin(),lane);
        }
        for (var e:replicas.values()) {
            if (e.getMemoryWithoutUpdate().getBoolean(COPY)) location.removeEntity(e); else e.removeTag(REMOTE);
        }
        last=n.longValue();
    }
    private SlipstreamTerrainPlugin2 personalLane(Lane lane) {
        SlipstreamTerrainPlugin2 candidate=null;
        for (var p:generated(sector.getPlayerFleet())) {
            if (p.getEntity().getContainingLocation()!=sector.getHyperspace()) continue;
            String bound=p.getEntity().getMemoryWithoutUpdate().getString(AUTH);
            if (lane.id().equals(bound)) return p;
            if (bound!=null || p.getSegments().size()<2 || p.getParams().burnLevel!=lane.params().burnLevel) continue;
            var first=p.getSegments().get(0).loc;var last=p.getSegments().get(p.getSegments().size()-1).loc;
            var begin=lane.parts().get(0);var end=lane.parts().get(lane.parts().size()-1);
            if (Math.hypot(first.x-begin.x(),first.y-begin.y())>500 || Math.hypot(last.x-end.x(),last.y-end.y())>800) continue;
            if (candidate!=null) return null;
            candidate=p;
        }
        return candidate;
    }
    private void mark(CampaignTerrainAPI terrain,Lane lane,boolean copy) {
        terrain.addTag(REMOTE);terrain.getMemoryWithoutUpdate().set(AUTH,lane.id());
        terrain.getMemoryWithoutUpdate().set(OWNER,lane.owner());terrain.getMemoryWithoutUpdate().set(COPY,copy);
    }
    private CampaignTerrainAPI create(Lane lane) {
        var location=sector.getHyperspace();
        var e=location.addTerrain(Terrain.SLIPSTREAM,lane.params());
        if (!(e instanceof CampaignTerrainAPI t) || !(t.getPlugin() instanceof SlipstreamTerrainPlugin2 plugin)) {
            if (e!=null) location.removeEntity(e);return null;
        }
        try {
            var begin=lane.parts().get(0); t.setLocation(begin.x(),begin.y()); t.addTag(Tags.SLIPSTREAM_VISIBLE_IN_ABYSS);
            for (var p:lane.parts()) plugin.addSegment(new Vector2f(p.x(),p.y()),p.width());
            plugin.recomputeIfNeeded();plugin.despawn(lane.delay(),lane.duration(),new Random(UUID.fromString(lane.id()).getLeastSignificantBits()));
            mark(t,lane,true);return t;
        } catch (RuntimeException ex) { location.removeEntity(t);throw ex; }
    }
    private void syncFade(SlipstreamTerrainPlugin2 plugin,Lane lane) {
        if (plugin.getSegments().size()!=lane.parts().size()) return;
        DELAY.set(plugin,lane.delay());DAYS.set(plugin,lane.duration());ELAPSED.set(plugin,lane.elapsed());
        for (int i=0;i<lane.parts().size();i++) {
            var part=lane.parts().get(i);var segment=plugin.getSegments().get(i);
            segment.bMult=part.mult();
            if (lane.elapsed()>0) segment.fader.fadeOut(); else segment.fader.fadeIn();
            segment.fader.setBrightness(part.brightness());
        }
    }
}
