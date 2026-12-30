package coop.combat;
import coop.net.CoopMessages;
import org.lwjgl.input.Keyboard;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static coop.combat.CoopRemoteControlView56Test.press;
import static coop.combat.CoopRemoteControlView56Test.input;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.fleet.CoopGuestMirrorHandle;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopBattleTransition.Action.*;
import static coop.combat.CoopRemoteControlAuthority.Result.*;
import static org.junit.jupiter.api.Assertions.*;

/** Native manager and actors are controlled doubles. The admission, pilot and ledger are production. */
class CoopRemoteControlAuthority56Test {
    static final String member="same-member";
    static CampaignFleetAPI fleet(FleetMemberAPI body){return fleet(body,null);}
    static CampaignFleetAPI fleet(FleetMemberAPI body,BattleAPI held){
        var location=api(LocationAPI.class,(m,x)->null);
        var data=api(FleetDataAPI.class,(m,x)->m.equals("getMembersListCopy")?List.of(body):null);
        return api(CampaignFleetAPI.class,(m,x)->switch(m) {
            case "isAlive"->true;
            case "getBattle"->held;
            case "getContainingLocation"->location;
            case "getFleetData"->data;
            default->null;
        });
    }
    static final class Arena implements AutoCloseable {
        final Rig room;
        final CoopBattleTransition round;
        final CoopRemoteControlAuthority authority;
        final CoopSharedDeploymentRuntime ledger;
        final Map<String,FleetMemberAPI> roster=new LinkedHashMap<>();
        final Map<FleetMemberAPI,ShipAPI> bodies=new IdentityHashMap<>();
        final List<ShipAPI> live=new ArrayList<>(),removed=new ArrayList<>();
        final List<FleetMemberAPI> reserves=new ArrayList<>(),departed=new ArrayList<>();
        final Map<ShipAPI,List<ShipCommand>> actions=new IdentityHashMap<>();
        final Set<ShipAPI> dead=Collections.newSetFromMap(new IdentityHashMap<>());
        final CombatEngineAPI engine;
        final Map<ShipAPI,DeployedFleetMemberAPI> bindings=new IdentityHashMap<>();
        final Map<ShipAPI,ShipAIPlugin> originalAI=new IdentityHashMap<>();
        final MutableStat commandPoints=new MutableStat(4f);
        final List<DeployedFleetMemberAPI> searched=new ArrayList<>();
        boolean choosing;
        float lastFacing,lastY;
        Runnable duringSpawn=()->{};
        boolean paused,late,throwAfter,conflict;
        int calls;
        FleetMemberAPI first;
        Arena(int seats,float cost){
            room=new Rig(seats);
            var h=room.h;var players=new LinkedHashSet<String>();
            for(var e:room.ends)if(e!=h){
                players.add(e.id());
                var hull=CoopD11DTDeploymentPoolTest.member("mirror-"+e.id(),cost);
                roster.put(key(e),hull);
                if(first==null)first=hull;
                CoopGuestMirrorHandle.publish(e.id(),fleet(hull),Map.of(hull.getId(),member));
            }
            var sid=h.session.sessionId();
            round=new CoopBattleTransition(sid,"st1.scene","scene",h.id(),players,1);
            assertTrue(round.apply(OFFER,h.id(),"",1));
            var proof=new CoopRemoteControlRound(round,true,600,"parent");
            for(var actor:players){
                assertTrue(round.apply(ACCEPT,actor,"",1));
                var owned=CoopRemoteControlAuthority.roster(actor,CoopGuestMirrorHandle.current(actor),true);
                var seat=new CoopRemoteControlRound.Seat(actor,owned,"verified");
                proof.seats.put(actor,seat);seat.ready=true;
            }
            assertTrue(round.apply(START,h.id(),"",1));proof.dispatched=true;
            assertTrue(round.commitRemote(proof,h.id(),1,()->true));
            assertFalse(round.acceptedActions().containsKey(SCENE_READY));
            var tasks=api(CombatTaskManagerAPI.class,(m,x)->switch(m) {
                case "getCommandPointsStat" -> commandPoints;
                case "getCommandPointsLeft" -> (int)commandPoints.getModifiedValue();
                case "orderSearchAndDestroy" -> { searched.add((DeployedFleetMemberAPI)x[0]);yield null; }
                default -> null;
            });
            var manager=api(CombatFleetManagerAPI.class,(m,x)->switch(m) {
                case "getDeployedFleetMember"->bindings.get(x[0]);
                case "getTaskManager" -> tasks;
                case "getRetreatedCopy"->departed;
                case "getDestroyedCopy","getDisabledCopy"->List.of();
                case "getDeployedCopy"->new ArrayList<>(bodies.keySet());
                case "getReservesCopy"->reserves;
                case "addToReserves"->throw new AssertionError("desk deploy must not populate native host reserve picker");
                case "getShipFor"->bodies.get(x[0]);
                case "spawnFleetMember"->{
                    lastFacing=((Number)x[2]).floatValue();
                    lastY=((Vector2f)x[1]).y;
                    calls++;
                    var ship=spawn((FleetMemberAPI)x[0]);
                    duringSpawn.run();
                    if(throwAfter)throw new IllegalStateException("after native add");
                    yield ship;
                }
                default->null;
            });
            var commander=api(ShipAPI.class,(m,x)->null);
            engine=api(CombatEngineAPI.class,(m,x)->switch(m){
                case "getPlayerShip"->commander;
                case "isPaused"->paused;
                case "getCombatUI"->choosing?api(CombatUIAPI.class,(method,args)->
                        method.equals("isShowingDeploymentDialog")?Boolean.TRUE:null):null;
                case "getFleetManager"->manager;
                case "getMapWidth","getMapHeight"->12000f;
                case "getShips"->live;
                case "removeEntity"->{removed.add((ShipAPI)x[0]);yield null;}
                case "isEntityInPlay"->live.contains(x[0]);
                default->null;
            });
            authority=new CoopRemoteControlAuthority(round,engine);
            ledger=new CoopSharedDeploymentRuntime(h.net,h.session,(e,s)->{});
            players.add(h.id());
            assertTrue(ledger.prepare(engine,round.battleId(),true,h.id(),players,this::identity,roster::get));
        }
        ShipAPI spawn(FleetMemberAPI body){
            List<ShipCommand> commands=new ArrayList<>();
            AtomicReference<ShipAIPlugin> ai=new AtomicReference<>(api(ShipAIPlugin.class,(m,x)->null));
            AtomicReference<ShipAPI> self=new AtomicReference<>();
            var ship=api(ShipAPI.class,(m,x)->switch(m) {
                case "getFleetMember"->body;
                case "getFleetMemberId"->body.getId();
                case "getShipAI"->ai.get();
                case "setShipAI"->{ai.set((ShipAIPlugin)x[0]);yield null;}
                case "giveCommand"->{commands.add((ShipCommand)x[0]);yield null;}
                case "getLocation","getVelocity"->new Vector2f();
                case "getAllWeapons","getWeaponGroupsCopy"->List.of();
                case "getHitpoints"->dead.contains(self.get())?0f:65f;
                case "isAlive"->!dead.contains(self.get());
                case "isHulk"->dead.contains(self.get());
                case "getMaxHitpoints"->100f;
                case "getCurrentCR"->.47f;
                case "getHullLevel"->.65f;
                default->null;
            });
            bindings.put(ship,api(DeployedFleetMemberAPI.class,(m,x)->switch(m){
                case "getMember"->body;
                case "getShip"->ship;
                case "canBeGivenOrders","isAlly"->true;
                default->null;
            }));
            originalAI.put(ship,ai.get());
            self.set(ship);actions.put(ship,commands);bodies.put(body,ship);
            if(!late)live.add(ship);return ship;
        }
        String identity(ShipAPI ship){
            return conflict?"other":roster.entrySet().stream().filter(e->e.getValue()==ship.getFleetMember())
                    .map(Map.Entry::getKey).findFirst().orElse(null);
        }
        String key(End e){return new CoopBattleEntityId(e.id(),member).wireKey();}
        String lease(End e){return e.session.peerSessionId();}
        CoopCombatInputCommand request(End e,int seq){
            return new CoopCombatInputCommand(round.sessionId(),round.battleId(),e.id(),lease(e),seq,20,
                    CoopCombatInputCommand.deploymentIdentity(e.id()),0,0,0,0,-1,false,false,"")
                    .withAutopilot(true).withDeployment(List.of(member));
        }
        CoopRemoteControlAuthority.Result deploy(End e,int seq){
            return deploy(e,lease(e),request(e,seq),()->true);
        }
        CoopRemoteControlAuthority.Result deploy(End e,String token,CoopCombatInputCommand order,java.util.function.BooleanSupplier authorized){
            return authority.deploy(e.id(),token,order,Map.of(member,(int)Math.ceil(first.getDeploymentPointsCost())),
                    ledger,roster::get,this::identity,new ArrayList<>(),authorized);
        }
        void pilot(End e,Map<String,ShipAPI> ships,CoopCombatAuthorityModel model,CoopCombatPilotControllers controller,int seq){
            var key=key(e);
            var command=new CoopCombatInputCommand(round.sessionId(),round.battleId(),e.id(),lease(e),seq,seq,
                    key,1,0,0,0,-1,false,false,"");
            var packet=new CoopCombatInputRedundancy().encode(command,seq);
            var actual=CoopCombatInputCommand.decodeBody(coop.net.CoopMessages.parseDatagram(packet).sections().get(0).body());
            model.registerControlledEntity(key,e.id());
            assertTrue(model.submitInput(actual,e.id(),seq).accepted());
            assertFalse(model.submitInput(actual,e.id(),seq).accepted());
            controller.accepted(actual);controller.apply(engine,ships,model,seq,true);
            var ship=ships.get(key);
            assertTrue(authority.hasLaunch(key,ship));
            ship.getShipAI().advance(.02f);
            assertEquals(1,Collections.frequency(actions.get(ship),ShipCommand.ACCELERATE));
        }
        public void close(){CoopGuestMirrorHandle.clear();room.close();}
    }
    @ParameterizedTest @ValueSource(ints={2,3})
    void deployPilotAndAttributeOnlyActualOwner(int seats)throws Exception{
        try(var f=new Arena(seats,37)){
            var h=f.room.h;var a=f.room.a;var b=f.room.b;
            var model=new CoopCombatAuthorityModel(f.round.sessionId(),f.round.battleId(),h.id(),Map.of());
            model.requirePeerSessionAuthorization();model.requireNamespacedPlayerEntities();
            Map<String,String> leases=new LinkedHashMap<>();
            Map<String,ShipAPI> ships=new LinkedHashMap<>();
            CoopCombatPilotControllers controllers=new CoopCombatPilotControllers(k->null,1000);
            var journal=new CoopCombatParticipantJournal();
            for(var seat:f.room.ends)if(seat!=h){
                assertEquals(DEPLOYED,f.deploy(seat,1));assertEquals(STALE,f.deploy(seat,1));assertEquals(USED,f.deploy(seat,2));
                var body=f.bodies.get(f.roster.get(f.key(seat)));ships.put(f.key(seat),body);
                leases.put(seat.id(),f.lease(seat));model.syncPeerSessionBindings(leases);
                f.pilot(seat,ships,model,controllers,4);
                var ack=new org.json.JSONObject(f.authority.feedback(seat.id(),f.ledger,DEPLOYED));
                assertEquals(member,ack.getJSONArray("members").getString(0));
                assertEquals(1,ack.getJSONArray("members").length());
                assertEquals(600-37*leases.size(),ack.getInt("remaining"));
                journal.observe(f.live,f::identity);
            }
            assertEquals(seats-1,f.calls);
            assertEquals(1,Collections.frequency(f.actions.get(f.bodies.get(f.first)),ShipCommand.ACCELERATE));
            if(seats==3)f.dead.add(f.bodies.get(f.roster.get(f.key(b))));
            var report=journal.finish();
            assertEquals(report,journal.finish());
            assertEquals(seats-1,report.size());
            var mine=report.stream().filter(r->r.ownerPlayerId().equals(a.id())).findFirst().orElseThrow();
            assertEquals(List.of(new CoopAllyBattleOutcome.Survivor(member,.65f,.47f)),mine.survivors());
            if(seats==3)assertEquals(List.of(member),report.stream().filter(r->r.ownerPlayerId().equals(b.id()))
                    .findFirst().orElseThrow().destroyedMemberIds());
            controllers.close();
        }
    }
    @Test void budgetIncludesHostAndNoChargeForAZeroDeploymentSeat() {
        try(var f=new Arena(3,300)){
            f.ledger.pool.charge(new CoopBattleEntityId(f.room.h.id(),"H").wireKey(),36);
            assertEquals(DEPLOYED,f.deploy(f.room.b,1));
            assertEquals(BUDGET,f.deploy(f.room.a,1));assertEquals(1,f.calls);
            assertFalse(f.authority.launched(f.key(f.room.a)));assertEquals(264,f.ledger.pool.remaining());
            assertEquals(BUDGET,f.deploy(f.room.a,2));
            assertEquals(1,f.calls);
        }
    }
    @Test void sameFrameNativeShipWinsWithoutDoubleSpawn() {
        try(var f=new Arena(3,330)){
            f.spawn(f.first);
            assertEquals(USED,f.deploy(f.room.a,1));
            assertEquals(BUDGET,f.deploy(f.room.b,1));
            assertEquals(270,f.ledger.pool.remaining());assertEquals(0,f.calls);
            assertFalse(f.authority.launched(f.key(f.room.a)));
        }
    }
    @Test void requestRejectsWrongMemberOtherSeatLeaseAndPause(){
        try(var f=new Arena(3,35)) {
            var a=f.room.a;
            assertEquals(BLOCKED,f.deploy(a,"other",f.request(a,1),()->true));
            assertEquals(BLOCKED,f.deploy(a,f.lease(a),f.request(f.room.b,1),()->true));
            assertEquals(BLOCKED,f.deploy(a,f.lease(a),f.request(a,1).withDeployment(List.of("other")),()->true));
            assertEquals(BLOCKED,f.deploy(a,f.lease(a),f.request(a,1).withDeployment(List.of(member,member)),()->true));
            var count=new AtomicInteger();
            assertEquals(BLOCKED,f.deploy(a,f.lease(a),f.request(a,1),()->count.incrementAndGet()==1));
            f.paused=true;assertEquals(WAIT,f.deploy(a,2));
            f.paused=false;f.departed.add(f.first);assertEquals(USED,f.deploy(a,3));
            assertEquals(0,f.calls);assertEquals(600,f.ledger.pool.remaining());
        }
    }
    @ParameterizedTest @ValueSource(strings={"exception","late","mappedElsewhere"})
    void uncertainEntryCannotSpawnTwice(String mode) {
        try(var f=new Arena(2,19)){
            f.late=true;var a=f.room.a;
            if(mode.equals("exception")){
                f.throwAfter=true;assertThrows(IllegalStateException.class,()->f.deploy(a,1));
            }else assertEquals(WAIT,f.deploy(a,1));
            assertTrue(f.authority.unresolved());
            assertEquals(WAIT,f.deploy(a,2));assertEquals(600,f.ledger.pool.remaining());
            assertEquals(581,f.ledger.visibleRemaining(),"the tentative hull holds DP while awaiting readback");
            f.live.add(f.bodies.get(f.first));f.conflict=mode.equals("mappedElsewhere");
            assertEquals(!f.conflict,f.authority.observe(f.ledger,f::identity));
            assertEquals(f.conflict,f.authority.unresolved());
            assertEquals(f.conflict?WAIT:USED,f.deploy(a,3));
            assertEquals(1,f.calls);assertEquals(f.conflict?600:581,f.ledger.pool.remaining());
            assertEquals(581,f.ledger.visibleRemaining(),"an applied native charge replaces the hold");
        }
    }
    private CoopMessages.Message message(End e,String action){
        return e.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.REMOTE_CONTROL
                && action.equals(CoopRemoteControlRound.body(m).get("action"))).reduce((x,y)->y).orElseThrow();
    }
    private CoopRemoteControlRound active(Arena f,End e,CoopBattleBridge bridge)throws Exception {
        var c=new CoopRemoteControlRound(f.round,e==f.room.h,600,"parent");
        for(var player:f.room.ends)if(player!=f.room.h && (e==f.room.h || e==player)) {
            var seat=new CoopRemoteControlRound.Seat(player.id(),Map.of(member,15),"verified");
            c.bind(e.session,e.net,seat);
            assertTrue(c.live(e.session,e.net,seat));
            seat.ready=seat.accepted=c.entered=c.dispatched=true;
        }
        set(bridge,"sharedBattleTransition",f.round);set(bridge,"controls",c);
        return c;
    }
    private void show(Arena f,End a,CoopCombatEntityStream.Sender source,CoopBattleBridge guest,long tick)throws Exception {
        var now=f.room.now.addAndGet(125);
        var frame=new CoopCombatAuthorityCapture().capture(f.engine,f.round.sessionId(),"scene",f.room.h.id(),
                tick,f::identity,now).withAuthorityMillis(now);
        for(var packet:source.encode(frame,Map.of(),now))
            for(var s:CoopMessages.parseDatagram(packet).sections())
                guest.enqueueAuthorityFrameChunk(f.room.h.id(),s.body(),s.chunk(),s.epoch(),now);
        call(guest,"remoteInputTick",new Class<?>[]{long.class},now);
        var replica=(CoopCombatAuthorityFrame)get(guest,"latestRemoteAuthorityFrame");
        assertNotNull(replica,"campaign pilot did not receive host frame");assertEquals(tick,replica.authorityTick());
        assertEquals(tick>1,replica.entities().stream().anyMatch(e->e.entityId().equals(f.key(a))));
    }

    @ParameterizedTest @org.junit.jupiter.params.provider.CsvSource({"2,A","3,A","3,B"})
    @org.junit.jupiter.api.parallel.ResourceLock("java.lang.System.properties")
    void campaignListenerToRemoteControlToHostNativeShipAndBack(int players,String who)throws Exception {
        String flag="coop.remoteBattleControl",old=System.getProperty(flag);
        var original=Global.getCombatEngine();
        System.setProperty(flag,"true");
        var screen=new CoopRemoteControlView56Test();
        try(var f=new Arena(players,15)){
            var h=f.room.h;var a=who.equals("A")?f.room.a:f.room.b;String sid=f.round.sessionId(),lease=f.lease(a);
            h.net=new CoopRemotePursuit55Test.Link(h);
            h.session.recordSeedLock(123,"seed","fp");h.session.releaseLobby();
            var leases=new LinkedHashMap<String,String>();
            for(var p:f.room.ends)if(p!=h){
                p.session.releaseLobby();
                leases.put(p.id(),f.lease(p));
                assertTrue(h.session.confirmRemoteBattleCapability(p.id(),sid,f.lease(p)));
                assertTrue(p.session.confirmRemoteBattleCapability(h.id(),sid,f.lease(p)));
            }
            var host=new CoopBattleBridge(h.net,h.session,f.room.now::get,new coop.time.CoopSharedPauseCoordinator());
            var guest=new CoopBattleBridge(a.net,a.session,f.room.now::get,new coop.time.CoopSharedPauseCoordinator());
            var hc=active(f,h,host);var gc=active(f,a,guest);
            set(host,"localBattleActive",true);set(host,"sawCombatFrame",true);
            set(host,"localBattleSharesTransition",true);set(host,"localBattleId","scene");
            call(host,"rememberCommittedScene",new Class<?>[]{CombatEngineAPI.class,String.class},f.engine,h.id());
            set(host,"fleetCommandEngine",f.engine);set(host,"fleetCommandEngineBattleId","scene");
            set(host,"deploymentRuntime",f.ledger);host.setRemoteCombatMemberResolver(f.roster::get);
            host.setCombatEntityMapper(f::identity);
            var source=new CoopCombatEntityStream.Sender(sid,"scene",h.id());
            try(var server=new CoopCombatSyncServer(sid,"scene",h.id(),source,null)){
                server.recipients(leases,1);
                set(host,"syncServer",server);set(host,"entityStreamSender",source);
                Global.setCombatEngine(f.engine);
                var args=new Class<?>[]{CombatEngineAPI.class,long.class,String.class};
                call(host,"applyQueuedCombatInputs",args,f.engine,f.room.now.get(),"scene");
                assertNotNull(get(host,"remoteControlAuthority"));
                Global.setCombatEngine(null);
                AtomicInteger localDp=new AtomicInteger(15);
                screen.roster.clear();
                screen.roster.add(api(FleetMemberAPI.class,(m,x)->switch(m) {
                    case "getId","getShipName" -> member;
                    case "canBeDeployedForCombat" -> true;
                    case "getDeploymentPointsCost" -> (float)localDp.get();
                    default -> null;
                }));
                screen.install();
                var production=call(guest,"makeRemoteDesk",new Class<?>[]{String.class,String.class,String.class,
                        String.class,String.class,Map.class,int.class},sid,"scene",h.id(),a.id(),lease,Map.of(member,15),600);
                var view=new CoopRemoteControlView(sid,"scene",h.id(),a.id(),lease,Map.of(member,15),600,
                        (CoopRemoteControlView.Output)get(production,"output"),screen.surface);
                gc.desk=view;
                try {
                    assertTrue(view.open(screen.sector));input();screen.draw();assertTrue(view.commit());
                    CoopCombatPause280Test.hello(guest,source.epoch,true);
                    guest.handle(CoopCombatPause280Test.state(guest,source.epoch,0,false));
                    show(f,a,source,guest,1);
                    localDp.set(31);press(Keyboard.KEY_RETURN);
                    assertTrue(a.net.wire.stream().noneMatch(w->w.m().type()==CoopMessages.Type.REMOTE_CONTROL
                            && "PILOT_DEPLOY".equals(CoopRemoteControlRound.body(w.m()).get("action"))));
                    localDp.set(15);press(Keyboard.KEY_RETURN);
                    var request=message(a,"PILOT_DEPLOY");
                    Global.setCombatEngine(f.engine);
                    String proof=hc.seats.get(a.id()).proof;
                    assertTrue(request.payloadJson().contains(proof));
                    host.handle(new CoopMessages.Message(request.type(),sid,request.seq(),request.sentAtMillis(),
                            request.payloadJson().replace(proof,"different"),a.id()));
                    assertEquals(0,f.calls);
                    host.enqueueCombatInput(a.id(),f.request(a,77),f.room.now.get());
                    assertTrue(((Deque<?>)get(host,"queuedCombatInputs")).isEmpty(),"UDP manifests must not deploy");
                    var journal=(CoopCombatParticipantJournal)get(host,"participantJournal");
                    var unsolicited=f.spawn(f.roster.get(f.key(a)));
                    call(host,"observeRemoteLaunch",new Class<?>[]{CombatEngineAPI.class,long.class},f.engine,f.room.now.get());
                    assertTrue(journal.finish().isEmpty(),"unrequested native mirror must not grant rewards");
                    f.live.remove(unsolicited);f.bodies.remove(f.roster.get(f.key(a)));
                    host.handle(request);host.handle(request);
                    assertEquals(1,f.calls);
                    assertTrue(journal.witnessed(f.key(a),f.bodies.get(f.roster.get(f.key(a)))));
                    assertEquals(List.of(a.id()),journal.finish().stream().map(r->r.ownerPlayerId()).toList());
                    var ack=message(h,"PILOT_ACK");
                    Global.setCombatEngine(null);
                    guest.handle(ack);guest.handle(ack);
                    assertEquals(Set.of(member),get(view,"deployed"));
                    assertEquals(585,f.ledger.pool.remaining());
                    show(f,a,source,guest,2);screen.draw();press(Keyboard.KEY_J);
                    var tactical=message(a,"PILOT_COMMAND");
                    Global.setCombatEngine(f.engine);
                    host.handle(tactical);host.handle(tactical);
                    var queued=message(h,"PILOT_RESULT");
                    var apply=new Class<?>[]{CombatEngineAPI.class,long.class};
                    call(host,"applyPendingFleetCommands",apply,f.engine,f.room.now.get());
                    host.handle(tactical); // late retry fetches the existing result without re-spending CP
                    call(host,"applyPendingFleetCommands",apply,f.engine,f.room.now.get());
                    var result=message(h,"PILOT_RESULT");
                    assertEquals(List.of(f.bindings.get(f.bodies.get(f.roster.get(f.key(a))))),f.searched);
                    assertEquals(3f,f.commandPoints.getModifiedValue());
                    Global.setCombatEngine(null);
                    guest.handle(queued);guest.handle(result);guest.handle(result);guest.handle(queued);
                    assertTrue(guest.lastFleetCommandResult().applied());
                    assertEquals(1,guest.lastFleetCommandResult().appliedCount());
                    press(Keyboard.KEY_RETURN);
                    input(CoopRemoteControlView56Test.event(Keyboard.KEY_W,"SHIP_ACCELERATE",false));
                    assertFalse(a.net.udp.isEmpty());
                    Global.setCombatEngine(f.engine);
                    for(var packet:a.net.udp)for(var section:CoopMessages.parseDatagram(packet.data()).sections()){
                        var c=CoopCombatInputCommand.decodeBody(section.body());
                        host.enqueueCombatInput(a.id(),c,f.room.now.get());
                        host.enqueueCombatInput(a.id(),c,f.room.now.get());
                    }
                    call(host,"applyQueuedCombatInputs",args,f.engine,f.room.now.get(),"scene");
                    var ship=f.bodies.get(f.roster.get(f.key(a)));assertNotNull(ship.getShipAI());
                    ship.getShipAI().advance(.02f);
                    assertEquals(1,Collections.frequency(f.actions.get(ship),ShipCommand.ACCELERATE));
                    assertEquals(1,f.calls);
                    // Run expiry before and after the pump drops the mirror registry.
                    var seats=(CoopHostedParticipation)get(host,"participation");
                    seats.lost(sid,a.id(),lease,f.room.now.get());
                    call(host,"finishExpiredSeats",new Class<?>[]{CombatEngineAPI.class,long.class},f.engine,f.room.now.get());
                    assertFalse(f.round.isParticipant(a.id()));
                    assertTrue(f.round.committedRound().rewardPlayers().contains(a.id()));
                    call(host,"applyQueuedCombatInputs",args,f.engine,f.room.now.get(),"scene");
                    assertTrue(f.removed.isEmpty());assertSame(f.originalAI.get(ship),ship.getShipAI(),"released to original AI");
                    CoopGuestMirrorHandle.clear();host.setCombatEntityMapper(ignored->null);
                    var witness=new Class<?>[]{CombatEngineAPI.class,ShipAPI.class};
                    assertEquals(f.key(a),call(host,"authorityWitness",witness,f.engine,ship));
                    assertNull(call(host,"authorityWitness",witness,f.engine,unsolicited));
                    assertEquals(f.key(a),call(host,"commissionKillSource",new Class<?>[]{ShipAPI.class},ship));
                    f.dead.add(ship);
                    assertEquals(List.of(member),journal.finish().get(0).destroyedMemberIds());
                } finally {
                    Global.setCombatEngine(null);view.close();
                    call(guest,"remotePilotTeardown",new Class<?>[]{});
                }
            }
        }finally{
            screen.restore();Global.setCombatEngine(original);
            if(old==null)System.clearProperty(flag);else System.setProperty(flag,old);
        }
    }

    @Test @org.junit.jupiter.api.parallel.ResourceLock("java.lang.System.properties")
    void delegatedGuestStillReceivesNativeFrameWhenDesktopFlagEnabled()throws Exception {
        String flag="coop.remoteBattleControl",old=System.getProperty(flag);
        var sector=Global.getSector();var engine=Global.getCombatEngine();
        System.setProperty(flag,"true");
        try(var r=new Rig(3)){
            var a=r.a;var b=r.b;r.h.session.recordSeedLock(123,"seed","fp");
            var battle=r.invite();
            var replica=new CoopBattleBridge(b.net,b.session,r.now::get,new coop.time.CoopSharedPauseCoordinator());
            set(replica,"delegated",b.co);
            assertTrue(b.session.remoteControlEnabled());assertTrue(b.co.replica());
            CoopCombatPause280Test.activate(replica,b.session,a.id(),Set.of(b.id()),battle);
            var frame=new CoopCombatAuthorityFrame(a.session.sessionId(),battle,a.id(),1,33,
                    List.of(),List.of(),List.of());
            for(var packet:CoopCombatAuthorityFrameTransfer.encodeDatagrams(frame,"s","h",10))
                for(var part:CoopMessages.parseDatagram(packet).sections())
                    replica.enqueueAuthorityFrameChunk(a.id(),part.body(),part.chunk(),part.epoch(),10);
            assertEquals(frame,get(replica,"latestRemoteAuthorityFrame"));
            assertTrue(b.net.wire.stream().noneMatch(w->w.m().type()==CoopMessages.Type.REMOTE_CONTROL));
        }finally{
            Global.setSector(sector);Global.setCombatEngine(engine);
            if(old==null)System.clearProperty(flag);else System.setProperty(flag,old);
        }
    }

    @Test void noDualAdmissionOfAnAiAllyOrConflictingEngineId(){
        try(var f=new Arena(3,32)){
            var a=f.room.a;var b=f.room.b;
            var nativeAlly=api(BattleAPI.class,(m,x)->null);
            var prior=CoopGuestMirrorHandle.current(a.id());
            var mirror=fleet(f.first,nativeAlly);
            var identities=Map.of(f.first.getId(),member);
            CoopGuestMirrorHandle.publish(a.id(),mirror,identities);
            assertTrue(CoopRemoteControlAuthority.roster(a.id(),mirror,true).isEmpty());
            assertTrue(CoopRemoteControlAuthority.roster(a.id(),prior,true).isEmpty());
            assertEquals(BLOCKED,f.deploy(a,1));assertSame(nativeAlly,mirror.getBattle());
            CoopGuestMirrorHandle.publish(a.id(),prior,identities);
            assertEquals(Map.of(member,32),CoopRemoteControlAuthority.roster(a.id(),prior,true));
            // Distinct sender-side names are legal, but two mirrors claiming the same H member are not.
            var copy=CoopD11DTDeploymentPoolTest.member(f.first.getId(),32);
            CoopGuestMirrorHandle.publish(b.id(),fleet(copy),Map.of(copy.getId(),"other-member"));
            assertTrue(CoopRemoteControlAuthority.roster(a.id(),prior,true).isEmpty());
            assertEquals(BLOCKED,f.deploy(a,2));
            assertEquals(0,f.calls);assertEquals(600,f.ledger.remoteRemaining());
        }
    }
    @Test void priorDeskCannotAcknowledgeAfterWithdrawal(){
        var p=new CoopRemoteControlRound.Seat("A",Map.of("f",37),"scene");
        p.ready=p.accepted=true;
        assertTrue(p.advanceDesk(10));
        p.detached(false);
        assertTrue(p.ready);assertTrue(p.reopen);assertFalse(p.accepted);
        assertFalse(p.advanceDesk(10));assertFalse(p.advanceDesk(9));
        assertTrue(p.advanceDesk(11));assertFalse(p.deploymentDone);
    }
    @Test void firstHullsOfOtherSeatsCannotBeSpentOnThisSeat(){
        try(var f=new Arena(2,19)){
            var a=f.room.a;f.paused=true;f.choosing=true;
            assertEquals(BUDGET,f.authority.deploy(a.id(),f.lease(a),f.request(a,1),Map.of(member,19),
                    f.ledger,f.roster::get,f::identity,new ArrayList<>(),()->true,CoopRemoteControlAuthority.Entry.INITIAL,581.5f));
            assertEquals(0,f.calls);assertEquals(600f,f.ledger.remoteRemaining());
            assertEquals(DEPLOYED,f.authority.deploy(a.id(),f.lease(a),f.request(a,2),Map.of(member,19),
                    f.ledger,f.roster::get,f::identity,new ArrayList<>(),()->true,CoopRemoteControlAuthority.Entry.INITIAL,581f));
            assertEquals(1,f.calls);assertEquals(581f,f.ledger.remoteRemaining());
        }
    }
    @Test void initialNeedsPanelAndObservedBodyEvenOnPause(){
        try(var f=new Arena(2,19)){
            var a=f.room.a;f.paused=true;f.late=true;
            assertEquals(WAIT,f.deploy(a,1));
            f.choosing=true;
            assertEquals(WAIT,f.authority.deploy(a.id(),f.lease(a),f.request(a,2),Map.of(member,19),
                    f.ledger,f.roster::get,f::identity,new ArrayList<>(),()->true,CoopRemoteControlAuthority.Entry.INITIAL));
            assertEquals(1,f.calls);assertTrue(f.lastY<0);assertEquals(90f,f.lastFacing);
            assertFalse(f.authority.confirmedFor(a.id(),1));
            assertEquals(581f,f.ledger.remoteRemaining());assertEquals(600f,f.ledger.pool.remaining());
            var expiry=new CoopHostedParticipation(f.round,f.room.h.session);
            expiry.lost(f.round.sessionId(),a.id(),f.lease(a),456);
            assertTrue(expiry.tick(f.room.h.session,id->false,456,f.authority::pendingFor).isEmpty());
            assertTrue(expiry.pending());assertFalse(expiry.stillHere(f.round,a.id(),f.lease(a)));
            f.live.add(f.bodies.get(f.first));
            assertTrue(f.authority.observe(f.ledger,f::identity));
            expiry.observed(f.key(a));
            assertEquals(Boolean.FALSE,expiry.tick(f.room.h.session,id->false,457,f.authority::pendingFor).get(a.id()));
            assertTrue(f.authority.confirmedFor(a.id(),1));assertFalse(f.authority.confirmedFor(a.id(),0));
            assertEquals(581f,f.ledger.remoteRemaining());assertEquals(581f,f.ledger.pool.remaining());
            assertEquals(USED,f.deploy(a,3));assertEquals(1,f.calls);
        }
    }
    @Test void strongestAffordableHullCannotLoseToAnOverBudgetShip(){
        var exact=CoopD11DTDeploymentPoolTest.member("exact",19f);
        var over=CoopD11DTDeploymentPoolTest.member("over",19.0005f);
        assertSame(exact,CoopSharedDeploymentRuntime.strongestAffordable(List.of(exact,over),m->true,19f));
        assertNull(CoopSharedDeploymentRuntime.strongestAffordable(List.of(exact,over),m->false,19f));
    }
    @Test void deferredSupportKeepsItsEdgeBeforeNativeReadback(){
        try(var f=new Arena(2,18)){
            var a=f.room.a;f.late=true;f.throwAfter=true;
            assertThrows(IllegalStateException.class,()->f.authority.deploy(a.id(),f.lease(a),f.request(a,1),
                    Map.of(member,18),f.ledger,f.roster::get,f::identity,new ArrayList<>(),()->true,
                    CoopRemoteControlAuthority.Entry.SUPPORT));
            var ship=f.bodies.get(f.first);
            assertTrue(f.ledger.isReinforcement(ship));
            assertEquals(1,f.ledger.supportSlots(List.of()).size());
            var copy=CoopD11DTDeploymentPoolTest.member(f.first.getId(),18);
            assertFalse(f.ledger.isReinforcement(api(ShipAPI.class,(m,x)->m.equals("getFleetMember")?copy:null)));
            assertEquals(600f,f.ledger.pool.remaining());assertEquals(582f,f.ledger.remoteRemaining());
            assertFalse(f.authority.launched(f.key(a)));assertEquals(1,f.calls);
            f.live.add(ship);assertTrue(f.authority.observe(f.ledger,f::identity));
            assertTrue(f.ledger.isReinforcement(ship));assertEquals(582f,f.ledger.pool.remaining());
            assertEquals(1,f.ledger.supportSlots(List.of()).size());
            f.ledger.clear();assertFalse(f.ledger.isReinforcement(ship));
            assertTrue(f.ledger.supportSlots(List.of()).isEmpty());
        }
    }
    @Test void supportIsNotNormalDeployment(){
        try(var f=new Arena(2,18)){
            var a=f.room.a;
            assertEquals(DEPLOYED,f.authority.deploy(a.id(),f.lease(a),f.request(a,1),Map.of(member,18),
                    f.ledger,f.roster::get,f::identity,new ArrayList<>(),()->true,CoopRemoteControlAuthority.Entry.SUPPORT));
            assertTrue(f.lastY>0);assertEquals(270f,f.lastFacing);
            assertTrue(f.ledger.isReinforcement(f.bodies.get(f.first)));
            assertEquals(STALE,f.deploy(a,1));assertEquals(USED,f.deploy(a,2));
            assertEquals(1,f.calls);assertEquals(582f,f.ledger.remoteRemaining());
        }
    }
    @Test void deploymentPanelFlickerDoesNotAuthorizeTacticalInput(){
        try(var f=new Arena(2,19)){
            var c=new CoopRemoteControlRound(f.round,true,600,"parent");
            c.sawPanel(10f);
            c.afterPanel(11f);assertFalse(c.initialPanelReleased);
            c.startAvailable=true;
            c.sawPanel(12f);
            c.afterPanel(12f);c.afterPanel(Float.NaN);c.afterPanel(11f);
            assertFalse(c.initialPanelReleased);
            c.afterPanel(12.01f);assertTrue(c.initialPanelReleased);
        }
    }
    @Test void renewedConnectionAloneCannotDischargeAnActiveDeadline(){
        try(var f=new Arena(2,19)){
            var a=f.room.a;var id=a.id();
            var c=new CoopRemoteControlRound(f.round,true,600,"parent");
            var seat=new CoopRemoteControlRound.Seat(id,Map.of(member,19),"verified");
            seat.lease=f.lease(a);c.seats.put(id,seat);
            var active=new CoopHostedParticipation(c);
            active.lost(f.round.sessionId(),id,seat.lease,900);
            assertFalse(active.canAttach(f.round,id,seat.lease,899));
            assertTrue(active.canAttach(f.round,id,"new",899));assertTrue(active.pending());
            assertFalse(active.confirmAttach(f.round,id,"new",900));
            assertTrue(active.pending());
            assertEquals(Boolean.TRUE,active.tick(f.room.h.session,x->true,900).get(id));
            assertFalse(active.canAttach(f.round,id,"later",901));
        }
    }
    @Test void voluntaryDeskWithdrawalAllowsOnlyTimelyReattachment(){
        try(var f=new Arena(2,19)){
            var a=f.room.a;var id=a.id();
            var c=new CoopRemoteControlRound(f.round,true,600,"parent");
            var seat=new CoopRemoteControlRound.Seat(id,Map.of(member,19),"verified");
            seat.lease=f.lease(a);c.seats.put(id,seat);
            var active=new CoopHostedParticipation(c);
            active.deskLost(f.round,id,seat.lease,120);
            assertFalse(active.stillHere(f.round,id,seat.lease));
            active.deskLost(f.round,id,seat.lease,240);
            assertFalse(active.canAttach(f.round,id,seat.lease,120));
            assertTrue(active.confirmAttach(f.round,id,seat.lease,119));
            assertTrue(active.stillHere(f.round,id,seat.lease));
            assertFalse(active.pending());
        }
    }
    @Test void fullAcknowledgementFitsNativeTransportByPage(){
        try(var f=new Arena(2,1)){
            List<String> ids=new ArrayList<>(),seen=new ArrayList<>();
            for(int i=0;i<256;i++)ids.add("舰".repeat(125)+String.format(java.util.Locale.ROOT,"%03d",i));
            for(var page:CoopRemoteControlAuthority.pages(ids)){
                String data=CoopRemoteControlAuthority.page(page,f.ledger,null,true,false);
                String body=coop.compat.CoopNexCommandLedger.json(Map.of("action","PILOT_ACK","data",data,
                        "battle",f.round.battleId(),"proof","a".repeat(64)));
                assertEquals(body,CoopMessages.parseRemoteControl(CoopMessages.remoteControl("session",1,1,body)));
                seen.addAll(page);
            }
            assertEquals(ids,seen);
            assertEquals(1,CoopRemoteControlAuthority.pages(List.of()).size());
            assertNotEquals(CoopRemoteControlAuthority.manifest(ids),
                    CoopRemoteControlAuthority.manifest(ids.subList(1,256)));
        }
    }
    @Test void delegatedResubmissionUsesOriginalEnvelopeAndAcknowledgesOnlyItsDigest(){
        var data=new LinkedHashMap<String,Object>();
        String raw=coop.compat.CoopNexCommandLedger.json(Map.of("battleId","child","engagingPlayerId","A"));
        var m=new CoopMessages.Message(CoopMessages.Type.BATTLE_RESULT,"world",17,1,raw);
        var retry=new CoopMessages.Message(CoopMessages.Type.BATTLE_RESULT,"world",32,6,raw);
        String digest=CoopDelegatedReceipt.signature(m);
        CoopDelegatedReceipt.await(data,m,"A");
        CoopDelegatedReceipt.await(data,retry,"A");
        var body=new LinkedHashMap<String,String>();
        CoopDelegatedReceipt.attach(data,"A","child",digest,"foreign",body);
        CoopDelegatedReceipt.attach(data,"B","child",digest,"world",body);
        CoopDelegatedReceipt.attach(data,"A","parent",digest,"world",body);
        assertTrue(body.isEmpty());
        CoopDelegatedReceipt.received(data,"A","child","0".repeat(64));
        CoopDelegatedReceipt.attach(data,"A","child",digest,"world",body);
        assertEquals(Map.of("sequence","17","report",raw),body);
        CoopDelegatedReceipt.received(data,"A","child",digest);
        CoopDelegatedReceipt.await(data,retry,"A");
        body.clear();
        CoopDelegatedReceipt.attach(data,"A","child",digest,"world",body);
        assertTrue(body.isEmpty());
        assertEquals(CoopDelegatedReceipt.fact("A","child",digest),
                ((Map<?,?>)data.get(CoopDelegatedReceipt.GOT)).get("child"));
    }
    @Test void twoTargetsKeepIndependentConsentAndCancellation() throws Exception {
        try(var rig=new Rig(3)){
            var guest=rig.b.co;
            for(String battle:List.of("one","two")){
                String body=coop.compat.CoopNexCommandLedger.json(Map.of("authority",rig.a.id(),
                        "target",battle,"enemy","enemy","location","site"));
                var payload=CoopMessages.payload(new CoopMessages.Message(CoopMessages.Type.DELEGATED_BATTLE,
                        rig.b.session.sessionId(),8,0,body));
                call(guest,"receiveInvitation",new Class<?>[]{String.class,CoopMessages.Payload.class},battle,payload);
            }
            var offers=(Map<?,?>)get(guest,"offers");
            assertEquals(2,offers.size());
            guest.decide("one",true);
            assertEquals("two",((Map<?,?>)get(guest,"invitation")).get("battle"));
            guest.decide("two",true);
            assertEquals("1",((Map<?,?>)offers.get("two")).get("accepted"));
            for(int i=0;i<2;i++)call(guest,"clearInvitation",new Class<?>[]{String.class},"one");
            assertEquals(Set.of("two"),offers.keySet());
            assertNull(guest.binding());
        }
    }
    @Test void entryRequiresTheOriginalRosterAndAnUnexpiredDeadline(){
        var original=Set.of("a","b");
        assertTrue(CoopDelegatedBattleCoordinator.originalPreparation(original,Set.of("b","a"),Set.of(),60,59));
        assertFalse(CoopDelegatedBattleCoordinator.originalPreparation(original,original,Set.of(),60,60));
        assertFalse(CoopDelegatedBattleCoordinator.originalPreparation(original,Set.of("a"),Set.of(),60,59));
        assertFalse(CoopDelegatedBattleCoordinator.originalPreparation(original,Set.of("a","c"),Set.of(),60,59));
        assertFalse(CoopDelegatedBattleCoordinator.originalPreparation(original,original,Set.of("b"),60,59));
    }
    @Test void inviteExpiryWinsEvenBeforeThePeriodicPoll(){
        assertTrue(CoopDelegatedBattleCoordinator.mayDecide(100,45099,"a","a","1"));
        assertFalse(CoopDelegatedBattleCoordinator.mayDecide(100,45100,"a","a","1"));
        assertFalse(CoopDelegatedBattleCoordinator.mayDecide(100,45101,"a","a","0"));
        assertFalse(CoopDelegatedBattleCoordinator.mayDecide(100,101,"b","a","1"));
        assertFalse(CoopDelegatedBattleCoordinator.mayDecide(100,101,"a","a","2"));
    }
    @Test void nestedNativeCallbackCannotSettleOrLaunchAgain(){
        try(var f=new Arena(3,19)){
            var a=f.room.a;
            f.duringSpawn=()->{
                assertTrue(f.authority.pendingFor(a.id()));
                assertFalse(f.authority.observe(f.ledger,f::identity));
                assertEquals(WAIT,f.deploy(f.room.b,1));
                assertEquals(600f,f.ledger.pool.remaining());
                assertEquals(581f,f.ledger.remoteRemaining());
            };
            assertEquals(DEPLOYED,f.deploy(a,1));
            assertEquals(1,f.calls);
            assertFalse(f.authority.unresolved());
            assertEquals(581f,f.ledger.pool.remaining());
            f.duringSpawn=()->{};
            assertEquals(DEPLOYED,f.deploy(f.room.b,1));
            assertEquals(2,f.calls);
            assertEquals(562f,f.ledger.pool.remaining());
        }
    }
    @Test void aThrownReadbackCanRetryWithoutDuplicatingNativeEffects(){
        try(var f=new Arena(2,19)){
            var a=f.room.a;
            f.late=true;
            assertEquals(WAIT,f.deploy(a,1));
            f.live.add(f.bodies.get(f.first));
            assertThrows(IllegalStateException.class,()->f.authority.observe(f.ledger,ship->{
                assertFalse(f.authority.observe(f.ledger,f::identity));
                throw new IllegalStateException("interrupted observation");
            }));
            assertTrue(f.authority.unresolved());
            assertTrue(f.authority.observe(f.ledger,f::identity));
            assertFalse(f.authority.observe(f.ledger,f::identity));
            assertEquals(1,f.calls);
            assertEquals(581f,f.ledger.pool.remaining());
        }
    }
    @Test void exactLateNativeReturnSurvivesMirrorLossWithoutAnotherLaunch(){
        try(var f=new Arena(2,19)){
            f.late=true;var a=f.room.a;
            assertEquals(WAIT,f.deploy(a,1));
            var ship=f.bodies.get(f.first);
            f.live.add(ship);
            assertTrue(f.authority.observe(f.ledger,s->null));
            assertEquals(f.key(a),f.authority.witnessedOwner(ship,null));
            assertFalse(f.authority.observe(f.ledger,s->null));
            assertEquals(USED,f.deploy(a,2));assertEquals(1,f.calls);
            assertEquals(581,f.ledger.pool.remaining());
        }
    }
    @Test void exceptionWithoutNativeReturnMustAwaitMapping(){
        try(var f=new Arena(2,19)){
            f.late=true;f.throwAfter=true;var a=f.room.a;
            assertThrows(IllegalStateException.class,()->f.deploy(a,1));
            f.live.add(f.bodies.get(f.first));
            assertFalse(f.authority.observe(f.ledger,s->null));
            assertTrue(f.authority.unresolved());
            assertTrue(f.authority.observe(f.ledger,f::identity));
            assertEquals(1,f.calls);
        }
    }
    @Test void competingWitnessCanOnlyDisputeAnUnappliedOriginal(){
        assertTrue(CoopDelegatedBattleCoordinator.openForConflict("WITNESSED"));
        assertTrue(CoopDelegatedBattleCoordinator.openForConflict("AWAIT_TARGET_PROOF"));
        for(String phase:List.of("APPLYING","APPLIED","DISPUTED","UNKNOWN"))
            assertFalse(CoopDelegatedBattleCoordinator.openForConflict(phase));
        assertFalse(CoopDelegatedBattleCoordinator.openForConflict(null));
    }
    @Test void nestedReportMustIdentifyTheExactBattleActorAndSequence(){
        for(String seq:List.of("1","01","+1","-1","0","9223372036854775808","x")){
            String raw="{\"battleId\":\"round\",\"engagingPlayerId\":\"A\"}";
            String body="{\"report\":\""+raw.replace("\"","\\\"")+"\",\"sequence\":\""+seq+"\"}";
            var p=CoopMessages.payload(new CoopMessages.Message(CoopMessages.Type.DELEGATED_BATTLE,"s",9,0,body));
            var report=CoopDelegatedBattleCoordinator.nestedReport("s","A","round",p);
            assertEquals(seq.equals("1"),report!=null);
            if(report!=null)assertEquals(1L,report.seq());
            assertNull(CoopDelegatedBattleCoordinator.nestedReport("s","B","round",p));
            assertNull(CoopDelegatedBattleCoordinator.nestedReport("s","A","other",p));
        }
    }
}
