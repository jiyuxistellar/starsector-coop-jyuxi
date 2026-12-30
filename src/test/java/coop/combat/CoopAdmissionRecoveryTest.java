package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopBattleTransition.Action.*;
import static coop.combat.CoopPursuitOrders.*;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static org.junit.jupiter.api.Assertions.*;

import coop.net.CoopMessages;
import static coop.net.CoopMessages.BattleTransitionAction;


class CoopAdmissionRecoveryTest {
 final CoopD11DFRoomLifecycleMatrixTest setup=new CoopD11DFRoomLifecycleMatrixTest();
 @BeforeEach void before(){setup.setup();}
 @AfterEach void after(){setup.reset();}
 static class Watch extends End {
  CoopBattleBridge bridge; int version=1, checks, retries; Map<String,Integer> pins=new HashMap<>();
  Watch(){retry=(id,c)->retries++;releaseTargets=pins::remove;}
  public boolean conflictsWithHost(String target,Set<String> players){return bridge!=null&&bridge.hostedClaim(target,players);}
  public boolean hostPreparing(String id){return bridge!=null&&bridge.hostPreparingSeat(id);}
  public boolean provisionalHostSeat(String id){return bridge!=null&&bridge.provisionalOfferSeat(id);}
  public void roundCommitted(CoopDelegatedBattleCoordinator.Binding b,String parent,Set<String> ids,Set<String> wings){bridge.retireCompetingOffer(ids);}
  public boolean holdTarget(String enc,String target){pins.put(enc,version);return true;}
  public boolean validInitialTarget(String enc,String target){checks++;return Objects.equals(pins.get(enc),version);}
 }
 static Watch init(Rig r,CoopBattleBridge bridge)throws Exception{
  Watch w=new Watch();w.bridge=bridge;
  r.h.co=new CoopDelegatedBattleCoordinator(r.h.net,r.h.session,r.now::get,w);
  if(bridge!=null)set(bridge,"delegated",r.h.co);
  return w;
 }
 static Object journal(Rig r,String id,String key){return ((Map<?,?>)r.saved.get("coop.delegatedBattleJournal.v1")).get(id+":"+key);}
 static String open(Rig r,int request)throws Exception{
  assertTrue(r.h.co.offer("npc",r.a.id(),request,"enemy","Corvus"));
  r.deliver(r.h,r.a);r.deliver(r.h,r.b);
  var m=(Map<?,?>)get(r.b.co,"invitation");assertNotNull(m);assertEquals("npc",m.get("target"));
  return (String)m.get("battle");
 }
 static void roster(Rig r,String id){
  for(var e:List.of(r.a,r.b)){assertNotNull(e.binding);assertEquals(id,e.binding.battleId());assertEquals(Set.of(r.a.id(),r.b.id()),e.binding.players());}
 }
 static void locked(Rig r,String id){
  assertEquals("ACTIVE",journal(r,id,"phase"));assertNull(journal(r,id,"fault"));
  assertTrue(r.h.co.conflictsWithDelegation("npc",Set.of()));
  assertTrue(r.h.co.conflictsWithDelegation("west",Set.of(r.b.id())));
 }
 @ParameterizedTest @ValueSource(strings={"B","A","lossPending","lossTimeout"})
 void occupation(String lost)throws Exception{try(var r=new Rig(3)){
  r.h.session.recordSeedLock(123,"seed","fp");
  String id=r.invite();roster(r,id);r.active(id);locked(r,id);
  if(lost.startsWith("loss")){
   r.action(id,r.a,BattleTransitionAction.RETURN_BEGIN);
   r.action(id,r.b,BattleTransitionAction.RETURN_READY);r.action(id,r.a,BattleTransitionAction.RETURN_COMMIT);
   assertEquals("LOSS_PENDING",journal(r,id,"returnWaiting"));assertEquals(0,r.h.settled);
   if(lost.equals("lossTimeout")){r.now.addAndGet(61000);r.h.co.tick(null);assertNotNull(journal(r,id,"fault"));}
  }else{
  r.h.net.connected.remove((lost.equals("B")?r.b:r.a).id());r.now.set(2000);r.h.co.tick(null);r.now.set(62001);r.h.co.tick(null);
  }
  var v=setup.ordinary(r.h,r,"west");Global.setSector(v.sector);set(v.bridge,"delegated",r.h.co);
  v.wrapper.optionSelected("交战",OptionId.ENGAGE);
  var t=(CoopBattleTransition)get(v.bridge,"sharedBattleTransition");
  boolean offered=t!=null&&t.participantPlayerIds().contains(r.b.id());
  System.out.println("wrapper "+lost+" west="+(t==null?"none":t.phase())+" includesB="+offered+" native="+v.calls.getAsInt()+" returnWaiting="+journal(r,id,"returnWaiting"));
  var room=((Map<?,?>)get(r.h.co,"rooms")).get(id);
  boolean target=r.h.co.conflictsWithDelegation("npc",Set.of()),seat=r.h.co.conflictsWithDelegation("west",Set.of(r.b.id()));
  System.out.println("occupation lost="+lost+" fault="+journal(r,id,"fault")+" target="+target+" B="+seat+" withdrawn="+((Set<?>)get(room,"withdrawn")).size()+" settled="+r.h.settled);
  if(lost.equals("B")){assertTrue(((Set<?>)get(room,"withdrawn")).contains(r.b.id()));locked(r,id);}
  else{if(lost.equals("A"))assertNotNull(journal(r,id,"fault"));assertEquals(0,r.h.settled);assertTrue(target);assertTrue(seat,"unsettled B must remain fenced");}
  assertFalse(offered);
 }}
 @ParameterizedTest @ValueSource(strings={"directAccept","delegatedAccept","directFails","delegatedFails"})
 void cross(String branch)throws Exception{try(var r=new Rig(3)){
  r.h.session.recordSeedLock(123,"seed","fp");
  var v=setup.ordinary(r.h,r,"east");Global.setSector(v.sector);
  var w=init(r,v.bridge);var guest=CoopD11BQPursuitTest.fresh(r.b,r);set(guest,"delegated",r.b.co);
  String id=open(r,11);var cargo=v.sector.getPlayerFleet().getCargo();
  v.wrapper.optionSelected("交战",OptionId.ENGAGE);
  var t=(CoopBattleTransition)get(v.bridge,"sharedBattleTransition");
  assertNotNull(t);assertEquals(CoopBattleTransition.Phase.OFFERED,t.phase());
  System.out.println("cross "+branch+" D=INVITE H="+(t==null?"none":t.phase()+"/"+t.participantPlayerIds().size())+" nativeCalls="+v.calls.getAsInt()+" credits="+cargo.getCredits().get()+" supplies="+cargo.getSupplies()+" retry="+w.retries);
  guest.handle(setup.offer(r.h,r.b,t));
  boolean both=t.transitionId().equals(get(guest,"consentTransitionId"))&&get(r.b.co,"invitation") instanceof Map<?,?> m&&id.equals(m.get("battle"));
  assertTrue(both);
  float supplies=cargo.getSupplies();
  assertTrue(guest.acceptBattleInvitation(t.transitionId()));Global.setSector(v.sector);
  r.b.co.decide(id,true);
  var wires=new ArrayList<>(r.b.net.wire);
  if(branch.startsWith("delegated"))Collections.reverse(wires);
  for(var wire:wires){
   var msg=wire.m();
   System.out.println("delivering "+msg.type());
   if(msg.type()==CoopMessages.Type.BATTLE_TRANSITION)v.bridge.handle(msg);else r.h.co.handle(msg);
  }
  var room=((Map<?,?>)get(r.h.co,"rooms")).get(id);
  boolean firstHost=branch.startsWith("direct");
  assertEquals(Set.of(r.b.id()),t.participantPlayerIds());
  assertEquals(firstHost?CoopBattleTransition.Phase.STARTING:CoopBattleTransition.Phase.ACCEPTED,t.phase());
  assertEquals(firstHost,get(room,"queuedAdmission"));
  assertNull(journal(r,id,"fault"));
  assertEquals(0,v.calls.getAsInt());
  r.b.net.wire.clear();
  if(branch.equals("directFails")){
   assertTrue(t.apply(ABORT,r.h.id(),"cancel",r.now.get()));
   r.now.addAndGet(1001);r.h.co.tick(null);
  }
  if(branch.equals("delegatedFails")){
   w.version++;
   r.deliver(r.h,r.a);r.deliver(r.h,r.b);
   r.active(id);
   assertNotNull(journal(r,id,"fault"));
   call(v.bridge,"resumeCompetingOffer",new Class<?>[]{long.class},r.now.get());
  }
  if(branch.equals("directAccept") || branch.equals("delegatedFails")){
   assertEquals(CoopBattleTransition.Phase.STARTING,t.phase());
   assertTrue(t.apply(SCENE_READY,r.b.id(),"",r.now.get()));
   assertTrue((boolean)call(v.bridge,"applyTransitionAction",new Class<?>[]{
       CoopBattleTransition.Action.class,String.class,String.class,long.class,String.class},
       COMMIT,r.h.id(),"",r.now.get(),"competing"));
   assertTrue(w.pins.isEmpty());
   assertNotNull(journal(r,id,"fault"));
   assertFalse(r.h.co.cancelInvitationRequest(r.a.id(),"npc",11));
   assertEquals(CoopBattleTransition.Phase.ACTIVE,t.phase());
   assertEquals(Set.of(r.b.id()),t.committedParticipantPlayerIds());
  }else{
   r.deliver(r.h,r.a);r.deliver(r.h,r.b);
   roster(r,id);
   r.active(id);
   assertEquals(CoopBattleTransition.Phase.ABORTED,t.phase());
   assertFalse(r.h.co.cancelInvitationRequest(r.a.id(),"npc",11));
   locked(r,id);
   assertEquals(1,w.pins.size());
  }
  assertEquals(0,w.solo);assertEquals(0,w.settled);
  assertEquals(1000f,cargo.getCredits().get());
  assertEquals(supplies,cargo.getSupplies());
  assertEquals(0,w.retries);
 }}

 @Test void coldSeatsStayBoundToTheirOwnUnsettledCommit() {
  Map<String,Object> data=new LinkedHashMap<>();
  var journal=new LinkedHashMap<String,String>();
  data.put("coop.delegatedBattleJournal.v1",journal);
  String id=CoopBattleIdentity.createId("session","A",31);
  coop.career.CoopEncounterRounds.seal(data,id,"","A","A",Set.of("A","B"),List.of("npc"));
  journal.put(id+":phase","RETURN_READY");
  journal.put(id+":fault","timeout");
  var xml=new com.thoughtworks.xstream.XStream(new com.thoughtworks.xstream.io.xml.DomDriver());
  var restored=(Map<String,Object>)xml.fromXML(xml.toXML(data));
  assertTrue(CoopDelegatedBattleCoordinator.pendingCommit(restored,"other",Set.of("B")));
  assertTrue(CoopDelegatedBattleCoordinator.pendingCommit(restored,"npc",Set.of()));
  assertFalse(CoopDelegatedBattleCoordinator.pendingCommit(restored,"other",Set.of("C")));
  journal.remove(id+":fault");
  journal.put(id+":phase","CLOSED");
  journal.put(id+":settlement","WORLD_PENDING");
  assertTrue(CoopDelegatedBattleCoordinator.pendingCommit(data,"other",Set.of("B")));
  journal.put(id+":settlement","READY");
  assertFalse(CoopDelegatedBattleCoordinator.pendingCommit(data,"other",Set.of("B")));
  journal.put(id+":fault","conflicting evidence");
  assertTrue(CoopDelegatedBattleCoordinator.pendingCommit(data,"other",Set.of("B")));
 }
}
