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

import static coop.combat.CoopFreshPursuitInvitation297Test.*;
import static coop.combat.CoopPursuitOrders.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
/** N20, F28. Each local engine has its own live FID and queue. No exit injection. */
class CoopSecondScene53Test {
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


    class Replica implements AutoCloseable {
        final CoopInvitationLifecycle293Test.View view;
        final CoopBattleTransition round;
        final CoopBattleBridge bridge;
        final CombatEngineAPI engine;
        final SectorAPI localSector;
        final AtomicInteger ended=new AtomicInteger();
        final AtomicBoolean paused=new AtomicBoolean();
        final End local;
        Replica(Rig r,End seat,String id,boolean commandOnly)throws Exception{
            local=seat;
            view=new CoopInvitationLifecycle293Test.View(local,r);
            bridge=view.bridge;var sid=r.h.session.sessionId();
            round=new CoopBattleTransition(sid,"st1."+id,id,r.h.id(),local.id(),1);
            assertTrue(round.apply(OFFER,r.h.id(),"",1));
            assertTrue(round.apply(ACCEPT,local.id(),"",2));
            assertTrue(round.apply(START,r.h.id(),"",3));
            set(bridge,"sharedBattleTransition",round);
            ((List<String>)get(bridge,"sharedTransitionNpcFleetIds")).add("b290");
            set(bridge,"sharedTransitionLocationName","Corvus");
            var nativeBattle=((FleetEncounterContextPlugin)view.menu.getContext()).getBattle();
            var where=api(LocationAPI.class,(m,a)->m.equals("getName")?"Corvus":null);
            var fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){
                case "getBattle"->view.left?null:nativeBattle;case "getContainingLocation"->where;
                default->null;
            });
            localSector=SectorAPI.class.cast(java.lang.reflect.Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),
                    new Class<?>[]{SectorAPI.class},(p,m,a)->m.getName().equals("getPlayerFleet")?fleet:m.invoke(view.sector,a)));

            var creation=new BattleCreationContext(fleet,FleetGoal.ATTACK,CoopCombatAuthorityExit281Test.enemy("b290"),FleetGoal.ESCAPE);

            var ui=api(CombatUIAPI.class,(m,a)->switch(m){
                case "isShowingCommandUI"->!commandOnly&&local==r.a;case "isShowingDeploymentDialog"->!commandOnly&&local==r.b;
                default->null;
            });
            engine=api(CombatEngineAPI.class,(m,a)->switch(m){
                case "getContext"->creation;case "isInCampaign"->true;case "getShips"->List.of();
                case "getCombatUI"->ui;case "setPaused"->{paused.set((boolean)a[0]);yield null;}
                case "isPaused"->paused.get();
                case "endCombat"->{assertNull(a[1]);ended.incrementAndGet();yield null;}
                default->null;
            });
        }
        void use(){
            Global.setSector(localSector);Global.setCombatEngine(engine);state.set(GameState.COMBAT);
        }
        CoopMessages.Message open(Rig r)throws Exception{
            use();bridge.prepareCombatScene(engine);
            assertSame(engine,get(bridge,"deploymentEntryEngine"));
            bridge.onCombatFrame(engine,r.now.get());
            assertEquals(CoopBattleTransition.Phase.SCENE_READY,round.phase());
            return local.net.wire.stream().map(w->w.m()).filter(m->m.type()==CoopMessages.Type.BATTLE_TRANSITION
                    &&CoopMessages.parseBattleTransition(m).action()==CoopMessages.BattleTransitionAction.SCENE_READY)
                .findFirst().orElseThrow().withSenderId(local.id());
        }
        void revoke(CoopMessages.Message msg,long now)throws Exception{
            use();bridge.handle(msg);bridge.handle(msg);bridge.onCombatFrame(engine,now);
            assertEquals(CoopBattleTransition.Phase.ABORTED,round.phase());
            assertEquals(1,ended.get());assertTrue(paused.get());
            assertFalse(bridge.submitFleetCommand(CoopFleetCommand.Action.FULL_RETREAT,"","",now));
            assertTrue(local.net.wire.stream().noneMatch(w->w.m().type()==CoopMessages.Type.FLEET_COMMAND_REQUEST));
            assertEquals("NATIVE_RETURN",bridge.saveHold("",""));assertTrue(round.committedParticipantPlayerIds().isEmpty());
            assertNull(get(bridge,"pendingResult"));
        }
        public void close(){view.close();}
    }
    @ParameterizedTest @CsvSource({"false,false,false","true,false,true","false,true,false","true,true,true","true,true,false","false,true,true"})
    void secondContactAfterPaidParent(boolean hosted, boolean aScene, boolean reverse)throws Exception{
        contact(hosted,aScene,reverse,false);
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(booleans={true,false})
    void renewedOwnerNeedsTheOriginalFrameAgain(boolean reverse)throws Exception{
        contact(true,true,reverse,true);
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(booleans={true,false})
    void ownerRenewalBeforeCommitThenASeatExpiresInBattle(boolean ownerExpires)throws Exception {
        contact(true,true,!ownerExpires,true,true);
    }

    /** No blocking panel from the outset in this variant. No native dismissal or return injected. */
    private void exerciseInput(Rig r,Host host,CombatEngineAPI he,CoopFleetCommandScopeBridgeTest.World world,
                               Replica departed,Replica survivor)throws Exception {
        var round=host.model();
        String sid=round.sessionId(),expired=departed.local.id(),remaining=survivor.local.id();
        for(var seat:List.of(survivor,departed)){
            seat.use();
            assertFalse(seat.bridge.submitFleetCommand(CoopFleetCommand.Action.FULL_RETREAT,"","",r.now.get()));
            var commit=r.h.net.wire.stream().filter(w->w.to().equals(seat.local.id())).map(Wire::m)
                    .filter(m->m.type()==CoopMessages.Type.BATTLE_TRANSITION &&
                           CoopMessages.parseBattleTransition(m).action()==CoopMessages.BattleTransitionAction.COMMIT
                           && round.battleId().equals(CoopMessages.parseBattleTransition(m).battleId()))
                    .toList();
            assertEquals(1,commit.size());
            seat.bridge.handle(commit.get(0));seat.bridge.handle(commit.get(0));
            seat.bridge.onCombatFrame(seat.engine,r.now.incrementAndGet());
            assertEquals(CoopBattleTransition.Phase.ACTIVE,seat.round.phase());
            assertEquals(0,seat.ended.get());
            world.add(seat.local.id(),seat==departed?"departing":"remaining",false);
        }
        host.use();Global.setCombatEngine(he);
        host.bridge.onCombatFrame(he,r.now.incrementAndGet());
        var stale=sendOrder(r,host,he,departed,CoopFleetCommand.Code.QUEUED);
        String oldLease=departed.local.session.peerSessionId();
        r.h.net.connected.remove(expired);r.h.session.peerRegistry().markReconnecting(expired);
        long deadline=r.now.get()+60000;
        host.bridge.observeDelegatedDrop(sid,expired,oldLease,deadline);
        r.now.set(deadline-1);
        host.bridge.beforeHostGraceExpires(sid,expired,r.now.get());
        assertTrue(round.isParticipant(expired));
        r.now.set(deadline);
        host.bridge.beforeHostGraceExpires(sid,expired,r.now.get());
        assertFalse(round.isParticipant(expired));
        assertTrue(round.isParticipant(remaining));
        assertTrue(round.committedRound().rewardPlayers().containsAll(Set.of(expired,remaining)));
        assertNotEquals(oldLease,CoopMultiplayerLifecycle285Test.renew(r,departed.local));
        host.bridge.onCombatFrame(he,r.now.incrementAndGet());
        host.bridge.handle(stale);
        assertEquals(CoopFleetCommand.Code.UNAUTHORIZED,
                CoopMessages.parseFleetCommandResult(answer(r,expired)).code());
        assertEquals(List.of(),world.calls);
        var current=sendOrder(r,host,he,survivor,CoopFleetCommand.Code.QUEUED);
        host.bridge.onCombatFrame(he,r.now.incrementAndGet());
        var done=answer(r,remaining);
        assertEquals(CoopFleetCommand.Code.APPLIED,CoopMessages.parseFleetCommandResult(done).code());
        host.bridge.handle(current);host.bridge.handle(stale);
        host.bridge.onCombatFrame(he,r.now.incrementAndGet());
        assertEquals(List.of("normal:orderRetreat:remaining"),world.calls);
        survivor.use();survivor.bridge.handle(done);
        assertNull(get(survivor.bridge,"pendingFleetCommand"));
        host.use();Global.setCombatEngine(he);
        assertEquals(CoopBattleTransition.Phase.ACTIVE,round.phase());
        assertEquals(Set.of(remaining),round.participantPlayerIds());
        System.out.println("F28 13-07 13-13 short reconnect COMMIT A/B, expired="+(departed.local==r.a?"A":"B")
                +" at="+deadline+" stale=UNAUTHORIZED active APPLIED="+world.calls+" both retain original participation");
    }
    private CoopMessages.Message sendOrder(Rig r,Host host,CombatEngineAPI he,Replica seat,CoopFleetCommand.Code expected)
            throws Exception{
        seat.use();assertTrue(seat.bridge.submitFleetCommand(CoopFleetCommand.Action.FULL_RETREAT,"","",r.now.incrementAndGet()));
        var req=seat.local.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.FLEET_COMMAND_REQUEST)
                .reduce((a,b)->b).orElseThrow();
        host.use();Global.setCombatEngine(he);
        assertEquals(host.model().battleId(),CoopMessages.parseFleetCommandRequest(req).battleId());
        host.bridge.handle(req);
        assertEquals(expected,CoopMessages.parseFleetCommandResult(answer(r,seat.local.id())).code());
        return req;
    }
    private static CoopMessages.Message answer(Rig r,String seat){
        return r.h.net.wire.stream().filter(w->w.to().equals(seat)).map(Wire::m)
                .filter(m->m.type()==CoopMessages.Type.FLEET_COMMAND_RESULT).reduce((a,b)->b).orElseThrow();
    }
    @Test void expiryBeforeAnyClientCreatesTheChildAllowsDifferentTargetWithFreshConsent() throws Exception{
        contact(false,false,false,false,true);
    }

    /** Independent upstream control. No previous child engine, command map or deployment
     * exists here. Fresh engine frames are stimuli, not observations of native UI return. */
    private void nextTarget(Rig r,Host host,Replica av,Replica bv,CoopHostedTransfer tx)throws Exception{
        var old=host.model();
        r.h.net.connected.remove(av.local.id());
        String sid=r.h.session.sessionId(),lease=av.local.session.peerSessionId();
        tx.drop(sid,av.local.id(),lease,60012);
        r.now.set(60012);
        assertNotEquals(lease,CoopMultiplayerLifecycle285Test.renew(r,av.local));
        CoopOrderFence53Test.poll(host,60012);
        assertEquals(CoopBattleTransition.Phase.ABORTED,old.phase());
        assertTrue(old.committedParticipantPlayerIds().isEmpty());
        var guests=List.of(bv,av);
        var abandoned=new HashMap<Replica,CoopMessages.Message>();
        for(var seat:guests){
            var abort=directed(r,seat,CoopMessages.BattleTransitionAction.ABORT);
            abandoned.put(seat,abort);
            Global.setSector(seat.localSector);
            seat.bridge.handle(abort);seat.bridge.handle(abort);
            assertEquals(CoopBattleTransition.Phase.ABORTED,seat.round.phase());
            assertFalse(seat.bridge.submitFleetCommand(CoopFleetCommand.Action.FULL_RETREAT,"","",60013));
        }
        for(var bridge:List.of(host.bridge,av.bridge,bv.bridge)){
            assertFalse((boolean)get(bridge,"localBattleActive"));
            assertNull(get(bridge,"deploymentEntryEngine"));
            assertFalse(bridge.needsOriginalSceneForSave());
        }
        assertTrue(r.ends.stream().flatMap(e->e.net.wire.stream()).noneMatch(w->w.m().type()==CoopMessages.Type.BATTLE_BEGIN));
        var world=new CoopFleetCommandScopeBridgeTest.World();
        host.bridge.setCombatEntityMapper(world::entityId);
        var next=new CoopCombatAuthorityExit281Test.Engine();next.target="other-d3";
        var stage=host.stage(next.target);
        var context=new BattleCreationContext(host.player,FleetGoal.ATTACK,stage.target,FleetGoal.ESCAPE);
        assertSame(stage.battle,host.player.getBattle());
        var he=CombatEngineAPI.class.cast(java.lang.reflect.Proxy.newProxyInstance(
                CombatEngineAPI.class.getClassLoader(),new Class<?>[]{CombatEngineAPI.class},
                (p,m,v)->switch(m.getName()){
                    case "getContext"->context;
                    case "getShips","getFleetManager","isEntityInPlay","getPlayerShip"->m.invoke(world.engine,v);
                    default->m.invoke(next.api,v);
                }));
        host.use();state.set(GameState.COMBAT);Global.setCombatEngine(he);
        r.now.set(65000);
        host.bridge.prepareCombatScene(he);
        host.bridge.onCombatFrame(he,r.now.get());
        var fresh=host.model();
        assertNotEquals(old.battleId(),fresh.battleId(),"old abort blocked a new BattleAPI, ends="+next.ends+" paused="+next.paused
                +" hold="+host.bridge.saveHold("","")+" active="+get(host.bridge,"localBattleActive"));
        assertEquals(CoopBattleTransition.Phase.OFFERED,fresh.phase());
        var engines=new HashMap<Replica,CoopCombatAuthorityExit281Test.Engine>();
        for(var seat:guests){
            Global.setSector(seat.localSector);
            var invite=directed(r,seat,CoopMessages.BattleTransitionAction.OFFER);
            seat.bridge.handle(invite);
            assertFalse(seat.bridge.acceptBattleInvitation(old.transitionId()));
            assertTrue(seat.bridge.acceptBattleInvitation(fresh.transitionId()));
            host.use();host.bridge.handle(CoopUnusedSeat53Test.last(seat.local,CoopMessages.BattleTransitionAction.ACCEPT));
        }
        assertEquals(CoopBattleTransition.Phase.STARTING,fresh.phase());
        for(var seat:guests){
            var replica=new CoopCombatAuthorityExit281Test.Engine();replica.target=next.target;engines.put(seat,replica);
            Global.setSector(seat.localSector);Global.setCombatEngine(replica.api);
            seat.bridge.handle(directed(r,seat,CoopMessages.BattleTransitionAction.START));
            seat.bridge.prepareCombatScene(replica.api);
            seat.bridge.onCombatFrame(replica.api,r.now.incrementAndGet());
            var ready=CoopUnusedSeat53Test.last(seat.local,CoopMessages.BattleTransitionAction.SCENE_READY);
            host.use();Global.setCombatEngine(he);
            host.bridge.handle(ready);
        }
        assertEquals(CoopBattleTransition.Phase.ACTIVE,fresh.phase());
        for(var seat:guests){
            var replica=engines.get(seat);
            Global.setSector(seat.localSector);Global.setCombatEngine(replica.api);
            seat.bridge.handle(directed(r,seat,CoopMessages.BattleTransitionAction.COMMIT));
            seat.bridge.handle(abandoned.get(seat));
            seat.bridge.onCombatFrame(replica.api,r.now.incrementAndGet());
            var model=(CoopBattleTransition)get(seat.bridge,"sharedBattleTransition");
            assertEquals(CoopBattleTransition.Phase.ACTIVE,model.phase());
            assertEquals(fresh.battleId(),model.battleId());
            assertEquals(0,replica.ends);
            world.add(seat.local.id(),seat==av?"A54":"B54",false);
        }
        host.use();Global.setCombatEngine(he);
        host.bridge.onCombatFrame(he,r.now.incrementAndGet());
        for(var seat:guests){
            var replica=engines.get(seat);
            for(int attempt=0;attempt<2;attempt++){
                Global.setSector(seat.localSector);Global.setCombatEngine(replica.api);
                assertTrue(seat.bridge.submitFleetCommand(CoopFleetCommand.Action.FULL_RETREAT,"","",r.now.incrementAndGet()));
                var req=seat.local.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.FLEET_COMMAND_REQUEST)
                        .reduce((x,y)->y).orElseThrow();
                host.use();Global.setCombatEngine(he);
                host.bridge.handle(req);
                var ack=answer(r,seat.local.id());
                if(attempt==0&&seat==av){
                    assertEquals(CoopFleetCommand.Code.STALE_REVISION,CoopMessages.parseFleetCommandResult(ack).code());
                    Global.setSector(seat.localSector);Global.setCombatEngine(replica.api);
                    seat.bridge.handle(ack);
                    continue;
                }
                assertEquals(CoopFleetCommand.Code.QUEUED,CoopMessages.parseFleetCommandResult(ack).code());
                host.bridge.onCombatFrame(he,r.now.incrementAndGet());
                var done=answer(r,seat.local.id());
                assertEquals(CoopFleetCommand.Code.APPLIED,CoopMessages.parseFleetCommandResult(done).code());
                host.bridge.handle(req);
                Global.setSector(seat.localSector);Global.setCombatEngine(replica.api);
                seat.bridge.handle(done);assertNull(get(seat.bridge,"pendingFleetCommand"));
                break;
            }
        }
        host.use();Global.setCombatEngine(he);
        host.bridge.onCombatFrame(he,r.now.incrementAndGet());
        assertEquals(List.of("normal:orderRetreat:B54","normal:orderRetreat:A54"),world.calls);
        assertEquals(0,next.ends);
        System.out.println("F28 13-07 13-13 before any native child scene, expiry at 60012, both reaccepted fresh COMMIT, old abort inert "+world.calls);
    }
    private static CoopMessages.Message directed(Rig r,Replica seat,CoopMessages.BattleTransitionAction action){
        return r.h.net.wire.stream().filter(w->w.to().equals(seat.local.id())).map(Wire::m)
                .filter(m->m.type()==CoopMessages.Type.BATTLE_TRANSITION
                        &&CoopMessages.parseBattleTransition(m).action()==action).reduce((a,b)->b).orElseThrow();
    }
    private void contact(boolean hosted,boolean aScene,boolean reverse,boolean resume)throws Exception{
        contact(hosted,aScene,reverse,resume,false);
    }
    private void contact(boolean hosted,boolean aScene,boolean reverse,boolean resume,boolean exercise)throws Exception{
        try(var r=new Rig(3);var host=new Host(r,3)){
            Stage old=null;
            if(reverse){
                old=host.stage("b290");
                host.sealPrior(old,r.a.id(),Set.of(r.h.id(),r.a.id(),r.b.id()));
            }
            var stage=host.stage("b290");
            var s=r.h.session;
            String sid=s.sessionId(),a=r.a.id(),h=r.h.id(),b=r.b.id(),target="b290";
            var seats=Set.of(a,b);
            var blank=new CoopBattleTransition(sid,"st1.initial","initial",h,seats,1);
            var initial=new CoopD11DFRoomLifecycleMatrixTest().copyClosed(r,blank,h,seats);
            String one=CoopBattleIdentity.createId(sid,h,77);
            var first=new CoopHostedTransfer(s,initial,one,target,a,seats,"P1",2,60000);
            var m=new CoopBattleTransition(sid,"st1."+one,one,h,seats,2);
            var fee=Map.of("storyPoints","19","credits","500","supplies","55");
            var wallet=new LinkedHashMap<>(fee);wallet.put("storyPoints","20");
            assertEquals(first.operation,beforeForce(r.saved,first,a,2,wallet));
            assertTrue(afterForce(r.saved,first,a,first.operation,fee));
            assertTrue(dispatch(r.saved,first,a,2,()->fee,()->{}));
            var proof=Map.<String,Object>of("round","initial","session",sid,"earned",List.of(h,a,b),"lost",Map.of(b,List.of("ship")));
            rememberParent(r.saved,first,proof);
            assertTrue(first.apply(s,r.h.net::isPeerConnected,m,OFFER,h,"",3));
            for(String g:seats)assertTrue(first.apply(s,r.h.net::isPeerConnected,m,ACCEPT,g,"",3));
            assertTrue(first.apply(s,r.h.net::isPeerConnected,m,START,h,"",4));
            for(String g:seats)assertTrue(first.apply(s,r.h.net::isPeerConnected,m,SCENE_READY,g,"",4));
            assertTrue(first.apply(s,r.h.net::isPeerConnected,m,COMMIT,h,"",5));
            assertTrue(m.apply(RETURN_BEGIN,h,"WIN",6));
            for(String g:seats)assertTrue(m.apply(RETURN_READY,g,"",6));
            assertTrue(m.apply(RETURN_COMMIT,h,"",7));

            r.now.set(9);
            host.sealPrior(stage,a,Set.of(a,b,h));
            assertEquals(one,host.model().battleId());
            set(call(host.bridge,"continuation",new Class<?>[0]),"dispatchVersion","G29|menu|PURSUE");
            var previousOrder=new LinkedHashMap<>(orders(r.saved));
            if(old!=null){
                host.current.set(old.dialog);host.currentBattle.set(old.battle);
                assertFalse(host.bridge.onHostFleetEngageSelected(old.dialog,"stale",OptionId.PURSUE,"FID"));
                host.current.set(stage.dialog);host.currentBattle.set(stage.battle);
                var live=stage.context.get();
                stage.context.set(new ReturnedContext(old.battle));
                assertFalse(host.bridge.onHostFleetEngageSelected(stage.dialog,"old target",OptionId.PURSUE,"FID"));
                stage.context.set(live);
            }
            assertFalse(host.bridge.onHostFleetEngageSelected(stage.dialog,"other",OptionId.ENGAGE,"FID"));
            assertTrue(host.bridge.shouldBlockStaleGuestEngage(stage.dialog,OptionId.ENGAGE));
            assertFalse(canExtendHosted(r.saved,sid,one,b,target));
            assertFalse(canExtendHosted(r.saved,sid,"unrelated",a,target));
            assertFalse(canExtendHosted(r.saved,"different",one,a,target));
            assertFalse(canExtendHosted(r.saved,sid,one,a,"different"));
            assertFalse(host.bridge.onHostFleetEngageSelected(stage.dialog,"force",OptionId.FORCE_ENGAGE,"FID"));
            assertEquals(previousOrder,orders(r.saved));
            assertTrue(canExtendHosted(r.saved,sid,one,a,target));
            assertTrue(host.bridge.onHostFleetEngageSelected(stage.dialog,"pursuit",OptionId.PURSUE,"FID"));
            var tx=(CoopHostedTransfer)get(host.bridge,"hostedTransfer");
            assertNotNull(tx);assertEquals(a,tx.owner);assertEquals(one,tx.parent);
            var second=host.model();
            var prior=read(r.saved,target,"initial");
            assertEquals("CONTINUED",prior.get("resolution"));assertEquals(proof,prior.get("parentProof"));
            assertEquals(first.operation,prior.get("operation"));assertEquals(fee,prior.get("storyAfter"));
            for(var g:seats)assertTrue(tx.apply(s,r.h.net::isPeerConnected,second,ACCEPT,g,"",10));
            assertTrue(tx.apply(s,r.h.net::isPeerConnected,second,START,h,"",11));
            assertFalse(tx.apply(s,r.h.net::isPeerConnected,second,COMMIT,b,"",11));
            var repair=new AtomicInteger();tx.parentRepairs=repair::incrementAndGet;
            var ctx=new BattleCreationContext(host.player,FleetGoal.ATTACK,stage.target,FleetGoal.ESCAPE);
            var stops=new AtomicInteger();
            var world=new CoopFleetCommandScopeBridgeTest.World();
            if(exercise)host.bridge.setCombatEntityMapper(world::entityId);
            var hui=api(CombatUIAPI.class,(n,x)->n.equals("isShowingDeploymentDialog")?!exercise:null);
            var he=api(CombatEngineAPI.class,(n,x)->switch(n){
                case "getContext"->ctx;case "isInCampaign"->true;case "getCombatUI"->hui;
                case "getShips"->exercise?world.engine.getShips():List.of();
                case "getPlayerShip"->exercise?world.engine.getPlayerShip():null;
                case "isEntityInPlay"->exercise&&world.engine.isEntityInPlay((CombatEntityAPI)x[0]);
                case "getFleetManager"->exercise?world.engine.getFleetManager((int)x[0]):null;
                case "endCombat"->{assertNull(x[1]);stops.incrementAndGet();yield null;}default->null;
            });
            try(var av=new Replica(r,r.a,tx.child,exercise);var bv=new Replica(r,r.b,tx.child,exercise)){
                r.now.set(12);
                if(exercise&&!resume){
                    host.use();
                    nextTarget(r,host,av,bv,tx);
                    assertEquals(prior,read(r.saved,target,"initial"));
                    assertEquals(REVIEW,read(r.saved,target,one).get("phase"));
                    assertEquals(1,repair.get());assertEquals(0,stops.get());
                    return;
                }
                if(hosted&&reverse){host.use();state.set(GameState.COMBAT);Global.setCombatEngine(he);host.bridge.prepareCombatScene(he);}
                for(var seat:reverse?List.of(av,bv):List.of(bv,av)){
                    if(seat==av&&!aScene)continue;
                    var ready=seat.open(r);
                    host.use();Global.setCombatEngine(hosted&&reverse?he:null);
                    host.bridge.handle(ready);
                    assertFalse(second.waitingForScene().contains(seat.local.id()));
                }
                host.use();state.set(hosted?GameState.COMBAT:GameState.CAMPAIGN);Global.setCombatEngine(hosted?he:null);
                if(hosted){host.bridge.prepareCombatScene(he);assertSame(he,get(host.bridge,"deploymentEntryEngine"));}
                r.h.net.connected.remove(a);
                tx.drop(sid,a,r.a.session.peerSessionId(),60012);
                assertFalse(tx.apply(s,r.h.net::isPeerConnected,second,COMMIT,h,"",13));
                if(resume){
                    String oldLease=r.a.session.peerSessionId();
                    assertNotEquals(oldLease,CoopMultiplayerLifecycle285Test.renew(r,r.a));
                    r.now.set(1750);
                    CoopOrderFence53Test.poll(host,1750);
                    assertEquals(Set.of(a),second.waitingForScene());
                    host.bridge.onCombatFrame(he,1750);
                    assertTrue(second.committedParticipantPlayerIds().isEmpty());
                    av.use();r.a.net.wire.clear();r.now.set(1850);av.bridge.onCombatFrame(av.engine,1850);
                    var again=r.a.net.wire.stream().map(w->w.m()).filter(x->x.type()==CoopMessages.Type.BATTLE_TRANSITION
                        &&CoopMessages.parseBattleTransition(x).action()==CoopMessages.BattleTransitionAction.SCENE_READY)
                        .findFirst().orElseThrow().withSenderId(a);
                    host.use();Global.setCombatEngine(he);
                    host.bridge.handle(again);host.bridge.handle(again);
                    assertEquals(CoopBattleTransition.Phase.ACTIVE,second.phase());
                    assertEquals(seats,second.committedParticipantPlayerIds());
                    var entered=read(r.saved,target,one);
                    assertEquals(ENTERED,entered.get("phase"));assertEquals(tx.operation,entered.get("operation"));
                    tx.drop(sid,a,oldLease,1851);tx.cancel(sid,tx.child,"old expiry");
                    assertEquals(entered,read(r.saved,target,one));
                    assertEquals(prior,read(r.saved,target,"initial"));
                    assertEquals(0,repair.get());assertEquals(0,stops.get());
                    if(exercise){
                        exerciseInput(r,host,he,world,reverse?bv:av,reverse?av:bv);
                        assertEquals(prior,read(r.saved,target,"initial"));
                        assertEquals(entered,read(r.saved,target,one));
                        assertEquals(0,repair.get());assertEquals(0,stops.get());
                    }
                    System.out.println("N20 original-A-renewed H live COMMIT second.entered priorFeePreserved=true reverse="+reverse);
                    return;
                }
                r.h.net.wire.clear();
                CoopOrderFence53Test.poll(host,60012);
                assertEquals(CoopBattleTransition.Phase.ABORTED,second.phase());
                if(hosted)host.bridge.onCombatFrame(he,60012);
                var abort=r.h.net.wire.stream().map(w->w.m()).filter(x->x.type()==CoopMessages.Type.BATTLE_TRANSITION
                    &&CoopMessages.parseBattleTransition(x).action()==CoopMessages.BattleTransitionAction.ABORT)
                    .findFirst().orElseThrow().withSenderId(h);
                assertEquals(hosted?1:0,stops.get());
                for(var seat:reverse?List.of(bv,av):List.of(av,bv))if(seat==bv||aScene)seat.revoke(abort,60013);
                host.use();Global.setCombatEngine(hosted?he:null);
                assertEquals(1,repair.get()); assertEquals(0,r.h.settled);
                tx.cancel(sid,tx.child,"stale");first.cancel(sid,one,"stale");
                assertEquals(prior,read(r.saved,target,"initial"));
                assertEquals(REVIEW,read(r.saved,target,one).get("phase"));assertEquals(List.of(),read(r.saved,target,one).get("occupied"));
                assertTrue(second.committedParticipantPlayerIds().isEmpty());
                assertEquals("",beforeForce(r.saved,first,a,60014,wallet));
                assertFalse(r.h.co.offer("other",b,1,"enemy","Corvus"),"no second connected guest");
                CoopMultiplayerLifecycle285Test.renew(r,r.a);
                assertFalse(r.h.co.offer(target,b,2,"enemy","Corvus"));
                assertTrue(r.h.co.offer("other",b,3,"enemy","Corvus"));
                System.out.println("N20 b290 H="+hosted+" A="+aScene+" reverse="+reverse+" endHAB="+stops+"/"+av.ended+"/"+bv.ended+
                    " parent.SP=20->19 repairs="+repair+" childCredit=0 otherOffer=true nativeReturn=unconfirmed");
            }
        }
    }
}
