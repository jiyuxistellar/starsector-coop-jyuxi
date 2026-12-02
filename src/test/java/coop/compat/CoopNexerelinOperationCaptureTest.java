package coop.compat;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;

import java.lang.reflect.Proxy;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CoopNexerelinOperationCaptureTest {
    @Test
    void emptyAuditedCampaignProducesAnEmptySnapshotWithoutMutation() {
        IntelManagerAPI manager = (IntelManagerAPI) Proxy.newProxyInstance(
                IntelManagerAPI.class.getClassLoader(), new Class<?>[]{IntelManagerAPI.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getIntel") && method.getParameterCount() == 0) return List.of();
                    return defaultValue(method.getReturnType());
                });
        SectorAPI sector = (SectorAPI) Proxy.newProxyInstance(
                SectorAPI.class.getClassLoader(), new Class<?>[]{SectorAPI.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getIntelManager")) return manager;
                    return defaultValue(method.getReturnType());
                });
        var capture = new CoopNexerelinOperationCapture();
        var snapshot = capture.capture(sector, 5, 1000,
                Thread.currentThread().getContextClassLoader());
        assertEquals(5, snapshot.authorityTick());
        assertTrue(snapshot.operations().isEmpty());
        assertEquals("tick=5,operations=0,invasions=0,raids=0,offensiveFleets=0,active=0,ended=0", snapshot.summary());
    }

    @Test
    void failsClosedWhenSectorOrRequiredOptionalModClassesAreUnavailable() {
        var capture = new CoopNexerelinOperationCapture();
        assertThrows(IllegalArgumentException.class, () -> capture.capture(null, 1, 1000, null));
        ClassLoader noNex = new ClassLoader(null) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("exerelin.")) throw new ClassNotFoundException("Nex disabled in test");
                return super.loadClass(name, resolve);
            }
        };
        SectorAPI sector = (SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),
                new Class<?>[]{SectorAPI.class}, (proxy, method, args) -> defaultValue(method.getReturnType()));
        assertThrows(IllegalStateException.class, () -> capture.capture(sector, 1, 1000, noNex));
    }

    @Test
    void classifiesNexSpecificIntelBeforeGenericOffensiveFleetBase() throws Exception {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        Class<?> offensive = optionalClass("exerelin.campaign.intel.fleets.OffensiveFleetIntel", loader);
        Class<?> invasion = optionalClass("exerelin.campaign.intel.invasion.InvasionIntel", loader);
        Class<?> raid = optionalClass("exerelin.campaign.intel.raid.NexRaidIntel", loader);
        Assumptions.assumeTrue(offensive != null && invasion != null && raid != null,
                "Nexerelin 0.12.2d API jars are not on this test runtime classpath");
        assertEquals(CoopNexerelinOperationSnapshot.Kind.OFFENSIVE_FLEET,
                CoopNexerelinOperationCapture.classifyKind(offensive, invasion, raid, offensive));
        assertEquals(CoopNexerelinOperationSnapshot.Kind.INVASION,
                CoopNexerelinOperationCapture.classifyKind(invasion, invasion, raid, offensive));
        assertEquals(CoopNexerelinOperationSnapshot.Kind.RAID,
                CoopNexerelinOperationCapture.classifyKind(raid, invasion, raid, offensive));
        assertNull(CoopNexerelinOperationCapture.classifyKind(String.class, invasion, raid, offensive));
    }

    private static Class<?> optionalClass(String name, ClassLoader loader) {
        try { return Class.forName(name, false, loader); }
        catch (ClassNotFoundException | LinkageError ex) { return null; }
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == char.class) return '\0';
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }
}
