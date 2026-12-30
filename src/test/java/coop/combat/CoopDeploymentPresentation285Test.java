package coop.combat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.input.InputEventAPI;
import coop.net.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Small production callback/ledger fixtures, never native GPU or load acceptance. */
class CoopDeploymentPresentation285Test {
    SettingsAPI previous;
    @BeforeEach void settings(){previous=Global.getSettings();Global.setSettings(coop.testing.ApiProxies.whiteSettings());}
    @AfterEach void restore(){Global.setSettings(previous);}

    static class View {
        final CoopCombatDeploymentEntry281Test.Scene nativeScene=new CoopCombatDeploymentEntry281Test.Scene();
        final AtomicInteger maximum=new AtomicInteger(17),draws=new AtomicInteger();
        String drawn;ShipAPI flagship;boolean deployment=true;
        final CombatFleetManagerAPI manager=api(CombatFleetManagerAPI.class,(name,args)->switch(name){
            case "getMaxStrength"->maximum.get();case "setMaxStrength"->{maximum.set((int)args[0]);yield null;}
            default->null;
        });
        final CombatUIAPI ui=api(CombatUIAPI.class,(name,args)->switch(name){
            case "isShowingDeploymentDialog"->deployment;
            case "getCurrentlySelectedInFleetDeploymentDialog"->List.of();default->null;
        });
        final CombatEngineAPI engine=(CombatEngineAPI)Proxy.newProxyInstance(CombatEngineAPI.class.getClassLoader(),new Class<?>[]{CombatEngineAPI.class},(proxy,method,args)->switch(method.getName()){
            case "getFleetManager"->manager;case "getCombatUI"->ui;case "getPlayerShip"->flagship;
            default->method.invoke(nativeScene.engine,args);
        });
        void draw(CombatEngineAPI engine,String text){assertSame(this.engine,engine);draws.incrementAndGet();drawn=text;}
    }
    static CoopBattleTransition starting(CoopBattleBridge bridge,End actor,String authority,Set<String> replicas,String battle,boolean sceneReady)throws Exception{
        var t=new CoopBattleTransition(actor.session.sessionId(),"st1."+battle,battle,authority,replicas,1);
        t.apply(CoopBattleTransition.Action.OFFER,authority,"",1);
        for(String id:replicas)t.apply(CoopBattleTransition.Action.ACCEPT,id,"",1);
        t.apply(CoopBattleTransition.Action.START,authority,"",1);
        if(sceneReady)for(String id:replicas)t.apply(CoopBattleTransition.Action.SCENE_READY,id,"",1);
        set(bridge,"sharedBattleTransition",t);set(bridge,"localBattleActive",false);set(bridge,"sawCombatFrame",false);set(bridge,"localBattleSharesTransition",false);
        CoopCombatAuthorityExit281Test.match(bridge);return t;
    }
    @Test void threeSeatsCannotSpendFromDisplayedBudgetBeforeCommit() throws Exception {
        try (var p=new CoopCombatPause280Test.Party(3)) {
            for(var actor:p.players) {
                var b=p.bridges.get(actor);var view=new View();view.nativeScene.local(p.room.saved);
                var round=starting(b,actor,p.room.h.id(),Set.of(p.room.a.id(),p.room.b.id()),p.battle,true);
                b.prepareCombatScene(view.engine);
                var input=new AtomicBoolean();
                b.captureCombatInputEvents(view.engine,List.of(strictKey(false,input)));
                assertTrue(input.get(),"uncommitted input "+actor.id());
                assertFalse(round.acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT));
                assertTrue(((CoopSharedDeploymentRuntime)get(b,"deploymentRuntime")).pool.snapshot().isEmpty());
                assertFalse((boolean)get(b,"localBattleActive"));
            }
        }
    }
    @TestFactory Collection<DynamicTest> everyThreeAndFourPlayerSeatGetsCounterBeforeFirstAdvance(){
        var cases=new ArrayList<DynamicTest>();
        for(int count:List.of(3,4))for(int seat=0;seat<count;seat++)for(boolean ready:List.of(false,true)){
            int n=count,which=seat;cases.add(DynamicTest.dynamicTest(n+" players seat"+which+" sceneReady="+ready,()->{
                try(var p=new CoopCombatPause280Test.Party(n)){
                    var actor=p.players.get(which);var b=p.bridges.get(actor);var view=new View();view.nativeScene.local(p.room.saved);
                    var replicas=new LinkedHashSet<String>();p.players.stream().skip(1).forEach(e->replicas.add(e.id()));
                    starting(b,actor,p.room.h.id(),replicas,p.battle,ready);
                    var rt=new CoopSharedDeploymentRuntime(actor.net,actor.session,view::draw);set(b,"deploymentRuntime",rt);
                    int messages=actor.net.wire.size();b.prepareCombatScene(view.engine);
                    assertTrue(rt.active());assertEquals(600,view.maximum.get());
                    for(int i=0;i<4;i++)b.renderDeploymentButton(view.engine);
                    assertEquals("DP: 600.0 / 600",view.drawn);assertEquals(4,view.draws.get());
                    assertEquals(messages,actor.net.wire.size(),"preparation/render cannot send a plan/state/request");
                    assertTrue(rt.pool.snapshot().isEmpty());assertFalse((boolean)get(b,"localBattleActive"),"no simulation callback required");
                    rt.pool.charge(new CoopBattleEntityId(actor.id(),"already-deployed").wireKey(),80);
                    view.maximum.set(520);b.prepareDeploymentUi(view.engine);b.renderDeploymentButton(view.engine);
                    assertEquals(520,view.maximum.get());assertEquals("DP: 520.0 / 600",view.drawn);
                    assertEquals(1,rt.pool.snapshot().size(),"render must not refund, duplicate or discover a charge");
                    var foreign=new View();b.renderDeploymentButton(foreign.engine);assertEquals(17,foreign.maximum.get());assertEquals(5,view.draws.get());
                }
            }));
        }
        return cases;
    }
    @TestFactory Collection<DynamicTest> thirdAndFourthGuestInstallAuthorityLedgerBeforeTickAndKeepItAcrossRenders(){
        var cases=new ArrayList<DynamicTest>();for(int seat:List.of(2,3)){int which=seat;cases.add(DynamicTest.dynamicTest("guest seat="+seat,()->{
            try(var p=new CoopCombatPause280Test.Party(4)){
                var actor=p.players.get(which);var b=p.bridges.get(actor);var view=new View();view.nativeScene.local(p.room.saved);
                starting(b,actor,p.room.h.id(),Set.of(actor.id()),p.battle,false);
                var rt=new CoopSharedDeploymentRuntime(actor.net,actor.session,view::draw);set(b,"deploymentRuntime",rt);b.prepareCombatScene(view.engine);
                var rows=new JSONArray().put(new JSONArray(List.of(new CoopBattleEntityId(actor.id(),"same-local").wireKey(),40,false)))
                        .put(new JSONArray(List.of(new CoopBattleEntityId(p.room.h.id(),"same-local").wireKey(),60,false)));
                var owners=p.players.stream().map(End::id).toList();
                var body=new JSONObject().put("action","STATE").put("battleId",p.battle).put("revision",3).put("players",new JSONArray(owners)).put("entries",rows)
                        .put("plans",new JSONObject().put(p.room.a.id(),20)).put("acks",new JSONObject());
                rt.handle(new CoopMessages.Message(CoopMessages.Type.DEPLOYMENT_POOL,actor.session.sessionId(),11,11,body.toString(),p.room.h.id()),11);
                int sent=actor.net.wire.size();
                for(String mode:List.of("undeployed","dead","hulk","deployment")){
                    view.deployment=mode.equals("deployment");view.flagship=mode.equals("undeployed")?null:api(ShipAPI.class,(m,a)->m.equals("isAlive")?!mode.equals("dead"):m.equals("isHulk")?mode.equals("hulk"):null);
                    b.prepareDeploymentUi(view.engine);b.renderDeploymentButton(view.engine);assertEquals("DP: 480.0 / 600",view.drawn,mode);
                }
                assertEquals(sent,actor.net.wire.size());assertEquals(500,rt.pool.remaining());assertEquals(2,rt.pool.snapshot().size());
                view.deployment=false;view.flagship=api(ShipAPI.class,(m,a)->m.equals("isAlive")?true:null);int draws=view.draws.get();b.renderDeploymentButton(view.engine);assertEquals(draws,view.draws.get(),"normal live flagship uses existing native status");
                b.close();b.renderDeploymentButton(view.engine);assertEquals(draws,view.draws.get(),"closed owner cannot redraw or reacquire its old runtime");assertFalse(rt.active());
            }
        }));}return cases;
    }
    @Test void nextSceneStartsFreshAndLateOldSceneCannotReplaceItsCounter()throws Exception{
        try(var p=new CoopCombatPause280Test.Party(3)){
            var b=p.host();var actor=p.room.h;var first=new View();first.nativeScene.local(p.room.saved);
            var latest=new AtomicReference<String>();var draws=new AtomicInteger();
            var rt=new CoopSharedDeploymentRuntime(actor.net,actor.session,(e,text)->{latest.set(text);draws.incrementAndGet();});set(b,"deploymentRuntime",rt);
            starting(b,actor,actor.id(),Set.of(p.room.a.id(),p.room.b.id()),p.battle,false);b.prepareCombatScene(first.engine);
            rt.pool.charge(new CoopBattleEntityId(actor.id(),"one").wireKey(),80);b.renderDeploymentButton(first.engine);assertEquals("DP: 520.0 / 600",latest.get());
            var next=new View();next.nativeScene.local(p.room.saved);starting(b,actor,actor.id(),Set.of(p.room.a.id(),p.room.b.id()),p.battle+"-next",false);
            b.prepareCombatScene(next.engine);b.renderDeploymentButton(next.engine);assertEquals("DP: 600.0 / 600",latest.get());assertTrue(rt.pool.snapshot().isEmpty());
            int seen=draws.get();b.renderDeploymentButton(first.engine);assertEquals(seen,draws.get());assertTrue(rt.activeFor(next.engine,p.battle+"-next"));
        }
    }
    @Test void uninvolvedOrSimulationSceneCannotAcquireTheSharedCounter()throws Exception{
        try(var p=new CoopCombatPause280Test.Party(4)){
            var actor=p.room.c;var b=p.bridges.get(actor);var view=new View();view.nativeScene.local(p.room.saved);
            starting(b,actor,p.room.h.id(),Set.of(p.room.a.id(),p.room.b.id()),p.battle,false);
            b.prepareCombatScene(view.engine);b.renderDeploymentButton(view.engine);assertNull(get(b,"deploymentRuntime"));assertEquals(17,view.maximum.get());
            starting(b,actor,p.room.h.id(),Set.of(actor.id()),p.battle,false);view.nativeScene.simulation=true;
            b.prepareCombatScene(view.engine);b.renderDeploymentButton(view.engine);assertNull(get(b,"deploymentRuntime"));assertEquals(17,view.maximum.get());
        }
    }
    @Test void delegatedAuthorityAndEverySupportingGuestPrepareWithoutRoomHostJoining()throws Exception{
        try(var p=new CoopCombatPause280Test.DelegatedParty(3)){
            for(var actor:p.players){var b=p.bridges.get(actor);var view=new View();view.nativeScene.local(p.room.saved);
                starting(b,actor,p.room.a.id(),Set.of(p.room.b.id(),p.room.c.id()),p.battle,false);
                var rt=new CoopSharedDeploymentRuntime(actor.net,actor.session,view::draw);set(b,"deploymentRuntime",rt);
                int messages=actor.net.wire.size();b.prepareCombatScene(view.engine);b.renderDeploymentButton(view.engine);
                assertEquals("DP: 600.0 / 600",view.drawn);assertEquals(600,view.maximum.get());assertEquals(messages,actor.net.wire.size());
                assertFalse(rt.pool.snapshot().containsKey(p.room.h.id()));
            }
        }
    }
    @Test void delegatedPauseReadsBeforeConsumeAndOnlyAChangesManualPause()throws Exception{
        try(var p=new CoopCombatPause280Test.DelegatedParty(3)){
            for(var actor:p.players){var b=p.bridges.get(actor);var method=CoopBattleBridge.class.getDeclaredMethod("captureCombatPause",CombatEngineAPI.class,List.class);method.setAccessible(true);
                for(boolean repeat:List.of(true,false)){
                    var consumed=new AtomicBoolean();assertDoesNotThrow(()->method.invoke(b,p.engines.get(actor).api,List.of(strictKey(repeat,consumed))));
                    assertTrue(consumed.get());assertEquals(actor==p.room.a&&!repeat,get(b,"manualCombatPause"));
                }
            }
        }
    }
    static InputEventAPI strictKey(boolean repeat,AtomicBoolean consumed){return api(InputEventAPI.class,(m,a)->{
        if(m.equals("isConsumed"))return consumed.get();if(m.equals("consume")){consumed.set(true);return null;}
        if(consumed.get())throw new IllegalStateException("Attempt to access data of a consumed InputEvent");
        return m.equals("isRepeat")?repeat:m.equals("isControlDownEvent")?"GENERAL_PAUSE".equals(a[0]):null;
    });}
    @TestFactory Collection<DynamicTest> pauseReadsAllInputFieldsBeforeConsumptionAndOnlyControllerToggles(){
        var tests=new ArrayList<DynamicTest>();for(int count:List.of(3,4))for(boolean repeat:List.of(false,true)){
            int n=count;tests.add(DynamicTest.dynamicTest("pause count="+n+" repeat="+repeat,()->{try(var p=new CoopCombatPause280Test.Party(n)){
                for(var actor:p.players){var b=p.bridges.get(actor);var used=new AtomicBoolean();var method=CoopBattleBridge.class.getDeclaredMethod("captureCombatPause",CombatEngineAPI.class,List.class);method.setAccessible(true);
                    assertDoesNotThrow(()->method.invoke(b,p.engines.get(actor).api,List.of(strictKey(repeat,used))));assertTrue(used.get());
                    assertEquals(actor==p.room.h&&!repeat,get(b,"manualCombatPause"));
                    var already=new AtomicBoolean(true);assertDoesNotThrow(()->method.invoke(b,p.engines.get(actor).api,List.of(strictKey(false,already))));
                }
            }}));
        }return tests;
    }
}
