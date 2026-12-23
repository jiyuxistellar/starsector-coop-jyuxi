package coop.campaign;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import com.fs.starfarer.campaign.CircularOrbitWithSpin;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import static coop.testing.ApiProxies.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopDebrisOrbits26Test {
    static class Sample {
        final List<CampaignTerrainAPI> list=new ArrayList<>();
        final LocationAPI location=proxy(LocationAPI.class,(n,a)->"getTerrainCopy".equals(n)?list:null);
        final PlanetAPI focus=proxy(PlanetAPI.class,(n,a)->switch(n) {
            case "getId" -> "system_168e";
            case "getLocation" -> new Vector2f();
            case "getContainingLocation" -> location;
            default -> null;
        });
        final Map<String,Object> data=new HashMap<>(Map.of(MemFlags.SALVAGE_SEED,-4861357031604208517L));
        final Vector2f center=new Vector2f();
        final DebrisFieldTerrainPlugin field=new DebrisFieldTerrainPlugin();
        CircularOrbitWithSpin orbit;
        Sample(float angle,float spin) {
            var memory=memory(data);
            var token=proxy(CampaignTerrainAPI.class,(n,a)->switch(n) {
                case "getId" -> "2438";
                case "getType" -> "debris_field";
                case "getLocation" -> center;
                case "getContainingLocation" -> location;
                case "getMemoryWithoutUpdate","getMemory" -> memory;
                case "getPlugin" -> field;
                case "getOrbit" -> orbit;
                case "getCircularOrbitAngle" -> orbit.getCurrAngle();
                case "getCircularOrbitPeriod" -> orbit.getOrbitalPeriod();
                case "getCircularOrbitRadius" -> orbit.getRadius();
                case "setCircularOrbitAngle" -> {orbit.setCurrAngle((float)a[0]);yield null;}
                case "isAlive" -> true;
                default -> null;
            });
            var p=new DebrisFieldTerrainPlugin.DebrisFieldParams(238.58966f,.10010756f,1e7f,0f);
            p.source=DebrisFieldTerrainPlugin.DebrisFieldSource.GEN;
            field.init("debris_field",token,p);
            orbit=new CircularOrbitWithSpin(token,focus,2426.959f,angle,spin,spin);
            orbit.setPeriod(115.064865f);orbit.setSpinVel(spin);
            orbit.updateLocation();list.add(token);
        }
        List<CoopOrbitSync.OrbitEntry> wire(){
            var out=new ArrayList<CoopOrbitSync.OrbitEntry>();CoopDebrisOrbits.append(location,out);
            return CoopOrbitSync.decode(CoopOrbitSync.encode(out));
        }
    }
    @Test void v306JumpPointSamePhaseWithoutRadiusOverride() {
        var h=new Sample(270.76892f,4.6032934f);
        var a=new Sample(47.632233f,4.6032934f);
        var b=new Sample(295.59344f,4.6032934f);
        for (var s : List.of(h,a,b)) {
            JumpPointAPI jump=proxy(JumpPointAPI.class,(n,args)->switch(n) {
                case "getId" -> "cdf";
                case "getLocation" -> new Vector2f(-6437.3f,-4922.16f);
                case "getContainingLocation" -> s.location;
                default -> null;
            });
            s.field.getParams().bandWidthInEngine=414.57663f;
            s.orbit=new CircularOrbitWithSpin(s.list.get(0),jump,510.15796f,s.orbit.getCurrAngle(),0f,0f);
            s.orbit.setPeriod(23.903996f);s.orbit.updateLocation();
        }
        assertEquals(948.873f,Vector2f.sub(a.center,h.center,null).length(),.1f);
        for(var s:List.of(a,b)) {
            assertEquals(1,new CoopDebrisOrbits().apply("Omicron",s.location,33,h.wire()));
            assertEquals(h.center,s.center);
        }
    }
    @Test void d8PreservesTerrainAndSpinButAlignsRealRC8Centers() {
        var host=new Sample(334.02136f,4.06458f);var a=new Sample(347.9431f,-4.06458f);
        var sync=new CoopDebrisOrbits();var original=a.orbit;var before=new HashMap<>(a.data);
        assertTrue(Vector2f.sub(a.center,host.center,null).length()>580f);
        var entries=host.wire();assertEquals(1,entries.size());assertTrue(CoopDebrisOrbits.tagged(entries.get(0)));
        assertEquals(1,sync.apply("Morganna",a.location,7,entries));
        assertEquals(2181.7327,a.center.x,.1);assertEquals(-1063.0956,a.center.y,.1);
        assertSame(original,a.orbit);assertEquals(-4.06458f,a.orbit.getSpinVel());assertEquals(before,a.data);
        assertEquals(0,sync.apply("Morganna",a.location,8,entries));
        host.orbit.setCurrAngle(12f);
        assertEquals(0,sync.apply("Morganna",a.location,6,host.wire()));
        sync.clear();assertEquals(1,sync.apply("Morganna",a.location,6,host.wire()));
    }
    @Test void missingOrMismatchedSeedAndAmbiguousOrBattleFieldsDoNotMove() {
        var host=new Sample(334.02136f,4f);var a=new Sample(347.9431f,-4f);
        var sync=new CoopDebrisOrbits();var rows=host.wire();var id=rows.get(0);
        assertEquals(0,sync.apply("S",a.location,1,List.of(id,id)));
        a.list.add(a.list.get(0));assertTrue(a.wire().isEmpty());a.list.remove(1);
        var seed=a.data.remove(MemFlags.SALVAGE_SEED);assertTrue(a.wire().isEmpty());
        a.data.put(MemFlags.SALVAGE_SEED,42L);assertEquals(0,sync.apply("S",a.location,2,rows));
        a.data.put(MemFlags.SALVAGE_SEED,seed);
        a.field.getParams().source=DebrisFieldTerrainPlugin.DebrisFieldSource.BATTLE;
        assertEquals(0,sync.apply("S",a.location,3,rows));assertEquals(347.9431f,a.orbit.getCurrAngle());
    }
    @Test void sameOrbitCannotReparentOrOverrideAConflictingLocalOrbit() {
        var a=new Sample(347.9431f,-4f);var sync=new CoopDebrisOrbits();
        var row=a.wire().get(0);String id=row.entityId(),focus=row.focusId();
        int seq=0;
        for(var bad:List.of(new CoopOrbitSync.OrbitEntry("2438",focus,row.radius(),row.period(),9f),
                new CoopOrbitSync.OrbitEntry(id,"wrong",row.radius(),row.period(),9f),
                new CoopOrbitSync.OrbitEntry(id,focus,1f,row.period(),9f),
                new CoopOrbitSync.OrbitEntry(id,focus,row.radius(),8f,9f),
                new CoopOrbitSync.OrbitEntry(id,focus,row.radius(),row.period(),Float.NaN))) {
            assertEquals(0,sync.apply("S",a.location,++seq,List.of(bad)));
        }
        assertEquals(347.9431f,a.orbit.getCurrAngle());
    }
}
