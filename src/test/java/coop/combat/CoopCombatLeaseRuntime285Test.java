package coop.combat;
import coop.net.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;
/** Actual Bridge lease-change callbacks and all remote mutation lanes, for finite 3/4-person rooms. */
class CoopCombatLeaseRuntime285Test {
 static CoopMessages.Message sync(End e,String battle,String epoch,String action,CoopCombatSyncJson body){return new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,e.session.sessionId(),1,1,body.put("action",action).put("battleId",battle).put("epoch",epoch).put("lease",e.session.peerSessionId()).put("target",e.co.binding().authority()).toString(),e.id());}
 static CoopMessages.Message deployment(End e,String battle,String action){return new CoopMessages.Message(CoopMessages.Type.DEPLOYMENT_POOL,e.session.sessionId(),1,1,new org.json.JSONObject(Map.of("action",action,"battleId",battle,"nonce","one","members",List.of("ship"))).toString(),e.id());}
 @TestFactory List<DynamicTest> renewedReplicaCannotMutateUntilBaselineAndPauseAreAcknowledged(){var tests=new ArrayList<DynamicTest>();for(int count:new int[]{2,3})tests.add(DynamicTest.dynamicTest("room="+(count+1),()->{exerciseLease(count,false);}));return tests;}
 @Test void pauseFirstProbeUntilBaselineMustNotEraseAcknowledgement()throws Exception{exerciseLease(2,true);}
 private static void exerciseLease(int count,boolean pauseFirst)throws Exception{
 try(var p=new CoopCombatPause280Test.DelegatedParty(count)){
  var r=p.room;var a=p.bridges.get(r.a);String sid=r.a.session.sessionId(),battle=p.battle;var controls=new ArrayList<CoopCombatSyncJson>();var frame=new CoopCombatAuthorityFrame(sid,battle,r.a.id(),1,100,List.of(),List.of(),List.of());
  try(var server=new CoopCombatSyncServer(sid,battle,r.a.id(),p.source,new CoopCombatSyncServer.Port(){
   public void control(String to,CoopCombatSyncJson data){controls.add(data);}public boolean datagram(String to,String packet){return true;}public CoopNetService.PeerPressure pressure(String to){return new CoopNetService.PeerPressure(0,0,0,0,0,0);}public List<CoopCombatEncodeWorker.Input> recovery(long now){return List.of(new CoopCombatEncodeWorker.Input(frame,Map.of(),now));}
  })){
   server.recipients(r.a.co.replicaLeases(),1);server.capture(frame,1);p.source.encode(frame,Map.of(),1);set(a,"syncServer",server);
   CoopCombatPause280Test.drive(a,p.engines.get(r.a));r.a.net.wire.clear();
   var scene=new CoopCombatDeploymentEntry281Test.Scene();scene.local(r.saved);var member=CoopD11DTDeploymentPoolTest.member("engine-member",40);String entity=new CoopBattleEntityId(r.b.id(),"ship").wireKey();var runtime=new CoopSharedDeploymentRuntime(r.a.net,r.a.session,(engine,text)->{});assertTrue(runtime.prepare(scene.engine,battle,true,r.a.id(),r.a.co.binding().players(),ship->null,key->key.equals(entity)?member:null));set(a,"deploymentRuntime",runtime);
   @SuppressWarnings("unchecked") var pending=(Map<String,String>)get(a,"remoteDeploymentRequests");pending.put(entity,r.b.id());
   r.h.net.connected.remove(r.b.id());r.h.session.peerRegistry().markReconnecting(r.b.id());r.now.set(1001);r.h.co.tick(null);p.deliver();assertFalse(pending.containsKey(entity),"accepted pre-drop deployment must not resurrect");assertNull(server.state(r.b.id()));
   String old=r.b.session.peerSessionId();CoopMultiplayerLifecycle285Test.renew(r,r.b);r.now.set(2001);r.h.co.tick(null);p.deliver();assertSame(server,get(a,"syncServer"));assertFalse(server.readyForInput(r.b.id(),r.b.session.peerSessionId()));if(count==3)assertTrue(server.readyForInput(r.c.id(),r.c.session.peerSessionId()));
   var command=new CoopCombatInputCommand(sid,battle,r.b.id(),r.b.session.peerSessionId(),1,1,entity,0,0,0,0,-1,false,false,"").withDeployment(List.of("ship"));a.enqueueCombatInput(r.b.id(),command,2001);assertTrue(((Deque<?>)get(a,"queuedCombatInputs")).isEmpty());
   for(String action:List.of("PLAN","REQUEST")){assertTrue(r.h.co.relayControl(deployment(r.b,battle,action)));p.deliver();}assertEquals(0,scene.spawns);assertTrue(((Map<?,?>)get(runtime,"plans")).isEmpty());
   for(int i=0;i<8&&controls.stream().noneMatch(x->x.getString("action").equals("COMMIT")&&x.getString("target").equals(r.b.id()));i++)server.tick(2100+i);
   if(pauseFirst){
    pauseAck(p,r.b,r.a.session.peerSessionId());
    a.enqueueCombatInput(r.b.id(),command,2199);
    assertTrue(((Deque<?>)get(a,"queuedCombatInputs")).isEmpty(),"pause alone cannot admit input");
   }
   var state=server.state(r.b.id());server.handle(sync(r.b,battle,server.epoch,"ACK",new CoopCombatSyncJson().put("token",state.recoveryToken).put("base",state.baselineVersion)),2200);assertTrue(server.readyForInput(r.b.id(),r.b.session.peerSessionId()));
   if(!pauseFirst){
   a.enqueueCombatInput(r.b.id(),command,2200);assertTrue(((Deque<?>)get(a,"queuedCombatInputs")).isEmpty(),"baseline alone cannot bypass renewed pause snapshot");
   var pause=(CoopCombatPauseState)get(a,"combatPause");var ack=new CoopCombatSyncJson().put("action","ACK").put("battleId",battle).put("target",r.a.id()).put("epoch",p.source.epoch).put("lease",r.b.session.peerSessionId()).put("revision",pause.revision()).put("authorityLease",r.a.session.peerSessionId());assertTrue(r.h.co.relayControl(new CoopMessages.Message(CoopMessages.Type.COMBAT_PAUSE,sid,1,2200,ack.toString(),r.b.id())));p.deliver();
   }
   a.enqueueCombatInput(r.b.id(),command,2200);assertEquals(1,((Deque<?>)get(a,"queuedCombatInputs")).size());assertTrue(r.h.co.relayControl(deployment(r.b,battle,"PLAN")));p.deliver();assertFalse(((Map<?,?>)get(runtime,"plans")).isEmpty());assertTrue(r.h.co.relayControl(deployment(r.b,battle,"REQUEST")));p.deliver();assertEquals(1,scene.spawns);assertTrue(scene.pending.get(0).getLocation().y>0);assertEquals(560,runtime.pool.remaining());assertFalse(old.equals(r.b.session.peerSessionId()));
   var hull=new CoopCombatInputFlow306Test.Hull("ship");
   var engine=CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.combat.CombatEngineAPI.class,(m,args)->switch(m){
    case "getShips"->List.of(hull.ship);
    case "isEntityInPlay"->args[0]==hull.ship;
    case "getMissiles","getProjectiles","getBeams"->List.of();
    default->null;
   });
   a.setCombatEntityMapper(ship->ship==hull.ship?entity:null);
   var apply=CoopBattleBridge.class.getDeclaredMethod("applyQueuedCombatInputs",com.fs.starfarer.api.combat.CombatEngineAPI.class,long.class,String.class);
   apply.setAccessible(true);
   r.h.net.udp.clear();
   for(String lease:List.of(old,r.b.session.peerSessionId())){
    boolean valid=!old.equals(lease);
    var steer=new CoopCombatInputCommand(sid,battle,r.b.id(),lease,valid?3:777,2221,entity,0,0,valid?1:-1,0,-1,true,false,"");
    var packet=CoopMessages.parseDatagram(CoopMessages.datagram(sid,r.b.id(),CoopMessages.Type.COMBAT_INPUT,3,2221,steer.encodeBody()));
    assertTrue(r.h.co.relayDatagram(r.b.id(),packet));
    assertEquals(valid?1:0,r.h.net.udp.size());
   }
   for(var wire:r.h.net.udp){
    assertEquals(r.a.id(),wire.to());assertTrue(a.routeDelegatedDatagram(r.h.id(),CoopMessages.parseDatagram(wire.data()),2222));
   }
   apply.invoke(a,engine,2223,battle);hull.ai.advance(.1f);
   assertTrue(hull.commands.contains(com.fs.starfarer.api.combat.ShipCommand.TURN_RIGHT),hull.commands.toString());
   assertFalse(hull.commands.contains(com.fs.starfarer.api.combat.ShipCommand.TURN_LEFT));
   assertEquals(1,scene.spawns);assertEquals(560,runtime.pool.remaining());
   var capture=new CoopCombatAuthorityCapture().capture(engine,sid,battle,r.a.id(),33,ship->entity);
   assertEquals(r.b.id(),CoopCombatAuthorityFrame.decodeBody(capture.encodeBody()).entities().get(0).ownerPlayerId());
   System.out.println("B->H->A fresh right, stale left rejected, one spawn, owner B, seats="+(count+1)+" pauseFirst="+pauseFirst);
  }
 }
 }
 @org.junit.jupiter.params.ParameterizedTest
 @org.junit.jupiter.params.provider.ValueSource(ints={2,3})
 void hostedG16cTwiceRenewedKeepsOneCurrentSeatAndRejectsEveryOldCommand(int count)throws Exception {
  try(var p=new CoopCombatPause280Test.Party(count)){
   var h=p.host();var r=p.room;var id=r.a.id();String sid=r.h.session.sessionId();
   var frame=new CoopCombatAuthorityFrame(sid,p.battle,r.h.id(),17,100,List.of(),List.of(),List.of());
   var seats=new LinkedHashMap<String,String>();var controls=new ArrayList<CoopCombatSyncJson>();
   for(var e:p.players.subList(1,count))seats.put(e.id(),e.session.peerSessionId());
   try(var server=new CoopCombatSyncServer(sid,p.battle,r.h.id(),p.source,new CoopCombatSyncServer.Port(){
    public void control(String to,CoopCombatSyncJson data){controls.add(data);}
    public boolean datagram(String to,String packet){return true;}
    public CoopNetService.PeerPressure pressure(String to){return new CoopNetService.PeerPressure(0,0,0,0,0,0);}
    public List<CoopCombatEncodeWorker.Input> recovery(long now){return List.of(new CoopCombatEncodeWorker.Input(frame,Map.of(),now));}
   })){
    server.recipients(seats,1);server.capture(frame,1);p.source.encode(frame,Map.of(),1);set(h,"syncServer",server);
    CoopCombatPause280Test.drive(h,p.hostEngine());r.h.net.wire.clear();
    var scene=new CoopCombatDeploymentEntry281Test.Scene();scene.local(r.saved);
    var member=CoopD11DTDeploymentPoolTest.member("engine-member",40);
    var entity=new CoopBattleEntityId(id,"ship").wireKey();
    var runtime=new CoopSharedDeploymentRuntime(r.h.net,r.h.session,(engine,text)->{});
    var actors=new LinkedHashSet<>(seats.keySet());actors.add(r.h.id());
    assertTrue(runtime.prepare(scene.engine,p.battle,true,r.h.id(),actors,ship->null,key->key.equals(entity)?member:null));
    set(h,"deploymentRuntime",runtime);
    var queue=(Deque<?>)get(h,"queuedCombatInputs");var prior=new ArrayList<String>();
    for(int i=1;i<=2;i++){
     long now=i*5000L;
     prior.add(seats.get(id));
     String lease=CoopMultiplayerLifecycle285Test.renew(r,r.a);
     seats.put(id,lease);server.recipients(seats,now);
     for(int n=0;n<9;n++)server.tick(now+n);
     var state=server.state(id);var pause=(CoopCombatPauseState)get(h,"combatPause");
     var ack=new CoopCombatSyncJson().put("action","ACK").put("target",r.h.id()).put("epoch",p.source.epoch)
      .put("revision",pause.revision()).put("battleId",p.battle).put("lease",lease).put("authorityLease","");
     h.handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_PAUSE,sid,now,now,ack.toString(),id));
     var cmd=new CoopCombatInputCommand(sid,p.battle,id,lease,1,1,entity,0,0,0,0,-1,false,false,"");
     h.enqueueCombatInput(id,cmd,now+12);assertEquals(0,queue.size());
     h.handle(deployment(r.a,p.battle,"REQUEST"));assertEquals(0,scene.spawns);
     assertFalse(server.readyForInput(id,lease));
     state.report(1,1,0,1900,1700,2,512,0,200,now+18);
     var cut=new CoopCombatSyncJson().put("token",state.recoveryToken).put("base",state.baselineVersion);
     server.handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,sid,now+20,now+20,cut.put("action","ACK").put("battleId",p.battle).put("lease",lease).put("target",r.h.id()).put("epoch",server.epoch).toString(),id),now+20);
     assertTrue(server.readyForInput(id,lease));
     assertEquals(17,state.appliedTick,"baseline ACK proves application through the actual captured tick");
     state.report(2,2,0,1900,1700,2,512,0,200,now+21);
     assertEquals(17,state.appliedTick);
     assertFalse(state.needsBaseline(now+2200),"late lag report before the proven cut must not demand another recovery");
     assertTrue(state.needsBaseline(now+4020),"real subsequent stall still demands recovery");
     for(var old:prior)h.enqueueCombatInput(id,new CoopCombatInputCommand(sid,p.battle,id,old,98,1,entity,1,0,0,0,-1,false,false,""),now+21);
     assertEquals(0,queue.size());
     h.enqueueCombatInput(id,cmd,now+22);assertEquals(1,queue.size());queue.removeFirst();
    }
    h.handle(deployment(r.a,p.battle,"PLAN"));h.handle(deployment(r.a,p.battle,"REQUEST"));
    h.handle(deployment(r.a,p.battle,"REQUEST"));
    assertEquals(1,scene.spawns);assertEquals(560,runtime.pool.remaining());
   }
  }
 }
 static void pauseAck(CoopCombatPause280Test.DelegatedParty p,End actor,String authorityLease)throws Exception{var a=p.bridges.get(p.room.a);var state=(CoopCombatPauseState)get(a,"combatPause");var data=new CoopCombatSyncJson().put("action","ACK").put("battleId",p.battle).put("target",p.room.a.id()).put("epoch",p.source.epoch).put("lease",actor.session.peerSessionId()).put("revision",state.revision()).put("authorityLease",authorityLease);assertTrue(p.room.h.co.relayControl(new CoopMessages.Message(CoopMessages.Type.COMBAT_PAUSE,actor.session.sessionId(),1,p.room.now.get(),data.toString(),actor.id())));p.deliver();}
 @TestFactory List<DynamicTest> renewedAuthorityRebaselinesExistingReplicasWithoutReactivatingScene(){var tests=new ArrayList<DynamicTest>();for(int count:new int[]{2,3})tests.add(DynamicTest.dynamicTest("authority room="+(count+1),()->{try(var p=new CoopCombatPause280Test.DelegatedParty(count)){
  var r=p.room;var a=p.bridges.get(r.a);String sid=r.a.session.sessionId();var transition=get(a,"sharedBattleTransition");var controls=new ArrayList<CoopCombatSyncJson>();var frame=new CoopCombatAuthorityFrame(sid,p.battle,r.a.id(),1,100,List.of(),List.of(),List.of());
  try(var server=new CoopCombatSyncServer(sid,p.battle,r.a.id(),p.source,new CoopCombatSyncServer.Port(){public void control(String to,CoopCombatSyncJson body){controls.add(body);}public boolean datagram(String to,String data){return true;}public CoopNetService.PeerPressure pressure(String to){return new CoopNetService.PeerPressure(0,0,0,0,0,0);}public List<CoopCombatEncodeWorker.Input> recovery(long now){return List.of(new CoopCombatEncodeWorker.Input(frame,Map.of(),now));}})){
   server.recipients(r.a.co.replicaLeases(),1);server.capture(frame,1);p.source.encode(frame,Map.of(),1);set(a,"syncServer",server);CoopCombatPause280Test.drive(a,p.engines.get(r.a));r.a.net.wire.clear();String oldAuthorityLease=r.a.session.peerSessionId();
   var model=new CoopCombatAuthorityModel(sid,p.battle,r.a.id(),Map.of());model.requirePeerSessionAuthorization();model.syncPeerSessionBindings(r.a.co.replicaLeases());set(a,"combatAuthorityModel",model);set(a,"combatAuthorityModelBattleId",p.battle);set(a,"combatAuthorityCaptureBattleId",p.battle);set(a,"combatAuthorityTick",1234L);String epoch=p.source.epoch;
   r.a.net.online=false;r.h.net.connected.remove(r.a.id());r.h.session.peerRegistry().markReconnecting(r.a.id());a.captureCombatInputEvents(p.engines.get(r.a).api,List.of());assertTrue(p.engines.get(r.a).paused);r.now.set(1001);r.h.co.tick(null);p.deliver();
   assertSame(model,get(a,"combatAuthorityModel"));assertSame(server,get(a,"syncServer"));assertSame(p.source,get(a,"entityStreamSender"));assertEquals(1234L,get(a,"combatAuthorityTick"));
   r.a.net.online=true;CoopMultiplayerLifecycle285Test.renew(r,r.a);r.now.set(2001);r.h.co.tick(null);p.deliver();var release=CoopBattleBridge.class.getDeclaredMethod("maintainDelegatedReconnectHold",com.fs.starfarer.api.combat.CombatEngineAPI.class);release.setAccessible(true);assertFalse((boolean)release.invoke(a,p.engines.get(r.a).api));assertFalse(p.engines.get(r.a).paused);assertSame(transition,get(a,"sharedBattleTransition"));assertSame(model,get(a,"combatAuthorityModel"));assertSame(server,get(a,"syncServer"));assertSame(p.source,get(a,"entityStreamSender"));assertEquals(epoch,p.source.epoch);assertEquals(1234L,get(a,"combatAuthorityTick"));assertTrue(r.a.net.wire.stream().anyMatch(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION&&CoopMessages.parseBattleTransition(w.m()).action()==CoopMessages.BattleTransitionAction.COMMIT),"the retained native COMMIT can repair a dropped original handshake");
   for(var replica:p.players.subList(1,count))assertFalse(server.readyForInput(replica.id(),replica.session.peerSessionId()));
   for(int i=0;i<8;i++)server.tick(2100+i);for(var replica:p.players.subList(1,count)){var state=server.state(replica.id());server.handle(sync(replica,p.battle,server.epoch,"ACK",new CoopCombatSyncJson().put("token","previous").put("base",state.baselineVersion)),2200);assertFalse(server.readyForInput(replica.id(),replica.session.peerSessionId()));server.handle(sync(replica,p.battle,server.epoch,"ACK",new CoopCombatSyncJson().put("token",state.recoveryToken).put("base",state.baselineVersion)),2200);assertTrue(server.readyForInput(replica.id(),replica.session.peerSessionId()));}
   for(var replica:p.players.subList(1,count)){pauseAck(p,replica,oldAuthorityLease);var command=new CoopCombatInputCommand(sid,p.battle,replica.id(),replica.session.peerSessionId(),1,1,new CoopBattleEntityId(replica.id(),"ship").wireKey(),0,0,0,0,-1,false,false,"");a.enqueueCombatInput(replica.id(),command,2200);}assertTrue(((Deque<?>)get(a,"queuedCombatInputs")).isEmpty(),"old authority generation pause ACK cannot authorize current scene");
   int accepted=0;for(var replica:p.players.subList(1,count)){pauseAck(p,replica,r.a.session.peerSessionId());var command=new CoopCombatInputCommand(sid,p.battle,replica.id(),replica.session.peerSessionId(),2,2,new CoopBattleEntityId(replica.id(),"ship").wireKey(),0,0,0,0,-1,false,false,"");a.enqueueCombatInput(replica.id(),command,2200);assertEquals(++accepted,((Deque<?>)get(a,"queuedCombatInputs")).size());}
  }
 }}));return tests;}

}
