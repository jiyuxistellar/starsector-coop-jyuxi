package coop.time;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_FactionDirectory;
import com.fs.starfarer.api.util.Misc;
import exerelin.campaign.SectorManager;
import exerelin.utilities.NexConfig;
import exerelin.utilities.NexFactionConfig;
import java.awt.Color;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Collectors;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static coop.time.CoopD11CCNativeMarketMemoryTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Real supplied Memory.advance and Nex_FactionDirectory listGroups/listFactions execute.
 * The renderer/engine singleton is an isolated shell, matching the prior audited memory fixtures.
 * This is an established native rules-page boundary, not a graphical game or four-process claim.
 * Baseline selects only reportedDirectoryClickReproducesFailureOnUnchanged302AndSurvivesFix with
 * -Dcoop303.expectBaselineFault=true. Candidate runs all methods without that property.
 */
class CoopNexDirectoryMemory303Test {
    static final String KEY="$nex_factionDirectoryGroups";
    @TempDir static Path nativeRoot;
    static URLClassLoader nativeLoader;
    static Class<?> engineType;
    static Object engine;
    SectorAPI oldSector;
    SettingsAPI oldSettings;
    List<NexFactionConfig> oldConfigs;
    NexFactionConfig oldDefault;
    final Map<String,Object> persistent=new LinkedHashMap<>();
    final Set<Object> options=new LinkedHashSet<>();
    final Set<Object> escape=new LinkedHashSet<>();
    final List<String> trace=new ArrayList<>();
    MemoryAPI local;
    RuleBasedInteractionDialogPluginImpl page;
    SectorAPI sector;
    InteractionDialogAPI dialog,current;
    SectorEntityToken target;
    final CoopMarketDialogMemory protection=new CoopMarketDialogMemory();

    @BeforeAll static void nativeRuntime()throws Exception {
        Path core=Path.of("offline-deps/starsector-core").toAbsolutePath();
        Path engineSource=nativeRoot.resolve("com/fs/starfarer/campaign/CampaignEngine.java");Files.createDirectories(engineSource.getParent());
        Files.writeString(engineSource,"package com.fs.starfarer.campaign; public class CampaignEngine {private static final CampaignEngine INSTANCE=new CampaignEngine(); private boolean paused; private final CampaignClock clock=new CampaignClock(); public static CampaignEngine getInstance(){return INSTANCE;} public boolean isPaused(){return paused;} public void setPaused(boolean b){paused=b;} public CampaignClock getClock(){return clock;} }");
        Path settingsSource=nativeRoot.resolve("com/fs/starfarer/settings/StarfarerSettings.java");Files.createDirectories(settingsSource.getParent());
        Files.writeString(settingsSource,"package com.fs.starfarer.settings; public class StarfarerSettings {public static org.json.JSONObject OÖ0000() throws org.json.JSONException {return new org.json.JSONObject().put(\"ruleCommandPackages\",new org.json.JSONArray().put(\"com.fs.starfarer.api.impl.campaign.rulecmd\"));} }");
        String cp=java.util.stream.Stream.of("starfarer.api.jar","starfarer_obf.jar","json.jar","lwjgl_util.jar").map(core::resolve).map(Object::toString).collect(Collectors.joining(java.io.File.pathSeparator));
        CoopNativeFixtureCompiler297.compile(nativeRoot,cp,engineSource,settingsSource);
        nativeLoader=new URLClassLoader(new URL[]{nativeRoot.toUri().toURL(),core.resolve("starfarer_obf.jar").toUri().toURL()},CoopNexDirectoryMemory303Test.class.getClassLoader()){
            @Override protected Class<?> loadClass(String name,boolean resolve)throws ClassNotFoundException {
                synchronized(getClassLoadingLock(name)) {
                    boolean own=name.startsWith("com.fs.starfarer.campaign.rules.")||name.equals("com.fs.starfarer.campaign.CampaignEngine")||name.equals("com.fs.starfarer.campaign.CampaignClock")||name.equals("com.fs.starfarer.settings.StarfarerSettings");
                    Class<?> c=findLoadedClass(name);if(c==null)c=own?findClass(name):super.loadClass(name,false);if(resolve)resolveClass(c);return c;
                }
            }
        };
        engineType=Class.forName("com.fs.starfarer.campaign.CampaignEngine",true,nativeLoader);engine=engineType.getMethod("getInstance").invoke(null);
    }
    @AfterAll static void closeNativeRuntime()throws Exception {if(nativeLoader!=null)nativeLoader.close();}
    static MemoryAPI memory()throws Exception{return (MemoryAPI)Class.forName("com.fs.starfarer.campaign.rules.Memory",true,nativeLoader).getConstructor().newInstance();}
    static void pause(boolean value)throws Exception {engineType.getMethod("setPaused",boolean.class).invoke(engine,value);}

    @BeforeEach void setup()throws Exception {
        oldSector=Global.getSector();oldSettings=Global.getSettings();
        var mods=api(ModManagerAPI.class,(m,a)->m.equals("isModEnabled")?Set.of("nexerelin","lw_lazylib","MagicLib").contains(a[0]):null);
        var settings=api(SettingsAPI.class,(m,a)->switch(m){
            case "getModManager"->mods;
            case "getColor"->Color.WHITE;
            case "getString"->a[a.length-1].toString();
            case "getInt"->1000;
            case "getMergedJSONForMod"->a[0].equals("exerelin_config.json")?new JSONObject().put("builtInFactions",new JSONArray().put("neutral")):new JSONObject();
            case "getMergedSpreadsheetDataForMod"->new JSONArray();
            default->null;
        });Global.setSettings(settings);
        local=memory();
        var faction=api(FactionAPI.class,(m,a)->switch(m){case "getId"->"independent";case "getDisplayName","getDisplayNameLong"->"Independent fixture";case "getBaseUIColor"->Color.WHITE;default->null;});
        var market=api(MarketAPI.class,(m,a)->switch(m){case "getId"->"fixture-market";case "getFactionId"->"independent";default->null;});
        var economy=api(EconomyAPI.class,(m,a)->m.equals("getMarketsCopy")?List.of(market):null);
        var intel=api(IntelManagerAPI.class,(m,a)->null);
        var listeners=api(ListenerManagerAPI.class,(m,a)->null);
        target=api(SectorEntityToken.class,(m,a)->switch(m){case "getId"->"fixture-market-planet";case "getMemory","getMemoryWithoutUpdate"->local;case "getMarket"->market;case "getFaction"->faction;default->null;});
        page=new RuleBasedInteractionDialogPluginImpl(){@Override public Map<String,MemoryAPI> getMemoryMap(){return Map.of(MemKeys.LOCAL,local);}};
        var panel=api(OptionPanelAPI.class,(m,a)->switch(m){
            case "clearOptions"->{options.clear();escape.clear();trace.add("clear");yield null;}
            case "addOption"->{options.add(a[1]);trace.add("add:"+a[1]);yield null;}
            case "setShortcut"->{if(((Integer)a[1])==1)escape.add(a[0]);yield null;}
            case "hasOption"->options.contains(a[0]);
            default->null;
        });
        dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->page;case "getInteractionTarget"->target;case "getOptionPanel"->panel;default->null;});current=dialog;
        var ui=api(CampaignUIAPI.class,(m,a)->switch(m){case "getCurrentInteractionDialog"->current;case "isShowingDialog"->current!=null;default->null;});
        sector=api(SectorAPI.class,(m,a)->switch(m){case "getCampaignUI"->ui;case "getPersistentData"->persistent;case "getAllFactions"->List.of(faction);case "getFaction","getPlayerFaction"->faction;case "getEconomy"->economy;case "getIntelManager"->intel;case "getListenerManager"->listeners;default->null;});Global.setSector(sector);
        oldConfigs=NexConfig.exerelinFactionConfigs;oldDefault=NexConfig.defaultConfig;
        NexConfig.exerelinFactionConfigs=new ArrayList<>();if(NexConfig.defaultConfig==null)NexConfig.defaultConfig=new NexFactionConfig("neutral");
        SectorManager.create();pause(false);
    }
    @AfterEach void cleanup(){
        protection.release();NexConfig.exerelinFactionConfigs=oldConfigs;NexConfig.defaultConfig=oldDefault;
        Global.setSector(oldSector);Global.setSettings(oldSettings);coop.ui.CoopSessionIntelFeed.uninstall();
    }
    void openGroups(){
        assertTrue(new Nex_FactionDirectory().execute("fixtureDirectory",dialog,Misc.tokenize("listGroups"),Map.of(MemKeys.LOCAL,local)));
        assertTrue(local.contains(KEY));assertTrue(local.getExpire(KEY)==0f||local.getExpire(KEY)==-1f);
        assertTrue(options.contains("nex_factionDirectoryList_1"));assertTrue(escape.contains("exerelinMarketSpecial"));
    }
    void chooseGroup(){
        local.set("$option","nex_factionDirectoryList_1",0f);
        assertTrue(new Nex_FactionDirectory().execute("fixtureDirectory",dialog,Misc.tokenize("listFactions"),Map.of(MemKeys.LOCAL,local)));
    }
    void assertNativeFactionPage(){
        assertTrue(options.contains(Nex_FactionDirectory.PRINT_FACTION_OPTION_PREFIX+"independent"),"actual native faction entry ID");
        assertTrue(options.contains("nex_factionDirectoryMain"));assertTrue(escape.contains("nex_factionDirectoryMain"));
    }
    @Test void reportedDirectoryClickReproducesFailureOnUnchanged302AndSurvivesFix()throws Exception {
        openGroups();Object groups=local.get(KEY);protection.tick(sector);pause(false);local.advance(.016f);
        if(Boolean.getBoolean("coop303.expectBaselineFault")) {
            assertFalse(local.contains(KEY));assertThrows(NullPointerException.class,this::chooseGroup);
            assertTrue(options.isEmpty(),"native clears every option before failing, reproducing the trapped page");
            assertTrue(escape.isEmpty(),"native return/ESC is added only after the failing lookup");
        }else {
            assertSame(groups,local.get(KEY));chooseGroup();assertNativeFactionPage();
            openGroups();protection.tick(sector);local.advance(.016f);chooseGroup();assertNativeFactionPage();
        }
    }
    @Test void directoryProtectionDoesNotRetainUnrelatedOrPositiveTimers()throws Exception {
        openGroups();local.set("$nex_factionDirectoryUnrelated",true,0f);local.set("$worldTimer",true,.001f);
        protection.tick(sector);local.advance(1f);
        assertTrue(local.contains(KEY));assertFalse(local.contains("$nex_factionDirectoryUnrelated"));assertFalse(local.contains("$worldTimer"));
        chooseGroup();assertNativeFactionPage();
    }
    @Test void unsetReplacementAndNewPositiveExpiryAreNeverResurrected()throws Exception {
        openGroups();protection.tick(sector);local.unset(KEY);protection.tick(sector);protection.release();assertFalse(local.contains(KEY));
        openGroups();protection.tick(sector);var permanent=new ArrayList<>();local.set(KEY,permanent);protection.tick(sector);protection.release();
        assertSame(permanent,local.get(KEY));assertEquals(-1f,local.getExpire(KEY));
        local.unset(KEY);openGroups();protection.tick(sector);local.expire(KEY,.001f);protection.tick(sector);protection.release();assertEquals(.001f,local.getExpire(KEY));
    }
    @Test void equalButDistinctGroupReplacementRetainsItsPermanentLifetime()throws Exception {
        openGroups();protection.tick(sector);
        var prior=(List<?>)local.get(KEY);var replacement=new ArrayList<>(prior);
        assertEquals(prior,replacement);assertNotSame(prior,replacement);
        local.set(KEY,replacement);protection.tick(sector);protection.release();
        assertSame(replacement,local.get(KEY));assertEquals(-1f,local.getExpire(KEY));
        local.advance(.016f);assertSame(replacement,local.get(KEY));
    }
    @Test void saveFailureAndSuccessRestoreOnlyTheSameCurrentDirectoryScope()throws Exception {
        for(int result=0;result<2;result++){
            openGroups();Object groups=local.get(KEY);protection.tick(sector);assertEquals(-1f,local.getExpire(KEY));
            protection.beforeSave();assertEquals(0f,local.getExpire(KEY));protection.tick(sector);assertEquals(0f,local.getExpire(KEY));
            protection.afterSave(sector);assertSame(groups,local.get(KEY));assertEquals(-1f,local.getExpire(KEY));
            chooseGroup();assertNativeFactionPage();protection.release();assertEquals(0f,local.getExpire(KEY));
        }
    }
    @Test void leavingTheDialogReleasesTheNativeZeroLifetime()throws Exception {
        openGroups();protection.tick(sector);assertEquals(-1f,local.getExpire(KEY));
        current=null;protection.tick(sector);assertEquals(0f,local.getExpire(KEY));local.advance(.016f);assertFalse(local.contains(KEY));
    }
}
