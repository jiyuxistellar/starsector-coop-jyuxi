package coop.time;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty.DifficultyChoice;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static coop.time.CoopD11CCNativeMarketMemoryTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Native BarCMD/rules writes -> PreFleetControl -> real Memory.advance -> pump protection.
 * Native bounty accept remains inherited all the way through real Intel/script registration.
 * Campaign rendering, generated bounty fleets and transport are explicit fixture boundaries.
 */
class CoopBarInputMemory312Test {
    @TempDir static Path runtime;
    SectorAPI oldSector;SettingsAPI oldSettings;FactoryAPI oldFactory;
    @BeforeAll static void startRuntime() throws Exception {
        CoopBarReturnMemory297Test.nativeRoot=runtime.resolve("bar");
        CoopBarReturnMemory297Test.nativeRuntime();
    }
    @AfterAll static void stopRuntime() throws Exception {CoopBarReturnMemory297Test.closeNativeRuntime();}
    @BeforeEach void before(){oldSector=Global.getSector();oldSettings=Global.getSettings();oldFactory=Global.getFactory();Global.setSettings(coop.testing.ApiProxies.whiteSettings());}
    @AfterEach void after(){Global.setSector(oldSector);Global.setSettings(oldSettings);Global.setFactory(oldFactory);coop.ui.CoopSessionIntelFeed.uninstall();}

    static void rule(CoopBarReturnMemory297Test.View v,String statement) throws Exception {
        var type=Class.forName("com.fs.starfarer.campaign.rules.oOOO",true,CoopBarReturnMemory297Test.nativeLoader);
        Object expression=type.getConstructor(String.class).newInstance(statement);
        type.getMethod("execute",String.class,InteractionDialogAPI.class,Map.class).invoke(expression,"native312",v.dialog,v.map);
    }
    /** Mirrors current native input order without an early hand-written protection tick. */
    static void nativeInput(CoopBarReturnMemory297Test.View v,String id,String difficulty) throws Exception {
        v.use();v.options.clear();v.options.add(id+"_showIntelBar");v.currentPlugin=v.bar;
        CoopBarReturnMemory297Test.pause(false);
        v.clock.processCampaignInputPreCore(List.of());
        assertFalse(CoopBarReturnMemory297Test.paused(),"unclassified native bar input keeps its existing pause");
        v.currentPlugin.optionSelected("原生任务详情",id+"_"+difficulty.toLowerCase(Locale.ROOT));
        rule(v,"$missionId = "+id);
        rule(v,"$"+id+"_difficulty = "+difficulty+" 0");
        assertEquals(difficulty,v.local.getString("$"+id+"_difficulty"));
        assertEquals(0f,v.local.getExpire("$"+id+"_difficulty"));
    }
    static void finishFrame(CoopBarReturnMemory297Test.View v) throws Exception {
        v.clock.processCampaignInputPreFleetControl(List.of());
        v.worldFrame(); // BaseLocation/entity memory runs before engine/Pump scripts.
        v.protection.tick(v.sector);
    }
    static void acceptAndVerify(CoopBarReturnMemory297Test.View v,String id,DifficultyChoice choice) {
        try(var accepted=new NativeBountyAcceptFixture(id,v.local)){
            accepted.bounty.accept(accepted.dialog,accepted.memoryMap);
            assertSame(accepted.alternatives.get(choice),accepted.notifiedData);
            assertEquals(BaseCustomBounty.Stage.BOUNTY,accepted.bounty.getCurrentStage());
            assertEquals(List.of(accepted.bounty),accepted.intel);
            assertEquals(List.of(accepted.bounty),accepted.scripts);
            assertEquals(accepted.alternatives.get(choice).baseReward,accepted.bounty.getCreditsReward());
            assertTrue(accepted.generatorAlternativesReleased());
            assertTrue(accepted.fleetMemory.get(choice).containsKey("$"+id+"_target"));
            assertEquals(2,accepted.effects.stream().filter(s->s.startsWith("abort:")).count());
            assertTrue(accepted.effects.indexOf("creator.accepted:"+choice)<accepted.effects.indexOf("intel.add"));
            assertTrue(accepted.effects.indexOf("intel.add")<accepted.effects.indexOf("script.add"));
        }
    }
    @TestFactory Stream<DynamicTest> firstUnclassifiedNativeInputKeepsRealBountyAcceptance(){
        var tests=new ArrayList<DynamicTest>();
        for(int players:List.of(2,3,4))for(String id:List.of("ucb","mcb"))for(var choice:DifficultyChoice.values()){
            tests.add(DynamicTest.dynamicTest(players+"p host native "+id+" "+choice,()->{
                var room=new CoopBarReturnMemory297Test.Room(players);
                try(var v=new CoopBarReturnMemory297Test.View(room.host,true,true)){
                    nativeInput(v,id,choice.name());finishFrame(v);
                    acceptAndVerify(v,id,choice); // Actual111 reaches native Enum.valueOf(null) here.
                    v.returnTask();
                }
            }));
        }
        return tests.stream();
    }

    static void establish(CoopBarReturnMemory297Test.View v,String id) throws Exception {
        nativeInput(v,id,"HIGH");v.protection.tick(v.sector);
    }
    @TestFactory Stream<DynamicTest> selectionLeaseRespectsNativeOwnershipAndMutations(){
        var tests=new ArrayList<DynamicTest>();
        for(String mode:List.of("unset","positive","replacement","invalid-value","wrong-task","task-switch","local-switch","target-switch","dialog-switch","consumed-return","save-same","save-task-switch","world-scope")){
            tests.add(DynamicTest.dynamicTest("selection "+mode,()->{
                var room=new CoopBarReturnMemory297Test.Room(2);
                try(var v=new CoopBarReturnMemory297Test.View(room.host,true,true)){
                    establish(v,"ucb");String key="$ucb_difficulty";MemoryAPI local=v.local;
                    switch(mode){
                        case "unset"->{local.unset(key);v.protection.tick(v.sector);assertFalse(local.contains(key));}
                        case "positive"->{local.set(key,"HIGH",.1f);v.protection.tick(v.sector);assertTrue(local.getExpire(key)>0f);}
                        case "replacement"->{local.set(key,"LOW",0f);v.protection.tick(v.sector);v.worldFrame();assertEquals("LOW",local.getString(key));}
                        case "invalid-value"->{local.set(key,"INVALID",0f);v.protection.tick(v.sector);v.worldFrame();assertFalse(local.contains(key));}
                        case "wrong-task"->{local.set("$missionId","ddro");local.set(key,"HIGH",0f);v.protection.tick(v.sector);v.worldFrame();assertFalse(local.contains(key));}
                        case "task-switch"->{local.set("$missionId","mcb");local.set("$mcb_difficulty","NORMAL",0f);v.protection.tick(v.sector);assertEquals(0f,local.getExpire(key));v.worldFrame();assertFalse(local.contains(key));assertEquals("NORMAL",local.getString("$mcb_difficulty"));}
                        case "local-switch"->{var next=CoopBarReturnMemory297Test.memory();next.set("$missionId","mcb");next.set("$mcb_difficulty","LOW",0f);v.map.put("local",next);v.protection.tick(v.sector);assertEquals(0f,local.getExpire(key));assertEquals(-1f,next.getExpire("$mcb_difficulty"));}
                        case "target-switch"->{v.target=api(SectorEntityToken.class,(m,a)->m.equals("getId")?"new-target":null);v.protection.tick(v.sector);assertEquals(0f,local.getExpire(key));v.worldFrame();assertFalse(local.contains(key));}
                        case "dialog-switch"->{v.currentDialog=null;v.protection.tick(v.sector);assertEquals(0f,local.getExpire(key));v.currentDialog=v.dialog;v.protection.tick(v.sector);v.worldFrame();assertFalse(local.contains(key),"retired return command cannot reopen the old task lease");}
                        case "consumed-return"->{v.selected().unset("$BarCMD");v.protection.tick(v.sector);assertEquals(0f,local.getExpire(key));v.worldFrame();assertFalse(local.contains(key));assertFalse(v.selected().contains("$BarCMD"));}
                        case "save-same"->{v.protection.beforeSave();assertEquals(0f,local.getExpire(key));v.protection.tick(v.sector);assertEquals(0f,local.getExpire(key));v.protection.afterSave(v.sector);assertEquals(-1f,local.getExpire(key));v.worldFrame();assertEquals("HIGH",local.getString(key));}
                        case "save-task-switch"->{v.protection.beforeSave();local.set("$missionId","mcb");v.protection.afterSave(v.sector);v.worldFrame();assertFalse(local.contains(key));}
                        case "world-scope"->{v.world.set(key,"HIGH",0f);v.protection.tick(v.sector);v.world.advance(.016f);assertFalse(v.world.contains(key));assertEquals("HIGH",local.getString(key));}
                        default->throw new AssertionError(mode);
                    }
                }
            }));
        }
        return tests.stream();
    }

    @Test void noPrivatePausePhaseProtectsWithoutReadingOrWritingPausePolicy(){
        var reads=new AtomicInteger();var writes=new AtomicInteger();var protects=new AtomicInteger();
        var sector=api(SectorAPI.class,(m,a)->switch(m){case "isPaused"->{reads.incrementAndGet();yield true;}case "setPaused"->{writes.incrementAndGet();yield null;}default->null;});
        var clock=new CoopHostMarketUiClock(()->true,()->{throw new AssertionError("world policy must remain unread");},protects::incrementAndGet);
        clock.finishInput(sector);assertEquals(1,protects.get());assertEquals(0,reads.get());assertEquals(0,writes.get());
    }
    @Test void explicitlyDisabledListenerDoesNotRepinAndCanBeEnabledAgain() throws Exception {
        var room=new CoopBarReturnMemory297Test.Room(2);
        try(var v=new CoopBarReturnMemory297Test.View(room.host,true,true)){
            var registrations=new ArrayList<String>();
            var listeners=api(ListenerManagerAPI.class,(m,a)->{if(m.equals("addListener")||m.equals("removeListener"))registrations.add(m);return null;});
            var sector=api(SectorAPI.class,(m,a)->switch(m){case "getListenerManager"->listeners;case "getCampaignUI"->v.sector.getCampaignUI();default->null;});
            var clock=new CoopHostMarketUiClock(()->true,()->{throw new AssertionError("no private phase");},()->v.protection.tick(sector));
            clock.sync(sector,true);clock.sync(sector,false);v.protection.release();v.local.set("$menuState","main",0f);
            clock.finishInput(sector);assertEquals(0f,v.local.getExpire("$menuState"),"a captured old PreFleet callback must not restore a released lease");
            assertEquals(List.of("addListener","removeListener"),registrations);
            clock.sync(sector,true);clock.finishInput(sector);assertEquals(-1f,v.local.getExpire("$menuState"));
            assertEquals(List.of("addListener","removeListener","addListener"),registrations);clock.sync(sector,false);
        }
    }
    @Test void inactiveAndMissingSectorDoNotRequestProtection(){
        var calls=new AtomicInteger();var clock=new CoopHostMarketUiClock(()->false,()->{throw new AssertionError();},calls::incrementAndGet);
        clock.finishInput(api(SectorAPI.class,(m,a)->null));clock.finishInput(null);assertEquals(0,calls.get());
    }
    @Test void actualNexGroupsWrittenDuringNativeInputSurviveTheFirstWorldStep() throws Exception {
        CoopNexDirectoryMemory303Test.nativeRoot=runtime.resolve("nex");CoopNexDirectoryMemory303Test.nativeRuntime();
        var f=new CoopNexDirectoryMemory303Test();
        try{f.setup();var clock=new CoopHostMarketUiClock(()->true,()->{throw new AssertionError("directory is not trading");},()->f.protection.tick(f.sector));
            clock.processCampaignInputPreCore(List.of());f.openGroups();Object groups=f.local.get(CoopNexDirectoryMemory303Test.KEY);
            clock.processCampaignInputPreFleetControl(List.of());f.local.advance(.016f);f.protection.tick(f.sector);
            assertSame(groups,f.local.get(CoopNexDirectoryMemory303Test.KEY));f.chooseGroup();f.assertNativeFactionPage();
        }finally{f.cleanup();CoopNexDirectoryMemory303Test.closeNativeRuntime();}
    }
}
