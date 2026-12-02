package coop.fleet;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import coop.net.CoopConnectionRole;
import coop.net.CoopStreamClock;
import coop.seed.CoopWorldIdentity;
import coop.seed.CoopWorldIdentityRegistry;
import coop.session.CoopSessionState;
import coop.testing.ApiProxies;
import coop.testing.GraphWorld299;
import coop.testing.RecordingNetService;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.*;
import org.json.JSONObject;
import org.json.JSONArray;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import static coop.testing.GraphWorld299.api;
import static org.junit.jupiter.api.Assertions.*;

/** Finite location-address business checks using the API output boundary of native loading.
 * The minimal world deliberately has two distinct systems with the same native system id;
 * H/G body IDs differ while physical graphs agree. Fleet stubs are explicit API inputs.
 * These checks do not start a renderer, socket, battle or multiple native clients. */
class CoopStableLocation299Test {
    SectorAPI oldSector;
    SettingsAPI oldSettings;

    @BeforeEach void before() {
        oldSector=Global.getSector();oldSettings=Global.getSettings();
        Global.setSettings(ApiProxies.whiteSettings());
        CoopLocations.invalidate();CoopWorldIdentityRegistry.invalidate();
    }
    @AfterEach void after() {
        CoopLocations.invalidate();CoopWorldIdentityRegistry.invalidate();
        Global.setSector(oldSector);Global.setSettings(oldSettings);
    }

    static GraphWorld299.World duplicatedSystemWorld(String nativePrefix) throws Exception {
        var data=GraphWorld299.minimal();var first=data.getJSONArray("systems").getJSONObject(0);
        first.put("systemId","deep space");
        var second=new JSONObject(first.toString());
        second.getJSONArray("anchor").put(0,-51000).put(1,29000);
        var systems=new JSONArray().put(first).put(second);
        for(int i=0;i<systems.length();i++) {
            var bodies=systems.getJSONObject(i).getJSONArray("planets");
            bodies.getJSONObject(0).put("id",nativePrefix+"sun-"+i);
            bodies.getJSONObject(1).put("id",nativePrefix+"planet-"+i)
                    .getJSONObject("orbit").put("focusId",nativePrefix+"sun-"+i);
        }
        return new GraphWorld299.World(data.put("systems",systems));
    }
    static CoopWorldIdentity.Index install(GraphWorld299.World world) {
        world.use();var index=CoopWorldIdentity.capture(world.sector);
        CoopWorldIdentityRegistry.install(world.sector,index);return index;
    }
    static CampaignFleetAPI fleet(LocationAPI location,float x,float y) {
        var data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?new ArrayList<>():null);
        return api(CampaignFleetAPI.class,(m,a)->switch(m) {
            case "getId"->"explicit-fleet-fixture";
            case "getName"->"Fleet";
            case "getContainingLocation"->location;
            case "getLocation"->new Vector2f(x,y);
            case "getVelocity"->new Vector2f(3f,4f);
            case "getFleetData"->data;
            default->null;
        });
    }
    static Object call(Object target,String name,Class<?>[] types,Object... arguments) throws Exception {
        Method method=target.getClass().getDeclaredMethod(name,types);method.setAccessible(true);
        return method.invoke(target,arguments);
    }
    static void set(Object target,String name,Object value) throws Exception {
        Field field=target.getClass().getDeclaredField(name);field.setAccessible(true);field.set(target,value);
    }

    @Test void productionPlayerCaptureUsesMatchingStableLocationFromIndependentLoadedObjects() throws Exception {
        var host=duplicatedSystemWorld("host-");var guest=duplicatedSystemWorld("guest-");
        var hostIndex=install(host);var hostSystem=host.systems.get(1);
        var sent=CoopFleetSnapshotFactory.capture(fleet(hostSystem,125f,250f),"A","Player A");
        assertEquals(hostIndex.locationKey(hostSystem),sent.locationId());
        assertTrue(sent.locationId().startsWith(CoopWorldIdentity.SYSTEM_PREFIX));
        assertEquals(125f,sent.x());assertEquals(250f,sent.y());
        assertEquals(3f,sent.velocityX());assertEquals(4f,sent.velocityY());

        var guestIndex=install(guest);var guestSystem=guest.systems.get(1);
        assertEquals(hostIndex.fingerprint(),guestIndex.fingerprint());
        assertEquals(sent.locationId(),CoopWorldIdentityRegistry.locationKey(guestSystem));
        assertSame(guestSystem,CoopLocations.byId(guest.sector,sent.locationId()));
        assertNotSame(hostSystem,CoopLocations.byId(guest.sector,sent.locationId()));
        var localCapture=CoopFleetSnapshotFactory.capture(fleet(guestSystem,125f,250f),"A","Player A");
        assertEquals(sent.locationId(),localCapture.locationId());
        assertEquals("host-planet-1",host.bodies.get(3).getId());
        assertEquals("guest-planet-1",guest.bodies.get(3).getId());
    }

    @Test void duplicateNativeSystemIdsResolveByActualObjectAndUnknownReservedAddressDoesNotFallback() throws Exception {
        var world=duplicatedSystemWorld("local-");var index=install(world);
        var first=world.systems.get(0);var second=world.systems.get(1);
        assertEquals(first.getId(),second.getId());
        String firstKey=index.locationKey(first),secondKey=index.locationKey(second);
        assertNotEquals(firstKey,secondKey);
        assertSame(first,CoopLocations.byId(world.sector,firstKey));
        assertSame(second,CoopLocations.byId(world.sector,secondKey));
        assertNull(CoopLocations.byId(world.sector,CoopWorldIdentity.SYSTEM_PREFIX+"0".repeat(64)));
        assertNull(CoopLocations.byId(world.sector,CoopWorldIdentity.BODY_PREFIX+"0".repeat(64)));

        // Exercise the production mirror's current-location fast path without constructing a
        // native CampaignFleet. A stale cached id cannot return the other same-native-id system.
        var mirror=new CoopFleetMirror(()->world.sector,new CoopPresenceIndicator());
        set(mirror,"mirrorFleet",fleet(first,0,0));set(mirror,"lastLocationId",secondKey);
        assertSame(second,call(mirror,"resolveLocation",new Class<?>[]{SectorAPI.class,String.class},world.sector,secondKey));
        assertNull(call(mirror,"resolveLocation",new Class<?>[]{SectorAPI.class,String.class},world.sector,"deep space"),"raw indexed location cannot select an arbitrary same-id system");
        assertNull(call(mirror,"resolveLocation",new Class<?>[]{SectorAPI.class,String.class},world.sector,
                CoopWorldIdentity.SYSTEM_PREFIX+"f".repeat(64)));
    }

    @Test void npcMotionRangeExcludesAnotherActualSystemEvenWhenItsNativeIdMatches() throws Exception {
        var world=duplicatedSystemWorld("local-");install(world);
        var first=world.systems.get(0);var second=world.systems.get(1);
        var wrongObserver=fleet(first,0,0);var rightObserver=fleet(second,0,0);var npc=fleet(second,50,0);
        var replicator=new CoopNpcFleetReplicator(new RecordingNetService(CoopConnectionRole.HOST,3),
                new CoopSessionState(),()->1000L,new CoopStreamClock(),packet->{});
        Class<?>[] types={List.class,CampaignFleetAPI.class,LocationAPI.class};
        assertEquals(Boolean.FALSE,call(replicator,"withinStreamRange",types,List.of(wrongObserver),npc,second));
        assertEquals(Boolean.TRUE,call(replicator,"withinStreamRange",types,List.of(rightObserver),npc,second));
        assertEquals(Boolean.TRUE,call(replicator,"withinStreamRange",types,List.of(wrongObserver,rightObserver),npc,second));
    }

    @Test void loadedSectorInvalidationCannotResolveThroughAnOldWorldIndex() throws Exception {
        var oldWorld=duplicatedSystemWorld("old-");var oldIndex=install(oldWorld);
        String wire=oldIndex.locationKey(oldWorld.systems.get(1));
        assertSame(oldIndex,CoopWorldIdentityRegistry.currentOrNull(oldWorld.sector));
        CoopLocations.invalidate();CoopWorldIdentityRegistry.invalidate();
        assertNull(CoopWorldIdentityRegistry.currentOrNull(oldWorld.sector));

        var reloaded=duplicatedSystemWorld("reloaded-");var current=install(reloaded);
        assertNull(CoopWorldIdentityRegistry.currentOrNull(oldWorld.sector));
        assertSame(current,CoopWorldIdentityRegistry.currentOrNull(reloaded.sector));
        assertSame(reloaded.systems.get(1),CoopLocations.byId(reloaded.sector,wire));
        assertNotSame(oldWorld.systems.get(1),CoopLocations.byId(reloaded.sector,wire));
        assertEquals("old-planet-1",oldWorld.bodies.get(3).getId());
        assertEquals("reloaded-planet-1",reloaded.bodies.get(3).getId());
    }
}
