package coop.time;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.util.Misc;
import coop.combat.CoopBattleBridge;
import coop.compat.CoopStationMarketDialog;
import coop.net.*;
import coop.session.*;
import coop.testing.RecordingNetService;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static coop.time.CoopD11CCNativeMarketMemoryTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Finite real Memory.advance / real BarCMD optionSelected and returnFromEvent composition.
 * The supplied boundary is an already established native BarCMD/market rules page; no random
 * mission generation, renderer, socket network, or four-process graphical acceptance is claimed.
 * Original RuleBased updateMemory and RulesAPI are observed API boundaries; BarCMD's actual
 * zero-timer write, plugin switch, return lookup/unset and returningFromEvent output all execute.
 */
class CoopBarReturnMemory297Test {
    static final String KEY="$BarCMD";
    static final Set<String> LEGACY=Set.of("$menuState","$tradeMode","$lastTradeMode");
    @TempDir static Path nativeRoot;
    static URLClassLoader nativeLoader;
    static Class<?> engineType;
    static Object engine;
    SectorAPI previousSector;
    SettingsAPI previousSettings;

    /** Same native Memory shell as CC, isolated so selecting both classes does not share/close
     * a loader or overwrite the other class's @TempDir/static lifecycle. */
    @BeforeAll static void nativeRuntime() throws Exception {
        Path core=Path.of("offline-deps/starsector-core").toAbsolutePath();
        Path engineSource=nativeRoot.resolve("com/fs/starfarer/campaign/CampaignEngine.java");
        Files.createDirectories(engineSource.getParent());
        Files.writeString(engineSource,"package com.fs.starfarer.campaign; public class CampaignEngine {private static final CampaignEngine INSTANCE=new CampaignEngine(); private boolean paused; private final CampaignClock clock=new CampaignClock(); public static CampaignEngine getInstance(){return INSTANCE;} public boolean isPaused(){return paused;} public void setPaused(boolean b){paused=b;} public CampaignClock getClock(){return clock;} }");
        Path settingsSource=nativeRoot.resolve("com/fs/starfarer/settings/StarfarerSettings.java");
        Files.createDirectories(settingsSource.getParent());
        Files.writeString(settingsSource,"package com.fs.starfarer.settings; public class StarfarerSettings {public static org.json.JSONObject OÖ0000() throws org.json.JSONException {return new org.json.JSONObject().put(\"ruleCommandPackages\",new org.json.JSONArray().put(\"com.fs.starfarer.api.impl.campaign.rulecmd\"));} }");
        String cp=Stream.of("starfarer.api.jar","starfarer_obf.jar","json.jar","lwjgl_util.jar")
                .map(core::resolve).map(Object::toString).collect(Collectors.joining(java.io.File.pathSeparator));
        CoopNativeFixtureCompiler297.compile(nativeRoot,cp,engineSource,settingsSource);
        nativeLoader=new URLClassLoader(new URL[]{nativeRoot.toUri().toURL(),core.resolve("starfarer_obf.jar").toUri().toURL()},CoopBarReturnMemory297Test.class.getClassLoader()){
            @Override protected Class<?> loadClass(String name,boolean resolve) throws ClassNotFoundException {
                synchronized(getClassLoadingLock(name)){
                    boolean own=name.startsWith("com.fs.starfarer.campaign.rules.")||name.equals("com.fs.starfarer.campaign.CampaignEngine")
                            ||name.equals("com.fs.starfarer.campaign.CampaignClock")||name.equals("com.fs.starfarer.settings.StarfarerSettings");
                    Class<?> c=findLoadedClass(name);if(c==null)c=own?findClass(name):super.loadClass(name,false);
                    if(resolve)resolveClass(c);return c;
                }
            }
        };
        engineType=Class.forName("com.fs.starfarer.campaign.CampaignEngine",true,nativeLoader);
        engine=engineType.getMethod("getInstance").invoke(null);
    }
    @AfterAll static void closeNativeRuntime() throws Exception {if(nativeLoader!=null)nativeLoader.close();}
    @BeforeEach void setup(){previousSector=Global.getSector();previousSettings=Global.getSettings();Global.setSettings(coop.testing.ApiProxies.whiteSettings());}
    @AfterEach void restore(){Global.setSector(previousSector);Global.setSettings(previousSettings);coop.ui.CoopSessionIntelFeed.uninstall();}
    static MemoryAPI memory() throws Exception {
        return (MemoryAPI)Class.forName("com.fs.starfarer.campaign.rules.Memory",true,nativeLoader).getConstructor().newInstance();
    }
    static void pause(boolean paused) throws Exception {engineType.getMethod("setPaused",boolean.class).invoke(engine,paused);}
    static boolean paused() throws Exception {return (boolean)engineType.getMethod("isPaused").invoke(engine);}

    /** Real authenticated session/seed-lock records; no socket traffic is synthesized. */
    static final class Room {
        final CoopSessionState host=new CoopSessionState();final List<CoopSessionState> players=new ArrayList<>();
        Room(int count){
            host.startHost("H");players.add(host);
            for(int seat=1;seat<count;seat++){
                var guest=new CoopSessionState();guest.startGuest(""+"HABC".charAt(seat));
                host.hostAcceptGuest(new CoopPlayerInfo(guest.localPlayerId(),guest.localName()),3);
                String session=host.hostAcceptHandshakeForPeer(guest.localPlayerId());
                var peer=host.peerRegistry().find(guest.localPlayerId()).orElseThrow();
                host.peerRegistry().recordSeedLock(guest.localPlayerId(),123,"seed","fingerprint");
                guest.guestAcceptLobby(host.provisionalLobbyId(),new CoopPlayerInfo(host.localPlayerId(),"H"));
                guest.guestAcceptHandshake(session,peer.peerSessionId());guest.recordSeedLock(123,"seed","fingerprint");players.add(guest);
            }
            host.recordSeedLock(123,"seed","fingerprint");
        }
    }
    static final class NativePage extends RuleBasedInteractionDialogPluginImpl {
        final Map<String,MemoryAPI> map;final List<String> trace;int updates;
        NativePage(Map<String,MemoryAPI> map,List<String> trace){this.map=map;this.trace=trace;}
        @Override public Map<String,MemoryAPI> getMemoryMap(){return map;}
        @Override public void updateMemory(){updates++;trace.add("updateMemory");}
    }
    /** Only installs the observed native object fields. All callbacks under test are inherited. */
    static final class NativeBar extends BarCMD {
        NativeBar(InteractionDialogAPI d,InteractionDialogPlugin original,Map<String,MemoryAPI> map){
            dialog=d;originalPlugin=original;memoryMap=map;entity=d.getInteractionTarget();
        }
    }
    static final class View implements AutoCloseable {
        final MemoryAPI local,entity,world;final Map<String,MemoryAPI> map=new LinkedHashMap<>();
        final List<String> trace=new ArrayList<>();final Set<Object> options=new LinkedHashSet<>();
        final AtomicBoolean active=new AtomicBoolean(true);final CoopMarketDialogMemory protection=new CoopMarketDialogMemory();
        final RecordingNetService net;final CoopBattleBridge bridge;
        final NativePage page;final InteractionDialogPlugin presentation;final InteractionDialogAPI dialog;final SectorAPI sector;
        final CoopHostMarketUiClock clock;final NativeBar bar;
        final Map<String,Object> saved=new LinkedHashMap<>();
        InteractionDialogPlugin currentPlugin;InteractionDialogAPI currentDialog;SectorEntityToken target;
        int clearedPeople,ruleLookups;boolean showedNull;
        View(CoopSessionState session,boolean useEntity,boolean wrapped) throws Exception {
            local=memory();entity=memory();world=memory();map.put("local",local);if(useEntity)map.put("entity",entity);
            local.set("$menuState","main",0f);local.set("$tradeMode","OPEN",0f);local.set("$lastTradeMode","OPEN",0f);
            page=new NativePage(map,trace);currentPlugin=page;
            var market=api(MarketAPI.class,(m,a)->m.equals("getId")?"jangala":null);
            target=api(SectorEntityToken.class,(m,a)->switch(m){
                case "getId"->"jangala";case "getMarket"->market;case "getMemoryWithoutUpdate"->useEntity?entity:local;
                case "setActivePerson"->{assertNull(a[0]);clearedPeople++;trace.add("clearActivePerson");yield null;}default->null;
            });
            var panel=api(OptionPanelAPI.class,(m,a)->switch(m){
                case "hasOption"->options.contains(a[0]);case "getSavedOptionList"->new ArrayList<>(options);
                case "clearOptions"->{options.clear();trace.add("clearOptions");yield null;}
                case "addOption"->{options.add(a[1]);trace.add("option:"+a[1]);yield null;}default->null;
            });options.add("marketOpenCoreUI");
            dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){
                case "getPlugin"->currentPlugin;
                case "setPlugin"->{currentPlugin=(InteractionDialogPlugin)a[0];showedNull|=currentPlugin==null;trace.add("plugin:"+(currentPlugin instanceof BarCMD?"bar":currentPlugin==null?"null":"rules"));yield null;}
                case "getInteractionTarget"->target;case "getOptionPanel"->panel;
                case "dismiss"->{currentDialog=null;yield null;}default->null;
            });currentDialog=dialog;
            var ui=api(CampaignUIAPI.class,(m,a)->switch(m){case "getCurrentInteractionDialog"->currentDialog;case "isShowingDialog"->currentDialog!=null;default->null;});
            var rules=api(RulesAPI.class,(m,a)->{
                if(m.equals("getBestMatching")){assertEquals("DialogOptionSelected",a[1]);assertSame(dialog,a[2]);assertSame(map,a[3]);ruleLookups++;trace.add("DialogOptionSelected");}
                return null; // Stable observed details-page boundary; random/generated rule text is outside this fixture.
            });
            sector=api(SectorAPI.class,(m,a)->switch(m){
                case "getCampaignUI"->ui;case "getMemoryWithoutUpdate"->world;case "getRules"->rules;case "getPersistentData"->saved;
                case "isPaused"->paused();case "setPaused"->{pause((boolean)a[0]);yield null;}default->null;
            });use();new PortsideBarData(); // A genuine native empty pool supports native abort/getWrapper iteration.
            net=new RecordingNetService(session.role());bridge=new CoopBattleBridge(net,session,()->1000L,new CoopSharedPauseCoordinator());
            presentation=wrapped?new CoopStationMarketDialog(page,bridge,dialog):page;currentPlugin=presentation;
            bar=new NativeBar(dialog,presentation,map);
            clock=new CoopHostMarketUiClock(active::get,()->false,()->protection.tick(active.get()?sector:null));
        }
        void use(){Global.setSector(sector);}
        MemoryAPI selected(){return map.containsKey("entity")?map.get("entity"):local;}
        /** Execute the real BarCMD callback from an established native command/page boundary.
         * It creates the return handle itself; the fixture never manually inserts a valid handle. */
        void openTask() throws Exception {
            use();pause(true);clock.applyWorldPause(sector,false);assertFalse(paused());assertFalse(selected().contains(KEY));
            clock.processCampaignInputPreCore(List.of());assertTrue(paused());
            bar.optionSelected("查看任务详情","hijack_lookBar");
            assertSame(bar,selected().get(KEY));assertEquals(0f,selected().getExpire(KEY));
            assertSame(presentation,currentPlugin);assertSame(map,currentPlugin.getMemoryMap());
            assertEquals("hijack_lookBar",local.get("$option"));assertEquals(1,ruleLookups);
            clock.processCampaignInputPreFleetControl(List.of());assertFalse(paused());
        }
        void worldFrame() throws Exception {use();pause(false);local.advance(.016f);entity.advance(.016f);}
        void returnTask(){
            use();trace.clear();int previousUpdates=page.updates,previousClears=clearedPeople;
            assertTrue(new BarCMD().execute("contact_declineBarNoContinue",dialog,Misc.tokenize("returnFromEvent true"),map));
            assertSame(bar,currentPlugin);assertFalse(showedNull);assertFalse(selected().contains(KEY));
            assertEquals(previousUpdates+1,page.updates);assertEquals(previousClears+1,clearedPeople);assertEquals(Set.of("barContinue"),options);
            assertEquals(List.of("plugin:bar","clearActivePerson","updateMemory","clearOptions","option:barContinue"),trace);
            protection.tick(sector);assertFalse(selected().contains(KEY),"native explicit unset must never be replayed");
            assertNoMissionOrRewardTraffic();
        }
        void assertNoMissionOrRewardTraffic(){
            assertTrue(net.sent.stream().noneMatch(m->m.type().name().startsWith("MISSION_CLAIM_")||m.type()==CoopMessages.Type.REWARD_POOL));
            assertFalse(saved.containsKey("coop.sharedRewardPools.v1"));
        }
        @Override public void close(){active.set(false);currentDialog=null;protection.release();clock.finishInput(sector);bridge.close();}
    }

    @TestFactory Collection<DynamicTest> actualNativeReturnSurvivesWorldFramesForEveryRoleAndMemoryScope(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(int seat=0;seat<count;seat++)for(boolean entity:List.of(false,true))for(boolean wrapped:List.of(false,true)){
            int size=count,who=seat;tests.add(DynamicTest.dynamicTest(size+"p "+"HABC".charAt(seat)+" entity="+entity+" marketWrapper="+wrapped,()->{
                var room=new Room(size);try(var v=new View(room.players.get(who),entity,wrapped)){
                    v.openTask();assertEquals(-1f,v.selected().getExpire(KEY));v.worldFrame();
                    assertSame(v.bar,v.selected().get(KEY));
                    for(String key:LEGACY)assertTrue(v.local.contains(key),"the existing LOCAL market whitelist remains protected: "+key);
                    v.returnTask();
                }
            }));
        }
        return tests;
    }

    @TestFactory Collection<DynamicTest> eachPlayersNativeReturnMemoryIsIndependent(){
        var tests=new ArrayList<DynamicTest>();for(int count:List.of(2,3,4)){int size=count;
            tests.add(DynamicTest.dynamicTest(size+"p independent native handles, consume each once",()->{
                var room=new Room(size);var views=new ArrayList<View>();try{
                    for(var player:room.players){var v=new View(player,true,true);views.add(v);v.openTask();v.worldFrame();}
                    for(int i=0;i<size;i++){
                        for(int j=i;j<size;j++)assertSame(views.get(j).bar,views.get(j).selected().get(KEY));
                        views.get(i).returnTask();
                        for(int j=i+1;j<size;j++)assertSame(views.get(j).bar,views.get(j).selected().get(KEY),"one player's return cannot consume another player's handle");
                    }
                    for(var v:views)v.assertNoMissionOrRewardTraffic();
                }finally{for(var v:views)v.close();}
            }));
        }return tests;
    }

    @Test void actualCurrentBarCallbackIsProtectedAtTheExistingWorldStepEntry() throws Exception {
        var room=new Room(2);try(var v=new View(room.host,true,true)){
            v.use();v.currentPlugin=v.bar;pause(true);
            assertFalse(CoopMarketTradePolicy.nativeMarketPlugin(v.currentPlugin),"BarCMD is not a RuleBased market plugin");
            v.clock.processCampaignInputPreCore(List.of());
            assertTrue(paused(),"unknown native bar input keeps its original pause; the clock must not guess a new policy");
            assertFalse(v.entity.contains(KEY));
            // Dispatch the actual current native plugin, not a detached callback on the page.
            v.currentPlugin.optionSelected("查看任务详情","hijack_lookBar");
            assertSame(v.presentation,v.currentPlugin);assertSame(v.bar,v.entity.get(KEY));assertEquals(0f,v.entity.getExpire(KEY));
            assertEquals(1,v.ruleLookups);assertSame(v.map,v.currentPlugin.getMemoryMap());
            // Existing NetPump/pause-coordinator entry invokes memory protection before the
            // engine's running world step, even when PreCore could not classify BarCMD.
            v.clock.applyWorldPause(v.sector,false);
            assertFalse(paused());assertEquals(-1f,v.entity.getExpire(KEY));
            v.worldFrame();assertSame(v.bar,v.entity.get(KEY));v.returnTask();
        }
    }

    @Test void unprotectedActualNativeZeroTimerReproducesTheNullPluginFailureBoundary() throws Exception {
        var room=new Room(2);try(var v=new View(room.host,true,false)){
            v.use();v.bar.optionSelected("查看任务详情","hijack_lookBar");assertSame(v.bar,v.entity.get(KEY));
            v.worldFrame();assertFalse(v.entity.contains(KEY));
            assertThrows(NullPointerException.class,()->new BarCMD().execute("contact_declineBarNoContinue",v.dialog,Misc.tokenize("returnFromEvent true"),v.map));
            assertNull(v.currentPlugin);assertTrue(v.showedNull);assertEquals(0,v.page.updates);
        }
    }

    @Test void entityScopeWinsEvenWhenLocalContainsAnotherRealNativeCommand() throws Exception {
        var room=new Room(2);try(var v=new View(room.host,true,false)){
            v.use();var localBar=new NativeBar(v.dialog,v.presentation,v.map);v.local.set(KEY,localBar,0f);
            v.openTask();v.worldFrame();assertSame(v.bar,v.entity.get(KEY));assertFalse(v.local.contains(KEY));v.returnTask();
        }
    }

    @TestFactory Collection<DynamicTest> invalidOrExplicitlyChangedHandlesAreNeverRestored(){
        var tests=new ArrayList<DynamicTest>();
        for(String kind:List.of("unset","opaque-replacement","different-map","positive-timer","non-bar-value")){
            tests.add(DynamicTest.dynamicTest(kind,()->{
                var room=new Room(2);try(var v=new View(room.host,true,false)){
                    v.openTask();Object replacement=null;
                    switch(kind){
                        case "unset"->v.entity.unset(KEY);
                        case "opaque-replacement","non-bar-value"->{replacement=new Object();v.entity.set(KEY,replacement,0f);}
                        case "different-map"->{replacement=new NativeBar(v.dialog,v.presentation,new LinkedHashMap<>(v.map));v.entity.set(KEY,replacement,0f);}
                        case "positive-timer"->{replacement=v.bar;v.entity.expire(KEY,.001f);}
                        default->throw new AssertionError(kind);
                    }
                    v.protection.tick(v.sector);
                    if(!kind.equals("unset")){assertSame(replacement,v.entity.get(KEY));assertTrue(v.entity.getExpire(KEY)>=0f);}
                    v.protection.release();if(!kind.equals("unset"))assertSame(replacement,v.entity.get(KEY));
                    v.use();pause(false);v.entity.advance(1f);v.protection.tick(v.sector);assertFalse(v.entity.contains(KEY));
                }
            }));
        }
        return tests;
    }

    @Test void sameEntityWithDifferentCurrentMapCannotBorrowAnOldCommandsOwnership() throws Exception {
        var room=new Room(2);try(var v=new View(room.host,true,false)){
            v.openTask();var nextMap=new LinkedHashMap<>(v.map);v.currentPlugin=new NativePage(nextMap,new ArrayList<>());
            v.protection.tick(v.sector);assertEquals(0f,v.entity.getExpire(KEY));v.worldFrame();assertFalse(v.entity.contains(KEY));
        }
    }

    @Test void aConsumedNativeCommandCanCreateAFreshHandleForTheNextTaskInTheSameDialog() throws Exception {
        var room=new Room(2);try(var v=new View(room.host,true,true)){
            v.openTask();v.worldFrame();v.returnTask();assertFalse(v.entity.contains(KEY));
            v.use();v.bar.optionSelected("查看下一个任务","hijack_lookBar");
            assertSame(v.bar,v.entity.get(KEY));assertEquals(0f,v.entity.getExpire(KEY));
            v.protection.tick(v.sector);assertEquals(-1f,v.entity.getExpire(KEY));v.worldFrame();v.returnTask();
            assertEquals(2,v.page.updates);assertEquals(2,v.ruleLookups);
        }
    }

    @Test void targetSwitchCannotReclaimTheSameStaleHandleOnTheFollowingTick() throws Exception {
        var room=new Room(2);try(var v=new View(room.host,true,false)){
            v.openTask();
            var market=api(MarketAPI.class,(m,a)->m.equals("getId")?"another-market":null);
            v.target=api(SectorEntityToken.class,(m,a)->m.equals("getMarket")?market:m.equals("getMemoryWithoutUpdate")?v.entity:null);
            // Deliberately leave the former map/handle visible for a second tick. A target
            // switch must not let an old native command acquire the new dialog ownership.
            v.protection.tick(v.sector);assertEquals(0f,v.entity.getExpire(KEY));
            v.protection.tick(v.sector);assertEquals(0f,v.entity.getExpire(KEY));
            v.worldFrame();assertFalse(v.entity.contains(KEY));
        }
    }

    @TestFactory Collection<DynamicTest> dialogAndTargetSwitchReleaseTheOldScopeWithoutResurrection(){
        var tests=new ArrayList<DynamicTest>();for(String kind:List.of("dialog","target","closed")){
            tests.add(DynamicTest.dynamicTest(kind,()->{
                var room=new Room(2);try(var v=new View(room.host,true,false)){
                    v.openTask();
                    if(kind.equals("dialog"))v.currentDialog=api(InteractionDialogAPI.class,(m,a)->null);
                    else if(kind.equals("closed"))v.currentDialog=null;
                    else {
                        var newLocal=memory();var newEntity=memory();
                        var market=api(MarketAPI.class,(m,a)->m.equals("getId")?"new-market":null);
                        v.target=api(SectorEntityToken.class,(m,a)->m.equals("getMarket")?market:m.equals("getMemoryWithoutUpdate")?newEntity:null);
                        // Native RuleBased changes target scopes by clearing/refilling its same map.
                        v.map.put("entity",newEntity);v.map.put("local",newLocal);
                    }
                    v.protection.tick(v.sector);assertEquals(0f,v.entity.getExpire(KEY));v.worldFrame();assertFalse(v.entity.contains(KEY));
                    v.protection.tick(v.sector);assertFalse(v.entity.contains(KEY));
                }
            }));
        }return tests;
    }

    @TestFactory Collection<DynamicTest> savingRestoresNativeExpiryAndRechecksTheCurrentHandle(){
        var tests=new ArrayList<DynamicTest>();for(String result:List.of("success","failure","consumed-during-save","positive-during-save","closed-during-save","target-during-save")){
            tests.add(DynamicTest.dynamicTest(result,()->{
                var room=new Room(2);try(var v=new View(room.host,true,true)){
                    v.openTask();v.protection.beforeSave();assertEquals(0f,v.entity.getExpire(KEY));
                    for(String key:LEGACY)assertEquals(0f,v.local.getExpire(key));
                    v.protection.tick(v.sector);assertEquals(0f,v.entity.getExpire(KEY),"the serialized save keeps vanilla TTL");
                    if(result.equals("consumed-during-save"))v.entity.unset(KEY);
                    if(result.equals("positive-during-save"))v.entity.expire(KEY,.1f);
                    if(result.equals("closed-during-save"))v.currentDialog=null;
                    if(result.equals("target-during-save")){
                        var market=api(MarketAPI.class,(m,a)->m.equals("getId")?"new-market-during-save":null);
                        v.target=api(SectorEntityToken.class,(m,a)->m.equals("getMarket")?market:m.equals("getMemoryWithoutUpdate")?v.entity:null);
                    }
                    // afterSave runs from the existing finally path on both success and failure.
                    v.protection.afterSave(v.sector);
                    if(result.equals("success")||result.equals("failure")){
                        assertSame(v.bar,v.entity.get(KEY));assertEquals(-1f,v.entity.getExpire(KEY));v.worldFrame();v.returnTask();
                    }else if(result.equals("consumed-during-save"))assertFalse(v.entity.contains(KEY));
                    else {assertTrue(v.entity.getExpire(KEY)>=0f);v.protection.tick(v.sector);assertTrue(v.entity.getExpire(KEY)>=0f);}
                }
            }));
        }return tests;
    }

    @Test void releaseCanProtectANewNativeCallbackWhileAnInactiveClockCannotRepinTheClosedSession() throws Exception {
        var room=new Room(2);try(var v=new View(room.host,true,false)){
            v.openTask();v.protection.release();assertEquals(0f,v.entity.getExpire(KEY));
            v.entity.unset(KEY);var next=new NativeBar(v.dialog,v.presentation,v.map);
            next.optionSelected("新一次合法酒馆查看","hijack_lookBar");v.protection.tick(v.sector);
            assertSame(next,v.entity.get(KEY));assertEquals(-1f,v.entity.getExpire(KEY),"release is reusable for a new native callback, not terminal close");
            v.active.set(false);v.protection.release();
            v.clock.processCampaignInputPreCore(List.of());v.clock.processCampaignInputPreFleetControl(List.of());
            v.clock.applyWorldPause(v.sector,false);assertEquals(0f,v.entity.getExpire(KEY));
            v.worldFrame();assertFalse(v.entity.contains(KEY));
            v.clock.applyWorldPause(v.sector,false);assertFalse(v.entity.contains(KEY));
        }
    }
}
