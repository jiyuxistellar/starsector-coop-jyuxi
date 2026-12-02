package coop.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.characters.CharacterCreationData;
import coop.config.CoopNexWorldgenData;
import coop.config.CoopOptionsRegistry;
import coop.config.CoopOptionsStore;
import coop.testing.ApiProxies;
import coop.testing.NexWorldgen300;
import coop.testing.ProxyDefaults;
import exerelin.campaign.ExerelinSetupData;
import exerelin.campaign.questskip.QuestChainSkipEntry;
import exerelin.utilities.NexConfig;
import exerelin.utilities.NexFactionConfig;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Optional extension to the minimal 301 baseline: public import plus native menu/file behavior. */
class CoopNexVersion301ImportTest {
    private static final List<String> PROPERTIES=List.of(
            CoopOptionsRegistry.HOST_PORT,CoopOptionsRegistry.CONNECT_HOST,CoopOptionsRegistry.CONNECT_PORT,
            CoopOptionsRegistry.PORT_MAPPING,CoopOptionsRegistry.RECONNECT_GRACE_SECONDS,
            CoopOptionsRegistry.PASSWORD,CoopOptionsRegistry.MAX_GUESTS,CoopOptionsRegistry.NEW_GAME_SEED,
            CoopOptionsRegistry.SECTOR_SIZE,CoopOptionsRegistry.SECTOR_AGE,CoopOptionsRegistry.EXPECTED_CAMPAIGN_ID,
            CoopNexWorldgenData.OPTION,CoopNexWorldgenData.IDENTITY_OPTION);

    @Test
    void actualInvitationImportUsesNativeFieldsQuestsMenuAndPersistenceOnAuditedVersions() throws Exception {
        SettingsAPI oldSettings=Global.getSettings();
        SectorAPI oldSector=Global.getSector();
        Map<String,String> oldProperties=new LinkedHashMap<>();
        PROPERTIES.forEach(key->oldProperties.put(key,System.getProperty(key)));
        String[] version={"0.12.2d"};
        AtomicReference<JSONObject> file=new AtomicReference<>();
        AtomicInteger writes=new AtomicInteger();
        SettingsAPI delegate=CoopNexVersion301Test.settings(version);
        SettingsAPI settings=(SettingsAPI)Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(),new Class<?>[]{SettingsAPI.class},(p,m,a)-> {
            if(m.getName().equals("writeJSONToCommon")&&a[0].equals(ExerelinSetupData.SAVE_FILE_PATH)) {
                file.set(new JSONObject(a[1].toString()));writes.incrementAndGet();return null;
            }
            if(m.getName().equals("readJSONFromCommon")&&a[0].equals(ExerelinSetupData.SAVE_FILE_PATH))return new JSONObject(file.get().toString());
            return m.invoke(delegate,a);
        });
        Map<String,Object> saved=new LinkedHashMap<>();
        Global.setSettings(settings);
        Global.setSector(CoopNexVersion301Test.sector(saved));
        List<NexFactionConfig> oldConfigs=NexConfig.exerelinFactionConfigs;
        NexFactionConfig oldDefault=NexConfig.defaultConfig;
        List<? extends QuestChainSkipEntry> oldEntries=QuestChainSkipEntry.entries;
        Set<String> oldSkipped=new LinkedHashSet<>(QuestChainSkipEntry.skippedQuestsFromFile);
        Field singleton=ExerelinSetupData.class.getDeclaredField("instance");
        singleton.setAccessible(true);
        Object oldSetup=singleton.get(null);
        try {
            NexConfig.exerelinFactionConfigs=new ArrayList<>();
            if(NexConfig.defaultConfig==null)NexConfig.defaultConfig=new NexFactionConfig("neutral");
            guestLaunch();
            for(String installed:List.of("0.12.2D","0.12.2d","0.12.2e","0.12.2","0.12.3")) {
                version[0]=installed;
                for(boolean fixed:List.of(true,false)) {
                    CoopNexWorldgenData wanted=distinctProfile(fixed);
                    System.setProperty(CoopNexWorldgenData.OPTION,wanted.encode());
                    CoopOptionsStore.system().reload();
                    ExerelinSetupData target=new ExerelinSetupData();
                    // Native fixed-mode import deliberately preserves hidden random parameters.
                    // Seed those parameters to the invitation so the final full 26-field record
                    // is comparable; 300's tests separately cover the hidden-parameter semantics.
                    Map<String,Object> hidden=new LinkedHashMap<>(wanted.fields());
                    hidden.keySet().removeAll(wanted.effectiveFields().keySet());
                    CoopNexVersion301Test.setNativeFields(target,hidden);
                    target.corvusMode=!fixed;
                    target.factions=new LinkedHashMap<>(Map.of("hegemony",true,"pirates",true));
                    target.spacerObligation=true;target.enableStipend=false;target.randomStartLocation=true;
                    target.enableCarePackage=0;target.dModLevel=3;
                    singleton.set(null,target);
                    var chain=CoopNexSetupImport300Test.chain();
                    chain.quests.get(0).isEnabled=true;
                    QuestChainSkipEntry.entries=List.of(chain);
                    Map<String,Object> memoryValues=new LinkedHashMap<>();
                    AtomicReference<String> difficulty=new AtomicReference<>();
                    CharacterCreationData character=(CharacterCreationData)Proxy.newProxyInstance(
                            CharacterCreationData.class.getClassLoader(),new Class<?>[]{CharacterCreationData.class},(p,m,a)-> {
                                if(m.getName().equals("setDifficulty"))difficulty.set((String)a[0]);
                                return ProxyDefaults.defaultValue(m.getReturnType());
                            });
                    memoryValues.put("$characterData",character);
                    String before=readNativeFields(target);
                    boolean audited=installed.equalsIgnoreCase("0.12.2d");
                    boolean baselineFault=Boolean.getBoolean("coop301.expectBaselineFault")&&installed.equals("0.12.2d");
                    if(!audited||baselineFault) {
                        assertThrows(IllegalArgumentException.class,()->CoopNexSetupImport.applyInvitation(null,ApiProxies.memory(memoryValues)),installed);
                        assertEquals(before,readNativeFields(target),"rejected versions must not mutate native setup");
                        assertTrue(chain.quests.get(0).isEnabled);assertFalse(chain.quests.get(1).isEnabled);
                        assertEquals(Set.of("$characterData"),memoryValues.keySet());
                        continue;
                    }
                    assertTrue(CoopNexSetupImport.applyInvitation(null,ApiProxies.memory(memoryValues)),installed);
                    assertEquals(CoopNexWorldgenProfile.canonical(wanted.fields()),readNativeFields(target),installed);
                    assertEquals(wanted.quests(),CoopNexWorldgenProfile.captureQuests());
                    assertEquals(fixed,memoryValues.get("$corvusMode"));
                    assertEquals(23,memoryValues.get("$numSystems"));
                    assertEquals(ExerelinSetupData.StartRelationsMode.RANDOM,memoryValues.get("$startRelationsMode"));
                    assertEquals("easy",difficulty.get());
                    assertTrue(target.spacerObligation);assertFalse(target.enableStipend);assertTrue(target.randomStartLocation);
                    assertEquals(0,target.enableCarePackage);assertEquals(3,target.dModLevel);

                    saved.clear();
                    CoopNexWorldgenProfile.captureNewCampaign();
                    assertEquals(wanted,CoopNexWorldgenData.parse((String)saved.get(CoopNexWorldgenProfile.PROFILE_KEY)));

                    // Exercise the native file implementation. Its documented NO_SAVE_FIELDS
                    // omit legacy transient switches; Coop's full record above must still include them.
                    writes.set(0);file.set(null);
                    ExerelinSetupData.writeToFile();
                    assertEquals(1,writes.get(),"native writer must actually produce a file");
                    singleton.set(null,new ExerelinSetupData());
                    ExerelinSetupData.readFromFile();
                    var loaded=ExerelinSetupData.getInstance();
                    for(String name:CoopNexWorldgenData.FIELDS) {
                        if(ExerelinSetupData.NO_SAVE_FIELDS.contains(name))continue;
                        Object nativeValue=ExerelinSetupData.class.getField(name).get(loaded);
                        assertEquals(wanted.fields().get(name),CoopNexWorldgenProfile.normalize(nativeValue),installed+" native file field "+name);
                    }
                }
            }
        } finally {
            singleton.set(null,oldSetup);
            QuestChainSkipEntry.entries=oldEntries;
            QuestChainSkipEntry.skippedQuestsFromFile.clear();QuestChainSkipEntry.skippedQuestsFromFile.addAll(oldSkipped);
            NexConfig.exerelinFactionConfigs=oldConfigs;NexConfig.defaultConfig=oldDefault;
            for(var entry:oldProperties.entrySet()) {
                if(entry.getValue()==null)System.clearProperty(entry.getKey());else System.setProperty(entry.getKey(),entry.getValue());
            }
            Global.setSettings(oldSettings);Global.setSector(oldSector);
            CoopOptionsStore.system().reload();
        }
    }

    private static void guestLaunch() {
        System.setProperty(CoopOptionsRegistry.HOST_PORT,"");
        System.setProperty(CoopOptionsRegistry.CONNECT_HOST,"127.0.0.1");
        System.setProperty(CoopOptionsRegistry.CONNECT_PORT,"7777");
        System.setProperty(CoopOptionsRegistry.PORT_MAPPING,"off");
        System.setProperty(CoopOptionsRegistry.RECONNECT_GRACE_SECONDS,"60");
        System.setProperty(CoopOptionsRegistry.PASSWORD,"");
        System.setProperty(CoopOptionsRegistry.MAX_GUESTS,"3");
        System.setProperty(CoopOptionsRegistry.NEW_GAME_SEED,"MN-301");
        System.setProperty(CoopOptionsRegistry.SECTOR_SIZE,"normal");
        System.setProperty(CoopOptionsRegistry.SECTOR_AGE,"mixed");
        System.setProperty(CoopOptionsRegistry.EXPECTED_CAMPAIGN_ID,"");
        System.setProperty(CoopNexWorldgenData.IDENTITY_OPTION,CoopNexWorldgenData.identity("MN-301","normal","mixed",""));
    }

    private static CoopNexWorldgenData distinctProfile(boolean fixed) {
        var fields=NexWorldgen300.fields();
        fields.put("corvusMode",fixed?1L:0L);
        fields.put("numSystems",23L);fields.put("numPlanets",57L);fields.put("numStations",19L);
        fields.put("maxPlanetsPerSystem",4L);fields.put("maxMarketsPerSystem",6L);
        fields.put("randomColonies",2L);fields.put("randomColoniesMaxSize",6L);fields.put("procGenColonySizeOffset",1L);
        // Native readFromFile overlays saved faction keys on defaults; retain independent here
        // so this file round trip measures missing values rather than that intentional merge.
        fields.put("factions",Map.of("hegemony",1L,"pirates",0L,"independent",1L));
        fields.put("respawnFactions",1L);fields.put("onlyRespawnStartingFactions",1L);
        fields.put("randomStartRelationships",1L);fields.put("randomStartRelationshipsPirate",1L);
        fields.put("startRelationsMode","RANDOM");fields.put("applyStartRelationsModeToPirates",1L);
        fields.put("homeworldPickMode","NON_CORE");fields.put("homeworldAllowNeighbors",0L);
        fields.put("easyMode",1L);fields.put("prismMarketPresent",0L);fields.put("randomAntiochEnabled",0L);
        fields.put("useFactionWeights",0L);fields.put("randomFactionWeights",1L);fields.put("skipStory",1L);
        return new CoopNexWorldgenData(fields,NexWorldgen300.profile().quests(),true);
    }

    private static String readNativeFields(ExerelinSetupData setup) throws Exception {
        Map<String,Object> fields=new LinkedHashMap<>();
        for(String name:CoopNexWorldgenData.FIELDS)fields.put(name,ExerelinSetupData.class.getField(name).get(setup));
        return CoopNexWorldgenProfile.canonical(fields);
    }
}
