package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager.RouteData;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager.RouteSegment;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import exerelin.campaign.intel.specialforces.SpecialForcesIntel;
import exerelin.campaign.intel.specialforces.SpecialForcesRouteAI;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.function.Function;

import static coop.career.NexGuestStrategicFleets.Action;
import static coop.career.NexGuestStrategicFleets.RouteView;
import static org.junit.jupiter.api.Assertions.*;

class NexGuestStrategicNativeTest {
    @Test
    void nativeCommandReplacesOnlyTheExactCurrentRouteTask() {
        var originalSector = Global.getSector();
        var originalSettings = Global.getSettings();
        try {
            Global.setSettings(ApiProxies.whiteSettings());
            var manager = proxy(IntelManagerAPI.class, name -> null);
            Global.setSector(proxy(SectorAPI.class, name -> "getIntelManager".equals(name) ? manager : null));
            var location = proxy(LocationAPI.class, name -> null);
            var home = token("home", location);
            var patrol = token("patrol", location);
            var controller = proxy(CampaignFleetAPI.class, name -> null);
            var intel = new NativeIntel(home);
            var adapter = new NexGuestStrategicNative();
            var first = view(intel, controller, patrol, home);
            assertTrue(adapter.assign(first, Action.PATROL));
            assertSame(patrol, intel.getRoute().getCurrent().getDestination());
            assertSame(SpecialForcesRouteAI.TaskType.PATROL, intel.getRouteAI().getCurrentTaskType());
            assertFalse(adapter.assign(first, Action.RECALL));

            var newView = view(intel, controller, patrol, home);
            assertTrue(adapter.assign(newView, Action.RECALL));
            assertSame(home, intel.getRoute().getCurrent().getDestination());
            assertSame(SpecialForcesRouteAI.TaskType.WAIT_ORBIT, intel.getRouteAI().getCurrentTaskType());
            assertEquals(100_000f, intel.getRouteAI().getCurrentTask().time);
            assertTrue(intel.getRouteAI().getCurrentTask().playerIssued);
        } finally {
            Global.setSector(originalSector);
            Global.setSettings(originalSettings);
        }
    }

    private static RouteView view(NativeIntel intel, CampaignFleetAPI actor, SectorEntityToken patrol, SectorEntityToken home) {
        var route = intel.getRoute();
        var task = intel.getRouteAI().getCurrentTask();
        return new RouteView(route, route.getCurrent(), task, null, actor, task.getEntity(), patrol, home, task.type.name(), "位置");
    }

    private static final class NativeIntel extends SpecialForcesIntel {
        NativeIntel(SectorEntityToken origin) {
            super(null, null, 150);
            route = new NativeRoute(this);
            route.addSegment(new RouteSegment(2, origin));
            routeAI = new SpecialForcesRouteAI(this) {
                @Override protected SectorEntityToken getRouteFrom() { return origin; }
            };
            var initial = new SpecialForcesRouteAI.SpecialForcesTask("wait_orbit", 100f);
            initial.setEntity(origin);
            routeAI.assignTask(initial, true);
        }
    }

    private static final class NativeRoute extends RouteData {
        NativeRoute(SpecialForcesIntel intel) {
            super(SpecialForcesIntel.SOURCE_ID, null, 42L, null);
            spawner = intel;
        }
    }

    private static SectorEntityToken token(String id, LocationAPI region) {
        return proxy(SectorEntityToken.class, name -> switch (name) {
            case "getId", "getName" -> id;
            case "getContainingLocation" -> region;
            case "getLocation" -> new Vector2f();
            default -> null;
        });
    }

    private static <T> T proxy(Class<T> type, Function<String, Object> read) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, arguments) -> {
            if ("equals".equals(method.getName())) return proxy == arguments[0];
            if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
            Object value = read.apply(method.getName());
            return value == null ? ProxyDefaults.defaultValue(method.getReturnType()) : value;
        }));
    }
}
