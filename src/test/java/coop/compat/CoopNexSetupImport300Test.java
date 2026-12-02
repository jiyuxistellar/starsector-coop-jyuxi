package coop.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import coop.config.CoopNexWorldgenData;
import coop.testing.NexWorldgen300;
import exerelin.campaign.ExerelinSetupData.HomeworldPickMode;
import exerelin.campaign.ExerelinSetupData.StartRelationsMode;
import exerelin.campaign.questskip.QuestChainSkipEntry;
import exerelin.campaign.questskip.QuestSkipEntry;
import exerelin.campaign.questskip.QuestSkipPlugin;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopNexSetupImport300Test {
    SettingsAPI previousSettings;
    List<? extends QuestChainSkipEntry> previousEntries;
    Set<String> previousSkipped;
    @BeforeEach void before(){
        previousSettings=Global.getSettings();Global.setSettings(coop.testing.ApiProxies.whiteSettings());
        previousEntries=QuestChainSkipEntry.entries;
        previousSkipped=new LinkedHashSet<>(QuestChainSkipEntry.skippedQuestsFromFile);
    }
    @AfterEach void after(){QuestChainSkipEntry.entries=previousEntries;QuestChainSkipEntry.skippedQuestsFromFile.clear();QuestChainSkipEntry.skippedQuestsFromFile.addAll(previousSkipped);Global.setSettings(previousSettings);}

    /** Public fields use the same descriptors as the supplied optional API. Personal values differ. */
    public static final class Setup {
        public int numSystems=16,numPlanets=36,numStations=12,maxPlanetsPerSystem=3,maxMarketsPerSystem=4;
        public int randomColonies=0,randomColoniesMaxSize=4,procGenColonySizeOffset=0;
        public Map<String,Boolean> factions=new HashMap<>(Map.of("hegemony",true,"pirates",true));
        public boolean corvusMode=true,respawnFactions=false,onlyRespawnStartingFactions=false;
        public boolean randomStartRelationships=false,randomStartRelationshipsPirate=false;
        public StartRelationsMode startRelationsMode=StartRelationsMode.DEFAULT;
        public boolean applyStartRelationsModeToPirates=false;
        public HomeworldPickMode homeworldPickMode=HomeworldPickMode.ANY;
        public boolean homeworldAllowNeighbors=true,easyMode=false,hardMode=false,prismMarketPresent=true;
        public boolean randomAntiochEnabled=true,useFactionWeights=true,randomFactionWeights=false,skipStory=false;
        public String startScenario=null;
        public boolean spacerObligation=true,enableStipend=false,randomStartLocation=true;
        public int enableCarePackage=0,dModLevel=3;
    }
    static final Set<String> FACTIONS=Set.of("hegemony","pirates");
    static final CoopNexSetupImport.MenuActions MENU=new CoopNexSetupImport.MenuActions(){
        public void selectScenario(String id){}
        public void refresh(){}
    };
    static QuestChainSkipEntry chain(){
        var chain=new QuestChainSkipEntry("galatia","Galatia","image","0");
        chain.quests.add(new QuestSkipEntry("academy","Academy",chain));
        chain.quests.add(new QuestSkipEntry("gates","Gates",chain));
        return chain;
    }
    static QuestSkipPlugin plugin(AtomicInteger enabled,boolean fail,boolean byDefault){
        return (QuestSkipPlugin)Proxy.newProxyInstance(QuestSkipPlugin.class.getClassLoader(),new Class<?>[]{QuestSkipPlugin.class},(p,m,a)->{
            if(m.getName().equals("onEnabled")){enabled.incrementAndGet();if(fail)throw new IllegalStateException("native option failure");}
            if(m.getName().equals("shouldEnableByDefault"))return byDefault;
            return coop.testing.ProxyDefaults.defaultValue(m.getReturnType());
        });
    }
    @Test void realNexQuestEntriesUseNativeCallbacksAndPreservePersonalChoices() throws Exception {
        var setup=new Setup();var chain=chain();var calls=new AtomicInteger();
        chain.quests.get(1).plugin=plugin(calls,false,false);
        var fields=NexWorldgen300.fields();fields.put("respawnFactions",1L);fields.put("prismMarketPresent",0L);
        var wanted=new CoopNexWorldgenData(fields,NexWorldgen300.profile().quests(),true);
        CoopNexSetupImport.apply(setup,List.of(chain),wanted,FACTIONS,MENU);
        assertTrue(setup.respawnFactions);assertFalse(setup.prismMarketPresent);
        assertEquals(1,calls.get());assertTrue(chain.quests.get(1).isEnabled);
        assertTrue(setup.spacerObligation);assertFalse(setup.enableStipend);assertTrue(setup.randomStartLocation);
        assertEquals(0,setup.enableCarePackage);assertEquals(3,setup.dModLevel);
        CoopNexSetupImport.apply(setup,List.of(chain),wanted,FACTIONS,MENU);
        assertEquals(1,calls.get(),"reapplying at Continue must not repeat native enabled callbacks");
        QuestChainSkipEntry.entries=List.of(chain);
        assertEquals(wanted.quests(),CoopNexWorldgenProfile.captureQuests());
    }
    @Test void unknownFactionOrQuestIsRejectedBeforeAnyLocalMutation() {
        var setup=new Setup();var chain=chain();var fields=NexWorldgen300.fields();
        fields.put("respawnFactions",1L);fields.put("factions",Map.of("unknown",1L));
        var faction=new CoopNexWorldgenData(fields,NexWorldgen300.profile().quests(),true);
        assertThrows(IllegalArgumentException.class,()->CoopNexSetupImport.apply(setup,List.of(chain),faction,FACTIONS,MENU));
        assertFalse(setup.respawnFactions);assertTrue(setup.prismMarketPresent);
        var quests=new CoopNexWorldgenData(NexWorldgen300.fields(),Map.of("galatia",Map.of("missing",1L)),true);
        assertThrows(IllegalArgumentException.class,()->CoopNexSetupImport.apply(setup,List.of(chain),quests,FACTIONS,MENU));
        assertFalse(chain.quests.get(0).isEnabled);assertFalse(chain.quests.get(1).isEnabled);
    }
    @Test void nativeCallbackFailureRestoresFieldsAndQuestFlags() {
        var setup=new Setup();var chain=chain();chain.quests.get(1).plugin=plugin(new AtomicInteger(),true,false);
        var fields=NexWorldgen300.fields();fields.put("respawnFactions",1L);fields.put("prismMarketPresent",0L);
        var wanted=new CoopNexWorldgenData(fields,NexWorldgen300.profile().quests(),true);
        assertThrows(IllegalStateException.class,()->CoopNexSetupImport.apply(setup,List.of(chain),wanted,FACTIONS,MENU));
        assertFalse(setup.respawnFactions);assertTrue(setup.prismMarketPresent);
        assertFalse(chain.quests.get(0).isEnabled);assertFalse(chain.quests.get(1).isEnabled);
    }
    @Test void nativeDefaultResetAndInvitationReapplyKeepTheirOwnQuestSemantics() throws Exception {
        var setup=new Setup();var chain=chain();var enabled=new AtomicInteger();
        chain.quests.get(0).plugin=plugin(enabled,false,true);
        QuestChainSkipEntry.entries=List.of(chain);
        CoopNexSetupImport.apply(setup,List.of(chain),NexWorldgen300.profile(),FACTIONS,MENU);
        QuestChainSkipEntry.resetEnabledEntries();
        assertTrue(chain.quests.get(0).isEnabled,"native defaults may enable a quest by default");
        assertFalse(chain.quests.get(1).isEnabled);
        CoopNexSetupImport.apply(new Setup(),List.of(chain),NexWorldgen300.profile(),FACTIONS,MENU);
        assertFalse(chain.quests.get(0).isEnabled);assertTrue(chain.quests.get(1).isEnabled);
    }
    @Test void oldProfileDoesNotInventOrOverwriteUnknownQuestChoices() throws Exception {
        var setup=new Setup();var chain=chain();chain.quests.get(0).isEnabled=true;
        var old=new CoopNexWorldgenData(NexWorldgen300.fields(),Map.of(),false);
        CoopNexSetupImport.apply(setup,List.of(chain),old,FACTIONS,MENU);
        assertTrue(chain.quests.get(0).isEnabled);assertFalse(chain.quests.get(1).isEnabled);
    }
    @Test void missingQuestPreventsScenarioCallbackAndMenuFailureRestoresAllSharedFields() throws Exception {
        var setup=new Setup();var chain=chain();var fields=NexWorldgen300.fields();
        fields.put("startScenario","derelict_empire_v2");
        var selected=new AtomicInteger();var refreshed=new AtomicInteger();
        var menu=new CoopNexSetupImport.MenuActions(){
            public void selectScenario(String id){selected.incrementAndGet();setup.randomColonies=12;setup.numSystems=999;setup.startScenario=id;}
            public void refresh(){if(refreshed.incrementAndGet()==1)throw new IllegalStateException("menu refresh failed");}
        };
        var unknown=new CoopNexWorldgenData(fields,Map.of("galatia",Map.of("missing",1L)),true);
        assertThrows(IllegalArgumentException.class,()->CoopNexSetupImport.apply(setup,List.of(chain),unknown,FACTIONS,menu));
        assertEquals(0,selected.get());assertEquals(0,setup.randomColonies);assertNull(setup.startScenario);
        var wanted=new CoopNexWorldgenData(fields,NexWorldgen300.profile().quests(),true);
        assertThrows(IllegalStateException.class,()->CoopNexSetupImport.apply(setup,List.of(chain),wanted,FACTIONS,menu));
        assertEquals(1,selected.get());assertEquals(2,refreshed.get());
        assertEquals(0,setup.randomColonies);assertEquals(16,setup.numSystems);assertNull(setup.startScenario);
        assertFalse(chain.quests.get(0).isEnabled);assertFalse(chain.quests.get(1).isEnabled);
    }
    @Test void nativeRandomFactionAbsenceIsPreservedAndLocalRandomChoicesCanBeReplaced() throws Exception {
        var setup=new Setup();var chain=chain();var fields=NexWorldgen300.fields();
        fields.put("factions",Map.of("pirates",1L));
        var random=new CoopNexWorldgenData(fields,NexWorldgen300.profile().quests(),true);
        CoopNexSetupImport.apply(setup,List.of(chain),random,FACTIONS,MENU);
        assertFalse(setup.factions.containsKey("hegemony"),"an absent faction key is the native random selection");
        CoopNexSetupImport.apply(setup,List.of(chain),NexWorldgen300.profile(),FACTIONS,MENU);
        assertEquals(Map.of("hegemony",true,"pirates",true),setup.factions);
    }
    @Test void newAuditedCallsExistOnTheSuppliedNexApi() throws Exception {
        var loader=getClass().getClassLoader();
        var defaults=Class.forName("com.fs.starfarer.api.impl.campaign.rulecmd.newgame.NGCGetExerelinDefaults",false,loader);
        assertTrue(CoopNexPublicAccess.has(defaults,true,"loadMemoryKeysAndMisc",com.fs.starfarer.api.campaign.rules.MemoryAPI.class));
        var scenarios=Class.forName("com.fs.starfarer.api.impl.campaign.rulecmd.newgame.Nex_NGCCustomScenario",false,loader);
        assertTrue(CoopNexPublicAccess.has(scenarios,true,"selectScenario",com.fs.starfarer.api.campaign.InteractionDialogAPI.class,com.fs.starfarer.api.campaign.rules.MemoryAPI.class,String.class));
        assertTrue(CoopNexPublicAccess.has(QuestChainSkipEntry.class,true,"getEntries"));
        assertTrue(CoopNexPublicAccess.has(QuestSkipEntry.class,false,"setEnabled",boolean.class));
        var config=Class.forName("exerelin.utilities.NexConfig",false,loader);
        assertTrue(CoopNexPublicAccess.has(config,true,"getFactions",boolean.class,boolean.class,boolean.class));
    }
}
