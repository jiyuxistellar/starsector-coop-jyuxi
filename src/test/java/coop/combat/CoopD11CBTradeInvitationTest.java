package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import coop.net.*;
import coop.time.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.stream.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Four logical peers, in-memory packets and API UI mocks, no live game clients. */
class CoopD11CBTradeInvitationTest {
 static SectorAPI sector(Rig r,boolean trading){
  Global.setSettings(coop.testing.ApiProxies.whiteSettings());
  var market=api(MarketAPI.class,(m,a)->m.equals("getId")?"market":null);
  var entity=api(SectorEntityToken.class,(m,a)->m.equals("getMarket")?market:null);
  var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->new RuleBasedInteractionDialogPluginImpl();case "getInteractionTarget"->entity;default->null;});
  var ui=api(CampaignUIAPI.class,(m,a)->m.equals("isShowingDialog")?trading:m.equals("getCurrentInteractionDialog")&&trading?dialog:null);
  return api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:m.equals("getPersistentData")?r.saved:null);
 }
 static CoopBattleBridge bridge(End e,Rig r){return new CoopBattleBridge(e.net,e.session,r.now::get,new CoopSharedPauseCoordinator());}
 @TestFactory Stream<DynamicTest> hostInvitesEveryCombinationOfThreeTradingGuests(){
  return IntStream.range(0,8).mapToObj(mask->DynamicTest.dynamicTest("host initiates / shopping guests="+mask,()->{
   try(var r=new Rig()){
    String id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),3);
    int n=0;
    for(End e:List.of(r.a,r.b,r.c)){
     boolean trading=(mask&(1<<n++))!=0;Global.setSector(sector(r,trading));var b=bridge(e,r);
     b.handle(CoopD11BQPursuitTest.offer(r,id,"ordinary invite","npc"));
     var model=(CoopBattleTransition)get(b,"sharedBattleTransition");assertNotNull(model);
     assertEquals(trading?CoopBattleTransition.Phase.ABORTED:CoopBattleTransition.Phase.OFFERED,model.phase());
     assertEquals(trading?"":"st1."+id,get(b,"consentTransitionId"));
     assertEquals(trading?1:0,e.net.wire.size());
     if(trading)assertEquals(CoopMessages.BattleTransitionAction.ABORT,CoopMessages.parseBattleTransition(e.net.wire.get(0).m()).action());
    }
   }
  }));
 }
 @TestFactory Stream<DynamicTest> allThreeGuestInitiatorsHostTradingAndBothSupportersShoppingOrAvailable(){
  var rows=new ArrayList<DynamicTest>();
  for(int origin=0;origin<3;origin++)for(int mask=0;mask<4;mask++){
   int o=origin,m=mask;rows.add(DynamicTest.dynamicTest("initiator="+origin+" host shops / supporterMask="+mask,()->{
    try(var r=new Rig()){
     r.h.session.recordSeedLock(123,"seed","fp");var peers=List.of(r.a,r.b,r.c);var initiator=peers.get(o);
     var supports=new ArrayList<>(peers);supports.remove(initiator);Global.setSector(sector(r,true));
     var h=bridge(r.h,r);set(h,"delegated",r.h.co);
     h.handle(CoopMessages.battleInvite(r.h.session.sessionId(),12,1,false,"npc",12).withSenderId(initiator.id()));
     assertEquals("",get(h,"requestedHostFleetId"));assertFalse((Boolean)get(h,"hostInvitePromptVisible"));
     Global.setSector(sector(r,false));r.deliver(r.h,initiator);
     Set<String> expected=new HashSet<>();expected.add(initiator.id());
     for(int j=0;j<2;j++){
      End peer=supports.get(j);boolean busy=(m&(1<<j))!=0;Global.setSector(sector(r,busy));r.deliver(r.h,peer);
      var invite=(Map<?,?>)get(peer.co,"invitation");
      if(busy){assertNull(invite);assertEquals(1,peer.net.wire.size());}
      else{assertNotNull(invite);peer.co.decide((String)invite.get("battle"),true);expected.add(peer.id());}
     }
     Global.setSector(sector(r,true));for(End peer:supports)r.deliver(peer,r.h);
     assertNull(r.h.binding);
     if(expected.size()==1){assertEquals(1,r.h.solo);assertNull(r.h.rewardPlayers);}
     else{assertEquals(expected,r.h.rewardPlayers);Global.setSector(sector(r,false));r.deliver(r.h,initiator);assertEquals(expected,initiator.binding.players());assertEquals(initiator.id(),initiator.binding.authority());}
    }
   }));
  }
  return rows.stream();
 }
 @Test void invitationQueuedBeforeShoppingIsDeclinedInsteadOfSurfacingAfterExit()throws Exception {
  try(var r=new Rig()){
   Global.setSector(sector(r,false));var a=bridge(r.a,r);
   String id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),4);
   a.handle(CoopD11BQPursuitTest.offer(r,id,"ordinary invite","npc"));
   Global.setSector(sector(r,true));var method=CoopBattleBridge.class.getDeclaredMethod("driveJoinConsent",SectorAPI.class);method.setAccessible(true);method.invoke(a,Global.getSector());
   assertEquals("",get(a,"consentTransitionId"));assertEquals(CoopBattleTransition.Phase.ABORTED,((CoopBattleTransition)get(a,"sharedBattleTransition")).phase());
   Global.setSector(sector(r,false));method.invoke(a,Global.getSector());assertFalse((Boolean)get(a,"consentDialogVisible"));
  }
 }
 @Test void delegatedInvitationQueuedBeforeShoppingIsDeclined()throws Exception {
  try(var r=new Rig()){
   assertTrue(r.h.co.offer("npc",r.a.id(),1,"enemy","Corvus"));Global.setSector(sector(r,false));r.deliver(r.h,r.b);
   assertNotNull(get(r.b.co,"invitation"));Global.setSector(sector(r,true));r.b.co.tick(Global.getSector());
   assertNull(get(r.b.co,"invitation"));assertEquals("0",CoopMessages.payload(r.b.net.wire.get(0).m()).requiredString("accept"));
  }
 }
 @Test void queuedHostInvitationIsReleasedWhenHostStartsTrading()throws Exception {
  try(var r=new Rig()){
   r.h.session.recordSeedLock(123,"seed","fp");Global.setSector(sector(r,false));var h=bridge(r.h,r);set(h,"delegated",r.h.co);
   h.handle(CoopMessages.battleInvite(r.h.session.sessionId(),9,1,false,"npc",9).withSenderId(r.a.id()));
   assertEquals("npc",get(h,"requestedHostFleetId"));Global.setSector(sector(r,true));
   var method=CoopBattleBridge.class.getDeclaredMethod("driveHostJoinConsent",SectorAPI.class);method.setAccessible(true);method.invoke(h,Global.getSector());
   assertEquals("",get(h,"requestedHostFleetId"));assertFalse((Boolean)get(h,"hostInvitePromptVisible"));
  }
 }
}
