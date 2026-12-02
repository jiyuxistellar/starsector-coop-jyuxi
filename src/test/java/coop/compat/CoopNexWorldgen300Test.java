package coop.compat;

import com.fs.starfarer.api.campaign.SectorAPI;
import coop.config.CoopNexWorldgenData;
import coop.handshake.CoopHandshakeDiff;
import coop.handshake.CoopHandshakeManifest;
import coop.testing.NexWorldgen300;
import coop.ui.CoopDesyncReason;
import coop.net.CoopConnectionRole;
import java.lang.reflect.Proxy;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopNexWorldgen300Test {
    @Test void fixedModeIgnoresOnlyTheSixHiddenRandomGenerationParameters() {
        var original=NexWorldgen300.profile();var values=NexWorldgen300.fields();
        values.put("numSystems",25L);values.put("numPlanets",100L);values.put("numStations",40L);
        values.put("maxPlanetsPerSystem",5L);values.put("maxMarketsPerSystem",7L);values.put("procGenColonySizeOffset",2L);
        values.put("useFactionWeights",0L);values.put("randomFactionWeights",1L);
        var changed=new CoopNexWorldgenData(values,original.quests(),true);
        assertTrue(CoopNexWorldgenData.differences(original.json(),changed.json()).isEmpty());
        values.put("corvusMode",0L);var random=new CoopNexWorldgenData(values,original.quests(),true);
        var other=new LinkedHashMap<>(values);other.put("numSystems",26L);
        assertEquals(List.of("星系数量"),CoopNexWorldgenData.differences(random.json(),new CoopNexWorldgenData(other,original.quests(),true).json()));
        other=new LinkedHashMap<>(original.fields());other.put("homeworldAllowNeighbors",0L);
        assertEquals(List.of("母星选择"),CoopNexWorldgenData.differences(original.json(),new CoopNexWorldgenData(other,original.quests(),true).json()));
    }
    @Test void currentQuestSelectionChangesTheAdmissionDecisionWhileOldSwitchStillMatters() {
        var original=NexWorldgen300.profile();
        var changed=new CoopNexWorldgenData(original.fields(),Map.of("galatia",Map.of("academy",1L,"gates",1L)),true);
        assertEquals(List.of("剧情跳过选项"),CoopNexWorldgenData.differences(original.json(),changed.json()));
        var values=new LinkedHashMap<>(original.fields());values.put("skipStory",1L);
        assertEquals(List.of("旧版剧情跳过开关"),CoopNexWorldgenData.differences(original.json(),new CoopNexWorldgenData(values,original.quests(),true).json()));
    }
    @Test void orderedAndReorderedQuestFlagsRoundTripThroughTheActualWireFormat() {
        var data=NexWorldgen300.profile();
        assertEquals(data,CoopNexWorldgenData.decode(data.encode()));
        assertEquals(data,CoopNexWorldgenData.parse(data.json()));
        var reordered=new CoopNexWorldgenData(data.fields(),Map.of("galatia",new LinkedHashMap<>(Map.of("gates",1L,"academy",0L))),true);
        assertEquals(data.json(),reordered.json());
        var noScenario=NexWorldgen300.fields();noScenario.put("startScenario","");
        assertEquals(data.json(),new CoopNexWorldgenData(noScenario,data.quests(),true).json());
    }
    @Test void legacyMissingAndCorruptRecordsHaveDistinctSemanticsAndNeverReadCurrentDefaults() {
        Map<String,Object> saved=new LinkedHashMap<>();
        SectorAPI sector=(SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class<?>[]{SectorAPI.class},
                (p,m,a)->m.getName().equals("getPersistentData")?saved:coop.testing.ProxyDefaults.defaultValue(m.getReturnType()));
        assertEquals(CoopNexWorldgenData.LEGACY,CoopNexWorldgenProfile.handshakeValue(sector));
        saved.put(CoopNexWorldgenProfile.KEY,CoopNexCommandLedger.json(NexWorldgen300.fields()));
        String legacy=CoopNexWorldgenProfile.handshakeValue(sector);
        assertFalse(CoopNexWorldgenData.parse(legacy).questsRecorded());
        assertTrue(CoopNexWorldgenData.differences(legacy,NexWorldgen300.profile().json()).isEmpty());
        assertFalse(saved.containsKey(CoopNexWorldgenProfile.PROFILE_KEY));
        saved.put(CoopNexWorldgenProfile.PROFILE_KEY,"broken");
        assertEquals(CoopNexWorldgenData.INVALID,CoopNexWorldgenProfile.handshakeValue(sector));
        assertFalse(CoopNexWorldgenData.differences(CoopNexWorldgenData.INVALID,CoopNexWorldgenData.INVALID).isEmpty());
        assertFalse(CoopNexWorldgenData.differences(CoopNexWorldgenData.LEGACY,"broken").isEmpty());
    }
    @Test void configurationMismatchUsesSpecificSettingsTextAndPreservesRealFileFailures() {
        String key=CoopNexWorldgenData.MANIFEST_KEY;var original=NexWorldgen300.profile();
        var values=NexWorldgen300.fields();values.put("prismMarketPresent",0L);
        var changed=new CoopNexWorldgenData(values,original.quests(),true);
        var left=manifest(Map.of(key,original.json(),CoopNexWorldgenProfile.CHECKSUM_KEY,"old-a"));
        var right=manifest(Map.of(key,changed.json(),CoopNexWorldgenProfile.CHECKSUM_KEY,"old-b"));
        String diff=CoopHandshakeDiff.compare(left,right).toDisplayString();
        assertTrue(diff.contains("棱镜自由港"));
        var row=CoopDesyncReason.classify(diff,CoopDesyncReason.Source.HANDSHAKE).modRows().get(0);
        assertEquals(CoopDesyncReason.ModVerdict.CREATION_SETTINGS_DIFFER,row.verdict());
        assertFalse(row.remedyText(CoopConnectionRole.GUEST).contains("重新安装"));
        var same=manifest(Map.of(key,original.json(),CoopNexWorldgenProfile.CHECKSUM_KEY,"old-b"));
        assertTrue(CoopHandshakeDiff.compare(left,same).isEmpty());
        var broken=manifest(Map.of(key,changed.json(),"mod_info.json","other-file"));
        var source=manifest(Map.of(key,original.json(),"mod_info.json","file"));
        var reason=CoopDesyncReason.classify(CoopHandshakeDiff.compare(source,broken).toDisplayString(),CoopDesyncReason.Source.HANDSHAKE);
        assertEquals(CoopDesyncReason.ModVerdict.CONTENT_DIFFERS,reason.modRows().get(0).verdict());
    }
    @Test void malformedTypesEnumsAndOversizedPayloadsAreRejected() {
        var fields=NexWorldgen300.fields();fields.put("corvusMode",2L);
        assertThrows(IllegalArgumentException.class,()->new CoopNexWorldgenData(fields,Map.of(),true));
        var other=NexWorldgen300.fields();other.put("startRelationsMode","OTHER");
        assertThrows(IllegalArgumentException.class,()->new CoopNexWorldgenData(other,Map.of(),true));
        assertThrows(IllegalArgumentException.class,()->CoopNexWorldgenData.decode("a".repeat(40000)));
        assertThrows(IllegalArgumentException.class,()->CoopNexWorldgenData.parse("{}"));
    }
    static CoopHandshakeManifest manifest(Map<String,String> checksums) {
        return new CoopHandshakeManifest("0.98a-RC8","0.2.100","fixture",List.of(new CoopHandshakeManifest.ModEntry("nexerelin","Nexerelin","0.12.2d","0.98a-RC8","mods/Nexerelin",List.of(),checksums)));
    }
}
