package coop.combat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.compat.CoopFleetInteractionDialogWrapper;
import coop.net.*;
import coop.time.CoopSharedPauseCoordinator;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static org.junit.jupiter.api.Assertions.*;
import com.fs.starfarer.api.input.InputEventAPI;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CoopDelegatedExpiry789Test {
    final CoopD11CSStationInitialTest settings = new CoopD11CSStationInitialTest();
    @BeforeEach void setup(){settings.setup();}
    @AfterEach void restore(){settings.reset();}

    // D3-14 A34867 committed; A35404 session ended in the original deployment UI.
    @ParameterizedTest @ValueSource(strings={"grace","host","expired","terminal","readError","retreat","missingRoster","changed","returning","fired","unproven"})
    void controlCannotSurviveTheDelegatedSession(String path) throws Exception {
        boolean host=path.equals("host"), stale=path.equals("expired")||path.equals("unproven")||path.equals("fired")
                ||path.equals("retreat")||path.equals("missingRoster")||path.equals("readError");
        try (var r=new Rig();var view=new CoopInvitationLifecycle293Test.View(host?r.h:r.a,r)) {
            End seat=host?r.h:r.a;
            String id=r.invite();r.active(id);view.show();
            String me=seat.id(),session=seat.session.sessionId(),wing=r.b.id();
            if(!host)set(view.bridge,"delegated",seat.co);
            var round=new CoopBattleTransition(session,"st1."+id,id,me,wing,1);
            for(var stage:List.of(CoopBattleTransition.Action.OFFER,CoopBattleTransition.Action.ACCEPT,
                    CoopBattleTransition.Action.START,CoopBattleTransition.Action.SCENE_READY,CoopBattleTransition.Action.COMMIT))
                assertTrue(round.apply(stage,switch(stage){case ACCEPT,SCENE_READY->wing;default->me;},"",2));
            set(view.bridge,"sharedBattleTransition",round);
            set(view.bridge,"localBattleActive",true);
            set(view.bridge,"localBattleSharesTransition",true);
            set(view.bridge,"localBattleId",id);
            var original=((FleetEncounterContextPlugin)view.menu.getContext()).getBattle();
            var end=new AtomicInteger();var pause=new AtomicBoolean();
            var ui=api(CombatUIAPI.class,(m,a)->m.equals("isShowingDeploymentDialog")?true:null);
            var fm=api(CombatFleetManagerAPI.class,(m,a)->{
                if(m.equals("getDestroyedCopy") && path.equals("readError"))throw new IllegalStateException("detaching");
                if(m.equals("getRetreatedCopy") && path.equals("retreat"))return List.of(new Object());
                if(m.equals("getDisabledCopy") && path.equals("missingRoster"))return null;
                return m.endsWith("Copy")?List.of():null;
            });
            var map=new HashMap<String,Object>();
            var engine=api(CombatEngineAPI.class,(m,a)->switch(m){
                case "isInCampaign"->true;
                case "isCombatOver"->path.equals("terminal");
                case "getWinningSideId"->path.equals("terminal")?0:-1;
                case "isPaused"->pause.get();
                case "setPaused"->{pause.set((boolean)a[0]);yield null;}
                case "getCombatUI"->ui;
                case "getListenerManager"->api(com.fs.starfarer.api.combat.listeners.CombatListenerManagerAPI.class,(n,args)->null);
                case "getFleetManager"->fm;
                case "getCustomData"->map;
                case "getShips"->List.of();
                case "getTotalElapsedTime"->path.equals("fired")?3f:0f;
                case "endCombat"->{assertNull(a[1]);end.incrementAndGet();yield null;}
                default->null;
            });
            set(view.bridge,"deploymentEntryEngine",engine);
            set(view.bridge,"deploymentEntryNativeBattle",original);
            set(view.bridge,"deploymentEntrySession",session);
            set(view.bridge,"deploymentEntryBattle",id);
            set(view.bridge,"deploymentEntryOwner",me);
            if(!path.equals("unproven"))set(view.bridge,"deploymentEntry",
                    new CoopCombatDeploymentEntry(engine,()->true,x->false,x->false,true,new ArrayList<>()));
            call(view.bridge,"rememberCommittedScene",new Class<?>[]{CombatEngineAPI.class,String.class},engine,me);
            if(path.equals("returning"))assertTrue(round.apply(CoopBattleTransition.Action.RETURN_BEGIN,me,"WIN",10));
            if(path.equals("changed"))set(view.bridge,"localBattleId","unrelated");
            if(!path.equals("grace"))seat.session.reset();
            var pressed=new AtomicBoolean();
            var click=api(InputEventAPI.class,(m,a)->switch(m){
                case "isConsumed"->pressed.get();
                case "consume"->{pressed.set(true);yield null;}
                case "isMouseDownEvent"->true;
                default->null;
            });
            var signature=new Class<?>[]{CombatEngineAPI.class};
            assertEquals(false,call(view.bridge,"maintainCancelledDelegatedScene",signature,
                    api(CombatEngineAPI.class,(m,a)->null)));
            assertEquals(stale,call(view.bridge,"maintainCancelledDelegatedScene",signature,engine),path);
            if(path.equals("grace")){
                seat.net.online=false;
                view.bridge.captureCombatInputEvents(engine,List.of(click));
                assertTrue(pause.get());
                assertTrue(pressed.get(),"deployment click leaked while the delegated authority was on hold");
                assertNull(get(view.bridge,"cancelledDelegatedScene"));
                assertEquals(CoopBattleTransition.Phase.ACTIVE,round.phase());
            }
            if(stale){
                view.bridge.captureCombatInputEvents(engine,List.of(click));
                assertTrue(pressed.get(),"stale native deployment click");
                assertEquals(CoopBattleTransition.Phase.ACTIVE,round.phase(),"no fabricated win, loss or surrender");
                if(!path.equals("expired")){
                    assertTrue(pause.get(),"unverified withdrawal must remain isolated");
                    var escape=api(InputEventAPI.class,(m,a)->switch(m){
                        case "isKeyDownEvent"->true;
                        case "getEventValue"->org.lwjgl.input.Keyboard.KEY_ESCAPE;
                        case "consume"->throw new AssertionError("system menu must stay available");
                        default->null;
                    });
                    view.bridge.captureCombatInputEvents(engine,List.of(escape));
                    assertNull(get(view.bridge,"cancelledDelegatedScene"));
                }else{
                    assertTrue((Boolean)call(view.bridge,"suppressCancelledNativeSettlement",new Class<?>[]{InteractionDialogAPI.class},view.dialog));
                    assertTrue((Boolean)call(view.bridge,"suppressCancelledNativeSettlement",new Class<?>[]{InteractionDialogAPI.class},view.dialog));
                    assertTrue((boolean)get(view.bridge,"localBattleActive"));
                    assertTrue(view.bridge.needsOriginalSceneForSave());
                    var previous=Global.getSettings();var oldEngine=Global.getCombatEngine();
                    try {
                        Global.setCombatEngine(null);
                        Global.setSettings(api(com.fs.starfarer.api.SettingsAPI.class,(m,a)->m.equals("getCurrentState")?com.fs.starfarer.api.GameState.CAMPAIGN:null));
                        call(view.bridge,"observeCancelledReturn",new Class<?>[]{SectorAPI.class},view.sector);
                    }finally{Global.setSettings(previous);Global.setCombatEngine(oldEngine);}
                    assertFalse((boolean)get(view.bridge,"localBattleActive"));
                    assertFalse(r.saved.containsKey("coop.sharedRewardPools.v1"));
                }
            }
            assertEquals(path.equals("expired")?1:0,end.get());
            assertTrue(seat.net.wire.stream().noneMatch(w->Set.of(CoopMessages.Type.BATTLE_RESULT,
                    CoopMessages.Type.ALLY_BATTLE_RESULT,CoopMessages.Type.BATTLE_END).contains(w.m().type())));
        }
    }
    @Test void lateReplicaCallbackAfterSessionResetCannotAcknowledgeAsANewSeat(){
        try(var r=new Rig()){
            String id=r.invite();r.active(id);
            r.b.net.wire.clear();r.b.session.reset();
            assertFalse(r.b.co.localReady());
            r.b.co.cancelledSceneReturned(id);
            assertTrue(r.b.net.wire.isEmpty());
        }
    }
}
