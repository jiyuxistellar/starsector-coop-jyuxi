package coop.compat;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CoopNexerelinCovertActionCaptureTest {
    @Test
    void actualNexPublicGetterSurfaceAndSubclassDetectionAreAudited() throws Exception {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        Class<?> actionClass = optionalClass("exerelin.campaign.intel.agents.CovertActionIntel", loader);
        Assumptions.assumeTrue(actionClass != null, "Nexerelin 0.12.2d JAR is not on the test runtime classpath");
        assertTrue(CoopNexerelinCovertActionCapture.readSurfaceReady(actionClass, loader));
        assertTrue(CoopNexerelinCovertActionCapture.isCovertActionClass(actionClass, actionClass));
        assertFalse(CoopNexerelinCovertActionCapture.isCovertActionClass(String.class, actionClass));
        assertFalse(CoopNexerelinCovertActionCapture.isCovertActionClass(null, actionClass));
    }

    @Test
    void emptyCampaignProducesEmptySnapshotAndDoesNotNeedCampaignWrites() {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        Class<?> actionClass = optionalClass("exerelin.campaign.intel.agents.CovertActionIntel", loader);
        Assumptions.assumeTrue(actionClass != null, "Nexerelin 0.12.2d JAR is not on the test runtime classpath");
        IntelManagerAPI manager = (IntelManagerAPI) Proxy.newProxyInstance(IntelManagerAPI.class.getClassLoader(),
                new Class<?>[]{IntelManagerAPI.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getIntel") && method.getParameterCount() == 0) return List.of();
                    return defaultValue(method.getReturnType());
                });
        SectorAPI sector = (SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),
                new Class<?>[]{SectorAPI.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getIntelManager")) return manager;
                    return defaultValue(method.getReturnType());
                });
        var capture = new CoopNexerelinCovertActionCapture();
        var snapshot = capture.capture(sector, 7, 1000, loader);
        assertEquals(7, snapshot.authorityTick());
        assertTrue(snapshot.actions().isEmpty());
        assertEquals("tick=7,covertActions=0,active=0,ended=0", snapshot.summary());
        capture.reset();
    }

    @Test
    void failsClosedIfNexerelinClassesAreHiddenOrSectorIsUnavailable() {
        var capture = new CoopNexerelinCovertActionCapture();
        assertThrows(IllegalArgumentException.class, () -> capture.capture(null, 1, 1000, null));
        ClassLoader noNex = new ClassLoader(null) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("exerelin.")) throw new ClassNotFoundException("Nex deliberately hidden");
                return super.loadClass(name, resolve);
            }
        };
        SectorAPI sector = (SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),
                new Class<?>[]{SectorAPI.class}, (proxy, method, args) -> defaultValue(method.getReturnType()));
        assertThrows(IllegalStateException.class, () -> capture.capture(sector, 1, 1000, noNex));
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
