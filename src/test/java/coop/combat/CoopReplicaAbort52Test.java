package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetGoal;
import coop.net.CoopMessages;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static coop.combat.CoopBattleTransition.Action.*;
import static org.junit.jupiter.api.Assertions.*;

/** D3 F38 localReplica != H shared. Verify real BATTLE_BEGIN/SCENE_READY and neutral BATTLE_END. */
class CoopReplicaAbort52Test {
    final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
    final AtomicReference<GameState> state=new AtomicReference<>(GameState.CAMPAIGN);
    CombatEngineAPI oldEngine;
    @BeforeEach void setup(){
        settings.setup(); oldEngine=Global.getCombatEngine(); Global.setCombatEngine(null);
        var old=Global.getSettings();
        Global.setSettings(SettingsAPI.class.cast(java.lang.reflect.Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(),
                new Class<?>[]{SettingsAPI.class},(p,m,a)->m.getName().equals("getCurrentState")?state.get():m.invoke(old,a))));
    }
    @AfterEach void reset(){Global.setCombatEngine(oldEngine);settings.reset();}

    @ParameterizedTest @CsvSource({"2,A,false","3,A,false","3,B,false","3,B,true"})
    void acceptedSceneClosesTheLocalReplicaAndOnlyThisReplica(int count,String seat,boolean tickFirst)throws Exception{
        try(var r=new Rig(count)){
            var local=seat.equals("A")?r.a:r.b;
            try(var view=new CoopInvitationLifecycle293Test.View(local,r)){
                var bridge=view.bridge;
                var sid=r.h.session.sessionId();
                var id=CoopBattleIdentity.createId(sid,r.h.id(),23205);
                var round=new CoopBattleTransition(sid,"st1."+id,id,r.h.id(),local.id(),1);
                assertTrue(round.apply(OFFER,r.h.id(),"",1));
                assertTrue(round.apply(ACCEPT,local.id(),"",2));
                assertTrue(round.apply(START,r.h.id(),"",3));
                set(bridge,"sharedBattleTransition",round);
                ((List<String>)get(bridge,"sharedTransitionNpcFleetIds")).add("npc");
                set(bridge,"sharedTransitionLocationName","Corvus");
                var nativeBattle=((FleetEncounterContextPlugin)view.menu.getContext()).getBattle();
                var where=api(LocationAPI.class,(m,a)->m.equals("getName")?"Corvus":null);
                var fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){
                    case "getBattle"->view.left?null:nativeBattle;case "getContainingLocation"->where;
                    default->null;
                });
                var sector=SectorAPI.class.cast(java.lang.reflect.Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),
                        new Class<?>[]{SectorAPI.class},(p,m,a)->m.getName().equals("getPlayerFleet")?fleet:m.invoke(view.sector,a)));
                Global.setSector(sector);state.set(GameState.COMBAT);
                var creation=new BattleCreationContext(fleet,FleetGoal.ATTACK,CoopCombatAuthorityExit281Test.enemy("npc"),FleetGoal.ATTACK);
                var ended=new AtomicInteger();
                var engine=api(CombatEngineAPI.class,(m,a)->switch(m){
                    case "isInCampaign"->true;
                    case "getContext"->creation;
                    case "getShips"->List.of();
                    case "endCombat"->{assertNull(a[1]);ended.incrementAndGet();yield null;}
                    default->null;
                });
                Global.setCombatEngine(engine);
                r.now.set(10);
                bridge.prepareCombatScene(engine);
                assertSame(engine,get(bridge,"deploymentEntryEngine"));
                call(bridge,"beginLocalBattle",new Class<?>[]{CombatEngineAPI.class,CoopMessages.BattleKind.class,String.class,List.class},
                        engine,CoopMessages.BattleKind.PLAYER,"enemy",List.of("npc"));
                var actual=(String)get(bridge,"localBattleId");
                assertNotEquals(id,actual);
                assertTrue(CoopBattleIdentity.belongsTo(actual,sid,local.id()));
                assertEquals(CoopBattleTransition.Phase.SCENE_READY,round.phase());
                assertTrue((boolean)get(bridge,"localBattleSharesTransition"));
                assertEquals(1,local.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.BATTLE_BEGIN).count());
                r.now.set(20);
                bridge.handle(CoopInvitationLifecycle293Test.message(r,round,r.h,CoopMessages.BattleTransitionAction.ABORT,"A lost"));
                assertEquals(CoopBattleTransition.Phase.ABORTED,round.phase());
                assertEquals(1,ended.get());
                assertEquals("NATIVE_RETURN",bridge.saveHold("",""));
                Global.setCombatEngine(null);state.set(GameState.CAMPAIGN);
                if(tickFirst) {
                    call(bridge,"maybeEndLocalBattle",new Class<?>[]{long.class},22L);
                    assertTrue(local.net.wire.stream().noneMatch(w->w.m().type()==CoopMessages.Type.BATTLE_END));
                    assertEquals("NATIVE_RETURN",bridge.saveHold("",""));
                }
                assertTrue(bridge.onSharedGuestSettlement(view.dialog,api(EngagementResultAPI.class,(m,a)->null)));
                var ends=local.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.BATTLE_END).toList();
                System.out.println("REPLICA_CANCEL count="+count+" seat="+seat+" earlyCampaign="+tickFirst+" local="+actual
                        +" shared="+id+" hold="+bridge.saveHold("","")+" ends="+ends);
                assertFalse((boolean)get(bridge,"localBattleActive"),"matching replica stranded active");
                assertFalse(bridge.needsOriginalSceneForSave());
                assertNull(get(bridge,"deploymentEntryEngine"));assertFalse(view.showing.get());
                assertEquals(1,ends.size(),"retire the guest's own BEGIN exactly once");
                var next=CoopBattleIdentity.createId(sid,r.h.id(),23206);
                var initial=CoopCombatPause280Test.activate(bridge,local.session,r.h.id(),Set.of(local.id()),next);
                var nextId=CoopBattleIdentity.createId(sid,local.id(),17585);
                set(bridge,"localBattleId",nextId);set(bridge,"localBattleActive",true);
                bridge.handle(CoopInvitationLifecycle293Test.message(r,round,r.h,CoopMessages.BattleTransitionAction.ABORT,"stale"));
                assertTrue(bridge.onSharedGuestSettlement(view.dialog,api(EngagementResultAPI.class,(m,a)->nativeBattle)));
                assertEquals(nextId,get(bridge,"localBattleId"));assertTrue((boolean)get(bridge,"localBattleActive"));
                assertEquals(CoopBattleTransition.Phase.ACTIVE,initial.phase());
                assertTrue(ends.get(0).m().payloadJson().contains(actual));
                assertTrue(ends.get(0).m().payloadJson().contains("NOT_STARTED"));
                assertNull(get(bridge,"pendingResult"));assertFalse(round.acceptedActions().containsKey(COMMIT));
                assertFalse(local.net.wire.stream().anyMatch(w->Set.of(CoopMessages.Type.BATTLE_RESULT,CoopMessages.Type.ALLY_BATTLE_RESULT).contains(w.m().type())));
            }
        }
    }
}
