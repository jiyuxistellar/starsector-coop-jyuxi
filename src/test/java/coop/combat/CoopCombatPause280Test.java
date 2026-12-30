package coop.combat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.input.InputEventAPI;
import coop.net.*;
import coop.session.CoopSessionState;
import coop.time.CoopSharedPauseCoordinator;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Production Bridge/Coordinator entry points and native-engine API readbacks, not graphical acceptance. */
class CoopCombatPause280Test {
 static class Engine {
  boolean paused,command,deployment,dialog,simulation,over;float elapsed=1;int ended,pauseWrites;
  final Map<Object,String> status=new HashMap<>();
  final List<String> history=new ArrayList<>(List.of("unrelated"));
  final CombatUIAPI ui=api(CombatUIAPI.class,(m,a)->switch(m){case "addMessage"->{history.add(Arrays.toString(a));yield null;}case "isShowingCommandUI"->command;case "isShowingDeploymentDialog"->deployment;default->null;});
  final CombatEngineAPI api=api(CombatEngineAPI.class,(m,a)->switch(m){
   case "maintainStatusForPlayerShip"->{status.put(a[0],String.valueOf(a[3]));yield null;}case "isInCampaign"->true;case "isSimulation"->simulation;case "isPaused"->paused;case "setPaused"->{paused=(boolean)a[0];pauseWrites++;yield null;}
   case "getCombatUI"->ui;case "isUIShowingDialog"->dialog;case "getTotalElapsedTime"->elapsed;case "getShips","getMissiles","getProjectiles","getBeams"->List.of();
   case "isCombatOver"->over;case "getWinningSideId"->0;case "endCombat"->{ended++;yield null;}default->null;});
 }
 @Test void streamGapAndRecoveryReplaceOneLiveStatusEvenDuringSlowFrames()throws Exception{
  var hold=CoopBattleBridge.class.getDeclaredMethod("holdReplicaForStream",CombatEngineAPI.class,long.class);
  hold.setAccessible(true);
  for(int ms:new int[]{16,95})try(var p=new Party(3)){
   var b=p.bridges.get(p.room.b);var e=p.engines.get(p.room.b);
   set(b,"authorityEngineReplica",new CoopCombatEngineReplica(e.api,p.room.b.id(),r->{}));
   hello(b,p.source.epoch,true);b.handle(state(b,p.source.epoch,0,false));drive(b,e);
   for(int i=0;i<3;i++){
    long now=p.now.addAndGet(3000);set(b,"latestRemoteAuthorityReceivedAtMillis",now-2500);
    assertEquals(true,hold.invoke(b,e.api,now));drive(b,e);assertTrue(e.paused);
    assertTrue(e.status.get("coop.stream.pause").contains("中断"));
    set(b,"latestRemoteAuthorityReceivedAtMillis",now);
    assertEquals(false,hold.invoke(b,e.api,now));e.elapsed+=ms*.001f;drive(b,e);
    assertFalse(e.paused);assertTrue(e.status.get("coop.stream.pause").contains("已继续"));
    assertEquals(List.of("unrelated"),e.history,"historical pause and resume must not stack");
    assertEquals(1,e.status.size());
   }
   e.status.clear();p.now.addAndGet(2050);drive(b,e);assertFalse(e.status.containsKey("coop.stream.pause"));
  }
 }
 static InputEventAPI key(boolean repeat,AtomicBoolean consumed){return api(InputEventAPI.class,(m,a)->switch(m){case "isConsumed"->consumed.get();case "consume"->{consumed.set(true);yield null;}case "isRepeat"->repeat;case "isControlDownEvent"->"GENERAL_PAUSE".equals(a[0]);default->null;});}
 static void press(CoopBattleBridge b,Engine e){var consumed=new AtomicBoolean();b.captureCombatInputEvents(e.api,List.of(key(false,consumed)));assertTrue(consumed.get());}
 static void drive(CoopBattleBridge b,Engine e)throws Exception{CoopD11ALControlRegressionTest.drive(b,e.api);}
 static CoopBattleTransition activate(CoopBattleBridge b,CoopSessionState s,String authority,Set<String> replicas,String battle)throws Exception{
  var t=new CoopBattleTransition(s.sessionId(),"st1."+battle,battle,authority,replicas,1);t.apply(CoopBattleTransition.Action.OFFER,authority,"",1);for(String id:replicas)t.apply(CoopBattleTransition.Action.ACCEPT,id,"",1);t.apply(CoopBattleTransition.Action.START,authority,"",1);for(String id:replicas)t.apply(CoopBattleTransition.Action.SCENE_READY,id,"",1);t.apply(CoopBattleTransition.Action.COMMIT,authority,"",1);
  set(b,"sharedBattleTransition",t);set(b,"localBattleActive",true);set(b,"sawCombatFrame",true);set(b,"localBattleSharesTransition",true);return t;
 }
 static CoopSessionState session(CoopBattleBridge b)throws Exception{return (CoopSessionState)get(b,"session");}
 static CoopBattleTransition transition(CoopBattleBridge b)throws Exception{return (CoopBattleTransition)get(b,"sharedBattleTransition");}
 static CoopMessages.Message state(CoopBattleBridge b,String epoch,long revision,boolean paused)throws Exception{var s=session(b);var t=transition(b);return CoopMessages.combatPause(s.sessionId(),revision+100,100,t.battleId(),paused,revision,epoch,s.localPlayerId(),s.peerSessionId()).withSenderId(t.authorityPlayerId());}
 static CoopCombatSyncClient hello(CoopBattleBridge b,String epoch,boolean poll)throws Exception{
  var s=session(b);var t=transition(b);var client=(CoopCombatSyncClient)get(b,"syncClient");if(client==null){client=new CoopCombatSyncClient(s.sessionId(),t.battleId(),t.authorityPlayerId(),s.localPlayerId(),s.peerSessionId(),p->{},false);set(b,"syncClient",client);}
  var p=new CoopCombatSyncJson().put("action","HELLO").put("battleId",t.battleId()).put("epoch",epoch).put("target",s.localPlayerId()).put("lease",s.peerSessionId()).put("version",1).put("tick",0).put("simulation",0);
  b.handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,s.sessionId(),1,100,p.toString(),t.authorityPlayerId()));client=(CoopCombatSyncClient)get(b,"syncClient");if(poll)for(int i=0;i<100&&!epoch.equals(client.epoch());i++)client.poll();return client;
 }
 static void resumed(CoopBattleBridge b)throws Exception{hello(b,"test-pause-epoch",true);b.handle(state(b,"test-pause-epoch",0,false));}
 static class Party implements AutoCloseable {
  final Rig room=new Rig();final AtomicLong now=room.now;final Map<End,CoopBattleBridge> bridges=new LinkedHashMap<>();final Map<End,Engine> engines=new LinkedHashMap<>();final List<End> players;final List<Wire> delivered=new ArrayList<>();final String battle;final CoopCombatEntityStream.Sender source;
  Party(int count)throws Exception{room.h.session.recordSeedLock(123,"seed","fp");players=List.of(room.h,room.a,room.b,room.c).subList(0,count);battle=CoopBattleIdentity.createId(room.h.session.sessionId(),room.h.id(),1);var replicas=new LinkedHashSet<String>();players.stream().skip(1).forEach(e->replicas.add(e.id()));for(var e:players){var b=new CoopBattleBridge(e.net,e.session,now::get,new CoopSharedPauseCoordinator());activate(b,e.session,room.h.id(),replicas,battle);bridges.put(e,b);engines.put(e,new Engine());}source=new CoopCombatEntityStream.Sender(room.h.session.sessionId(),battle,room.h.id());set(host(),"entityStreamSender",source);}
  CoopBattleBridge host(){return bridges.get(room.h);}Engine hostEngine(){return engines.get(room.h);}
  void initializeGuests()throws Exception{for(var e:players.subList(1,players.size()))hello(bridges.get(e),source.epoch,true);}
  void deliver()throws Exception{var rows=new ArrayList<>(room.h.net.wire);room.h.net.wire.clear();for(var w:rows)if(w.m().type()==CoopMessages.Type.COMBAT_PAUSE){delivered.add(w);var recipient=players.stream().skip(1).filter(e->e.id().equals(w.to())).findFirst().orElseThrow();var payload=CoopMessages.payload(w.m());assertEquals(recipient.id(),payload.requiredString("target"));assertEquals(recipient.session.peerSessionId(),payload.requiredString("lease"));bridges.get(recipient).handle(w.m());drive(bridges.get(recipient),engines.get(recipient));}}
  public void close(){for(var b:bridges.values())b.close();room.close();}
 }
 @TestFactory Collection<DynamicTest> onlyRoomHostPausesTwoThreeFourParticipantsEvenWhenGuestInitiated(){var out=new ArrayList<DynamicTest>();for(int n=2;n<=4;n++){int count=n;out.add(DynamicTest.dynamicTest(n+" players",()->{try(var p=new Party(count)){
  set(p.host(),"sharedEncounterInitiator",p.room.a.id());p.initializeGuests();drive(p.host(),p.hostEngine());p.deliver();for(var e:p.players)assertFalse(p.engines.get(e).paused);
  press(p.host(),p.hostEngine());p.deliver();for(var e:p.players)assertTrue(p.engines.get(e).paused);
  for(var e:p.players.subList(1,count)){int sent=e.net.wire.size();press(p.bridges.get(e),p.engines.get(e));assertEquals(sent,e.net.wire.size());assertTrue(p.engines.get(e).paused);}
  press(p.host(),p.hostEngine());p.deliver();for(var e:p.players)assertFalse(p.engines.get(e).paused);assertEquals(p.players.stream().skip(1).map(End::id).collect(java.util.stream.Collectors.toSet()),p.delivered.stream().map(Wire::to).collect(java.util.stream.Collectors.toSet()));
 }}));}return out;}

 @Test void unknownStateAndHelloWorkerRaceNeverReleaseTheNativeScene()throws Exception{try(var p=new Party(2)){
  var b=p.bridges.get(p.room.a);var e=p.engines.get(p.room.a);drive(b,e);assertTrue(e.paused);assertNull(get(b,"syncClient"));
  var client=hello(b,p.source.epoch,false);b.handle(state(b,p.source.epoch,0,false));drive(b,e);assertTrue(e.paused,"false0 waits for the authenticated HELLO epoch");client.poll();drive(b,e);assertFalse(e.paused);assertTrue(((CoopCombatPauseState)get(b,"combatPause")).known());
  b.handle(state(b,p.source.epoch,0,true));drive(b,e);assertFalse(e.paused,"same revision cannot change its value");b.handle(state(b,p.source.epoch,1,true));drive(b,e);assertTrue(e.paused);
  b.handle(state(b,p.source.epoch,2,false));b.handle(state(b,p.source.epoch,1,true));drive(b,e);assertFalse(e.paused);
 }}
 @Test void newEpochAndLeaseNeedTheirOwnTrustedSnapshotAndRejectRetiredResume()throws Exception{try(var p=new Party(2)){
  var b=p.bridges.get(p.room.a);var e=p.engines.get(p.room.a);hello(b,"first",true);b.handle(state(b,"first",0,false));drive(b,e);assertFalse(e.paused);
  var client=hello(b,"second",false);b.handle(state(b,"second",0,true));client.poll();drive(b,e);assertTrue(e.paused);b.handle(state(b,"first",99,false));drive(b,e);assertTrue(e.paused);
  p.room.a.session.guestAcceptHandshake(p.room.a.session.sessionId(),"replacement-lease");drive(b,e);assertTrue(e.paused);b.handle(CoopMessages.combatPause(p.room.a.session.sessionId(),3,100,p.battle,false,3,"second",p.room.a.id(),"wrong-lease").withSenderId(p.room.h.id()));drive(b,e);assertTrue(e.paused);
  hello(b,"second",true);b.handle(state(b,"second",0,false));drive(b,e);assertFalse(e.paused);
 }}
 @Test void incorrectScopesAndLegacyTogglesCannotAcquirePauseAuthority()throws Exception{try(var p=new Party(2)){
  var b=p.bridges.get(p.room.a);var e=p.engines.get(p.room.a);hello(b,p.source.epoch,true);b.handle(state(b,p.source.epoch,0,false));
  var valid=state(b,p.source.epoch,1,true);for(String field:List.of("battleId","target","lease","action","epoch")){var body=new org.json.JSONObject(valid.payloadJson()).put(field,field.equals("action")?"TOGGLE":"wrong");b.handle(new CoopMessages.Message(valid.type(),valid.sessionId(),valid.seq(),valid.sentAtMillis(),body.toString(),valid.senderId()));drive(b,e);assertFalse(e.paused);}
  b.handle(new CoopMessages.Message(valid.type(),valid.sessionId(),valid.seq(),valid.sentAtMillis(),valid.payloadJson(),p.room.b.id()));b.handle(new CoopMessages.Message(valid.type(),"foreign-session",1,1,valid.payloadJson(),valid.senderId()));b.handle(CoopMessages.combatPause(valid.sessionId(),1,1,p.battle,false,true,1).withSenderId(valid.senderId()));drive(b,e);assertFalse(e.paused);
  for(long invalid:new long[]{-1,2}){var body=new org.json.JSONObject(valid.payloadJson()).put("paused",invalid);b.handle(new CoopMessages.Message(valid.type(),valid.sessionId(),valid.seq(),valid.sentAtMillis(),body.toString(),valid.senderId()));}drive(b,e);assertFalse(e.paused);
 }}
 @Test void heldRepeatAndConsumedKeysDoNotToggleAndSimulatorsKeepNativePause()throws Exception{try(var p=new Party(2)){
  var h=p.host();var e=p.hostEngine();drive(h,e);for(boolean consumed:List.of(false,true)){var flag=new AtomicBoolean(consumed);h.captureCombatInputEvents(e.api,List.of(key(true,flag)));assertTrue(flag.get());assertFalse(e.paused);}
  h.captureCombatInputEvents(e.api,List.of(key(false,new AtomicBoolean(true))));assertFalse(e.paused);h.captureCombatInputEvents(e.api,List.of(key(false,new AtomicBoolean()),key(false,new AtomicBoolean())));assertTrue(e.paused);
  e.simulation=true;var flag=new AtomicBoolean();h.captureCombatInputEvents(e.api,List.of(key(false,flag)));assertFalse(flag.get());drive(h,e);assertTrue(e.paused);
 }}
 @Test void authorityUiPauseAndManualPauseHaveIndependentOwnership()throws Exception{try(var p=new Party(2)){
  p.initializeGuests();var h=p.host();var e=p.hostEngine();drive(h,e);p.deliver();e.command=true;e.paused=true;drive(h,e);p.deliver();assertTrue(p.engines.get(p.room.a).paused);
  e.command=false;e.paused=false;drive(h,e);p.deliver();assertFalse(p.engines.get(p.room.a).paused);press(h,e);e.deployment=true;e.paused=false;drive(h,e);assertTrue(e.paused);e.deployment=false;drive(h,e);assertTrue(e.paused,"closing native UI cannot clear manual pause");press(h,e);p.deliver();assertFalse(e.paused);
  var g=p.engines.get(p.room.a);g.command=true;g.paused=true;set(p.bridges.get(p.room.a),"latestRemoteAuthorityFrame",new CoopCombatAuthorityFrame(p.room.h.session.sessionId(),p.battle,p.room.h.id(),1,100,List.of(),List.of(),List.of(),List.of(),List.of(),List.of()));set(p.bridges.get(p.room.a),"latestRemoteAuthorityReceivedAtMillis",p.now.get());drive(p.bridges.get(p.room.a),g);assertFalse(g.paused,"guest command UI is local and must not freeze the source");assertFalse(e.paused);
 }}
 @Test void streamAndFaultHoldsCannotBeReleasedByResumeAndStagingCannotClearPause()throws Exception{try(var p=new Party(2)){
  var b=p.bridges.get(p.room.a);var e=p.engines.get(p.room.a);hello(b,p.source.epoch,true);b.handle(state(b,p.source.epoch,1,true));drive(b,e);set(b,"replicaStreamPaused",true);b.handle(state(b,p.source.epoch,2,false));drive(b,e);assertTrue(e.paused);set(b,"replicaStreamPaused",false);drive(b,e);assertFalse(e.paused);
  b.handle(state(b,p.source.epoch,3,true));drive(b,e);set(b,"latestRemoteAuthorityFrame",new CoopCombatAuthorityFrame(p.room.h.session.sessionId(),p.battle,p.room.h.id(),1,100,List.of(),List.of(),List.of(),List.of(),List.of(),List.of()));var release=CoopBattleBridge.class.getDeclaredMethod("releaseReplicaStagingPause",CombatEngineAPI.class);release.setAccessible(true);release.invoke(b,e.api);assertTrue(e.paused);
 }}
 @Test void authorityDisconnectedNativePauseChoiceDoesNotReverseAtReconnect()throws Exception{try(var p=new Party(2)){
  var e=p.hostEngine();press(p.host(),e);assertTrue(e.paused);p.room.h.net.online=false;press(p.host(),e);assertFalse(e.paused);p.room.h.net.online=true;drive(p.host(),e);assertFalse(e.paused);
  p.room.h.net.online=false;press(p.host(),e);assertTrue(e.paused);p.room.h.net.online=true;drive(p.host(),e);assertTrue(e.paused);
 }}
 @Test void confirmedTerminalExitStaysUnpausedAcrossPreCoreCallbacks()throws Exception{try(var p=new Party(2)){
  var e=p.hostEngine();press(p.host(),e);e.over=true;var consumed=new AtomicBoolean();var esc=api(InputEventAPI.class,(m,a)->switch(m){case "isConsumed"->consumed.get();case "consume"->{consumed.set(true);yield null;}case "isKeyDownEvent"->true;case "getEventValue"->org.lwjgl.input.Keyboard.KEY_ESCAPE;default->null;});
  p.host().captureCombatInputEvents(e.api,List.of(esc));assertTrue(consumed.get());for(int i=0;i<5;i++){p.host().captureCombatInputEvents(e.api,List.of());drive(p.host(),e);assertFalse(e.paused);}assertEquals(1,e.ended);
 }}
 @Test void pauseDiscardsHeldAndReliableIntentButKeepsAuthenticationAndSequenceWatermarks(){
  String id=new CoopBattleEntityId("g","ship").wireKey();var m=new CoopCombatAuthorityModel("s","b","h",Map.of(id,"g"));m.requirePeerSessionAuthorization();m.syncPeerSessionBindings(Map.of("g","lease"));
  var input=new CoopCombatInputCommand("s","b","g","lease",8,100,id,1,0,0,1,-1,true,true,"");assertTrue(m.submitInput(input,"g",100).accepted());assertTrue(m.submitReliableAction(input,"g",100).accepted());m.pauseInputs(true);assertNull(m.latestFreshInput(id,101,500));assertTrue(m.drainFreshActions(id,101,500).isEmpty());
  var during=new CoopCombatInputCommand("s","b","g","lease",9,100,id,1,0,0,1,-1,true,true,"");assertTrue(m.submitInput(during,"g",102).accepted());assertTrue(m.submitReliableAction(during,"g",102).accepted());m.pauseInputs(false);assertTrue(m.submitReliableAction(input,"g",103).accepted());assertTrue(m.submitReliableAction(during,"g",103).accepted());assertTrue(m.drainFreshActions(id,103,500).isEmpty());assertEquals(CoopCombatAuthorityModel.InputStatus.STALE,m.submitInput(input,"g",104).status());assertEquals(CoopCombatAuthorityModel.InputStatus.DUPLICATE,m.submitInput(during,"g",104).status());
 }
 @Test void twentySecondPauseStillCapturesFrozenAuthorityFramesAndResendsSnapshots()throws Exception{try(var p=new Party(2)){
  press(p.host(),p.hostEngine());var capture=CoopBattleBridge.class.getDeclaredMethod("sendAuthorityStateFrame",CombatEngineAPI.class,long.class,String.class);capture.setAccessible(true);
  for(int i=0;i<=100;i++){p.now.set(100+i*200);drive(p.host(),p.hostEngine());capture.invoke(p.host(),p.hostEngine().api,p.now.get(),p.battle);assertTrue(p.hostEngine().paused);}
  assertTrue((long)get(p.host(),"combatAuthorityTick")>=100);assertTrue(p.room.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.COMBAT_PAUSE).count()>=20);assertEquals(1f,p.hostEngine().elapsed);
 }}
 static class DelegatedParty implements AutoCloseable {
  final Rig room=new Rig();final Map<End,CoopBattleBridge> bridges=new LinkedHashMap<>();final Map<End,Engine> engines=new LinkedHashMap<>();final List<End> players;final AtomicInteger campaignPauseWrites=new AtomicInteger();String battle;CoopCombatEntityStream.Sender source;final List<Wire> forwarded=new ArrayList<>();
  DelegatedParty(int count)throws Exception {this(count,true,r->{});}
  DelegatedParty(int count,boolean start,java.util.function.Consumer<Rig> customizeHost)throws Exception {
   room.h.session.recordSeedLock(123,"seed","fp");players=List.of(room.a,room.b,room.c).subList(0,count);
   var location=api(LocationAPI.class,(m,a)->m.equals("getId")?"Corvus":null);var fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getContainingLocation"->location;case "getLocation"->new org.lwjgl.util.vector.Vector2f(1,2);default->null;});
   Global.setSector(api(SectorAPI.class,(m,a)->switch(m){case "getPersistentData"->room.saved;case "getPlayerFleet"->fleet;case "setPaused"->{campaignPauseWrites.incrementAndGet();yield null;}default->null;}));
   for(var e:List.of(room.a,room.b,room.c)){var b=new CoopBattleBridge(e.net,e.session,room.now::get,new CoopSharedPauseCoordinator());bridges.put(e,b);engines.put(e,new Engine());var init=CoopBattleBridge.class.getDeclaredMethod("delegation");init.setAccessible(true);e.co=(CoopDelegatedBattleCoordinator)init.invoke(b);}
   customizeHost.accept(room);
   assertTrue(room.h.co.offer("npc",room.a.id(),1,"enemy","Corvus"));deliver();room.b.co.decide(room.invited(room.b),true);room.c.co.decide(room.invited(room.c),count==3);room.deliver(room.b,room.h);room.deliver(room.c,room.h);deliver();battle=room.a.co.binding().battleId();if(start)start();
  }
  void deliver()throws Exception {var rows=new ArrayList<>(room.h.net.wire);room.h.net.wire.clear();for(var w:rows){var e=List.of(room.a,room.b,room.c).stream().filter(x->x.id().equals(w.to())).findFirst().orElseThrow();if(CoopMessages.payload(w.m()).optionalString("action","").equals("FORWARD")&&CoopMessages.payload(w.m()).optionalString("type","").equals("COMBAT_PAUSE")&&CoopMessages.payload(new CoopMessages.Message(CoopMessages.Type.COMBAT_PAUSE,w.m().sessionId(),1,1,CoopMessages.payload(w.m()).requiredString("payload"))).optionalString("action","").equals("STATE")){forwarded.add(w);var inner=new org.json.JSONObject(CoopMessages.payload(w.m()).requiredString("payload"));assertTrue(players.contains(e));assertEquals(e.id(),inner.getString("target"));assertEquals(e.session.peerSessionId(),inner.getString("lease"));}bridges.get(e).handle(w.m());}}
  void relayPause()throws Exception {for(var e:players){var rows=new ArrayList<>(e.net.wire);e.net.wire.clear();for(var w:rows)if(w.m().type()==CoopMessages.Type.COMBAT_PAUSE)assertTrue(room.h.co.relayControl(w.m()));}deliver();for(var e:players)drive(bridges.get(e),engines.get(e));}
  void start()throws Exception {
   room.h.net.wire.clear();for(var e:players){assertFalse(e.co.faulted());activate(bridges.get(e),e.session,room.a.id(),room.a.co.binding().replicas(),battle);var remember=CoopBattleBridge.class.getDeclaredMethod("rememberCommittedScene",CombatEngineAPI.class,String.class);remember.setAccessible(true);remember.invoke(bridges.get(e),engines.get(e).api,e.id());e.net.wire.clear();}
   for(var e:players.subList(1,players.size()))room.action(battle,e,CoopMessages.BattleTransitionAction.ACCEPT);room.action(battle,room.a,CoopMessages.BattleTransitionAction.START);for(var e:players.subList(1,players.size()))room.action(battle,e,CoopMessages.BattleTransitionAction.SCENE_READY);room.action(battle,room.a,CoopMessages.BattleTransitionAction.COMMIT);room.h.net.wire.clear();
   source=new CoopCombatEntityStream.Sender(room.h.session.sessionId(),battle,room.a.id());set(bridges.get(room.a),"entityStreamSender",source);
   for(var e:players.subList(1,players.size())){var b=bridges.get(e);var client=new CoopCombatSyncClient(e.session.sessionId(),battle,room.a.id(),e.id(),e.session.peerSessionId(),p->{},false);set(b,"syncClient",client);var body=new CoopCombatSyncJson().put("action","HELLO").put("battleId",battle).put("epoch",source.epoch).put("target",e.id()).put("lease",e.session.peerSessionId()).put("version",1).put("tick",0).put("simulation",0);assertTrue(room.h.co.relayControl(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,e.session.sessionId(),1,1,body.toString(),room.a.id())));deliver();client.poll();assertEquals(source.epoch,client.epoch());}
  }
  public void close(){for(var b:bridges.values())b.close();room.close();}
 }
 @TestFactory Collection<DynamicTest> delegatedAuthorityUsesRealForwardHooksAndPursuitKeepsAuthorityButNotOldPause(){var tests=new ArrayList<DynamicTest>();for(int count:new int[]{2,3})tests.add(DynamicTest.dynamicTest("delegated "+count,()->{try(var p=new DelegatedParty(count)){
  var a=p.bridges.get(p.room.a);var ae=p.engines.get(p.room.a);drive(a,ae);p.relayPause();for(var e:p.players)assertFalse(p.engines.get(e).paused);
  press(a,ae);p.relayPause();for(var e:p.players)assertTrue(p.engines.get(e).paused);
  var oldState=state(p.bridges.get(p.room.b),p.source.epoch,100,false);p.bridges.get(p.room.b).handle(oldState);drive(p.bridges.get(p.room.b),p.engines.get(p.room.b));assertTrue(p.engines.get(p.room.b).paused,"a direct claimed A cannot bypass authenticated room-host FORWARD");
  for(var e:p.players.subList(1,count)){int sent=e.net.wire.size();press(p.bridges.get(e),p.engines.get(e));assertTrue(p.engines.get(e).paused);assertEquals(sent,e.net.wire.size());}
  assertEquals(p.room.a.co.binding().replicas(),p.forwarded.stream().map(Wire::to).collect(java.util.stream.Collectors.toSet()));assertEquals(0,p.campaignPauseWrites.get());
  String old=p.battle;p.room.action(old,p.room.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);for(var e:p.players.subList(1,count)){assertTrue(p.room.h.co.relayControl(CoopMessages.allyBattleResult(e.session.sessionId(),1,1,"shared:"+old+":"+e.id(),p.room.a.id(),new CoopAllyBattleOutcome(e.id(),List.of(),List.of())).withSenderId(p.room.a.id())));p.room.action(old,e,CoopMessages.BattleTransitionAction.RETURN_READY);}p.room.action(old,p.room.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);p.room.h.net.wire.clear();for(var e:p.players)e.co.localClosed();assertFalse(p.room.b.co.requestPursuit());assertTrue(p.room.a.co.requestPursuit());p.room.deliver(p.room.a,p.room.h);p.room.h.co.tick(null);p.deliver();p.battle=p.room.a.co.binding().battleId();assertNotEquals(old,p.battle);assertEquals(p.room.a.id(),p.room.a.co.binding().authority());assertTrue(p.room.a.co.inheritedScene());p.start();drive(a,ae);p.relayPause();for(var e:p.players)assertFalse(p.engines.get(e).paused,"new pursuit starts with new scoped pause state");
  p.bridges.get(p.room.b).handle(oldState);drive(p.bridges.get(p.room.b),p.engines.get(p.room.b));assertFalse(p.engines.get(p.room.b).paused);press(a,ae);p.relayPause();for(var e:p.players)assertTrue(p.engines.get(e).paused);assertEquals(0,p.campaignPauseWrites.get());
 }}));return tests;}
 @Test void bridgePauseEdgesReachTheActualReplicaClockAndKeepNativePhaseScale()throws Exception {try(var p=new Party(2);var body=new CoopCombat280MotionClockTest.Body()){
  var b=p.bridges.get(p.room.a);body.scale(3);var globalTime=new MutableStat(1);var engine=api(CombatEngineAPI.class,(m,args)->switch(m){case "isInCampaign"->true;case "getTimeMult"->globalTime;case "setPaused"->{body.paused=(boolean)args[0];yield null;}default->{try{var method=Arrays.stream(CombatEngineAPI.class.getMethods()).filter(x->x.getName().equals(m)&&x.getParameterCount()==args.length).findFirst().orElseThrow();yield method.invoke(body.engine,args);}catch(ReflectiveOperationException ex){throw new RuntimeException(ex.getCause());}}});
  var replica=new CoopCombatEngineReplica(engine,p.room.a.id(),r->{});set(b,"authorityEngineReplica",replica);hello(b,p.source.epoch,true);b.handle(state(b,p.source.epoch,0,false));CoopD11ALControlRegressionTest.drive(b,engine);assertFalse(body.paused);var buffer=(CoopCombatSnapshotBuffer)get(replica,"snapshots");long tick=0;
  for(int i=0;i<=20;i++){p.now.set(1000+i*100);replica.offer(CoopCombat280MotionClockTest.frame(++tick,i*45,i*100,i*27,200),p.now.get());replica.advance(p.now.get());body.integrate(.1f);}assertEquals(.45,buffer.rate(),.0001);assertFalse(body.listeners.isEmpty());
  b.handle(state(b,p.source.epoch,1,true));CoopD11ALControlRegressionTest.drive(b,engine);assertTrue(body.paused);float pausedX=body.at.x;for(int i=1;i<=80;i++){p.now.set(3000+i*200);body.integrate(.1f);replica.offer(CoopCombat280MotionClockTest.frame(++tick,900,2000+i*200,540,200),p.now.get());replica.advance(p.now.get());}assertEquals(pausedX,body.at.x,.001);assertEquals(0,buffer.rate());
  b.handle(state(b,p.source.epoch,2,false));CoopD11ALControlRegressionTest.drive(b,engine);assertFalse(body.paused,"resume is not blocked on rate0");assertEquals(0,buffer.rate());p.now.set(19200);replica.offer(CoopCombat280MotionClockTest.frame(++tick,900,18200,540,200),p.now.get());replica.advance(p.now.get());assertEquals(0,buffer.rate());p.now.set(19300);replica.offer(CoopCombat280MotionClockTest.frame(++tick,945,18300,567,200),p.now.get());body.integrate(.1f);replica.advance(p.now.get());assertEquals(.45,buffer.rate(),.0001);assertEquals(3,body.mutable.getTimeMult().getModifiedValue());assertEquals(0,body.advances);assertEquals(1,globalTime.getModifiedValue(),"existing shared global clock is retained");
  hello(b,"network-recovery",true);b.handle(state(b,"network-recovery",0,false));replica.baseline(19400,990);replica.offer(CoopCombat280MotionClockTest.frame(++tick,990,18400,594,200),19400);assertEquals(.45,buffer.rate(),.0001);assertEquals(3,body.mutable.getTimeMult().getModifiedValue());
 }}

 @Test void pausedNativeSceneStillAppliesRecoveryBaselineAndAcknowledgesItBeforeResume()throws Exception{try(var p=new Party(2)){
  var b=p.bridges.get(p.room.a);var e=p.engines.get(p.room.a);String local=p.room.a.id(),authority=p.room.h.id(),sid=p.room.a.session.sessionId(),lease=p.room.a.session.peerSessionId();var sent=new ArrayList<String>();var controls=new ArrayList<String>();var holder=new CoopCombatSyncServer[1];
  var client=new CoopCombatSyncClient(sid,p.battle,authority,local,lease,body->{sent.add(body.getString("action"));holder[0].handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,sid,1,p.now.get(),body.toString(),local),p.now.get());},false);set(b,"syncClient",client);
  var entity=new CoopCombatAuthorityFrame.EntityState(new CoopBattleEntityId(authority,"ship").wireKey(),authority,CoopSharedCombatFrame.EntityKind.SHIP,CoopSharedCombatFrame.Side.FRIENDLY,"wolf","Wolf",0,0,0,0,0,0,1,0,0,true);var frame=new CoopCombatAuthorityFrame(sid,p.battle,authority,7,1000,List.of(entity),List.of(),List.of(),List.of(),List.of(),List.of(),1000);
  try(var server=new CoopCombatSyncServer(sid,p.battle,authority,p.source,new CoopCombatSyncServer.Port(){
   public void control(String target,CoopCombatSyncJson body){controls.add(body.getString("action"));b.handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,sid,1,p.now.get(),body.toString(),authority));}
   public boolean datagram(String target,String packet){var d=CoopMessages.parseDatagram(packet);for(var row:d.sections())client.accept(row.body(),row.chunk(),row.epoch(),p.now.get());return true;}
   public CoopNetService.PeerPressure pressure(String target){return new CoopNetService.PeerPressure(0,0,0,0,0,0);}
   public List<CoopCombatEncodeWorker.Input> recovery(long now){return List.of(new CoopCombatEncodeWorker.Input(frame,Map.of(),now));}
  })){
   holder[0]=server;p.now.set(5000);server.recipients(Map.of(local,lease),p.now.get());server.capture(frame,p.now.get());server.tick(p.now.get());client.poll();b.handle(state(b,p.source.epoch,1,true));drive(b,e);assertTrue(e.paused);client.overloaded("test authenticated same-battle baseline recovery");client.tick(p.now.get());var flush=CoopBattleBridge.class.getDeclaredMethod("flushEntityStream",long.class);flush.setAccessible(true);
   for(int i=1;i<=30&&server.state(local).baselineRecoveries==0;i++){p.now.set(5000+i*100);server.tick(p.now.get());flush.invoke(b,p.now.get());drive(b,e);assertTrue(e.paused,"native pause cannot block protocol publication/ACK");}
   assertTrue(controls.containsAll(List.of("HELLO","BEGIN","PART","COMMIT")),controls.toString());assertFalse(client.holding(),client.failure()+" server="+server.state(local).failure+" controls="+controls);assertTrue(sent.contains("ACK"),sent.toString()+" client="+client.failure()+" controls="+controls);assertEquals(1,server.state(local).baselineRecoveries);assertFalse(client.holding());assertEquals(frame.authorityTick(),((CoopCombatAuthorityFrame)get(b,"latestRemoteAuthorityFrame")).authorityTick());assertTrue(((CoopCombatPauseState)get(b,"combatPause")).paused());
   b.handle(state(b,p.source.epoch,2,false));drive(b,e);assertFalse(e.paused);
  }
 }}

}
