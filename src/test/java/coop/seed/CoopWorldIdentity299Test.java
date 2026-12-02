package coop.seed;

import com.fs.starfarer.api.campaign.*;
import coop.handshake.CoopChecksum;
import coop.testing.GraphWorld299;
import coop.testing.GraphWorld299.World;
import java.util.*;
import org.json.JSONObject;
import org.json.JSONArray;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** Finite tests of the actual production graph/address capability using audited native-save
 * physical primitives and complete API focus references. These are not graphical/native reloads. */
class CoopWorldIdentity299Test {
    @ParameterizedTest @ValueSource(strings={"S2-G-current","S2-G-bak","S2-H-bak"})
    void allSuppliedBodiesResolveAcrossIndependentNativeIdsWithoutChangingThoseIds(String alias)throws Exception {
        var host=new World(GraphWorld299.fixture("S2-H-current"));var guest=new World(GraphWorld299.fixture(alias));
        var h=CoopWorldIdentity.capture(host.sector);var g=CoopWorldIdentity.capture(guest.sector);
        assertEquals(223,h.systemCount());assertEquals(937,h.bodyCount());assertEquals(1160,h.snapshot().entryCount());
        assertEquals(h.fingerprint(),g.fingerprint());assertEquals(h.canonical(),g.canonical());
        assertTrue(h.canonical().startsWith("coop-structure-v3\n"));assertEquals(CoopChecksum.sha256Text(h.canonical()),h.fingerprint());
        assertEquals(h.bodyKeys(),g.bodyKeys());int different=0;
        var localTargets=Collections.newSetFromMap(new IdentityHashMap<SectorEntityToken,Boolean>());
        for(var body:host.bodies) {
            String before=body.getId(),key=h.entityKey(body);var mapped=g.entity(key);
            assertTrue(mapped instanceof PlanetAPI);var other=(PlanetAPI)mapped;
            assertTrue(localTargets.add(other),"cross-world mapping is one-to-one");
            assertEquals(body.getTypeId(),other.getTypeId());assertEquals(body.getRadius(),other.getRadius());assertEquals(body.isStar(),other.isStar());
            assertEquals(h.locationKey(body.getContainingLocation()),g.locationKey(other.getContainingLocation()));
            assertEquals(body.getOrbit()==null,other.getOrbit()==null);
            if(body.getOrbit()!=null) {
                assertEquals(body.getCircularOrbitRadius(),other.getCircularOrbitRadius());assertEquals(body.getCircularOrbitPeriod(),other.getCircularOrbitPeriod());
                assertEquals(h.entityKey(body.getOrbit().getFocus()),g.entityKey(other.getOrbit().getFocus()));
            }
            if(!before.equals(other.getId()))different++;
            assertEquals(before,body.getId(),"indexing never renames the native entity");
            assertEquals(other.getId(),g.toLocalEntity(h.toWireEntity(before)));
            if(body.getMarket()!=null) {
                String marketKey=h.marketKey(body.getMarket());
                assertSame(other.getMarket(),g.market(marketKey));
                assertEquals(other.getMarket().getId(),g.toLocalMarket(h.toWireMarket(body.getMarket().getId())));
            }
        }
        assertEquals(937,localTargets.size());assertEquals(alias.startsWith("S2-G")?743:0,different);
        assertEquals(13,host.externalFocuses.size());
        for(var focus:host.externalFocuses) {
            var mapped=g.entity(h.entityKey(focus));assertTrue(guest.externalFocuses.contains(mapped));
            assertEquals(h.locationKey(focus.getContainingLocation()),g.locationKey(mapped.getContainingLocation()));
        }
    }
    @Test void twoSameNamedSystemsHaveDistinctStableAddressesAndRequireObjectsForCapture()throws Exception {
        var world=new World(GraphWorld299.fixture("S2-H-current"));var index=CoopWorldIdentity.capture(world.sector);
        var repeated=world.systems.stream().filter(s->s.getId().equals("deep space")).toList();assertEquals(2,repeated.size());
        String a=index.locationKey(repeated.get(0)),b=index.locationKey(repeated.get(1));assertNotEquals(a,b);
        assertSame(repeated.get(0),index.location(a));assertSame(repeated.get(1),index.location(b));
        assertThrows(IllegalArgumentException.class,()->index.toWireLocation("deep space"));
    }
    @Test void rawNativeNameCollisionCannotRedirectTheStableAddress()throws Exception {
        var host=new World();var data=GraphWorld299.minimal();var planets=data.getJSONArray("systems").getJSONObject(0).getJSONArray("planets");
        planets.getJSONObject(0).put("id","planet_3_0");planets.getJSONObject(1).put("id","sun");
        planets.getJSONObject(1).getJSONObject("orbit").put("focusId","planet_3_0");
        var guest=new World(data);var h=CoopWorldIdentity.capture(host.sector);var g=CoopWorldIdentity.capture(guest.sector);
        assertEquals(h.fingerprint(),g.fingerprint());var hostPlanet=host.bodies.get(1);
        assertTrue(((PlanetAPI)guest.sector.getEntityById(hostPlanet.getId())).isStar(),"raw lookup really would choose the wrong body");
        var target=(PlanetAPI)g.entity(h.entityKey(hostPlanet));assertFalse(target.isStar());assertEquals(120f,target.getRadius());
    }
    @Test void namesOwnershipPopulationDiscoveryAngleAndCurrentPositionDoNotChangePhysicalIdentity()throws Exception {
        var host=new World();var guest=new World();guest.displayName="renamed locally";guest.faction="pirates";guest.size=8;guest.colony=true;guest.visited=true;guest.angle=71.8f;
        assertEquals(CoopWorldIdentity.capture(host.sector).fingerprint(),CoopWorldIdentity.capture(guest.sector).fingerprint());
    }
    @Test void inputOrderDoesNotChangePhysicalIdentity()throws Exception {
        var world=new World(GraphWorld299.fixture("S2-H-current"));var before=CoopWorldIdentity.capture(world.sector).fingerprint();
        Collections.reverse(world.systems);for(var system:world.systems)Collections.reverse(system.getPlanets());
        assertEquals(before,CoopWorldIdentity.capture(world.sector).fingerprint());
    }
    @ParameterizedTest @ValueSource(strings={"systemId","anchor","systemType","planetType","radius","focus","orbitRadius","period","missingPlanet"})
    void actualPhysicalDifferencesStillChangeTheWorldDigest(String kind)throws Exception {
        var baseline=GraphWorld299.minimal();var data=GraphWorld299.minimal();var system=data.getJSONArray("systems").getJSONObject(0);var body=system.getJSONArray("planets").getJSONObject(1);
        switch(kind) {
            case "systemId"->system.put("systemId","different-system");
            case "anchor"->system.getJSONArray("anchor").put(0,9000);
            case "systemType"->system.put("systemType","BINARY_FAR");
            case "planetType"->body.put("type","desert");
            case "radius"->body.put("radius",140);
            case "focus"->{
                // Both worlds contain the same distinct star; only the focus edge changes.
                var other=new JSONObject().put("id","other-sun").put("type","star_red").put("radius",800);
                system.getJSONArray("planets").put(new JSONObject(other.toString()));
                baseline.getJSONArray("systems").getJSONObject(0).getJSONArray("planets").put(new JSONObject(other.toString()));
                body.getJSONObject("orbit").put("focusId","other-sun");
            }
            case "orbitRadius"->body.getJSONObject("orbit").put("radius",6000);
            case "period"->body.getJSONObject("orbit").put("period",200);
            case "missingPlanet"->system.put("planets",new JSONArray().put(system.getJSONArray("planets").getJSONObject(0)));
            default->throw new AssertionError(kind);
        }
        assertNotEquals(CoopWorldIdentity.capture(new World(baseline).sector).fingerprint(),CoopWorldIdentity.capture(new World(data).sector).fingerprint());
    }
    @Test void nativeBodyAndGeneratedMarketIdsAreLabelsRatherThanPhysicalIdentity()throws Exception {
        var data=GraphWorld299.minimal();var planets=data.getJSONArray("systems").getJSONObject(0).getJSONArray("planets");
        planets.getJSONObject(0).put("id","replacement-native-star");planets.getJSONObject(1).put("id","replacement-native-planet");
        planets.getJSONObject(1).getJSONObject("orbit").put("focusId","replacement-native-star");
        var h=CoopWorldIdentity.capture(new World().sector);var g=CoopWorldIdentity.capture(new World(data).sector);
        assertEquals(h.fingerprint(),g.fingerprint());assertEquals(h.bodyKeys(),g.bodyKeys());
    }
    @ParameterizedTest @ValueSource(strings={"missingFocus","cycle","ambiguousBody","ambiguousSystem","nonfiniteRadius","nonfiniteAnchor"})
    void incompleteAmbiguousOrNonfiniteGraphsFailBeforeAnAddressIsPublished(String kind)throws Exception {
        var data=GraphWorld299.minimal();var system=data.getJSONArray("systems").getJSONObject(0);var bodies=system.getJSONArray("planets");
        switch(kind) {
            case "missingFocus"->bodies.getJSONObject(1).getJSONObject("orbit").put("focusId","absent");
            case "cycle"->bodies.getJSONObject(0).put("orbit",new JSONObject().put("focusId","planet_3_0").put("radius",3).put("period",10));
            case "ambiguousBody"->bodies.put(new JSONObject(bodies.getJSONObject(1).toString()).put("id","indistinguishable-other"));
            case "ambiguousSystem"->data.getJSONArray("systems").put(new JSONObject(system.toString()));
            case "nonfiniteRadius"->bodies.getJSONObject(1).put("radius","NaN");
            case "nonfiniteAnchor"->system.getJSONArray("anchor").put(0,"Infinity");
            default->throw new AssertionError(kind);
        }
        var world=new World(data);assertThrows(RuntimeException.class,()->CoopWorldIdentity.capture(world.sector));
    }
    @ParameterizedTest @ValueSource(strings={"noncenter","orbit","nonzero","nonfinite"})
    void anUnverifiedExternalFocusIsNotAcceptedAsAFixedSystemCenter(String kind)throws Exception {
        var data=GraphWorld299.minimal();var system=data.getJSONArray("systems").getJSONObject(0);
        var root=new JSONObject().put("id","actual-center").put("nativeClass","LocationToken")
                .put("systemId",system.getString("systemId")).put("systemAnchor",system.getJSONArray("anchor"))
                .put("location",new JSONArray().put(0).put(0)).put("hasOrbit",false);
        var roots=new JSONArray().put(root);data.put("externalFocusEntities",roots);
        var orbit=system.getJSONArray("planets").getJSONObject(1).getJSONObject("orbit");orbit.put("focusId","actual-center");
        switch(kind) {
            case "noncenter"->{var other=new JSONObject(root.toString()).put("id","other-fixed-token");roots.put(other);orbit.put("focusId","other-fixed-token");}
            case "orbit"->root.put("hasOrbit",true);
            case "nonzero"->root.getJSONArray("location").put(0,1);
            case "nonfinite"->root.getJSONArray("location").put(0,"NaN");
            default->throw new AssertionError(kind);
        }
        var world=new World(data);assertThrows(RuntimeException.class,()->CoopWorldIdentity.capture(world.sector));
    }
    @Test void unknownReservedAddressesCannotFallThroughToNativeLookup()throws Exception {
        var world=new World();var index=CoopWorldIdentity.capture(world.sector);String unknown="0".repeat(64);
        assertThrows(IllegalArgumentException.class,()->index.entity(CoopWorldIdentity.BODY_PREFIX+unknown));
        assertThrows(IllegalArgumentException.class,()->index.location(CoopWorldIdentity.SYSTEM_PREFIX+unknown));
        assertThrows(IllegalArgumentException.class,()->index.market(CoopWorldIdentity.MARKET_PREFIX+unknown));
        assertThrows(IllegalArgumentException.class,()->index.toLocalEntity(CoopWorldIdentity.BODY_PREFIX+unknown));
        assertThrows(IllegalArgumentException.class,()->index.toLocalMarket(CoopWorldIdentity.MARKET_PREFIX+unknown));
        assertThrows(IllegalArgumentException.class,()->index.toWireEntity("~cx99:unsupported"));
        assertEquals("declared_core_market",index.marketKey(world.coreMarket));
        assertEquals("declared_core_market",index.toWireMarket("declared_core_market"));
        assertEquals("declared_core_market",index.toLocalMarket("declared_core_market"));
    }
    @Test void independentReloadsResolveToNewLocalObjectsAndCarryAnExplicitOwner()throws Exception {
        var before=new World();var after=new World();var oldIndex=CoopWorldIdentity.capture(before.sector);var newIndex=CoopWorldIdentity.capture(after.sector);
        assertTrue(oldIndex.belongsTo(before.sector));assertFalse(oldIndex.belongsTo(after.sector));
        String key=oldIndex.entityKey(before.bodies.get(1));assertSame(after.bodies.get(1),newIndex.entity(key));assertNotSame(before.bodies.get(1),newIndex.entity(key));
    }
}
