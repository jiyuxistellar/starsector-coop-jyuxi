package coop.combat;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.combat.CoopD11BFContinuationTest.choice;
import coop.net.CoopMessages;
import coop.career.CoopEncounterRounds;

/** D3-21: H returns with B while A is away. Drive the real continuation and child offers. */
class CoopReturnedOwnerPursuitTest {
 final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
 @BeforeEach void setup(){settings.setup();}
 @AfterEach void reset(){settings.reset();}
 @ParameterizedTest @ValueSource(ints={2,3,4})
 @SuppressWarnings("unchecked")
 void returnedOwnerCanChooseOnFreshLeaseOnly(int count) throws Exception {
   try(var room=new Rig();var host=new CoopFreshPursuitInvitation297Test.Host(room,count)){
     var stage=host.stage("npc");
     var owner=room.a.id();var other=room.b.id();var hid=room.h.id();
     var players=new LinkedHashSet<String>();host.all.forEach(e->players.add(e.id()));
     var guests=new LinkedHashSet<>(players);guests.remove(hid);
     var others=new LinkedHashSet<>(guests);others.remove(owner);
     host.sealPrior(stage,owner,players,Set.of(owner));host.use();
     var model=host.model();
     String parent=model.battleId();
     assertEquals(others,model.participantPlayerIds());
     assertEquals(guests,model.committedParticipantPlayerIds());
     CoopEncounterRounds.seal(host.sector.getPersistentData(),parent,"",owner,hid,players,List.of("npc"));
     var fn=CoopBattleBridge.class.getDeclaredMethod("continuation");fn.setAccessible(true);
     var c=(CoopEncounterContinuation)fn.invoke(host.bridge);
     assertTrue(c.offerCopy(stage.dialog,owner));
     var roster=CoopBattleBridge.class.getDeclaredMethod("previousPursuitGuests",
          com.fs.starfarer.api.campaign.InteractionDialogAPI.class);
     roster.setAccessible(true);
     assertEquals(others,roster.invoke(host.bridge,stage.dialog));
     String prior=next(room);room.h.net.wire.clear();
     room.h.net.connected.remove(owner);
     assertTrue(room.h.session.peerRegistry().markReconnecting(owner));c.tick(null);
     room.now.addAndGet(4799);
     CoopMultiplayerLifecycle285Test.renew(room,room.a);host.use();c.tick(null);
     String fresh=next(room);assertNotEquals(prior,fresh);
     assertEquals(others,roster.invoke(host.bridge,stage.dialog),"reconnect alone never grants pursuit");
     c.handle(choice(room,owner,prior,"PURSUE"));
     if(count>2)c.handle(choice(room,other,fresh,"PURSUE"));
     assertFalse(CoopPursuitOrders.chosen(host.sector.getPersistentData(),parent));
     c.handle(choice(room,owner,fresh,"PURSUE"));
     var order=CoopPursuitOrders.read(host.sector.getPersistentData(),"npc",parent);
     assertEquals(owner,order.get("owner"),"returned initiator missing from hosted selection");
     assertEquals(guests,host.model().participantPlayerIds());
     assertNotEquals(parent,host.model().battleId());
     assertEquals(host.model().battleId(),order.get("next"));
     assertEquals(0,stage.menu.pursuits());
     c.handle(choice(room,owner,fresh,"PURSUE"));
     assertEquals(order,CoopPursuitOrders.read(host.sector.getPersistentData(),"npc",parent));
     assertEquals(others,model.participantPlayerIds(),"the closed return must not be reopened");
     assertEquals(players,new LinkedHashSet<>((List<?>)order.get("eligible")));
     assertEquals(guests.size(),host.offers().size());
     for(int n=count-1;n>0;n--){
       var e=host.all.get(n);
       var freshBridge=CoopD11BQPursuitTest.fresh(e,room);
       try {
         set(freshBridge,"sharedBattleTransition",CoopD11BQPursuitTest.round(room.h.session.sessionId(),parent,hid,e.id(),true));
         ((List<String>)get(freshBridge,"sharedTransitionNpcFleetIds")).add("npc");
         var child=host.offered(e);
         int before=e.net.wire.size();
         freshBridge.handle(child);
         var pending=get(freshBridge,"pendingEngage");assertNotNull(pending,e.id());
         freshBridge.handle(child);
         assertSame(pending,get(freshBridge,"pendingEngage"));
         assertEquals(before+1,e.net.wire.size());
         assertEquals(CoopMessages.BattleTransitionAction.ACCEPT,CoopMessages.parseBattleTransition(e.net.wire.get(before).m()).action());
         host.use();host.forward(e);
       }finally{freshBridge.close();host.use();}
     }
     assertEquals(guests,host.model().acceptedParticipantPlayerIds());
     assertEquals(CoopBattleTransition.Phase.STARTING,host.model().phase());
     assertEquals(parent,CoopPursuitOrders.read(host.sector.getPersistentData(),"npc",parent).get("parent"));
   }
 }
 @ParameterizedTest @ValueSource(booleans={false,true})
 void expiryOrDecisionRetirementKeepsOriginalSettlementAndBlocksChild(boolean retired) throws Exception {
   try(var room=new Rig();var host=new CoopFreshPursuitInvitation297Test.Host(room,3)){
     var stage=host.stage("npc");var owner=room.a.id();var hid=room.h.id();
     var players=Set.of(hid,owner,room.b.id());
     host.sealPrior(stage,owner,players,Set.of(owner));host.use();
     var model=host.model();var parent=model.battleId();
     CoopEncounterRounds.seal(host.sector.getPersistentData(),parent,"",owner,hid,players,List.of("npc"));
     var fn=CoopBattleBridge.class.getDeclaredMethod("continuation");fn.setAccessible(true);
     var c=(CoopEncounterContinuation)fn.invoke(host.bridge);
     c.hostClock(room.now::get,60000);
     assertTrue(c.offerCopy(stage.dialog,owner));String prior=next(room);room.h.net.wire.clear();
     room.h.net.connected.remove(owner);assertTrue(room.h.session.peerRegistry().markReconnecting(owner));c.tick(null);
     room.now.addAndGet(retired?1:60000);
     if(retired)c.retireDecision(parent,owner);
     CoopMultiplayerLifecycle285Test.renew(room,room.a);host.use();c.tick(null);
     c.handle(choice(room,owner,prior,"PURSUE"));
     assertTrue(host.offers().isEmpty());assertEquals(0,stage.menu.pursuits());
     var outcome=CoopPursuitOrders.read(host.sector.getPersistentData(),"npc",parent);
     assertEquals("REVIEW",outcome.get("phase"));
     assertEquals("UNRESOLVED",outcome.get("choice"));
     assertEquals("NO_VERIFIED_EXIT",outcome.get("reason"));
     assertFalse(outcome.containsKey("next"));
     assertEquals(List.of(),outcome.get("occupied"));
     assertEquals(players,model.committedRound().rewardPlayers());
     assertSame(model,host.model());
   }
 }

 @Test void aReturnedSlotOutsideTheConfirmedRecoveryRosterCannotBeAdded() throws Exception {
   try(var room=new Rig();var host=new CoopFreshPursuitInvitation297Test.Host(room,3)){
     var stage=host.stage("npc");var owner=room.a.id();var hid=room.h.id();
     var players=Set.of(hid,owner,room.b.id());
     host.sealPrior(stage,owner,players,Set.of(owner));host.use();
     var model=host.model();var parent=model.battleId();
     CoopEncounterRounds.seal(host.sector.getPersistentData(),parent,"",owner,hid,players,List.of("npc"));
     var rewards=host.bridge.sharedRewards(stage.dialog);
     rewards.bindRecoveryEncounter(stage.battle,parent,Set.of(hid,room.b.id()),"",false);
     assertFalse(rewards.boundRecoveryPlayers(stage.battle).contains(owner));
     var fn=CoopBattleBridge.class.getDeclaredMethod("continuation");fn.setAccessible(true);
     var c=(CoopEncounterContinuation)fn.invoke(host.bridge);
     assertTrue(c.offerCopy(stage.dialog,owner));String prior=next(room);room.h.net.wire.clear();
     room.h.net.connected.remove(owner);assertTrue(room.h.session.peerRegistry().markReconnecting(owner));c.tick(null);
     room.now.addAndGet(4799);
     CoopMultiplayerLifecycle285Test.renew(room,room.a);host.use();c.tick(null);
     String renewed=next(room);assertNotEquals(prior,renewed);
     c.handle(choice(room,owner,renewed,"PURSUE"));c.handle(choice(room,owner,renewed,"PURSUE"));
     assertTrue(host.offers().isEmpty());assertEquals(0,stage.menu.pursuits());
     assertFalse(CoopPursuitOrders.chosen(host.sector.getPersistentData(),parent));
     assertSame(model,host.model());
     assertFalse(rewards.boundRecoveryPlayers(stage.battle).contains(owner));
   }
 }

 static String next(Rig r){
  return r.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION)
   .map(w->CoopMessages.payload(w.m())).filter(p->"OFFER".equals(p.requiredString("action")))
   .map(p->p.requiredString("token")).reduce((a,b)->b).orElseThrow();
 }
}
