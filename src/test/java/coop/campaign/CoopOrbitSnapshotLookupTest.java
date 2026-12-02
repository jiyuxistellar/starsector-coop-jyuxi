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
}
