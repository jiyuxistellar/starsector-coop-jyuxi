package coop.campaign;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import static coop.testing.GraphWorld299.api;
import static org.junit.jupiter.api.Assertions.*;

class GeneratedHomeSitesTest {
    static final String KEY="$originalStableLocation";
    static final String NAV="nav_buoy_makeshift", RELAY="comm_relay_makeshift";
    final List<SectorEntityToken> entities=new ArrayList<>();
    final LocationAPI system=api(LocationAPI.class,(k,a)->switch(k){
        case "getEntitiesWithTag","getAllEntities" -> entities;
        case "getEntityById" -> entities.stream().filter(x->x.getId().equals(a[0])).findFirst().orElse(null);
        default -> null;
    });
    final SectorEntityToken center=api(SectorEntityToken.class,(k,a)->null);
    class ObjectAt {
        String id,type,owner;
        Vector2f at;
        OrbitAPI orbit;
        Set<String> tags=new HashSet<>();
        Map<String,Object> data=new HashMap<>();
        boolean reject;
        SectorEntityToken t;
        ObjectAt(String name,String what,String faction,float x) {
            id=name;type=what;owner=faction;at=new Vector2f(x,x+12);orbit=path(x,center);
            var mem=ApiProxies.memory(data);
            t=api(CustomCampaignEntityAPI.class,(k,a)->switch(k){
                case "getId" -> id;
                case "getCustomEntityType" -> type;
                case "getMemoryWithoutUpdate" -> mem;
                case "getContainingLocation" -> system;
                case "getFaction" -> api(FactionAPI.class,(m,b)->m.equals("getId")?owner:null);
                case "getOrbit" -> orbit;
                case "getLocation" -> at;
                case "setLocation" -> {at.set((float)a[0],(float)a[1]);yield null;}
                case "setOrbit" -> {if(reject){reject=false;throw new IllegalStateException("second move");}orbit=(OrbitAPI)a[0];yield null;}
                case "hasTag" -> tags.contains(a[0]);
                case "isAlive" -> entities.contains(t);
                default -> null;
            });
        }
        ObjectAt build(String anchor) {
            var orig=new ObjectAt(anchor,"stable_location","neutral",at.x);
            orig.tags.add(Tags.STABLE_LOCATION);
            data.put(KEY,orig.t);
            tags.add(Tags.OBJECTIVE);tags.add(Tags.MAKESHIFT);entities.add(t);return this;
        }
    }
    OrbitAPI path(float period,SectorEntityToken focus){
        return api(OrbitAPI.class,(k,a)->switch(k){
            case "getFocus" -> focus;case "getOrbitalPeriod" -> period;
            case "makeCopy" -> path(period,focus);
            default -> null;
        });
    }
    @Test void exactD3PairExchangesThePhysicalNativeOrbitAndAnchorOnce() {
        var nav=new ObjectAt("a244",NAV,"player",85).build("15dd");
        var relay=new ObjectAt("a2f4",RELAY,"player",170).build("15de");
        var a=nav.data.get(KEY);var b=relay.data.get(KEY);
        assertTrue(CoopGeneratedHomeSites.order(system));
        assertSame(b,nav.data.get(KEY));assertSame(a,relay.data.get(KEY));
        assertEquals(170,nav.at.x);assertEquals(85,relay.at.x);
        assertEquals(170,nav.orbit.getOrbitalPeriod());assertEquals(85,relay.orbit.getOrbitalPeriod());
        assertFalse(CoopGeneratedHomeSites.order(system));
        assertEquals(List.of(nav.t,relay.t),entities);
        assertEquals("player",nav.owner);assertEquals("player",relay.owner);
    }
    @Test void incompleteForeignOrMissionInstallationsRemainUntouched() {
        var nav=new ObjectAt("a",NAV,"player",85).build("15dd");
        assertFalse(CoopGeneratedHomeSites.order(system));
        var relay=new ObjectAt("b",RELAY,"pirates",95).build("15de");
        assertFalse(CoopGeneratedHomeSites.order(system));
        relay.owner="player";nav.tags.add(Tags.MISSION_LOCATION);
        assertFalse(CoopGeneratedHomeSites.order(system));
        nav.tags.remove(Tags.MISSION_LOCATION);nav.data.put(CoopWorldEntitySpawn.COOP_ENTITY_TAG,"play");
        assertFalse(CoopGeneratedHomeSites.order(system));
        nav.data.remove(CoopWorldEntitySpawn.COOP_ENTITY_TAG);
        var follower=new ObjectAt("f","ship","independent",99);follower.orbit=path(99,relay.t);entities.add(follower.t);
        assertFalse(CoopGeneratedHomeSites.order(system));entities.remove(follower.t);
        relay.data.put(KEY,nav.data.get(KEY));
        assertFalse(CoopGeneratedHomeSites.order(system));
        assertEquals(85,nav.at.x);assertEquals(95,relay.at.x);
    }
    @Test void failedSecondMoveRestoresOriginalNativeObjectsAndReportsFailure() {
        var nav=new ObjectAt("a",NAV,"player",85).build("15dd");
        var relay=new ObjectAt("b",RELAY,"player",95).build("15de");
        var a=nav.data.get(KEY);var b=relay.data.get(KEY);
        var o=nav.orbit;var p=relay.orbit;relay.reject=true;
        assertThrows(IllegalStateException.class,()->CoopGeneratedHomeSites.order(system));
        assertSame(a,nav.data.get(KEY));assertSame(b,relay.data.get(KEY));
        assertSame(o,nav.orbit);assertSame(p,relay.orbit);
        assertEquals(85,nav.at.x);assertEquals(95,relay.at.x);
    }
}
