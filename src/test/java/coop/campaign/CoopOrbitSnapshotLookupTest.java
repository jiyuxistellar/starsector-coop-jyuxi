package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.testing.ProxyDefaults;
import coop.testing.RecordingNetService;
import coop.testing.TestSessions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class CoopOrbitSnapshotLookupTest {
    @AfterEach void clearSector(){Global.setSector(null);}

    @Test
    void repeatedProductionOrbitSnapshotsUseLocalSystemIndexWithoutGlobalEntityScan() {
        int[] globalLookups={0},writes={0};float[] angle={0};
        OrbitAPI orbit=proxy(OrbitAPI.class,(p,m,a)->ProxyDefaults.defaultValue(m.getReturnType()));
        SectorEntityToken body=proxy(SectorEntityToken.class,(p,m,a)->switch(m.getName()) {
            case "getId" -> "jangala";
            case "getOrbit" -> orbit;
            case "getCircularOrbitRadius" -> 1000f;
            case "getCircularOrbitPeriod" -> 80f;
            case "setCircularOrbitAngle" -> {angle[0]=(Float)a[0];writes[0]++;yield null;}
            default -> ProxyDefaults.defaultValue(m.getReturnType());
        });
        StarSystemAPI system=proxy(StarSystemAPI.class,(p,m,a)->switch(m.getName()) {
            case "getId" -> "corvus";
            case "getAllEntities" -> List.of(body);
            case "getPlanets","getJumpPoints","getCustomEntities" -> List.of();
            default -> ProxyDefaults.defaultValue(m.getReturnType());
        });
        SectorAPI sector=proxy(SectorAPI.class,(p,m,a)->switch(m.getName()) {
            case "getStarSystems" -> List.of(system);
            case "getEntityById" -> {globalLookups[0]++;throw new AssertionError("sector scan");}
            default -> ProxyDefaults.defaultValue(m.getReturnType());
        });
        Global.setSector(sector);
        var replicator=new CoopCampaignReplicator(new RecordingNetService(CoopConnectionRole.GUEST),
                TestSessions.activeGuestSession(),()->100L);
        for(int i=0;i<7;i++) {
            var entry=new CoopOrbitSync.OrbitEntry("jangala",null,1000,80,20+i);
            assertTrue(replicator.handle(CoopMessages.orbitSnapshot("session-a",i,100,"corvus",
                    CoopOrbitSync.encode(List.of(entry)))));
        }
        assertEquals(7,writes[0]);assertEquals(26,angle[0]);assertEquals(0,globalLookups[0]);
    }

    @Test
    void missingSystemIdRetainsStableEntityFallbackWhileHexIdsNeverTriggerGlobalSearch() {
        int[] calls={0};
        LocationAPI legacy=proxy(LocationAPI.class,(p,m,a)->ProxyDefaults.defaultValue(m.getReturnType()));
        SectorEntityToken body=proxy(SectorEntityToken.class,(p,m,a)->m.getName().equals("getContainingLocation")
                ?legacy:ProxyDefaults.defaultValue(m.getReturnType()));
        SectorAPI sector=proxy(SectorAPI.class,(p,m,a)->switch(m.getName()) {
            case "getStarSystems" -> List.of();
            case "getEntityById" -> {calls[0]++;yield body;}
            default -> ProxyDefaults.defaultValue(m.getReturnType());
        });
        assertSame(legacy,CoopCampaignReplicator.orbitSnapshotLocation(sector,"legacy",
                List.of(new CoopOrbitSync.OrbitEntry("jangala",null,1,1,0))));
        assertEquals(1,calls[0]);
        assertNull(CoopCampaignReplicator.orbitSnapshotLocation(sector,"missing",
                List.of(new CoopOrbitSync.OrbitEntry("a1bc",null,1,1,0))));
        assertEquals(1,calls[0]);
    }

    private static <T>T proxy(Class<T> type,java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},handler));
    }

    @Test void d06AlignGeneratedGateNotASecondObjectAtSameRadius() throws Exception {
        int[] writes={0};float[] angle={125.61902f};
        OrbitAPI orbit=proxy(OrbitAPI.class,(p,m,a)->ProxyDefaults.defaultValue(m.getReturnType()));
        SectorEntityToken star=proxy(SectorEntityToken.class,(p,m,a)->"getId".equals(m.getName())?"sun":ProxyDefaults.defaultValue(m.getReturnType()));
        CustomCampaignEntityAPI gate=proxy(CustomCampaignEntityAPI.class,(p,m,a)->switch(m.getName()) {
            case "getId" -> "19db";case "getCustomEntityType" -> "inactive_gate";case "hasTag" -> true;
            case "getOrbit" -> orbit;case "getOrbitFocus" -> star;
            case "getCircularOrbitRadius" -> 18479.844f;
            case "getCircularOrbitPeriod" -> 889.12427f;
            case "getCircularOrbitAngle" -> angle[0];
            case "setCircularOrbitAngle" -> {angle[0]=(Float)a[0];writes[0]++;yield null;}
            default -> ProxyDefaults.defaultValue(m.getReturnType());
        });
        var system=proxy(StarSystemAPI.class,(p,m,a)->switch(m.getName()) {
            case "getId" -> "delta";
            case "getAllEntities","getCustomEntities" -> List.of(gate);
            case "getPlanets","getJumpPoints" -> List.of();
            default -> ProxyDefaults.defaultValue(m.getReturnType());
        });
        Global.setSector(proxy(SectorAPI.class,(p,m,a)->m.getName().equals("getStarSystems")?List.of(system):ProxyDefaults.defaultValue(m.getReturnType())));
        var repl=new CoopCampaignReplicator(new RecordingNetService(CoopConnectionRole.GUEST),TestSessions.activeGuestSession(),()->100L);
        var encode=CoopCampaignReplicator.class.getDeclaredMethod("orbitEntries",List.class);encode.setAccessible(true);
        String id=((CoopOrbitSync.OrbitEntry)((List<?>)encode.invoke(null,List.of(gate))).get(0)).entityId();
        assertEquals("gate33/19db",id);
        int seq=0;
        for(var entry:List.of(new CoopOrbitSync.OrbitEntry("gate33/19dc","sun",18479.844f,889.12427f,121f),
                new CoopOrbitSync.OrbitEntry(id,"wrong",18479.844f,889.12427f,121f),
                new CoopOrbitSync.OrbitEntry(id,"sun",18479f,889.12427f,121f),
                new CoopOrbitSync.OrbitEntry(id,"sun",18479.844f,889.12427f,121.174255f))){
            assertTrue(repl.handle(CoopMessages.orbitSnapshot("session-a",++seq,100,"delta",CoopOrbitSync.encode(List.of(entry)))));
        }
        assertEquals(1,writes[0]);assertEquals(121.174255f,angle[0]);
        System.out.println("D06 19dc focus=19db angle 125.61902 -> 121.174255 wrong identity/focus/radius held");
    }
}
