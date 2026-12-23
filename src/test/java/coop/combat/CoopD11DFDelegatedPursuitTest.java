package coop.combat;
import com.fs.starfarer.api.Global;
import coop.net.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.stream.*;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DFDelegatedPursuitTest {
 final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
 @BeforeEach void setup(){settings.setup();}@AfterEach void reset(){settings.reset();}
 @TestFactory Stream<DynamicTest> guestAuthorityCanPursueItsKnownStationDefendersWithHostOutside(){return IntStream.range(0,3).mapToObj(i->DynamicTest.dynamicTest("guest-authority="+i,()->{try(var r=new Rig()){
  var all=List.of(r.a,r.b,r.c);var owner=all.get(i);var replicas=all.stream().filter(e->e!=owner).toList();
  assertTrue(r.h.co.offer("station-market:jangala",owner.id(),1,"station","Corvus"));for(var e:all)r.deliver(r.h,e);
  for(var e:replicas){e.co.decide(r.invited(e),true);r.deliver(e,r.h);}for(var e:all)r.deliver(r.h,e);
  String battle=owner.binding.battleId();var matrix=new CoopD11DFRoomLifecycleMatrixTest();matrix.activeDelegated(r,owner,replicas,battle);
  // Actual authority BATTLE_BEGIN is the only admissible source of the defender identity.
  var notice=CoopMessages.battleBegin(r.h.session.sessionId(),1,1,battle,owner.id(),"Corvus","station and defenders","station-market:jangala,guard",CoopMessages.BattleKind.ENGAGE_GUEST).withSenderId(owner.id());
  r.h.co.presence(notice);
  for(var e:replicas){var client=CoopD11BQPursuitTest.fresh(e,r);set(client,"delegated",e.co);client.handle(notice);}
  matrix.finishDelegated(r,owner,replicas,battle);r.h.net.wire.removeIf(w->w.m().type()!=CoopMessages.Type.DELEGATED_BATTLE);
  for(var e:all)e.co.localClosed();
  var b=CoopD11BQPursuitTest.fresh(owner,r);set(b,"delegated",owner.co);
  var model=matrix.copyClosed(r,new CoopBattleTransition(r.h.session.sessionId(),"st1."+battle,battle,owner.id(),owner.binding.replicas(),1),owner.id(),owner.binding.replicas());set(b,"sharedBattleTransition",model);
  ((List<String>)get(b,"sharedTransitionNpcFleetIds")).addAll(List.of("station-market:jangala","guard"));
  var ui=new CoopD11DFNativePursuitTest.UI(r,true,true);((Deque<com.fs.starfarer.api.campaign.BattleAPI>)get(b,"sharedCampaignBattles")).add(ui.battle);
  assertTrue(b.onGuestFleetEngageSelected(ui.dialog,"追击",com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.PURSUE,"native"));
  assertTrue(owner.co.pursuitPending());r.deliver(owner,r.h);r.now.addAndGet(1001);r.h.co.tick(null);
  for(var e:all)r.deliver(r.h,e);assertEquals("guard",owner.binding.target());assertNull(r.h.binding);
  for(var e:all){assertEquals(Set.of(r.a.id(),r.b.id(),r.c.id()),e.binding.players());assertEquals("guard",e.binding.target());}
 }}));}

 @Test void unsupportedEnemyCannotBeSmuggledIntoInheritedPursuit()throws Exception{try(var r=new Rig()){
  String battle=r.invite();r.active(battle);var matrix=new CoopD11DFRoomLifecycleMatrixTest();matrix.finishDelegated(r,r.a,List.of(r.b),battle);
  var fake=CoopMessages.battleBegin(r.h.session.sessionId(),1,1,battle,r.a.id(),"Corvus","fake","foreign-enemy",CoopMessages.BattleKind.ENGAGE_GUEST).withSenderId(r.c.id());r.h.co.presence(fake);
  var body=new org.json.JSONObject().put("action","PURSUIT").put("battle",battle).put("target","foreign-enemy");
  // A stale or missing lease is dropped first. The actual owner still cannot import an alien target.
  var old=new CoopMessages.Message(CoopMessages.Type.DELEGATED_BATTLE,r.h.session.sessionId(),100,100,body.toString(),r.a.id());
  r.h.co.handle(old);
  assertNull(r.h.binding);
  assertFalse(CoopPursuitOrders.chosen(r.saved,battle));
  body.put("lease",r.a.session.peerSessionId());
  var live=new CoopMessages.Message(CoopMessages.Type.DELEGATED_BATTLE,r.h.session.sessionId(),101,101,body.toString(),r.a.id());
  assertThrows(IllegalArgumentException.class,()->r.h.co.handle(live));
  assertNull(r.h.binding);
  assertFalse(CoopPursuitOrders.chosen(r.saved,battle));
 }}
 @Test void outsiderCannotRequestTheActualParticipantsPursuit()throws Exception{try(var r=new Rig()){
  String battle=r.invite();r.active(battle);var matrix=new CoopD11DFRoomLifecycleMatrixTest();matrix.finishDelegated(r,r.a,List.of(r.b),battle);
  var body=new org.json.JSONObject().put("action","PURSUIT").put("battle",battle).put("target","npc");r.h.co.handle(new CoopMessages.Message(CoopMessages.Type.DELEGATED_BATTLE,r.h.session.sessionId(),100,100,body.toString(),r.c.id()));
  r.now.addAndGet(1001);r.h.co.tick(null);assertNull(r.h.binding);assertEquals(battle,r.a.binding.battleId());
 }}
}
