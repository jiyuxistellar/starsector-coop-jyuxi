package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.impl.campaign.intel.events.ht.HTFactorTracker;
import com.fs.starfarer.api.impl.campaign.intel.events.ht.HTPoints;
import com.fs.starfarer.api.impl.campaign.intel.events.ht.HyperspaceTopographyEventIntel;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator.StarSystemType;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CareerTopographyTest {
    @Test void sameOriginalScanCountsOnceButADifferentSystemAddsItsOwnResearch() throws Exception {
        var prior = Global.getSector();
        var settings = Global.getSettings();
        Global.setSettings(ApiProxies.whiteSettings());
        try {
            StarSystemAPI alpha = binary("alpha"), beta = binary("beta");
            var host = new Campaign(alpha);
            var first = new Campaign(alpha);
            var second = new Campaign(alpha);
            first.scanned.add("systemtypescan_alpha");
            second.scanned.add("systemtypescan_alpha");
            var reportA = first.report();
            var reportB = second.report();
            assertEquals(reportA.get("topoScans"),reportB.get("topoScans"));
            CoopGuestMirrorHandle.publish("A",first.fleet);
            CoopGuestMirrorHandle.publish("B",second.fleet);
            Global.setSector(host.sector);
            var a = host.research.authority("A","a",1,reportA);
            var duplicate = host.research.authority("B","b",2,reportB);
            assertEquals(HTPoints.SCAN_BINARY,a.get("research"));
            assertEquals(HTPoints.SCAN_BINARY,duplicate.get("research"));

            var visitingBeta = new Campaign(beta);
            visitingBeta.scanned.add("systemtypescan_beta");
            var different = visitingBeta.report();
            assertEquals(HTPoints.SCAN_BINARY,host.research.authority("B","b",3,different).get("research"));
            second.location.set(beta);
            var received = host.research.authority("B","b",4,different);
            assertEquals(HTPoints.SCAN_BINARY*2,received.get("research"));
            assertEquals(List.of("systemtypescan_alpha","systemtypescan_beta"),List.copyOf(host.scanned));

            var late = new Campaign(beta);
            Global.setSector(late.sector);
            late.research.apply(received);
            late.research.apply(received);
            assertEquals(HTPoints.SCAN_BINARY*2,HyperspaceTopographyEventIntel.get().getProgress());
            assertEquals(List.of("systemtypescan_beta"),List.copyOf(late.scanned));
        } finally {
            Global.setSettings(settings);
            Global.setSector(prior);
            CoopGuestMirrorHandle.clear();
        }
    }

    private static StarSystemAPI binary(String id) {
        return proxy(StarSystemAPI.class,(method,args)->switch (method) {
            case "getId" -> id;
            case "getType" -> StarSystemType.BINARY_CLOSE;
            case "getPlanets", "getTerrainCopy" -> List.of();
            default -> null;
        });
    }

    private static final class Campaign {
        final AtomicReference<StarSystemAPI> location;
        final HTFactorTracker tracker = new HTFactorTracker();
        final LinkedHashSet<String> scanned;
        final CampaignFleetAPI fleet;
        final SectorAPI sector;
        final CareerTopography research;

        @SuppressWarnings("unchecked")
        Campaign(StarSystemAPI system) throws ReflectiveOperationException {
            location = new AtomicReference<>(system);
            var tracked = HTFactorTracker.class.getDeclaredField("scanned");
            tracked.setAccessible(true);
            scanned = (LinkedHashSet<String>)tracked.get(tracker);
            var flags = ApiProxies.memory(new HashMap<>());
            fleet = proxy(CampaignFleetAPI.class,(method,args)->switch (method) {
                case "getStarSystem", "getContainingLocation" -> location.get();
                case "isAlive" -> true;
                case "getLocation" -> new Vector2f();
                case "getMemoryWithoutUpdate" -> flags;
                default -> null;
            });
            var state = CareerEngineFixture.sector(new HashMap<>(),new ArrayList<>());
            sector = proxy(SectorAPI.class,(method,args)->switch (method) {
                case "getMemoryWithoutUpdate" -> state.getMemoryWithoutUpdate();
                case "getIntelManager" -> state.getIntelManager();
                case "getPersistentData" -> state.getPersistentData();
                case "getCampaignUI" -> state.getCampaignUI();
                case "getListenerManager" -> state.getListenerManager();
                case "getPlayerFleet" -> fleet;
                case "getScripts" -> List.of(tracker);
                default -> null;
            });
            research = new CareerTopography(sector);
        }

        Map<String,Object> report() {
            var result = new LinkedHashMap<String,Object>();
            research.write(result);
            return result;
        }
    }
}
