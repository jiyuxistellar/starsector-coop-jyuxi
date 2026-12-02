package coop.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.config.CoopNexWorldgenData;
import coop.testing.NexWorldgen300;
import coop.testing.ProxyDefaults;
import exerelin.campaign.ExerelinSetupData;
import exerelin.campaign.questskip.QuestChainSkipEntry;
import exerelin.utilities.NexConfig;
import exerelin.utilities.NexFactionConfig;
import java.awt.Color;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Uses the actual optional Nex classes and the real public capture entry point. Run in a fresh
 * test JVM with the audited C jar, then with the audited D jar replacing C on the classpath.
 * The ModManager proxy advertises each exact version; it does not replace any optional class.
 * With the unmodified 0.2.100 final Coop jar, set -Dcoop301.expectBaselineFault=true:
 * C is captured, while D silently has no saved creation profile in either sector mode.
 * No reference to the new version helper is allowed here, so the same test compiles on 0.2.100.
 */
class CoopNexVersion301Test {
    @Test
    void actualCaptureHonorsAuditedVersionsAndPreservesTheNativeSectorMode() throws Exception {
        SettingsAPI oldSettings=Global.getSettings();
        SectorAPI oldSector=Global.getSector();
        Map<String,Object> saved=new LinkedHashMap<>();
        String[] version={"0.12.2d"};
        Global.setSettings(settings(version));
        Global.setSector(sector(saved));
        // Initialize native config only after the controlled engine settings are installed.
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
            for(String installed:List.of("0.12.2D","0.12.2d","0.12.2e","0.12.2","0.12.3")) {
                version[0]=installed;
                for(boolean fixed:List.of(true,false)) {
                    saved.clear();
                    ExerelinSetupData nativeSetup=new ExerelinSetupData();
                    Map<String,Object> fields=NexWorldgen300.fields();
                    fields.put("corvusMode",fixed?1L:0L);
                    setNativeFields(nativeSetup,fields);
                    singleton.set(null,nativeSetup);
                    var chain=CoopNexSetupImport300Test.chain();
                    chain.quests.get(1).isEnabled=true;
                    QuestChainSkipEntry.entries=List.of(chain);
                    CoopNexWorldgenProfile.captureNewCampaign();
                    boolean audited=installed.equalsIgnoreCase("0.12.2d");
                    boolean baselineFault=Boolean.getBoolean("coop301.expectBaselineFault")&&installed.equals("0.12.2d");
                    if(!audited||baselineFault) {
                        assertFalse(saved.containsKey(CoopNexWorldgenProfile.KEY),installed+" legacy profile");
                        assertFalse(saved.containsKey(CoopNexWorldgenProfile.PROFILE_KEY),installed+" full profile");
                        assertEquals(CoopNexWorldgenData.LEGACY,CoopNexWorldgenProfile.handshakeValue(Global.getSector()));
                        if(baselineFault)System.out.println("301 BASELINE FAULT: Nex "+installed+", corvusMode="+fixed+", creation profile missing");
                    } else {
                        var expected=new CoopNexWorldgenData(fields,NexWorldgen300.profile().quests(),true);
                        assertEquals(expected,CoopNexWorldgenData.parse((String)saved.get(CoopNexWorldgenProfile.PROFILE_KEY)),installed);
                        assertEquals(CoopNexWorldgenProfile.canonical(fields),saved.get(CoopNexWorldgenProfile.KEY));
                        assertEquals(expected.json(),CoopNexWorldgenProfile.handshakeValue(Global.getSector()));
                        assertEquals(fixed?1L:0L,expected.fields().get("corvusMode"));
                    }
                }
            }
        } finally {
            singleton.set(null,oldSetup);
            QuestChainSkipEntry.entries=oldEntries;
            QuestChainSkipEntry.skippedQuestsFromFile.clear();
            QuestChainSkipEntry.skippedQuestsFromFile.addAll(oldSkipped);
            NexConfig.exerelinFactionConfigs=oldConfigs;
            NexConfig.defaultConfig=oldDefault;
            Global.setSettings(oldSettings);
            Global.setSector(oldSector);
        }
    }

    @SuppressWarnings({"rawtypes","unchecked"})
    static void setNativeFields(ExerelinSetupData setup,Map<String,Object> fields) throws Exception {
        for(var entry:fields.entrySet()) {
            Field field=ExerelinSetupData.class.getField(entry.getKey());
            Object current=field.get(setup),value=entry.getValue();
            if(current instanceof Boolean)value=value.equals(1L);
            else if(current instanceof Integer)value=Math.toIntExact((Long)value);
            else if(current instanceof Enum<?> option)value=Enum.valueOf(option.getDeclaringClass(),(String)value);
            else if(current instanceof Map<?,?>) {
                Map<String,Boolean> factions=new LinkedHashMap<>();
                ((Map<String,Object>)value).forEach((id,enabled)->factions.put(id,enabled.equals(1L)));
                value=factions;
            } else if(value.equals("<unset>"))value=null;
            field.set(setup,value);
        }
    }

    static SettingsAPI settings(String[] version) {
        ModSpecAPI spec=proxy(ModSpecAPI.class,(m,a)->m.equals("getVersion")?version[0]:null);
        ModManagerAPI mods=proxy(ModManagerAPI.class,(m,a)->switch(m) {
            case "isModEnabled" -> Set.of("nexerelin","lw_lazylib","MagicLib").contains(a[0]);
            case "getModSpec" -> spec;
            default -> null;
        });
        return proxy(SettingsAPI.class,(m,a)->switch(m) {
            case "getModManager" -> mods;
            case "getScriptClassLoader" -> CoopNexVersion301Test.class.getClassLoader();
            case "getColor" -> Color.WHITE;
            case "getString" -> a[a.length-1].toString();
            case "getInt" -> 1000;
            case "getMergedJSONForMod" -> a[0].equals("exerelin_config.json")
                    ?new JSONObject().put("builtInFactions",new JSONArray().put("neutral"))
                    :a[0].equals("data/config/exerelin/customScenarios.json")
                    ?new JSONObject().put("scenarios",new JSONArray()):new JSONObject();
            case "getMergedSpreadsheetDataForMod" -> new JSONArray();
            default -> null;
        });
    }

    static SectorAPI sector(Map<String,Object> saved) {
        FactionAPI faction=proxy(FactionAPI.class,(m,a)->m.equals("getId")?"neutral":null);
        return proxy(SectorAPI.class,(m,a)->switch(m) {
            case "getPersistentData" -> saved;
            case "getFaction" -> faction;
            case "getAllFactions" -> List.of();
            default -> null;
        });
    }

    private interface Answer { Object answer(String method,Object[] arguments) throws Exception; }
    @SuppressWarnings("unchecked")
    private static <T>T proxy(Class<T> type,Answer answer) {
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)-> {
            if(m.getName().equals("equals"))return p==a[0];
            if(m.getName().equals("hashCode"))return System.identityHashCode(p);
            if(m.getName().equals("toString"))return "301 "+type.getSimpleName();
            Object value=answer.answer(m.getName(),a==null?new Object[0]:a);
            return value!=null?value:ProxyDefaults.defaultValue(m.getReturnType());
        });
    }
}
