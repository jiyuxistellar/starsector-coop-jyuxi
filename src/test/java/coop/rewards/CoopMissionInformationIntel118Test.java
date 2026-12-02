package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import coop.rewards.CoopRewardJson.ObjectValue;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static coop.rewards.CoopSharedRewardServiceTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopMissionInformationIntel118Test {
    @Test void receivedBlueprintClueSupportsNativeNewFilter() {
        assertPanelCanAddTag(registerInformation("blueprint", "蓝图情报"), Tags.INTEL_NEW);
    }

    @Test void receivedRuinsClueSupportsNativeImportantFilter() {
        assertPanelCanAddTag(registerInformation("ruins", "遗迹情报"), Tags.INTEL_IMPORTANT);
    }

    @Test void reopeningTheIntelScreenDoesNotKeepTransientPanelTags() {
        var intel = registerInformation("reopen", "蓝图情报");
        var first = intel.getIntelTags(null);
        first.add(Tags.INTEL_NEW);
        first.remove(Tags.INTEL_EXPLORATION);
        var second = intel.getIntelTags(null);
        assertEquals(Set.of(Tags.INTEL_EXPLORATION), second);
        assertNotSame(first, second);
    }

    private static void assertPanelCanAddTag(IntelInfoPlugin intel, String tag) {
        Set<String> tags = intel.getIntelTags(null);
        assertEquals(Set.of(Tags.INTEL_EXPLORATION), tags);
        // The stock EventsPanel makes this mutation on the plugin's returned set.
        assertTrue(tags.add(tag));
        assertEquals(Set.of(Tags.INTEL_EXPLORATION, tag), tags);
    }

    private static IntelInfoPlugin registerInformation(String key, String title) {
        var previousSector = Global.getSector();
        var previousSettings = Global.getSettings();
        var entries = new ArrayList<IntelInfoPlugin>();
        var manager = api(IntelManagerAPI.class, (method, args) -> switch (method) {
            case "getIntel" -> List.copyOf(entries);
            case "addIntel" -> {
                assertEquals(Boolean.TRUE, args[1]);
                entries.add((IntelInfoPlugin) args[0]);
                yield null;
            }
            default -> null;
        });
        try {
            Global.setSettings(ApiProxies.whiteSettings());
            Global.setSector(api(SectorAPI.class, (method, args) -> method.equals("getIntelManager") ? manager : null));
            var grant = new ObjectValue().put("title", title).put("target", "point").put("targetName", "location")
                    .put("sourceName", "队友").put("description", "共享探索情报").put("location", "system");
            var engine = new CoopSharedMissionRewards.NativeEngine();
            engine.information(key, grant);
            engine.information(key, grant);
            assertEquals(1, entries.size());
            var intel = assertInstanceOf(CoopMissionInformationIntel.class, entries.get(0));
            assertEquals(key, intel.key());
            return intel;
        } finally {
            Global.setSettings(previousSettings);
            Global.setSector(previousSector);
        }
    }
}
