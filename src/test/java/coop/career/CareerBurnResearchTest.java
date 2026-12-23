package coop.career;

import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.concurrent.atomic.AtomicLong;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CareerBurnResearchTest {
    @Test void onlySustainedNaturalTravelIsCountedAndReplayDoesNotMintProgress() {
        var timestamp = new AtomicLong(1);
        var save = new HashMap<String, Object>();
        var hyperspace = proxy(LocationAPI.class, (name, args) -> null);
        var clock = proxy(CampaignClockAPI.class, (name, args) -> switch (name) {
            case "getTimestamp" -> timestamp.get();
            case "getElapsedDaysSince" -> (timestamp.get() - (Long) args[0]) / 1000f;
            default -> null;
        });
        var sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getPersistentData" -> save;
            case "getClock" -> clock;
            case "getHyperspace" -> hyperspace;
            default -> null;
        });
        var local = new HashMap<String, Object>();
        float[] burn = {50f, 10f};
        var fleet = fleet(hyperspace, burn, 0, local);
        var outsider = fleet(hyperspace, burn, 1, new HashMap<>());
        var research = new CareerBurnResearch(sector);
        for (int sample = 0; sample <= 10; sample++) {
            timestamp.set(1 + sample * 200L);
            long event = 1 + sample * 200L;
            assertEquals(0, research.observe("A", "lease-a", event, fleet, false));
            assertEquals(0, research.observe("B", "lease-b", event, outsider, false));
            assertEquals(0, research.observe("C", "lease-c", event, fleet, true));
        }
        burn[0] = 10f;
        for (int sample = 11; sample <= 13; sample++) {
            long event = timestamp.addAndGet(200);
            assertEquals(sample == 13 ? 20 : 0, research.observe("A", "lease-a", event, fleet, false));
            assertEquals(0, research.observe("A", "lease-a", event, fleet, false));
            assertEquals(0, research.observe("C", "lease-c", event, fleet, false));
        }
        research = new CareerBurnResearch(sector);
        assertEquals(0, research.observe("A", "newlease", timestamp.addAndGet(200), fleet, false));
        assertFalse(CareerBoard.table(save, "topographyBurnFractions").containsKey("B"));
        assertFalse(CareerBoard.table(save, "topographyBurnFractions").containsKey("C"));
        assertEquals(0f, CareerBurnResearch.rate(20), .01);
        assertEquals(3f, CareerBurnResearch.rate(30), .01);
        assertEquals(9f, CareerBurnResearch.rate(45), .01);
    }

    private static CampaignFleetAPI fleet(LocationAPI location, float[] burn, int index, HashMap<String, Object> flags) {
        return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getContainingLocation" -> location;
            case "isAlive", "isInHyperspace" -> true;
            case "getCurrBurnLevel" -> burn[index];
            case "getMemoryWithoutUpdate" -> memory(flags);
            default -> null;
        });
    }
}
