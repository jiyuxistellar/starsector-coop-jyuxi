package coop.combat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetGoal;
import coop.session.CoopPlayerInfo;
import coop.net.CoopMessages;
import static coop.net.CoopMessages.BattleTransitionAction.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopD11CFMultiReturnTest.invoke;
import static org.junit.jupiter.api.Assertions.*;

/** A real COMMIT and disconnect on two bridges. Native RC8 events and readbacks are controlled here. */
class CoopCommittedReturn55Test {
    final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
    CombatEngineAPI old;
    @BeforeEach void setup(){old=Global.getCombatEngine();settings.setup();}
    @AfterEach void reset(){Global.setCombatEngine(old);settings.reset();}

    @ParameterizedTest @ValueSource(strings={"callback","detached","pending","wrongBattle","wrongEngine","wrongOwner","wrongEntry",
            "wrongFleetBattle","changedLease","newSession","changedTransition","changedSeat","wrongDialog",
            "listenerBefore","listenerAfter","pendingOrder","renewedOrder","finishBefore","finishAfter","dismissBefore","dismissAfter","reentrant"})
    void expiredGuestOnlyRetiresItsOwnScene(String mode)throws Exception{
        try(var f=new CoopCombatDisconnectedReturnTest.FourPlayer(2)){
            var a=f.room.a;var me=a.id();var local=f.clients.get(me);var sid=a.session.sessionId();
            var inventory=new CoopExpiredHostPayout52Test.Inventory("A1");
            var before=inventory.read();
            var state=new AtomicReference<>(GameState.COMBAT);
            var active=new AtomicReference<BattleAPI>();
            var current=new AtomicReference<InteractionDialogAPI>();
            var involved=new AtomicBoolean(true);
            var done=new AtomicBoolean(false);
            var settingsBefore=Global.getSettings();
            Global.setSettings(SettingsAPI.class.cast(java.lang.reflect.Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(),
                    new Class<?>[]{SettingsAPI.class},(p,m,v)->m.getName().equals("getCurrentState")?state.get():m.invoke(settingsBefore,v))));
            var npc=CoopCombatAuthorityExit281Test.enemy("npc");
            var map=api(LocationAPI.class,(m,v)->m.equals("getName")?"Corvus":null);
            var own=api(CampaignFleetAPI.class,(m,v)->switch(m){
                case "getContainingLocation"->map;case "getBattle"->active.get();case "getFleetData"->inventory.data;case "getCargo"->inventory.cargo;default->null;
            });
            var leaves=new AtomicInteger();var finishes=new AtomicInteger();var dismissals=new AtomicInteger();
            var interrupted=new AtomicBoolean();
            var battle=api(BattleAPI.class,(m,v)->switch(m){
                case "getPlayerCombined"->own;case "getNonPlayerCombined"->npc;
                case "isDone"->done.get();case "isPlayerInvolved"->involved.get();
                case "isInvolved"->involved.get() && v[0]==own;case "getPlayerSide"->List.of(own);
                case "leave"->{assertSame(own,v[0]);assertEquals(false,v[1]);leaves.incrementAndGet();
                    involved.set(false);active.set(null);yield null;}
                case "finish"->{
                    assertEquals(BattleAPI.BattleSide.NO_JOIN,v[0]);assertEquals(false,v[1]);
                    if(mode.equals("finishBefore")&&!interrupted.getAndSet(true))throw new IllegalStateException("before finish");
                    if(mode.equals("reentrant")&&!interrupted.getAndSet(true))
                        assertTrue(local.onSharedGuestSettlement(current.get(),null));
                    finishes.incrementAndGet();done.set(true);
                    if(mode.equals("finishAfter")&&!interrupted.getAndSet(true))throw new NoSuchMethodError("after finish");
                    yield null;}
                default->null;
            });
            var other=api(BattleAPI.class,(m,v)->{if(m.equals("finish")||m.equals("leave"))fail("foreign battle");return null;});
            active.set(battle);
            var context=api(FleetEncounterContextPlugin.class,(m,v)->m.equals("getBattle")?battle:null);
            var plugin=api(InteractionDialogPlugin.class,(m,v)->m.equals("getContext")?context:null);
            var dialog=api(InteractionDialogAPI.class,(m,v)->switch(m){
                case "getPlugin"->plugin;
                case "dismiss"->{
                    if(mode.equals("dismissBefore")&&!interrupted.getAndSet(true))throw new IllegalStateException("before dismiss");
                    dismissals.incrementAndGet();current.set(null);
                    if(mode.equals("dismissAfter")&&!interrupted.getAndSet(true))throw new IllegalStateException("after dismiss");
                    yield null;}
                default->null;
            });
            current.set(dialog);
            var menu=api(CampaignUIAPI.class,(m,v)->switch(m){
                case "getCurrentInteractionDialog"->current.get();case "isShowingDialog"->current.get()!=null;default->null;
            });
            var sector=api(SectorAPI.class,(m,v)->switch(m){
                case "getPlayerFleet"->own;case "getCampaignUI"->menu;
                case "getPersistentData"->inventory.saved;case "getPlayerStats"->inventory.stats;default->null;
            });
            Global.setSector(sector);
            var ui=api(CombatUIAPI.class,(m,v)->m.equals("isShowingDeploymentDialog"));
            var ended=new AtomicInteger();
            var data=new HashMap<String,Object>();
            var listeners=new HashSet<Object>();var detaches=new AtomicInteger();
            var manager=api(com.fs.starfarer.api.combat.listeners.CombatListenerManagerAPI.class,(m,v)->switch(m){
                case "addListener"->{listeners.add(v[0]);yield null;}
                case "hasListener"->listeners.contains(v[0]);
                case "removeListener"->{
                    if(v[0] instanceof CoopCombatDeploymentEntry){
                        if(mode.equals("listenerBefore")&&!interrupted.getAndSet(true))throw new IllegalStateException("before listener removal");
                        detaches.incrementAndGet();listeners.remove(v[0]);
                        if(mode.equals("listenerAfter")&&!interrupted.getAndSet(true))throw new IllegalStateException("after listener removal");
                    }else listeners.remove(v[0]);
                    yield null;}
                default->null;
            });
            var creation=new BattleCreationContext(own,FleetGoal.ATTACK,npc,FleetGoal.ESCAPE);
            var engine=api(CombatEngineAPI.class,(m,v)->switch(m){
                case "isInCampaign"->true;case "getContext"->creation;
                case "getCombatUI"->ui;case "getCustomData"->data;case "getListenerManager"->manager;
                case "getShips","getMissiles","getProjectiles","getBeams"->List.of();
                case "endCombat"->{assertNull(v[1]);ended.incrementAndGet();yield null;}
                case "isCombatOver"->ended.get()>0;default->null;
            });
            Global.setCombatEngine(engine);
            invoke(local,"ensureAuthorityEngineReplica",new Class<?>[]{CombatEngineAPI.class,String.class},engine,f.battle);
            invoke(local,"rememberCommittedScene",new Class<?>[]{CombatEngineAPI.class,String.class},engine,me);
            local.prepareCombatScene(engine);
            CoopMessages.Message oldRequest=null;
            if(mode.equals("pendingOrder")){
                assertTrue(local.submitFleetCommand(CoopFleetCommand.Action.FULL_RETREAT,"","",10));
                oldRequest=a.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.FLEET_COMMAND_REQUEST).findFirst().orElseThrow();
                assertNotNull(get(local,"pendingFleetCommand"));
            }
            a.net.online=false;f.disconnect(a,true);a.net.wire.clear();
            f.room.now.set(59999);local.onCombatFrame(engine,f.room.now.get());
            assertEquals(0,ended.get());assertTrue(a.session.onChannelDisconnected());
            local.onCombatFrame(engine,f.room.now.addAndGet(1100));
            assertEquals(1,ended.get());assertEquals("ACTIVE",local.saveHold("",""));
            var cut=get(local,"cancelledDelegatedScene");assertNotNull(cut);
            assertNull(get(local,"pendingFleetCommand"),"expired command still queued");
            if(mode.equals("renewedOrder")){
                a.session.guestAcceptLobby(f.room.h.session.provisionalLobbyId(),new CoopPlayerInfo(f.room.h.id(),"H"));
                CoopMultiplayerLifecycle285Test.renew(f.room,a);a.net.online=true;
                assertFalse(local.submitFleetCommand(CoopFleetCommand.Action.FULL_RETREAT,"","",f.room.now.incrementAndGet()),
                        "replacement lease must not submit on the retired replica");
                assertTrue(a.net.wire.isEmpty());
            }
            var result=api(EngagementResultAPI.class,(m,v)->m.equals("getBattle")?battle:null);
            state.set(GameState.CAMPAIGN);Global.setCombatEngine(null);
            boolean detach=mode.equals("detached");
            if(mode.equals("pending")||detach){
                if(detach)current.set(null);
                local.tickCampaign(sector,false,f.room.now.incrementAndGet());
                assertEquals("ACTIVE",local.saveHold("",""),"early tick must not release the seat");
                assertEquals(false,get(cut,"returned"));
            }
            boolean reject=mode.startsWith("wrong")||mode.startsWith("changed")||mode.equals("newSession")||mode.equals("renewedOrder");
            if(mode.equals("wrongEngine"))Global.setCombatEngine(f.nativeHost.engine);
            if(mode.equals("wrongOwner"))set(local,"deploymentEntryOwner",f.room.h.id());
            if(mode.equals("wrongEntry"))set(local,"deploymentEntryBattle","another-round");
            if(mode.equals("wrongFleetBattle"))active.set(other);
            if(mode.equals("wrongDialog"))current.set(api(InteractionDialogAPI.class,(m,v)->null));
            if(mode.equals("changedTransition"))set(local,"sharedBattleTransition",new CoopBattleTransition(sid,"st2."+f.battle,
                    f.battle,f.room.h.id(),List.of(me),2));
            if(mode.equals("changedSeat"))a.session.startGuest("another");
            if(mode.equals("changedLease")||mode.equals("newSession")){
                a.session.guestAcceptLobby(f.room.h.session.provisionalLobbyId(),new CoopPlayerInfo(f.room.h.id(),"H"));
                a.session.guestAcceptHandshake(mode.equals("newSession")?"replacement":sid,"replacement-lease");
            }
            if(detach){
                active.set(null);involved.set(false);done.set(true);
                local.tickCampaign(sector,false,f.room.now.incrementAndGet());
            }else{
                assertTrue(local.onSharedGuestSettlement(dialog,mode.equals("wrongBattle")
                        ?api(EngagementResultAPI.class,(m,v)->m.equals("getBattle")?other:null):result));
            }
            if(mode.startsWith("finish")||mode.startsWith("dismiss")||mode.startsWith("listener")){
                assertEquals(false,get(cut,"returned"));assertTrue(local.needsOriginalSceneForSave());
                local.tickCampaign(sector,false,f.room.now.incrementAndGet());
            }
            assertEquals(!reject,get(cut,"returned"),mode);
            assertEquals(!reject,get(cut,"cleaned"),mode);
            if(!reject){
                assertTrue(listeners.stream().noneMatch(CoopCombatDeploymentEntry.class::isInstance));
                assertFalse(data.containsKey("coop.manual-entry.v1"));assertEquals(1,detaches.get());
                assertEquals("",local.saveHold("",""),"do not strand the expired guest transition");
                assertFalse((boolean)get(local,"localBattleActive"));assertNull(get(local,"deploymentEntryEngine"));
                assertNull(get(local,"pendingResult"));assertNull(get(local,"committedScene"));
                assertTrue(local.onSharedGuestSettlement(dialog,result));
                if(mode.equals("callback")){
                    var shell=api(InteractionDialogAPI.class,(m,v)->null);
                    assertTrue(local.onSharedGuestSettlement(shell,result),"do not forward the retired result after FID replacement");
                }
                local.tickCampaign(sector,false,f.room.now.incrementAndGet());
                assertEquals("",local.saveHold("",""));
            }
            int expected=reject||detach?0:1;
            assertEquals(expected,leaves.get());assertEquals(expected,finishes.get());assertEquals(expected,dismissals.get());
            assertTrue(a.net.wire.isEmpty());assertEquals(before,inventory.read());
            assertFalse(inventory.saved.containsKey("coop.sharedRewardPools.v1"));
            assertEquals(CoopBattleTransition.Phase.ACTIVE,f.model(f.host).phase());
            assertTrue((boolean)get(f.host,"localBattleActive"));
            System.out.println("F31 controlled="+mode+" nativeReturn="+get(cut,"returned")+" hold="+local.saveHold("","")
                    +" neutral="+finishes.get()+" dismissals="+dismissals.get()+" hostActive=true inventoryUnchanged=true");
            if(mode.equals("callback")||detach||oldRequest!=null)nextBattle(f,sector,local,state,dialog,result,oldRequest);
        }
    }

    /** Keep both bridges. End H on its own result, renew A, then operate a different fleet. */
    private static void nextBattle(CoopCombatDisconnectedReturnTest.FourPlayer f,SectorAPI guestSector,
                                   CoopBattleBridge guest,AtomicReference<GameState> state,InteractionDialogAPI oldDialog,
                                   EngagementResultAPI oldResult,CoopMessages.Message oldRequest)throws Exception{
        var room=f.room;var a=room.a;var sid=room.h.session.sessionId();var h=f.host;
        var prior=f.model(h);
        state.set(GameState.COMBAT);Global.setCombatEngine(f.nativeHost.engine);
        h.beforeHostGraceExpires(sid,a.id(),room.now.get());
        h.onPlayerEngagement("LOSS");
        invoke(h,"endLocalBattle",new Class<?>[]{String.class},"LOSS");
        assertEquals(CoopBattleTransition.Phase.CLOSED,prior.phase());
        a.session.guestAcceptLobby(room.h.session.provisionalLobbyId(),new CoopPlayerInfo(room.h.id(),"H"));
        CoopMultiplayerLifecycle285Test.renew(room,a);a.net.online=true;
        room.h.net.wire.clear();a.net.wire.clear();
        try(var map=new CoopFreshPursuitInvitation297Test.Host(room,2)){
            var world=new CoopFleetCommandScopeBridgeTest.World();h.setCombatEntityMapper(world::entityId);
            var hostApi=new CoopCombatAuthorityExit281Test.Engine();
            var replica=new CoopCombatAuthorityExit281Test.Engine();
            replica.target=hostApi.target="fresh-d2";
            var fresh=map.stage(hostApi.target);
            var creation=new BattleCreationContext(map.player,FleetGoal.ATTACK,fresh.target,FleetGoal.ESCAPE);
            var engine=CombatEngineAPI.class.cast(java.lang.reflect.Proxy.newProxyInstance(
                    CombatEngineAPI.class.getClassLoader(),new Class<?>[]{CombatEngineAPI.class},
                    (p,m,v)->switch(m.getName()){
                        case "getContext"->creation;
                        case "getShips","getFleetManager","isEntityInPlay","getPlayerShip"->m.invoke(world.engine,v);
                        default->m.invoke(hostApi.api,v);
                    }));
            map.use();Global.setCombatEngine(engine);
            h.prepareCombatScene(engine);h.onCombatFrame(engine,room.now.addAndGet(5000));
            var round=f.model(h);
            assertNotEquals(prior.battleId(),round.battleId());
            assertEquals(CoopBattleTransition.Phase.OFFERED,round.phase());
            Global.setSector(guestSector);Global.setCombatEngine(null);
            deliver(room,guest);
            assertFalse(guest.acceptBattleInvitation(prior.transitionId()));
            assertTrue(guest.acceptBattleInvitation(round.transitionId()));
            map.use();Global.setCombatEngine(engine);
            h.handle(CoopUnusedSeat53Test.last(a,ACCEPT));
            assertEquals(CoopBattleTransition.Phase.STARTING,round.phase());
            Global.setSector(guestSector);Global.setCombatEngine(replica.api);
            deliver(room,guest);
            guest.prepareCombatScene(replica.api);guest.onCombatFrame(replica.api,room.now.incrementAndGet());
            map.use();Global.setCombatEngine(engine);
            h.handle(CoopUnusedSeat53Test.last(a,SCENE_READY));
            assertEquals(CoopBattleTransition.Phase.ACTIVE,round.phase());
            Global.setSector(guestSector);Global.setCombatEngine(replica.api);
            deliver(room,guest);
            guest.handle(f.control(ABORT,"old"));
            assertTrue(guest.onSharedGuestSettlement(oldDialog,oldResult));
            guest.onCombatFrame(replica.api,room.now.incrementAndGet());
            assertEquals(CoopBattleTransition.Phase.ACTIVE,f.model(guest).phase());
            assertEquals(round.battleId(),f.model(guest).battleId());
            world.add(a.id(),"A55",false);
            map.use();Global.setCombatEngine(engine);
            h.onCombatFrame(engine,room.now.incrementAndGet());
            if(oldRequest!=null){
                h.handle(oldRequest);h.onCombatFrame(engine,room.now.incrementAndGet());
                assertEquals(List.of(),world.calls);
                Global.setSector(guestSector);Global.setCombatEngine(replica.api);guest.handle(answer(room));
                assertNull(get(guest,"pendingFleetCommand"));
            }
            for(int i=0;i<2;i++){
                Global.setSector(guestSector);Global.setCombatEngine(replica.api);
                assertTrue(guest.submitFleetCommand(CoopFleetCommand.Action.FULL_RETREAT,"","",room.now.incrementAndGet()));
                var request=a.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.FLEET_COMMAND_REQUEST)
                        .reduce((x,y)->y).orElseThrow();
                map.use();Global.setCombatEngine(engine);h.handle(request);
                var ack=answer(room);
                if(i==0&&CoopMessages.parseFleetCommandResult(ack).code()==CoopFleetCommand.Code.STALE_REVISION){
                    Global.setSector(guestSector);Global.setCombatEngine(replica.api);guest.handle(ack);continue;
                }
                assertEquals(CoopFleetCommand.Code.QUEUED,CoopMessages.parseFleetCommandResult(ack).code());
                h.onCombatFrame(engine,room.now.incrementAndGet());
                var done=answer(room);
                assertEquals(CoopFleetCommand.Code.APPLIED,CoopMessages.parseFleetCommandResult(done).code());
                h.handle(request);h.onCombatFrame(engine,room.now.incrementAndGet());
                Global.setSector(guestSector);Global.setCombatEngine(replica.api);
                guest.handle(done);assertNull(get(guest,"pendingFleetCommand"));break;
            }
            assertEquals(List.of("normal:orderRetreat:A55"),world.calls);
            assertEquals(0,replica.ends);assertEquals(0,hostApi.ends);
            System.out.println("F31 renewed A same two bridges new COMMIT stale ABORT + old native return inert, applied once "+world.calls);
        }
    }
    private static void deliver(Rig room,CoopBattleBridge a) {
        var controls=room.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION
                && (w.to().equals(room.a.id()) || w.to().isBlank())).toList();
        assertFalse(controls.isEmpty());
        room.h.net.wire.removeAll(controls);
        for(var wire:controls)a.handle(wire.m());
    }
    private static CoopMessages.Message answer(Rig room) {
        return room.h.net.wire.stream().filter(w->w.to().equals(room.a.id())||w.to().isBlank()).map(Wire::m)
                .filter(m->m.type()==CoopMessages.Type.FLEET_COMMAND_RESULT).reduce((x,y)->y).orElseThrow();
    }
}
