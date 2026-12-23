package coop.combat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.net.*;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.stream.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** 16 roster masks; every participating initiator makes 32 valid paths. No live game instances. */
class CoopD11BSFourPlayerBattleMatrixTest {
 private final CoopD11CSStationInitialTest nativeSettings=new CoopD11CSStationInitialTest();
 @BeforeEach void initializeNative(){nativeSettings.setup();}
 @AfterEach void restoreNative(){nativeSettings.reset();}
 @TestFactory Stream<DynamicTest> allRostersAndEveryEligibleInitiator(){
  List<DynamicTest> tests=new ArrayList<>();
  for(int mask=1;mask<16;mask++)for(int initiator=0;initiator<4;initiator++)if((mask&(1<<initiator))!=0){
   int m=mask,i=initiator;tests.add(DynamicTest.dynamicTest("mask="+String.format("%4s",Integer.toBinaryString(mask)).replace(' ','0')+" initiator="+List.of("H","A","B","C").get(i),()->check(m,i)));
  }return tests.stream();
 }
 static List<End> all(Rig r){return List.of(r.h,r.a,r.b,r.c);}
 static Set<String> ids(List<End> all,int mask){Set<String> ids=new LinkedHashSet<>();for(int n=0;n<4;n++)if((mask&(1<<n))!=0)ids.add(all.get(n).id());return ids;}
 static CoopCombatInputCommand input(Rig r,String battle,End player,String member){return new CoopCombatInputCommand(r.h.session.sessionId(),battle,player.id(),player.session.peerSessionId(),1,1,new CoopBattleEntityId(player.id(),member).wireKey(),1,0,0,1,-1,false,false,"");}
 static void check(int mask,int initiator)throws Exception{try(var r=new Rig()){
  r.h.session.recordSeedLock(123,"seed","fp");var ends=all(r);var players=ids(ends,mask);var origin=ends.get(initiator);
  if((mask&1)!=0)hostPresent(r,players,origin);else delegated(r,players,origin);
 }}
 static CoopBattleTransition model(CoopBattleBridge b)throws Exception{return (CoopBattleTransition)get(b,"sharedBattleTransition");}
 static void hostPresent(Rig r,Set<String> players,End origin)throws Exception{
  Map<End,CoopBattleBridge> bridges=new IdentityHashMap<>();for(End e:all(r))bridges.put(e,new CoopBattleBridge(e.net,e.session,r.now::get,new CoopSharedPauseCoordinator()));
  var h=bridges.get(r.h);var battle=api(BattleAPI.class,(m,a)->m.equals("isInvolved")?true:null);var location=api(LocationAPI.class,(m,a)->m.equals("getName")?"Corvus":null);
  var player=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getBattle"->battle;case "getContainingLocation"->location;case "isHostileTo"->true;default->null;});
  var target=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getBattle"->battle;case "getId"->"npc";case "isHostileTo"->true;default->null;});
  Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?player:m.equals("getPersistentData")?r.saved:null));
  Object[] sceneContext={api(FleetEncounterContextPlugin.class,(m,a)->m.equals("getBattle")?battle:null)};
  var page=new CoopD11BFContinuationTest.UI();
  InteractionDialogAPI[] current=new InteractionDialogAPI[1];
  var menu=new CoopD11BFContinuationTest.Menu(sceneContext[0]){
   @Override public Object getContext(){return sceneContext[0];}
   @Override public void optionSelected(String label,Object option){
    super.optionSelected(label,option);
    assertTrue(h.onHostFleetEngageSelected(current[0],label,option,"matrix"));
   }
  };
  var wrapper=new coop.compat.CoopFleetInteractionDialogWrapper(menu,null);
  var dialog=api(InteractionDialogAPI.class,(m,a)->m.equals("getPlugin")?wrapper:m.equals("getInteractionTarget")?target:m.equals("getOptionPanel")?page.panel:null);
  current[0]=dialog;
  wrapper.attachExisting(dialog);
  if(origin!=r.h){set(h,"pendingEncounterInitiator",origin.id());set(bridges.get(origin),"requestedGuestFleetId","npc");}
  assertTrue(h.onHostFleetEngageSelected(dialog,"接敌",OptionId.ENGAGE,"matrix"));String id=model(h).battleId();
  for(End e:List.of(r.a,r.b,r.c)){
   var offers=r.h.net.wire.stream().filter(w->w.to().equals(e.id())).toList();r.h.net.wire.removeAll(offers);for(var w:offers)bridges.get(e).handle(w.m());
   var b=bridges.get(e);String invitation=(String)get(b,"consentTransitionId");
   if(e!=origin){assertFalse(invitation.isEmpty());if(players.contains(e.id()))assertTrue(b.acceptBattleInvitation(invitation));else assertTrue(b.declineBattleInvitation(invitation));}
   else assertEquals(CoopBattleTransition.Phase.ACCEPTED,model(b).phase());
   var replies=new ArrayList<>(e.net.wire);e.net.wire.clear();for(var w:replies)if(w.m().type()==CoopMessages.Type.BATTLE_TRANSITION)h.handle(w.m());
  }
  if(players.size()==1){assertEquals(CoopBattleTransition.Phase.ABORTED,model(h).phase());assertEquals(coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.READY,h.nativeEngageGateState(dialog));return;}
  var remotes=new LinkedHashSet<>(players);remotes.remove(r.h.id());assertEquals(remotes,model(h).participantPlayerIds());assertEquals(CoopBattleTransition.Phase.STARTING,model(h).phase());
  for(End e:all(r))if(remotes.contains(e.id())){
   var starts=r.h.net.wire.stream().filter(w->w.to().equals(e.id())).toList();r.h.net.wire.removeAll(starts);for(var w:starts)bridges.get(e).handle(w.m());
   var guest=bridges.get(e);set(guest,"localBattleActive",true);set(guest,"sawCombatFrame",true);set(guest,"localBattleSharesTransition",true);set(guest,"localBattleLocationName","Corvus");((List<String>)get(guest,"localBattleNpcFleetIds")).add("npc");
   model(guest).apply(CoopBattleTransition.Action.SCENE_READY,e.id(),"",1);
  }
  set(h,"localBattleId",id);set(h,"localBattleActive",true);set(h,"sawCombatFrame",true);set(h,"localBattleLocationName","Corvus");((List<String>)get(h,"localBattleNpcFleetIds")).add("npc");
  for(End e:List.of(r.a,r.b,r.c))if(players.contains(e.id()))h.handle(CoopMessages.battleTransition(r.h.session.sessionId(),100,1,"st1."+id,id,CoopMessages.BattleTransitionAction.SCENE_READY,"","enemy","Corvus","npc").withSenderId(e.id()));
  assertEquals(CoopBattleTransition.Phase.ACTIVE,model(h).phase());assertEquals(players,((Map<BattleAPI,Set<String>>)get(h,"rewardParticipants")).get(battle));
  for(End e:all(r))if(remotes.contains(e.id())){var commits=r.h.net.wire.stream().filter(w->w.to().equals(e.id())).toList();r.h.net.wire.removeAll(commits);for(var w:commits)bridges.get(e).handle(w.m());assertEquals(CoopBattleTransition.Phase.ACTIVE,model(bridges.get(e)).phase());}
  assertEquals(origin.id(),((Map<BattleAPI,String>)get(h,"encounterInitiators")).get(battle));
  // Same member name on three players must remain three independently controlled entities.
  var controls=new CoopCombatAuthorityModel(r.h.session.sessionId(),id,r.h.id(),Map.of());controls.requirePeerSessionAuthorization();controls.requireNamespacedPlayerEntities();
  var leases=new LinkedHashMap<String,String>();for(End e:all(r))if(e!=r.h&&players.contains(e.id()))leases.put(e.id(),e.session.peerSessionId());controls.syncPeerSessionBindings(leases);
  for(End e:all(r))if(e!=r.h){var in=input(r,id,e,"same-member");controls.registerControlledEntity(in.controlledEntityId(),e.id());assertEquals(players.contains(e.id()),controls.submitInput(in,e.id(),1).accepted());}
  assertEquals(remotes.size(),controls.entityOwners().keySet().stream().filter(k->players.contains(CoopBattleEntityId.fromWireKey(k).playerId())).count());
  model(h).apply(CoopBattleTransition.Action.RETURN_BEGIN,r.h.id(),"WIN",1);set(h,"localBattleActive",false);
  for(End e:all(r))if(remotes.contains(e.id())){var guest=bridges.get(e);guest.handle(CoopMessages.battleTransition(r.h.session.sessionId(),200,1,"st1."+id,id,CoopMessages.BattleTransitionAction.RETURN_BEGIN,"WIN","enemy","Corvus","npc").withSenderId(r.h.id()));set(guest,"localBattleActive",false);model(guest).apply(CoopBattleTransition.Action.RETURN_READY,e.id(),"",1);h.handle(CoopMessages.battleTransition(r.h.session.sessionId(),201,1,"st1."+id,id,CoopMessages.BattleTransitionAction.RETURN_READY,"","enemy","Corvus","npc").withSenderId(e.id()));}
  assertEquals(CoopBattleTransition.Phase.CLOSED,model(h).phase());
  for(End e:all(r))if(remotes.contains(e.id())){var commits=r.h.net.wire.stream().filter(w->w.to().equals(e.id())).toList();r.h.net.wire.removeAll(commits);for(var w:commits)bridges.get(e).handle(w.m());assertEquals(CoopBattleTransition.Phase.CLOSED,model(bridges.get(e)).phase());}
  // A closed Coop transition alone does not prove that this native dialog is the returned encounter.
  sceneContext[0]=new CoopFreshPursuitInvitation297Test.ReturnedContext(battle);
  r.h.net.wire.clear();
  if(origin==r.h) assertTrue(h.onHostFleetEngageSelected(dialog,"追击",OptionId.PURSUE,"matrix"));
  else {
   // Guest pursuit may enter the bridge only during dispatch of the live, leased decision.
   var controller=new CoopEncounterContinuation(r.h.net,r.h.session);
   controller.settlementRound(d->id);
   set(h,"continuation",controller);
   controller.offer(dialog,origin.id());
   var offer=r.h.net.wire.remove(0);
   assertEquals(origin.id(),offer.to());
   String token=CoopMessages.payload(offer.m()).requiredString("token");
   var selection=CoopD11BFContinuationTest.choice(r,origin.id(),token,"PURSUE");
   controller.handle(selection);controller.handle(selection);
   assertEquals(1,menu.calls);
  }
  assertNotEquals(id,model(h).battleId());
  assertEquals(remotes,model(h).participantPlayerIds());
  assertTrue(r.h.net.wire.stream().allMatch(w->remotes.contains(w.to())));assertEquals(origin.id(),get(h,"pendingEncounterInitiator"));
  for(End e:all(r))if(remotes.contains(e.id())){var guest=bridges.get(e);var offers=r.h.net.wire.stream().filter(w->w.to().equals(e.id())).toList();r.h.net.wire.removeAll(offers);for(var w:offers)guest.handle(w.m());assertEquals("",get(guest,"consentTransitionId"));assertEquals(CoopBattleTransition.Phase.ACCEPTED,model(guest).phase());for(var w:new ArrayList<>(e.net.wire))if(w.m().type()==CoopMessages.Type.BATTLE_TRANSITION)h.handle(w.m());e.net.wire.clear();}
  assertEquals(CoopBattleTransition.Phase.STARTING,model(h).phase());
 }
 static void delegated(Rig r,Set<String> players,End origin)throws Exception{
  assertTrue(r.h.co.offer("npc",origin.id(),1,"enemy","Corvus"));for(End e:List.of(r.a,r.b,r.c))r.deliver(r.h,e);
  for(End e:List.of(r.a,r.b,r.c))if(e!=origin){e.co.decide(r.invited(e),players.contains(e.id()));r.deliver(e,r.h);}
  for(End e:List.of(r.a,r.b,r.c))r.deliver(r.h,e);
  if(players.size()==1){assertEquals(1,r.h.solo);assertNull(origin.binding);for(End e:all(r))assertNull(e.binding);return;}
  var binding=origin.binding;assertNotNull(binding);assertEquals(players,binding.players());assertEquals(origin.id(),binding.authority());assertNull(r.h.binding);
  for(End e:List.of(r.a,r.b,r.c))if(players.contains(e.id()))assertEquals(binding,e.binding);else assertNull(e.binding);
  String id=binding.battleId();var replicas=binding.replicas();
  for(End e:all(r))if(replicas.contains(e.id()))r.action(id,e,CoopMessages.BattleTransitionAction.ACCEPT);
  r.action(id,origin,CoopMessages.BattleTransitionAction.START);for(End e:all(r))if(replicas.contains(e.id()))r.action(id,e,CoopMessages.BattleTransitionAction.SCENE_READY);r.action(id,origin,CoopMessages.BattleTransitionAction.COMMIT);
  for(End e:all(r))if(replicas.contains(e.id())){
   r.h.net.udp.clear();var command=input(r,id,e,"same-member");assertTrue(r.h.co.relayDatagram(e.id(),CoopMessages.parseDatagram(CoopMessages.datagram("s","p",CoopMessages.Type.COMBAT_INPUT,1,1,command.encodeBody()))));
   assertEquals(Set.of(origin.id()),r.h.net.udp.stream().map(Packet::to).collect(Collectors.toSet()));
  }
  r.action(id,origin,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
  for(End e:all(r))if(replicas.contains(e.id())){assertTrue(r.h.co.relayControl(CoopMessages.allyBattleResult(r.h.session.sessionId(),1,1,"shared:"+id+":"+e.id(),origin.id(),new CoopAllyBattleOutcome(e.id(),List.of(),List.of())).withSenderId(origin.id())));r.action(id,e,CoopMessages.BattleTransitionAction.RETURN_READY);}
  r.action(id,origin,CoopMessages.BattleTransitionAction.RETURN_COMMIT);assertEquals(1,r.h.settled);for(End e:all(r))if(players.contains(e.id()))e.co.localClosed();
  r.h.net.wire.clear();assertTrue(origin.co.requestPursuit());r.deliver(origin,r.h);r.now.set(2000);r.h.co.tick(null);for(End e:List.of(r.a,r.b,r.c))r.deliver(r.h,e);
  assertNotEquals(id,origin.binding.battleId());assertEquals(players,origin.binding.players());assertEquals(origin.id(),origin.binding.authority());for(End e:all(r))if(players.contains(e.id()))assertEquals(origin.binding,e.binding);else assertNull(e.binding);
 }
 @Test void emptyRosterMeansNoBattleAndNoInvitations(){try(var r=new Rig()){for(End e:all(r)){var b=new CoopBattleBridge(e.net,e.session,r.now::get,new CoopSharedPauseCoordinator());assertFalse(b.isAnyCoopBattleActive());assertNull(e.co.binding());assertTrue(e.net.wire.isEmpty());}}}
}
