package coop.combat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import coop.compat.*;
import coop.net.*;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.stream.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;
/** API/real handler regressions, no renderer or native multiplayer claim. */
class CoopD11DGReturnConsentTest {
 final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
 @BeforeEach void setup(){settings.setup();}@AfterEach void reset(){settings.reset();}
 static class Net extends CoopD11CLReturnReplayTest.Net {boolean connectedNow=true;Net(String id){super(id);}public boolean isConnected(){return connectedNow;}}
 @Test void lastPeerDisconnectStillSealsCompletedReturnForAuthenticatedReplay()throws Exception{try(var r=new Rig()){
  r.h.session.recordSeedLock(123,"seed","fp");var n=new Net(r.h.id());n.connected.addAll(List.of(r.a.id(),r.b.id(),r.c.id()));
  var b=new CoopBattleBridge(n,r.h.session,r.now::get,new CoopSharedPauseCoordinator());var t=CoopD11CLReturnReplayTest.active(r);set(b,"sharedBattleTransition",t);
  var send=CoopBattleBridge.class.getDeclaredMethod("sendTransitionAction",CoopMessages.BattleTransitionAction.class,String.class);send.setAccessible(true);
  send.invoke(b,CoopMessages.BattleTransitionAction.RETURN_BEGIN,"WIN");t.apply(CoopBattleTransition.Action.RETURN_BEGIN,r.h.id(),"WIN",1);
  for(var e:List.of(r.a,r.b,r.c))t.apply(CoopBattleTransition.Action.RETURN_READY,e.id(),"",1);
  t.apply(CoopBattleTransition.Action.RETURN_COMMIT,r.h.id(),"",1);n.connectedNow=false;n.wire.clear();send.invoke(b,CoopMessages.BattleTransitionAction.RETURN_COMMIT,"last peer gone");assertTrue(n.wire.isEmpty());
  n.connectedNow=true;String next=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),99);set(b,"sharedBattleTransition",CoopD11BQPursuitTest.round(r.h.session.sessionId(),next,r.h.id(),r.a.id(),true));
  b.handle(CoopMessages.battleTransition(r.h.session.sessionId(),111,100,"transition","battle",CoopMessages.BattleTransitionAction.RETURN_READY,"","","","").withSenderId(r.b.id()));
  assertEquals(1,n.wire.size());assertEquals(r.b.id(),n.wire.get(0).to());assertEquals(CoopMessages.BattleTransitionAction.RETURN_COMMIT,CoopMessages.parseBattleTransition(n.wire.get(0).m()).action());
  n.wire.clear();b.handle(CoopMessages.battleTransition(r.h.session.sessionId(),112,100,"transition","battle",CoopMessages.BattleTransitionAction.RETURN_READY,"","","","").withSenderId("outsider"));assertTrue(n.wire.isEmpty());
 }}
 @Test void authenticatedReturnBeginAnswersAgainAfterThirtyRetriesAreExhausted()throws Exception{try(var r=new Rig()){
  Global.setSettings(api(com.fs.starfarer.api.SettingsAPI.class,(m,a)->m.equals("getCurrentState")?com.fs.starfarer.api.GameState.CAMPAIGN:null));
  var b=CoopD11BQPursuitTest.fresh(r.a,r);String id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),17);
  var t=CoopD11BQPursuitTest.round(r.h.session.sessionId(),id,r.h.id(),r.a.id(),false);t.apply(CoopBattleTransition.Action.RETURN_READY,r.a.id(),"",1);set(b,"sharedBattleTransition",t);
  var retry=(CoopCombatReturnRetry)get(b,"returnRetry");retry.sent(t.transitionId(),CoopMessages.BattleTransitionAction.RETURN_READY,1);
  for(int i=1;i<=30;i++)assertTrue(retry.due(t.transitionId(),CoopMessages.BattleTransitionAction.RETURN_READY,i*1001L));assertFalse(retry.due(t.transitionId(),CoopMessages.BattleTransitionAction.RETURN_READY,40000));
  b.handle(CoopMessages.battleTransition(r.h.session.sessionId(),111,40000,t.transitionId(),id,CoopMessages.BattleTransitionAction.RETURN_BEGIN,"WIN","enemy","Corvus","npc").withSenderId(r.h.id()));
  assertEquals(1,r.a.net.wire.size());assertEquals(CoopMessages.BattleTransitionAction.RETURN_READY,CoopMessages.parseBattleTransition(r.a.net.wire.get(0).m()).action());
 }}
 @TestFactory Stream<DynamicTest> neutralAttackCannotBypassOutstandingReturnForAnyGuest(){return IntStream.range(0,3).mapToObj(i->DynamicTest.dynamicTest("guest="+i,()->{try(var r=new Rig()){
  var e=List.of(r.a,r.b,r.c).get(i);var b=CoopD11BQPursuitTest.fresh(e,r);String previous=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);
  var t=CoopD11BQPursuitTest.round(r.h.session.sessionId(),previous,r.h.id(),e.id(),false);t.apply(CoopBattleTransition.Action.RETURN_READY,e.id(),"",1);set(b,"sharedBattleTransition",t);((List<String>)get(b,"sharedTransitionNpcFleetIds")).add("old-enemy");
  var mem=api(com.fs.starfarer.api.campaign.rules.MemoryAPI.class,(m,a)->m.equals("contains")?"$coopNpcFleetId".equals(a[0]):m.equals("get")?"neutral":null);
  var target=api(CampaignFleetAPI.class,(m,a)->m.equals("getMemoryWithoutUpdate")?mem:m.equals("getId")?"local-neutral":null);var dialog=api(InteractionDialogAPI.class,(m,a)->m.equals("getInteractionTarget")?target:null);
  assertTrue(b.shouldInterceptFleetInteraction(target));assertTrue(b.shouldBlockStaleGuestEngage(dialog,com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE));
  t.apply(CoopBattleTransition.Action.RETURN_COMMIT,r.h.id(),"",1);
  assertFalse(b.shouldBlockStaleGuestEngage(dialog,com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE));
  assertTrue(b.onGuestFleetEngageSelected(dialog,"attack",com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE,"native"));
  assertEquals(1,e.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.BATTLE_INVITE_REQUEST).count());
 }}));}
 @TestFactory Stream<DynamicTest> marketWithoutLiveStationStillWrapsExplicitLeaveAndRespectsConfirmation(){return IntStream.range(0,8).mapToObj(i->DynamicTest.dynamicTest("role="+(i/2)+" confirm="+(i%2),()->{try(var r=new Rig()){
  boolean confirm=i%2==1;var e=List.of(r.h,r.a,r.b,r.c).get(i/2);r.h.session.recordSeedLock(123,"seed","fp");var b=CoopD11BQPursuitTest.fresh(e,r);
  var actions=new ArrayList<Object>();var raw=new RuleBasedInteractionDialogPluginImpl(){public void optionSelected(String text,Object data){actions.add(data);}};
  var current=new AtomicReference<InteractionDialogPlugin>(raw);var dismissed=new AtomicBoolean();
  var market=api(MarketAPI.class,(m,a)->m.equals("getId")?"no-station-market":null);var entity=api(SectorEntityToken.class,(m,a)->m.equals("getMarket")?market:null);
  var panel=api(OptionPanelAPI.class,(m,a)->switch(m){case "hasOption"->"marketLeave".equals(a[0]);case "optionHasConfirmDelegate"->confirm;default->null;});
  var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->current.get();case "setPlugin"->{current.set((InteractionDialogPlugin)a[0]);yield null;}case "getInteractionTarget"->entity;case "getOptionPanel"->panel;case "dismiss"->{dismissed.set(true);yield null;}default->null;});
  var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?dialog:null);Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:m.equals("getPersistentData")?r.saved:null));
  b.ensureGuestEncounterWrapped(Global.getSector());assertInstanceOf(CoopStationMarketDialog.class,current.get());current.get().optionSelected("离开","marketLeave");
  assertEquals(List.of("marketLeave"),actions);assertEquals(!confirm,dismissed.get());
 }}));}
}
