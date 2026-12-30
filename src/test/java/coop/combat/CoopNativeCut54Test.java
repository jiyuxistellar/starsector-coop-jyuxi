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
class CoopNativeCut54Test {
    private final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
    private CombatEngineAPI previous;
    @BeforeEach void setup(){previous=Global.getCombatEngine();settings.setup();}
    @AfterEach void restore(){Global.setCombatEngine(previous);settings.reset();}

    private static final class Scene {
        final CombatEngineAPI engine;
        boolean paused, panel=true, command, uiFailed;
        int writes, releases, ended, panelUnpauses, requests, lockedFrames;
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
                case "setPaused" -> {writes++;paused=(boolean)a[0];if(!paused)releases++;if((panel||command)&&!paused)panelUnpauses++;yield null;}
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


    @ParameterizedTest @org.junit.jupiter.params.provider.CsvSource({
        "2,before","3,before","3,after","2,after","2,deploy","3,deploy","3,map","3,both",
        "3,delayed","2,delayed","3,replaced","3,staleReturn","2,staleReturn","3,misrouted"})
    void cancelledRequestUnderNativeFault(int seats,String mode)throws Exception{
        try(var room=new Rig(seats);var host=new Host(room,seats)){
            var stage=new Stage(host,"b290",false);
            var tx=start(host,stage,true);
            var scene=new Scene(host,stage);
            scene.transientFailure=mode.equals("before");
            scene.afterFailure=mode.equals("after");
            scene.panel=mode.equals("deploy")||mode.equals("both");
            scene.command=mode.equals("map")||mode.equals("both");
            scene.terminal=true;
            Global.setCombatEngine(scene.engine);
            var settings=Global.getSettings();var type=com.fs.starfarer.api.SettingsAPI.class;
            Global.setSettings(type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(),
                new Class<?>[]{type},(p,m,a)->m.getName().equals("getCurrentState")
                    ?com.fs.starfarer.api.GameState.COMBAT:m.invoke(settings,a))));
            var plugin=new CoopBattleStatusCombatPlugin();
            room.now.set(5);
            if(!mode.equals("delayed"))plugin.init(scene.engine);
            assertTrue(host.model().apply(ABORT,room.h.id(),"expired",300));
            scene.paused=true;scene.writes=scene.releases=0;
            room.now.set(301);call(host.bridge,"captureCancelledUncommittedSharedScene",new Class<?>[0]);
            tx.cancel(tx.session,tx.child,"PREPARATION_EXPIRED");
            set(host.bridge,"hostedTransfer",null);
            if(mode.equals("delayed"))plugin.init(scene.engine);
            if(scene.transientFailure || scene.afterFailure){
                assertTrue(scene.paused,"must stay isolated after throwing end");
                assertEquals(0,scene.releases,"no pulse before an accepted end");
                assertEquals(1,scene.requests);
            }
            var cut=get(host.bridge,"cancelledDelegatedScene");
            assertNotNull(cut);
            if(mode.equals("staleReturn") || mode.equals("misrouted")){
                // Same BattleAPI is insufficient: a stale local id / rolled-over
                // context cannot acknowledge, release the fleet or dismiss the menu.
                if(mode.equals("staleReturn")){
                    set(host.bridge,"localBattleActive",true);
                    set(host.bridge,"localBattleId","round.OTHER");
                } else set(cut,"context",new Object());
                assertTrue(host.bridge.onSharedGuestSettlement(stage.dialog,api(EngagementResultAPI.class,(m,a)->null)));
                assertFalse((boolean)get(cut,"returned"));
                assertFalse((boolean)get(cut,"cleaned"));
                assertTrue(host.bridge.needsOriginalSceneForSave());
                return;
            }
            for(int i=0;i<4;i++){
                room.now.set(410+1000*i);
                plugin.processInputPreCoreControls(0,List.of());
                plugin.advance(0,List.of());
            }
            if(mode.equals("replaced")){
                var other=new Scene(host,stage);
                Global.setCombatEngine(other.engine);
                scene.paused=true;
                plugin.advance(0,List.of());
                assertTrue(scene.paused,"late frame may not release replaced engine");
                assertEquals(0,other.requests);
            } else if(scene.panel || scene.command){
                assertTrue(scene.paused);
                assertEquals(0,scene.writes,"a native pause needs no continuous writes");
                scene.paused=false; // engine resumes while the overlay is still up
                plugin.advance(0,List.of());
                assertTrue(scene.paused);assertEquals(1,scene.writes);
            }else{
                assertFalse(scene.paused);
                assertEquals(1,scene.releases);
            }
            assertEquals(1,scene.ended);
            assertEquals(scene.transientFailure?2:1,scene.requests);
            assertTrue(CoopPursuitOrders.blocked(room.saved,tx.target));
            assertFalse((boolean)get(cut,"returned"));
            assertTrue(host.bridge.needsOriginalSceneForSave());
            assertFalse(host.model().acceptedActions().containsKey(COMMIT));
            System.out.println("F38 controlled "+mode+" seats="+seats+" attempts="+scene.requests+" effects="+scene.ended+" pauseWrites="+scene.writes+" release="+scene.releases+" return=false");
        }
    }

    @ParameterizedTest @ValueSource(strings={"missingPlayer","missingEnemy","sameSide","wrongTarget","wrongBattle","sameIdOtherBattle"})
    void unrelatedLateInitDoesNotInheritAnAbort(String fault)throws Exception{
        try(var room=new Rig(3);var host=new Host(room,3)){
            var stage=new Stage(host,"b290",false);
            var tx=start(host,stage,true);
            assertTrue(host.model().apply(ABORT,room.h.id(),"expired",300));
            room.now.set(301);
            call(host.bridge,"captureCancelledUncommittedSharedScene",new Class<?>[0]);
            tx.cancel(tx.session,tx.child,"PREPARATION_EXPIRED");
            set(host.bridge,"hostedTransfer",null);
            var cut=get(host.bridge,"cancelledDelegatedScene");
            assertNotNull(cut);assertNull(get(cut,"engine"));
            assertSame(stage.battle,get(cut,"nativeBattle"));
            var player=stage.battle.getPlayerCombined();
            var other=api(BattleAPI.class,(m,a)->null);
            var enemy=switch(fault){
                case "missingEnemy" -> null;
                case "sameSide" -> player;
                case "wrongTarget" -> CoopCombatAuthorityExit281Test.enemy("otherTarget");
                case "wrongBattle","sameIdOtherBattle" -> api(com.fs.starfarer.api.campaign.CampaignFleetAPI.class,(m,a)->switch(m){
                    case "getBattle" -> other;
                    case "getId" -> fault.equals("wrongBattle")?"otherTarget":"b290";
                    default -> null;
                });
                default -> stage.battle.getNonPlayerCombined();
            };
            var creation=new BattleCreationContext(fault.equals("missingPlayer")?null:player,FleetGoal.ATTACK,enemy,FleetGoal.ESCAPE);
            var ended=new AtomicInteger();
            var engine=api(CombatEngineAPI.class,(m,a)->switch(m){
                case "getContext"->creation;
                case "isInCampaign"->true;
                case "endCombat"->{ended.incrementAndGet();yield null;}
                default->null;
            });
            Global.setCombatEngine(engine);
            new CoopBattleStatusCombatPlugin().init(engine);
            assertEquals(0,ended.get(),"an old abort may not end an unrelated engine");
            assertNull(get(cut,"engine"));
            var original=new Scene(host,stage);
            Global.setCombatEngine(original.engine);
            new CoopBattleStatusCombatPlugin().init(original.engine);
            assertSame(original.engine,get(cut,"engine"));
            assertEquals(1,original.ended);
            assertTrue(original.paused);assertTrue(host.bridge.needsOriginalSceneForSave());
        }
    }
}
