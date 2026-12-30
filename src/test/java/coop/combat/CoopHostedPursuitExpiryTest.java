package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.input.InputEventAPI;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.combat.CoopBattleTransition.Action.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopFreshPursuitInvitation297Test.*;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.input.Keyboard.KEY_G;

/** F38, D2 group 29. TCP goes down after START, before the first engine callback.
 * Use the real bridge and pursuit journal. Only RC8 and the transport are stand-ins. */
class CoopHostedPursuitExpiryTest {
    private final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
    private CombatEngineAPI previous;
    @BeforeEach void setup(){previous=Global.getCombatEngine();settings.setup();}
    @AfterEach void restore(){Global.setCombatEngine(previous);settings.reset();}

    private static void campaignExit(Host host,Stage stage)throws Exception{
        var cut=get(host.bridge,"cancelledDelegatedScene");
        assertTrue((boolean)get(cut,"callbackSeen"));assertFalse((boolean)get(cut,"returned"));
        assertTrue(host.bridge.needsOriginalSceneForSave());
        assertEquals(0,stage.finishCalls);
        Global.setCombatEngine(null);
        var old=Global.getSettings();var type=com.fs.starfarer.api.SettingsAPI.class;
        Global.setSettings(type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(),
                new Class<?>[]{type},(p,m,a)->m.getName().equals("getCurrentState")
                    ?com.fs.starfarer.api.GameState.CAMPAIGN:m.invoke(old,a))));
        stage.done=true;stage.released=true;host.currentBattle.set(null);host.current.set(null);
        call(host.bridge,"observeCancelledReturn",new Class<?>[]{com.fs.starfarer.api.campaign.SectorAPI.class},host.sector);
    }
    private static final class Scene {
        final CombatEngineAPI engine;
        boolean paused, panel=true, command, uiFailed;
        int ended, panelUnpauses, requests, lockedFrames;
        boolean absentUi, terminal, blind, delayed, afterFailure, transientFailure, hintFailure;
        final List<String> hints=new java.util.ArrayList<>();
        Scene(Host host,Stage stage) {
            var battle=host.currentBattle.get();
            var context=new BattleCreationContext(battle.getPlayerCombined(),FleetGoal.ATTACK,
                    battle.getNonPlayerCombined(),FleetGoal.ESCAPE);
            var data=new HashMap<String,Object>();
            var ui=api(CombatUIAPI.class,(m,a)->switch(m){
                case "isShowingDeploymentDialog"->{if(uiFailed)throw new IllegalStateException("overlay detached");yield panel;}
                case "isShowingCommandUI"->command;
                case "setDisablePlayerShipControlOneFrame"->{if(Boolean.TRUE.equals(a[0]))lockedFrames++;yield null;}
                case "addMessage"->{
                    if(hintFailure){hintFailure=false;throw new IllegalStateException("message UI detached");}
                    hints.add(Arrays.deepToString(a));yield null;
                }
                default->null;
            });
            engine=api(CombatEngineAPI.class,(m,a)->switch(m){
                case "getContext" -> context;
                case "isInCampaign" -> true;
                case "getCombatUI" -> absentUi?null:ui;
                case "isCombatOver" -> {
                    if(blind&&ended>0)throw new IllegalStateException("terminal flag unavailable");
                    yield !delayed&&terminal&&ended>0;
                }
                case "getShips" -> List.of();
                case "getCustomData" -> data;
                case "isPaused" -> paused;
                case "setPaused" -> {paused=(boolean)a[0];if((panel||command)&&!paused)panelUnpauses++;yield null;}
                case "endCombat" -> {assertNull(a[1],"no invented winner");requests++;
                    if(transientFailure&&requests==1)throw new IllegalStateException("before end");
                    ended++;
                    if(afterFailure&&requests==1)throw new IllegalStateException("after end");
                    yield null;}
                default -> null;
            });
        }
    }

    private static CoopHostedTransfer start(Host host,Stage stage,boolean guest) throws Exception {
        var room=host.room;
        String h=room.h.id(),a=room.a.id();
        host.sealPrior(stage,guest?a:h,Set.of(h,a));
        // At the boundary of the authenticated menu dispatch, before RC8 creates its scene.
        if(guest)set(call(host.bridge,"continuation",new Class<?>[0]),"dispatchVersion","G29|menu|PURSUE");
        assertTrue(host.bridge.onHostFleetEngageSelected(stage.dialog,"pursuit",OptionId.PURSUE,"FID"));
        var tx=(CoopHostedTransfer)get(host.bridge,"hostedTransfer");
        assertNotNull(tx);
        assertEquals(guest?a:h,tx.owner);
        assertTrue(tx.apply(room.h.session,room.h.net::isPeerConnected,host.model(),ACCEPT,a,"",2));
        assertTrue(tx.apply(room.h.session,room.h.net::isPeerConnected,host.model(),START,h,"",3));
        return tx;
    }

    @ParameterizedTest @ValueSource(ints={2,3})
    void cancelledSceneNeverPulsesUnpausedBeneathNativeDeployment(int seats) throws Exception {
        try(var room=new Rig(seats);var host=new Host(room,seats)){
            var stage=new Stage(host,"b290",false);
            start(host,stage,true);
            var scene=new Scene(host,stage);
            Global.setCombatEngine(scene.engine);
            var settings=Global.getSettings();
            var type=com.fs.starfarer.api.SettingsAPI.class;
            Global.setSettings(type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(),
                new Class<?>[]{type},(p,m,a)->m.getName().equals("getCurrentState")
                    ?com.fs.starfarer.api.GameState.COMBAT:m.invoke(settings,a))));
            var plugin=new CoopBattleStatusCombatPlugin();
            room.h.net.online=false;
            room.h.net.connected.clear();
            room.now.set(5);
            plugin.init(scene.engine);
            room.now.set(60_006);
            room.h.session.onChannelDisconnected();
            for(int i=0;i<5;i++){
                var click=input(0);
                plugin.processInputPreCoreControls(0f,List.of(click));
                plugin.advance(0f,List.of());
                assertTrue(click.isConsumed());
                assertTrue(scene.paused);
            }
            assertEquals(0,scene.panelUnpauses);
            scene.panel=false;
            plugin.advance(0f,List.of());
            assertFalse(scene.paused);
            assertEquals(1,scene.ended);
            assertFalse((boolean)get(get(host.bridge,"cancelledDelegatedScene"),"returned"));
            assertTrue(host.bridge.onSharedGuestSettlement(stage.dialog,api(EngagementResultAPI.class,(m,a)->null)));
            campaignExit(host,stage);
            assertTrue((boolean)get(get(host.bridge,"cancelledDelegatedScene"),"returned"));
        }
    }

    // The original native overlay is permanent. No input, synthetic dismissal, or return callback.
    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"2,deploy","3,deploy","2,command","3,command",
            "2,loss","3,loss","2,read","3,read","2,before","3,before","2,after","3,after",
            "2,hint","3,hint","2,pending","3,pending","2,blind","3,blind","2,delayed","3,delayed",
            "2,initialLoss","3,initialLoss","2,blindNormal","3,blindNormal"})
    void cancelledPanelWithoutAnyKeysNeverBecomesAReceipt(int seats,String path)throws Exception{
        try(var room=new Rig(seats);var host=new Host(room,seats)){
            var stage=new Stage(host,"b290",false);
            var tx=start(host,stage,true);var scene=new Scene(host,stage);
            scene.command=path.equals("command");scene.panel=!scene.command;
            scene.blind=path.equals("blind");scene.delayed=path.equals("delayed");
            scene.afterFailure=path.equals("after")||scene.blind||scene.delayed;scene.transientFailure=path.equals("before");
            scene.hintFailure=path.equals("hint");scene.terminal=!path.equals("pending");
            Global.setCombatEngine(scene.engine);
            var settings=Global.getSettings();var type=com.fs.starfarer.api.SettingsAPI.class;
            Global.setSettings(type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(),
                new Class<?>[]{type},(p,m,a)->m.getName().equals("getCurrentState")
                    ?com.fs.starfarer.api.GameState.COMBAT:m.invoke(settings,a))));
            var plugin=new CoopBattleStatusCombatPlugin();
            room.now.set(5);plugin.init(scene.engine);
            assertTrue(host.model().apply(ABORT,room.h.id(),"expired",300));
            scene.absentUi=path.equals("initialLoss");
            room.now.set(301);call(host.bridge,"captureCancelledUncommittedSharedScene",new Class<?>[0]);
            tx.cancel(tx.session,tx.child,"PREPARATION_EXPIRED");
            set(host.bridge,"hostedTransfer",null);
            var drains=new AtomicInteger();
            if(path.equals("blindNormal"))host.bridge.setCombatInboundDrainer(()->{
                assertTrue(host.bridge.connectionOnlyDrain());
                drains.incrementAndGet();
            });
            for(int i=0;i<120;i++){
                if(i==2)scene.blind=scene.delayed=false;
                if(path.equals("blindNormal"))scene.blind=i<2;
                room.now.set(305+(i<2?100L*i:1_100L*i));
                scene.absentUi=path.equals("loss")&&i%3==1;
                scene.uiFailed=path.equals("read")&&i%3==1;
                int previous=scene.lockedFrames;
                plugin.processInputPreCoreControls(0f,List.of());
                plugin.advance(.02f,List.of());
                if(path.equals("blindNormal"))assertEquals(i+1,drains.get(),"control drain missing");
                assertTrue(scene.paused,"a vanished UI is not evidence of a closed panel");
                assertTrue(host.bridge.needsOriginalSceneForSave());
                assertFalse((boolean)get(get(host.bridge,"cancelledDelegatedScene"),"returned"));
                assertTrue(CoopPursuitOrders.blocked(room.saved,tx.target));
                if(i>=2&&!scene.absentUi&&!scene.uiFailed)assertTrue(scene.lockedFrames>previous);
            }
            System.out.println("F38 NO_KEYS seats="+seats+" case="+path+" ui="+(scene.panel?"deployment":"command")
                    +" requests="+scene.requests+" endEffects="+scene.ended+" over="+scene.engine.isCombatOver()
                    +" frames=120 runningPulses="+scene.panelUnpauses+" hints="+scene.hints+" returned=false saveHeld=true");
            assertEquals(0,scene.panelUnpauses);
            assertEquals(1,scene.ended);assertEquals(scene.transientFailure?2:1,scene.requests);
            assertEquals(1,scene.hints.size());
            assertTrue(scene.hints.get(0).contains("Esc")&&scene.hints.get(0).contains(scene.command?"指挥":"部署"));
        }
    }

    @Test void resendLostStartOnlyToWaitingSeatAndNeverReopenParent() throws Exception {
        try(var r=new Rig(2);var h=new Host(r,2)) {
            var tx=start(h,new Stage(h,"b290",false),true);
            var old=Map.copyOf(CoopPursuitOrders.read(r.saved,tx.target,tx.parent));
            r.now.set(1646);
            r.h.net.wire.clear();
            h.bridge.replayConfirmedReturn("nonparticipant");
            assertTrue(r.h.net.wire.isEmpty());
            h.bridge.replayConfirmedReturn(r.a.id());
            assertEquals(1,CoopInvitationConsent294Test.actions(r.h,coop.net.CoopMessages.BattleTransitionAction.START));
            assertEquals(old,CoopPursuitOrders.read(r.saved,tx.target,tx.parent));
            assertTrue(tx.apply(r.h.session,r.h.net::isPeerConnected,h.model(),SCENE_READY,r.a.id(),"",1647));
            r.now.set(1648);
            h.bridge.replayConfirmedReturn(r.a.id());
            assertEquals(1,CoopInvitationConsent294Test.actions(r.h,coop.net.CoopMessages.BattleTransitionAction.START));
        }
    }

    @Test void rebuiltParentMenuCannotOfferAnotherChoiceDuringChildStart() throws Exception {
        try(var r=new Rig(2);var h=new Host(r,2)) {
            var first=new Stage(h,"b290",false);
            var tx=start(h,first,true);
            var same=new Stage(h,"b290",false);
            same.page.show(OptionId.AUTORESOLVE_PURSUE);
            var menu=(CoopEncounterContinuation)call(h.bridge,"continuation",new Class<?>[0]);
            assertFalse(menu.offerCopy(same.dialog,r.a.id()));
            assertFalse(menu.needsOriginalMenu());
            tx.cancel(r.h.session.sessionId(),tx.child,"PREPARATION_EXPIRED");
            assertFalse(menu.offerCopy(same.dialog,r.a.id()));
            var other=new Stage(h,"unrelated",false);
            other.page.show(OptionId.PURSUE,OptionId.LET_THEM_GO);
            assertTrue(menu.offerCopy(other.dialog,r.a.id()));
            assertTrue(menu.needsOriginalMenu());
        }
    }

    private static InputEventAPI input(int key) {
        var consumed=new AtomicBoolean();
        return api(InputEventAPI.class,(m,a)->switch(m){
            case "isMouseDownEvent" -> key==0;
            case "isKeyDownEvent" -> key!=0;
            case "isUnmodified" -> true;
            case "getEventValue" -> key;
            case "consume" -> {consumed.set(true);yield null;}
            case "isConsumed" -> consumed.get();
            default -> null;
        });
    }

    @ParameterizedTest @ValueSource(strings={"host","guest","lateInit","sceneReady","frameReset","writeFailure","preCore","combined"})
    void lostBeforeInitCannotRedeployAfterExpiry(String path) throws Exception {
        try(var room=new Rig(2);var host=new Host(room,2)) {
            var stage=new Stage(host,"b290",path.equals("combined"));
            var tx=start(host,stage,!path.equals("host"));
            var round=host.model();
            if(path.equals("sceneReady"))
                assertTrue(tx.apply(room.h.session,room.h.net::isPeerConnected,round,SCENE_READY,room.a.id(),"",4));
            var before=CoopPursuitOrders.read(room.saved,tx.target,tx.parent);
            var repairs=new AtomicInteger();
            boolean writeFailure=path.equals("writeFailure");
            tx.parentRepairs=()->{
                if(repairs.getAndIncrement()==0 && writeFailure)throw new IllegalStateException("receipt write interrupted");
            };
            var scene=new Scene(host,stage);
            Global.setCombatEngine(scene.engine);
            var plugin=new CoopBattleStatusCombatPlugin();
            room.h.net.online=false;
            room.h.net.connected.clear();
            room.now.set(5);
            if(path.equals("lateInit")){
                room.now.set(60_006);
                room.h.session.onChannelDisconnected();
            }
            if(!path.equals("preCore"))plugin.init(scene.engine);
            room.now.set(60_006);
            if(path.equals("frameReset")) {
                host.bridge.setCombatInboundDrainer(room.h.session::onChannelDisconnected);
                plugin.advance(0f,List.of());
            } else room.h.session.onChannelDisconnected();
            for(boolean panel:List.of(true,false,true)) {
                scene.panel=panel;
                var click=input(0);var reopen=input(KEY_G);
                plugin.processInputPreCoreControls(0f,List.of(click,reopen));
                plugin.advance(0f,List.of());
                assertTrue(click.isConsumed(),"expired deployment click");
                assertTrue(reopen.isConsumed(),"expired G shortcut");
            }
            assertEquals(CoopBattleTransition.Phase.ABORTED,round.phase());
            assertFalse(round.acceptedActions().containsKey(COMMIT));
            assertEquals(1,scene.ended);
            if(writeFailure) {
                assertEquals(CoopPursuitOrders.PENDING,CoopPursuitOrders.read(room.saved,tx.target,tx.parent).get("phase"));
                tx.cancel(tx.session,tx.child,"SESSION_ENDED_BEFORE_ENTRY");
            }
            tx.cancel(tx.session,tx.child,"late duplicate");
            assertEquals(writeFailure?2:1,repairs.get());
            var after=CoopPursuitOrders.read(room.saved,tx.target,tx.parent);
            assertEquals(CoopPursuitOrders.REVIEW,after.get("phase"));
            assertEquals(List.of(),after.get("occupied"));
            for(var k:List.of("operation","owner","next","parent","fees","result","holder"))
                assertEquals(before.get(k),after.get(k),k);
            assertTrue(CoopPursuitOrders.blocked(room.saved,tx.target));
            assertTrue(host.bridge.onSharedGuestSettlement(stage.dialog,api(EngagementResultAPI.class,(m,a)->null)));
            campaignExit(host,stage);
            assertTrue((boolean)get(get(host.bridge,"cancelledDelegatedScene"),"returned"));
            assertNull(get(host.bridge,"deploymentEntryEngine"));
            assertEquals(after,CoopPursuitOrders.read(room.saved,tx.target,tx.parent));
        }
    }

    @ParameterizedTest @ValueSource(ints={2,3})
    void drainingWhileNativeAbortStillOwnsThePanelCannotGrantControl(int seats) throws Exception {
        try(var room=new Rig(seats);var host=new Host(room,seats)){
            var stage=host.stage("b290");
            var tx=start(host,stage,true);
            var round=host.model();
            var scene=new Scene(host,stage);
            Global.setCombatEngine(scene.engine);
            host.bridge.prepareCombatScene(scene.engine);
            assertTrue(round.apply(ABORT,room.h.id(),"peer timeout",400));
            call(host.bridge,"captureCancelledUncommittedSharedScene",new Class<?>[0]);
            var revoked=get(host.bridge,"cancelledDelegatedScene");
            assertNotNull(revoked);
            assertEquals(1,scene.ended);
            var drains=new java.util.concurrent.atomic.AtomicInteger();
            host.bridge.setCombatInboundDrainer(()->{
                assertTrue(host.bridge.connectionOnlyDrain());
                assertNull(assertDoesNotThrow(()->get(host.bridge,"fleetCommandEngine")));
                assertEquals("",assertDoesNotThrow(()->get(host.bridge,"fleetCommandEngineBattleId")));
                assertFalse(tx.apply(room.h.session,room.h.net::isPeerConnected,round,
                        SCENE_READY,room.a.id(),"",450));
                drains.incrementAndGet();
            });
            for(int i=1;i<=3;i++){
                var click=input(0);
                host.bridge.captureCombatInputEvents(scene.engine,List.of(click));
                assertTrue(click.isConsumed());
                host.bridge.onCombatFrame(scene.engine,500+i);
                assertEquals(i,drains.get(),"one connection drain per cancelled combat frame");
                assertFalse(host.bridge.connectionOnlyDrain());
                assertEquals(1,scene.ended);
                assertTrue(scene.paused);
                assertFalse((boolean)get(revoked,"returned"));
            }
            assertEquals(CoopBattleTransition.Phase.ABORTED,round.phase());
            room.h.session.onChannelDisconnected();
            host.bridge.onCombatFrame(scene.engine,510);
            assertEquals(3,drains.get(),"no drain for a different or retired session");
            assertEquals(0,scene.panelUnpauses);
        }
    }

    @ParameterizedTest @ValueSource(strings={"faded","callback","unknownState","foreign","involved","live","engine","attached","covered","afterReturn","afterInvolved","afterCovered"})
    void nativeCompletionIsNeitherLostNorExecutedTwiceWhenTheDialogFades(String path) throws Exception {
        try(var room=new Rig(3);var host=new Host(room,3)){
            var stage=host.stage("b290");
            var tx=start(host,stage,true);
            var scene=new Scene(host,stage);
            scene.terminal=scene.afterFailure=path.startsWith("after");
            Global.setCombatEngine(scene.engine);
            host.bridge.prepareCombatScene(scene.engine);
            assertTrue(host.model().apply(ABORT,room.h.id(),"timeout",400));
            call(host.bridge,"captureCancelledUncommittedSharedScene",new Class<?>[0]);
            var revoked=get(host.bridge,"cancelledDelegatedScene");
            assertEquals(1,scene.ended);
            if(scene.afterFailure){
                host.bridge.onCombatFrame(scene.engine,410);
                assertTrue((boolean)get(revoked,"terminalObserved"));
                assertFalse((boolean)get(revoked,"returned"));
                assertTrue(host.bridge.needsOriginalSceneForSave());
                assertEquals(1,scene.requests);
            }
            var original=Map.copyOf(CoopPursuitOrders.read(room.saved,tx.target,tx.parent));
            var old=Global.getSettings();
            var type=com.fs.starfarer.api.SettingsAPI.class;
            Global.setSettings(type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(),
                new Class<?>[]{type},(p,m,a)->m.getName().equals("getCurrentState")
                    ?(path.equals("unknownState")?null:com.fs.starfarer.api.GameState.CAMPAIGN):m.invoke(old,a))));
            if(!path.equals("engine"))Global.setCombatEngine(null);
            if(!path.equals("attached"))host.currentBattle.set(null);
            if(!path.equals("callback"))host.current.set(null);
            stage.done=!path.equals("live");
            stage.released=!path.equals("involved")&&!path.equals("afterInvolved");
            if(path.equals("covered")||path.equals("afterCovered"))host.current.set(api(com.fs.starfarer.api.campaign.InteractionDialogAPI.class,(m,a)->null));
            if(path.equals("foreign"))set(revoked,"player","other-seat");
            boolean valid=path.equals("faded")||path.equals("callback")||path.equals("afterReturn");
            if(path.equals("callback")){
                assertTrue(host.bridge.onSharedGuestSettlement(stage.dialog,api(EngagementResultAPI.class,(m,a)->null)));
            }else{
                host.bridge.tickCampaign(host.sector,true,490);
            }
            assertEquals(valid,get(revoked,"returned"),path);
            assertEquals(0,stage.finishCalls,"already finished or no authority");
            if(valid) {
                assertTrue((boolean)get(revoked,"cleaned"));
                assertTrue(host.bridge.onSharedGuestSettlement(stage.dialog,api(EngagementResultAPI.class,(m,a)->null)));
                assertEquals(0,stage.finishCalls);
                assertNull(get(host.bridge,"deploymentEntryEngine"));
            }
            var after=CoopPursuitOrders.read(room.saved,tx.target,tx.parent);
            for(var k:List.of("operation","owner","next","parent","fees","result","holder"))
                assertEquals(original.get(k),after.get(k),k);
        }
    }

    @ParameterizedTest @ValueSource(strings={"command","switch","broken","duplicate"})
    void revokedOverlayStillBlocksCutAndInputWhenAuthorityHasNoLiveTransfer(String mode) throws Exception {
        try(var room=new Rig(3);var host=new Host(room,3)){
            var stage=host.stage("b290");var tx=start(host,stage,true);var scene=new Scene(host,stage);
            Global.setCombatEngine(scene.engine);
            var plugin=new CoopBattleStatusCombatPlugin();
            plugin.init(scene.engine);
            var round=host.model();
            assertTrue(round.apply(ABORT,room.h.id(),"expired",300));
            call(host.bridge,"captureCancelledUncommittedSharedScene",new Class<?>[0]);
            tx.cancel(tx.session,tx.child,"PREPARATION_EXPIRED");
            set(host.bridge,"hostedTransfer",null);
            if(mode.equals("duplicate"))call(host.bridge,"captureCancelledUncommittedSharedScene",new Class<?>[0]);
            scene.uiFailed=mode.equals("broken");
            for(int i=0;i<3;i++) {
                scene.command=mode.equals("command") || mode.equals("switch") && i==1;
                scene.panel=!scene.command;
                var deploy=input(0);var fire=input(KEY_G);
                plugin.processInputPreCoreControls(0f,List.of(deploy,fire));
                plugin.advance(0f,List.of());
                assertTrue(deploy.isConsumed() && fire.isConsumed(),"failed native UI read cannot reopen control");
                assertTrue(scene.paused);assertEquals(1,scene.ended);
                assertTrue(host.bridge.needsOriginalSceneForSave(),"must await original campaign return");
            }
            scene.uiFailed=false;scene.panel=false;scene.command=false;
            plugin.advance(0f,List.of());
            assertFalse(scene.paused);
            assertTrue(host.bridge.needsOriginalSceneForSave(),"an uncovered engine is not a receipt");
            assertTrue(host.bridge.onSharedGuestSettlement(stage.dialog,api(EngagementResultAPI.class,(m,a)->null)));
            campaignExit(host,stage);
            assertFalse(host.bridge.needsOriginalSceneForSave(),"released locally while original fee remains under review");
            assertTrue(CoopPursuitOrders.blocked(room.saved,tx.target));
            assertEquals(1,scene.ended);
        }
    }

    @Test void nativePrecommitGuardDoesNotDependOnHostOnlyTransfer() throws Exception {
        try(var room=new Rig(2);var host=new Host(room,2)) {
            var stage=host.stage("b290");
            var tx=start(host,stage,true);
            var scene=new Scene(host,stage);
            Global.setCombatEngine(scene.engine);
            host.bridge.prepareCombatScene(scene.engine);
            assertSame(scene.engine,get(host.bridge,"deploymentEntryEngine"));
            // Secondary callbacks have the transition and exact native entry, no host transfer.
            set(host.bridge,"hostedTransfer",null);
            var click=input(0);var key=input(KEY_G);
            host.bridge.captureCombatInputEvents(scene.engine,List.of(click,key));
            assertTrue(click.isConsumed() && key.isConsumed());
            assertEquals(0,scene.ended);
            assertTrue(tx.apply(room.h.session,room.h.net::isPeerConnected,host.model(),SCENE_READY,room.a.id(),"",500));
            assertTrue(tx.apply(room.h.session,room.h.net::isPeerConnected,host.model(),COMMIT,room.h.id(),"",501));
            var allowed=input(0);
            host.bridge.captureCombatInputEvents(scene.engine,List.of(allowed));
            assertFalse(allowed.isConsumed());
        }
    }

    @Test void releasedThirdSeatBeforeChoiceCannotKillSurvivorsOrRewriteParent() throws Exception {
        try(var room=new Rig(3);var host=new Host(room,3)){
            var stage=host.stage("b290");
            var all=Set.of(room.h.id(),room.a.id(),room.b.id());
            host.sealPrior(stage,room.h.id(),all);
            var parent=host.model();
            String lost=room.b.id();
            room.h.net.connected.remove(lost);
            room.h.session.peerRegistry().markReconnecting(lost);
            host.bridge.observeDelegatedDrop(room.h.session.sessionId(),lost,room.b.session.peerSessionId(),60000);
            room.now.set(60000L);
            assertTrue(room.h.session.removePeer(lost));
            stage.wrapper.optionSelected("追击",OptionId.PURSUE);
            assertEquals(List.of(room.a.id()),host.offers().stream().map(host::recipient).toList());
            assertTrue(parent.committedParticipantPlayerIds().contains(lost));
            assertNotNull(get(host.bridge,"hostedTransfer"));
        }
    }

    @Test void coldReviewMustStopOfferEvenWhenNoLiveDelegationExists() throws Exception {
        for(String suffix:List.of("1943","1991")){
            try(var room=new Rig(3);var host=new Host(room,3)){
                var stage=host.stage("b290");host.use();
                CoopPursuitOrders.isolate(room.saved,"old-room","old."+suffix,"b290","AUTHORITY_EXPIRED_IN_SCENE");
                var copy=new LinkedHashMap<>(CoopPursuitOrders.orders(room.saved));
                room.saved.put(CoopPursuitOrders.KEY,new LinkedHashMap<>(copy));
                assertTrue(CoopPursuitOrders.blocked(room.saved,"b290"));
                assertFalse((boolean)call(host.bridge,"blockedByDelegation",new Class<?>[]{String.class,Set.class},"free",Set.of()));
                assertTrue((boolean)call(host.bridge,"blockedByDelegation",new Class<?>[]{String.class,Set.class},"b290",Set.of()));
                stage.page.show(OptionId.ENGAGE,OptionId.LEAVE);
                stage.wrapper.optionSelected("未决舰队",OptionId.ENGAGE);
                assertTrue(host.offers().isEmpty());assertTrue(stage.menu.selected.isEmpty());
                assertEquals(copy,CoopPursuitOrders.orders(room.saved));
            }
        }
    }

    @Test void reviewArrivingBetweenReadyAndCommitRetainsBothOriginalRows() throws Exception {
        try(var room=new Rig(2);var host=new Host(room,2)){
            var stage=host.stage("b290");var tx=start(host,stage,true);
            assertTrue(tx.apply(room.h.session,room.h.net::isPeerConnected,host.model(),SCENE_READY,room.a.id(),"",500));
            CoopPursuitOrders.isolate(room.saved,"other-room","old.1943","b290","AUTHORITY_EXPIRED_IN_SCENE");
            assertTrue((boolean)call(host.bridge,"hostedSetConflicts",new Class<?>[]{}));
            assertEquals(2,CoopPursuitOrders.orders(room.saved).size());
            assertEquals(CoopPursuitOrders.PENDING,CoopPursuitOrders.read(room.saved,"b290",tx.parent).get("phase"));
        }
    }

    @Test void graceKeepsTheSameChoiceAndAProvenReconnectCanCommit() throws Exception {
        try(var room=new Rig(2);var host=new Host(room,2)) {
            var stage=host.stage("b290");
            var tx=start(host,stage,true);
            var scene=new Scene(host,stage);
            Global.setCombatEngine(scene.engine);
            room.h.net.online=false;
            room.h.net.connected.clear();
            room.now.set(100L);
            host.bridge.prepareCombatScene(scene.engine);
            host.bridge.onCombatFrame(scene.engine,100L);
            var click=input(0);
            host.bridge.captureCombatInputEvents(scene.engine,List.of(click));
            assertTrue(click.isConsumed());
            assertTrue(scene.paused);
            assertEquals(0,scene.ended);
            assertNull(get(host.bridge,"deploymentEntry"),"no offline deployment listener");
            assertEquals(CoopBattleTransition.Phase.STARTING,host.model().phase());
            assertEquals(CoopPursuitOrders.PENDING,CoopPursuitOrders.read(room.saved,tx.target,tx.parent).get("phase"));
            room.h.net.online=true;
            CoopMultiplayerLifecycle285Test.renew(room,room.a);
            room.now.set(500L);
            assertTrue(tx.apply(room.h.session,room.h.net::isPeerConnected,host.model(),SCENE_READY,room.a.id(),"",500L));
            assertTrue(tx.apply(room.h.session,room.h.net::isPeerConnected,host.model(),COMMIT,room.h.id(),"",501L));
            tx.cancel(tx.session,tx.child,"old abort");
            var entered=CoopPursuitOrders.read(room.saved,tx.target,tx.parent);
            assertEquals(tx.operation,entered.get("operation"));
            assertEquals(CoopPursuitOrders.ENTERED,entered.get("phase"));
            assertEquals(tx.child,entered.get("holder"));
            host.bridge.prepareCombatScene(scene.engine);
            assertNotNull(get(host.bridge,"deploymentEntry"));
            var legal=input(0);
            host.bridge.captureCombatInputEvents(scene.engine,List.of(legal));
            assertFalse(legal.isConsumed());
            room.h.session.onChannelDisconnected();
            host.bridge.captureCombatInputEvents(scene.engine,List.of(input(0)));
            assertEquals(0,scene.ended);
            assertEquals(CoopBattleTransition.Phase.ACTIVE,host.model().phase());
            assertEquals(entered,CoopPursuitOrders.read(room.saved,tx.target,tx.parent));
        }
    }

    @ParameterizedTest @ValueSource(strings={"differentBattle","staleEngine","newSession","secondEngine"})
    void pendingPursuitCannotClaimOtherScenes(String path) throws Exception {
        try(var room=new Rig(2);var host=new Host(room,2)) {
            var stage=host.stage("b290");
            var tx=start(host,stage,true);
            var scene=new Scene(host,stage);
            var other=new Scene(host,stage);
            room.h.net.online=false;
            room.h.net.connected.clear();
            Global.setCombatEngine(other.engine);
            if(path.equals("secondEngine"))host.bridge.prepareCombatScene(other.engine);
            room.h.session.onChannelDisconnected();
            if(!path.equals("staleEngine"))Global.setCombatEngine(scene.engine);
            if(path.equals("differentBattle"))host.currentBattle.set(api(BattleAPI.class,(m,a)->null));
            if(path.equals("newSession"))CoopMultiplayerLifecycle285Test.renew(room,room.a);
            host.bridge.prepareCombatScene(scene.engine);
            var click=input(0);
            host.bridge.captureCombatInputEvents(scene.engine,List.of(click));
            assertFalse(click.isConsumed());
            assertFalse(scene.paused);
            assertEquals(0,scene.ended);
            assertEquals(CoopBattleTransition.Phase.STARTING,host.model().phase());
            assertEquals(CoopPursuitOrders.PENDING,CoopPursuitOrders.read(room.saved,tx.target,tx.parent).get("phase"));
        }
    }

    @Test void preparationExpiryCanArriveBeforeTheNetworkReset() throws Exception {
        try(var room=new Rig(2);var host=new Host(room,2)) {
            var stage=host.stage("b290");
            var tx=start(host,stage,true);
            var scene=new Scene(host,stage);
            Global.setCombatEngine(scene.engine);
            room.h.net.online=false;
            room.h.net.connected.clear();
            host.bridge.prepareCombatScene(scene.engine);
            room.now.set(500L);
            host.bridge.onCombatFrame(scene.engine,room.now.get());
            room.now.set(60_501L);
            host.bridge.onCombatFrame(scene.engine,room.now.get());
            assertEquals(CoopBattleTransition.Phase.ABORTED,host.model().phase());
            assertEquals(1,scene.ended);
            room.h.session.onChannelDisconnected();
            var press=input(KEY_G);
            host.bridge.captureCombatInputEvents(scene.engine,List.of(press));
            assertTrue(press.isConsumed());
            assertEquals(1,scene.ended);
            assertEquals(CoopPursuitOrders.REVIEW,CoopPursuitOrders.read(room.saved,tx.target,tx.parent).get("phase"));
        }
    }
}
