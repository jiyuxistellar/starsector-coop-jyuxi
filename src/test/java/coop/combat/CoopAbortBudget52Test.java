package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static coop.combat.CoopBattleTransition.Action.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopFreshPursuitInvitation297Test.*;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static coop.combat.CoopCombatLeaseRuntime285Test.deployment;
import static org.junit.jupiter.api.Assertions.*;

class CoopAbortBudget52Test {
    final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
    CombatEngineAPI before;
    @BeforeEach void setup(){before=Global.getCombatEngine();settings.setup();}
    @AfterEach void restore(){Global.setCombatEngine(before);settings.reset();}
    @ParameterizedTest @CsvSource({"false,false","true,false","false,true","true,true"})
    void hostBudgetAndBodiesStayPristineThroughAnExpiredOwner(boolean command,boolean lateInit)throws Exception{
        exercise(command,lateInit,"none");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"repair","receipt","drop","repairTwice","after"})
    void abortStillRevokesTheSceneWhenParentPublicationFails(String fault)throws Exception{
        exercise(false,false,fault);
    }
    @Test void pendingCancellationWriteCannotDiscardTheUntouchedParentMenu()throws Exception{
        try(var r=new Rig(3);var h=new Host(r,3)){
            var stage=h.stage("b290");
            h.sealPrior(stage,r.h.id(),Set.of(r.h.id(),r.a.id(),r.b.id()));
            stage.wrapper.optionSelected("pursuit",OptionId.PURSUE);
            assertTrue(stage.wrapper.hasDeferredEngage());
            var tx=(CoopHostedTransfer)get(h.bridge,"hostedTransfer");
            var tries=new AtomicInteger();
            tx.parentRepairs=()->{if(tries.incrementAndGet()<3)throw new IllegalStateException("interrupted before repair");};
            r.now.set(61001);
            call(h.bridge,"expirePendingPreEngageIfNeeded",new Class<?>[]{long.class},61001L);
            assertEquals(CoopBattleTransition.Phase.ABORTED,h.model().phase());
            System.out.println("F38 unentered before retry menu="+(h.current.get()==stage.dialog)+" finish="+stage.finishCalls);
            assertEquals(0,stage.finishCalls);assertSame(stage.dialog,h.current.get());
            assertTrue(h.bridge.needsOriginalSceneForSave());
            for(int n=0;n<3;n++){
                r.now.incrementAndGet();h.bridge.tickCampaign(h.sector,true,r.now.get());
            }
            assertNull(get(h.bridge,"hostedTransfer"));
            assertEquals(CoopPursuitOrders.REVIEW,CoopPursuitOrders.read(r.saved,"b290",tx.parent).get("phase"));
            assertEquals(0,stage.finishCalls);assertSame(stage.dialog,h.current.get());
            assertTrue(stage.wrapper.settlementOnly());
            stage.wrapper.optionSelected("pursuit",OptionId.PURSUE);
            stage.wrapper.optionSelected("leave",OptionId.LEAVE);
            assertEquals(List.of(OptionId.LEAVE),stage.menu.selected);
        }
    }
    private void exercise(boolean command,boolean lateInit,String fault)throws Exception{
        try(var r=new Rig(3);var h=new Host(r,3)){
            var stage=h.stage("b290");
            var players=Set.of(r.h.id(),r.a.id(),r.b.id());
            h.sealPrior(stage,r.a.id(),players);
            set(call(h.bridge,"continuation",new Class<?>[0]),"dispatchVersion","G29|menu|PURSUE");
            assertTrue(h.bridge.onHostFleetEngageSelected(stage.dialog,"pursuit",OptionId.PURSUE,"FID"));
            var tx=(CoopHostedTransfer)get(h.bridge,"hostedTransfer");
            assertNotNull(tx);assertEquals(r.a.id(),tx.owner);
            for(var g:List.of(r.b,r.a))
                assertTrue(tx.apply(r.h.session,r.h.net::isPeerConnected,h.model(),ACCEPT,g.id(),"",2));
            assertTrue(tx.apply(r.h.session,r.h.net::isPeerConnected,h.model(),START,r.h.id(),"",3));
            assertTrue(tx.apply(r.h.session,r.h.net::isPeerConnected,h.model(),SCENE_READY,r.b.id(),"",4));
            var order=CoopPursuitOrders.read(r.saved,"b290",tx.parent);
            var scene=new CoopCombatDeploymentEntry281Test.Scene();
            var local=scene.member("local");scene.selected.add(local);
            var member=CoopD11DTDeploymentPoolTest.member("engine-member",40);
            var key=new CoopBattleEntityId(r.b.id(),"ship").wireKey();
            h.bridge.setRemoteCombatMemberResolver(k->k.equals(key)?member:null);
            var ctx=new BattleCreationContext(h.player,FleetGoal.ATTACK,stage.target,FleetGoal.ESCAPE);
            var ended=new AtomicInteger();var paused=new AtomicBoolean();
            var panel=api(CombatUIAPI.class,(m,a)->switch(m){
                case "isShowingCommandUI"->command;
                case "isShowingDeploymentDialog"->!command;
                case "getCurrentlySelectedInFleetDeploymentDialog"->scene.selected;
                default->null;
            });
            var engine=CombatEngineAPI.class.cast(java.lang.reflect.Proxy.newProxyInstance(CombatEngineAPI.class.getClassLoader(),
                new Class<?>[]{CombatEngineAPI.class},(p,m,a)->switch(m.getName()){
                    case "getContext"->ctx;
                    case "getCombatUI"->panel;
                    case "endCombat"->{assertNull(a[1]);ended.incrementAndGet();yield null;}
                    case "setPaused"->{paused.set((boolean)a[0]);yield null;}
                    case "isPaused"->paused.get();
                    default->m.invoke(scene.engine,a);
                }));
            r.now.set(5);
            if(!lateInit){Global.setCombatEngine(engine);h.bridge.prepareCombatScene(engine);}
            r.h.net.connected.remove(r.a.id());
            tx.drop(tx.session,r.a.id(),r.a.session.peerSessionId(),60005);
            if(lateInit){Global.setCombatEngine(engine);h.bridge.prepareCombatScene(engine);}
            assertSame(engine,get(h.bridge,"deploymentEntryEngine"));
            var runtime=(CoopSharedDeploymentRuntime)get(h.bridge,"deploymentRuntime");
            assertNotNull(runtime);assertTrue(runtime.activeFor(engine,tx.child));
            var pilot=new CoopCombatInputCommand(tx.session,tx.child,r.b.id(),r.b.session.peerSessionId(),
                    1,1,key,0,0,0,0,-1,false,false,"").withDeployment(List.of("ship"));
            var attempts=new AtomicInteger();
            var persisted=new AtomicBoolean();
            if(fault.startsWith("repair")){
                tx.parentRepairs=()->{
                    if(attempts.incrementAndGet()<=(fault.equals("repairTwice")?2:1))
                        throw new IllegalStateException("interrupted parent repair write");
                    persisted.set(true);
                };
            } else if(!fault.equals("none")){
                var table=new LinkedHashMap<String,String>(CoopPursuitOrders.orders(r.saved)){
                    public String put(String k,String v){
                        if(v.contains("\"phase\":\"REVIEW\"")&&attempts.incrementAndGet()==1){
                            if(fault.equals("drop"))return super.get(k);
                            if(fault.equals("after"))super.put(k,v);
                            throw new IllegalStateException("interrupted pending write");
                        }
                        return super.put(k,v);
                    }
                };
                r.saved.put(CoopPursuitOrders.KEY,table);
            }
            r.h.net.wire.clear();
            for(long t:List.of(6L,60005L,60006L,60007L,60008L)){
                r.now.set(t);
                if(t==60005L){
                    assertEquals(CoopHostedTransfer.Status.EXPIRED,tx.status(r.h.session,r.h.net::isPeerConnected,t));
                    call(h.bridge,"driveSharedTransitionInCombat",new Class<?>[]{long.class},t);
                    assertEquals(CoopBattleTransition.Phase.ABORTED,h.model().phase());
                }
                if(t>60005L && !fault.equals("none"))call(h.bridge,"checkHostedTransfer",new Class<?>[]{long.class},t);
                // Input admission at the Bridge; no key events or UI calls.
                var consumed=new AtomicBoolean();
                var click=api(InputEventAPI.class,(m,a)->switch(m){
                    case "isMouseDownEvent"->true;
                    case "consume"->{consumed.set(true);yield null;}
                    case "isConsumed"->consumed.get();
                    default->null;
                });
                h.bridge.captureCombatInputEvents(engine,List.of(click));
                if(t==60005L && !fault.equals("none")){
                    long notices=r.h.net.wire.stream().filter(w->w.m().type()==coop.net.CoopMessages.Type.BATTLE_TRANSITION
                        && coop.net.CoopMessages.parseBattleTransition(w.m()).action()==coop.net.CoopMessages.BattleTransitionAction.ABORT).count();
                    System.out.println("expiry cut="+fault+" held="+h.bridge.saveHold("","")+" consumed="+consumed+" sent="+notices+" attempts="+attempts);
                    assertTrue(notices>0,"missing ABORT notice after irreversible local revocation");
                    assertEquals("NATIVE_RETURN",h.bridge.saveHold("",""));
                }
                assertTrue(consumed.get());
                h.bridge.enqueueCombatInput(r.b.id(),pilot,t);
                for(var e:List.of(r.h,r.a,r.b))for(String action:List.of("PLAN","REQUEST"))
                    h.bridge.handle(deployment(e,tx.child,action));
                assertTrue(((Deque<?>)get(h.bridge,"queuedCombatInputs")).isEmpty());
                assertTrue(((Map<?,?>)get(runtime,"plans")).isEmpty());
                assertEquals(600,runtime.pool.remaining());
                assertEquals(0,scene.spawns);assertTrue(scene.ships.isEmpty());assertTrue(scene.pending.isEmpty());
                assertTrue(scene.deployed.isEmpty());
            }
            if(fault.startsWith("repair"))assertTrue(persisted.get());
            if(!fault.equals("none"))assertNull(get(h.bridge,"hostedTransfer"),"unresolved parent write must retry");
            var finalOrder=CoopPursuitOrders.read(r.saved,"b290",tx.parent);
            for(var k:List.of("fees","owner","parent","holder","target","operation"))assertEquals(order.get(k),finalOrder.get(k));
            assertEquals(CoopPursuitOrders.REVIEW,finalOrder.get("phase"));assertTrue(CoopPursuitOrders.blocked(r.saved,"b290"));
            assertEquals(1,ended.get());assertTrue(paused.get());assertTrue(h.bridge.needsOriginalSceneForSave());
            System.out.println("F38 budget command="+command+" late="+lateInit+" end="+ended+" dp="+runtime.pool.remaining()
                    +" bodies="+scene.deployed.size()+" spawns="+scene.spawns+" original=held");
        }
    }
}
