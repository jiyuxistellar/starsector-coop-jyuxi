package coop.combat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.compat.*;
import coop.net.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;
/** 4 initiators x 3^3 choices: all 32 binary choices plus 76 shopping combinations.
 * Real handlers/wrappers/coordinators, seeded native API worlds; not Windows gameplay. */
class CoopD11CYFullRoomMatrixTest {
 final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
 @BeforeEach void setup(){settings.setup();}@AfterEach void reset(){settings.reset();}
 @TestFactory Stream<DynamicTest> everyInitiatorAndEveryOtherPlayerChoice(){
  var tests=new ArrayList<DynamicTest>();
  for(int origin=0;origin<4;origin++)for(int mask=0;mask<27;mask++){
   int[] choices=new int[4];choices[origin]=1;int n=mask;
   for(int i=0;i<4;i++)if(i!=origin){choices[i]=n%3;n/=3;}
   int who=origin;int[] state=choices;
   String name="origin="+"HABC".charAt(origin)+" HABC="+Arrays.toString(state);
   tests.add(DynamicTest.dynamicTest(name,()->run(who,state)));
  }
  return tests.stream();
 }
 void neutral(Rig r){Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?r.saved:null));}
 void shopping(Rig r,End e)throws Exception{
  var market=new CoopD11CSStationInitialTest.UI(e,r,"shop");
  var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?market.dialog:null);
  Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:m.equals("getPersistentData")?r.saved:null));
  assertTrue(coop.time.CoopMarketTradePolicy.localDeclinesBattleInvitation());
 }
 void run(int origin,int[] state)throws Exception{try(var r=new Rig()){
  r.h.session.recordSeedLock(123,"seed","fp");var players=List.of(r.h,r.a,r.b,r.c);
  var expected=new LinkedHashSet<String>();for(int i=0;i<4;i++)if(state[i]==1)expected.add(players.get(i).id());
  assertTrue(expected.contains(players.get(origin).id()));
  if(state[0]==1)standard(r,players,origin,state,expected);else delegated(r,players,origin,state,expected);
 }}
 void standard(Rig r,List<End> players,int origin,int[] state,Set<String> expected)throws Exception{
  neutral(r);var bridge=CoopD11BQPursuitTest.fresh(r.h,r);
  var battle=api(BattleAPI.class,(m,a)->m.equals("isInvolved")?true:null);
  var player=api(CampaignFleetAPI.class,(m,a)->m.equals("isHostileTo")?true:m.equals("getBattle")?battle:null);
  var target=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getId"->"npc";case "getBattle"->battle;case "isHostileTo"->true;default->null;});
  var sector=api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?player:m.equals("getPersistentData")?r.saved:null);Global.setSector(sector);
  var menu=new CoopD11BFContinuationTest.Menu(api(FleetEncounterContextPlugin.class,(m,a)->m.equals("getBattle")?battle:null));
  var options=new LinkedHashSet<Object>(List.of(OptionId.ENGAGE,OptionId.LEAVE));
  var panel=api(OptionPanelAPI.class,(m,a)->switch(m){case "hasOption"->options.contains(a[0]);case "getSavedOptionList"->new ArrayList<>(options);case "clearOptions"->{options.clear();yield null;}case "addOption"->{options.add(a[1]);yield null;}case "restoreSavedOptions"->{options.addAll((List<?>)a[0]);yield null;}default->null;});
  var plugin=new AtomicReference<InteractionDialogPlugin>();
  var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->plugin.get();case "setPlugin"->{plugin.set((InteractionDialogPlugin)a[0]);yield null;}case "getInteractionTarget"->target;case "getOptionPanel"->panel;default->null;});
  var wrapper=CoopFleetInteractionCampaignPlugin.wrap(bridge,menu);plugin.set(wrapper);wrapper.attachExisting(dialog);
  if(origin==0)wrapper.optionSelected("交战",OptionId.ENGAGE);
  else{set(bridge,"initialInitiatorTarget","npc");set(bridge,"pendingEncounterInitiator",players.get(origin).id());var m=CoopBattleBridge.class.getDeclaredMethod("continuation");m.setAccessible(true);assertTrue(((CoopEncounterContinuation)m.invoke(bridge)).startAcceptedInitial(dialog,players.get(origin).id()));}
  var t=(CoopBattleTransition)get(bridge,"sharedBattleTransition");assertNotNull(t);assertEquals(0,menu.calls);
  Map<End,CoopD11CXSupportEntryTest.UI> uis=new LinkedHashMap<>();
  for(int i=1;i<4;i++){
   var e=players.get(i);neutral(r);var ui=new CoopD11CXSupportEntryTest.UI(e,r,"npc");uis.put(e,ui);
   if(i==origin)set(ui.bridge,"requestedGuestFleetId","npc");
   if(state[i]==2)shopping(r,e);
   var offer=r.h.net.wire.stream().filter(w->w.to().equals(e.id())&&w.m().type()==CoopMessages.Type.BATTLE_TRANSITION&&CoopMessages.parseBattleTransition(w.m()).action()==CoopMessages.BattleTransitionAction.OFFER).findFirst().orElseThrow().m();
   ui.bridge.handle(offer);
   if(i!=origin&&state[i]!=2){if(state[i]==1)assertTrue(ui.bridge.acceptBattleInvitation(t.transitionId()));else assertTrue(ui.bridge.declineBattleInvitation(t.transitionId()));}
   var replies=e.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION).toList();assertEquals(1,replies.size());
   Global.setSector(sector);for(var w:replies)bridge.handle(w.m());
  }
  Global.setSector(sector);wrapper.advance(.016f);wrapper.advance(.016f);assertEquals(1,menu.calls);
  assertEquals(players.get(origin).id(),((Map<?,?>)get(bridge,"encounterInitiators")).get(battle));
  if(expected.size()==1){
   assertEquals(CoopBattleTransition.Phase.ABORTED,t.phase());
   assertFalse(t.acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT), "solo entry cannot seal a shared round");
   assertEquals(Set.of(r.h.id()),bridge.rewardPlayers(dialog), "only the host retains native solo recovery eligibility");
  }
  else{
   assertEquals(CoopBattleTransition.Phase.STARTING,t.phase());var guests=new LinkedHashSet<>(expected);guests.remove(r.h.id());assertEquals(guests,t.participantPlayerIds());
   for(int i=1;i<4;i++){
    var e=players.get(i);var ui=uis.get(e);
    if(state[i]!=1){assertFalse(ui.bridge.dispatchAcceptedGuestEntry(ui.dialog));assertEquals(0,ui.menu.calls);continue;}
    var start=r.h.net.wire.stream().filter(w->w.to().equals(e.id())&&w.m().type()==CoopMessages.Type.BATTLE_TRANSITION&&CoopMessages.parseBattleTransition(w.m()).action()==CoopMessages.BattleTransitionAction.START).findFirst().orElseThrow().m();
    neutral(r);ui.bridge.handle(start);
    if(i!=origin){assertTrue(ui.bridge.dispatchAcceptedGuestEntry(ui.dialog));ui.wrapper.advance(.016f);assertEquals(1,ui.menu.calls);assertFalse(ui.bridge.dispatchAcceptedGuestEntry(ui.dialog));}
    assertTrue(e.net.wire.stream().noneMatch(w->w.m().type()==CoopMessages.Type.BATTLE_INVITE_REQUEST));
   }
   // Native scene readiness/COMMIT are seeded, not claimed as real scene loading.
   for(var id:guests)t.apply(CoopBattleTransition.Action.SCENE_READY,id,"simulated native scene",1);
   t.apply(CoopBattleTransition.Action.COMMIT,r.h.id(),"simulated commit",1);
   Global.setSector(sector);var remember=CoopBattleBridge.class.getDeclaredMethod("rememberSharedCampaignBattle");remember.setAccessible(true);remember.invoke(bridge);
   assertEquals(expected,bridge.rewardPlayers(dialog));
  }
 }
 void delegated(Rig r,List<End> players,int origin,int[] state,Set<String> expected)throws Exception{
  assertNotEquals(0,origin);neutral(r);
  if(state[0]==2){
   var host=CoopD11BQPursuitTest.fresh(r.h,r);set(host,"delegated",r.h.co);shopping(r,r.h);
   host.handle(CoopMessages.battleInvite(r.h.session.sessionId(),1,1,false,"npc",1).withSenderId(players.get(origin).id()));
  }else assertTrue(r.h.co.offer("npc",players.get(origin).id(),1,"enemy","Corvus"));
  neutral(r);r.deliver(r.h,players.get(origin));
  for(int i=1;i<4;i++)if(i!=origin){var e=players.get(i);neutral(r);if(state[i]==2)shopping(r,e);r.deliver(r.h,e);if(state[i]!=2)e.co.decide(r.invited(e),state[i]==1);r.deliver(e,r.h);}
  neutral(r);for(int i=1;i<4;i++)r.deliver(r.h,players.get(i));
  assertNull(r.h.binding);
  if(expected.size()==1){assertEquals(1,r.h.solo);assertNull(r.h.rewardPlayers);for(var e:players)assertNull(e.binding);return;}
  assertEquals(expected,r.h.rewardPlayers);String battle=players.get(origin).binding.battleId();
  for(int i=1;i<4;i++){var e=players.get(i);if(state[i]==1){assertNotNull(e.binding);assertEquals(expected,e.binding.players());assertEquals(players.get(origin).id(),e.binding.authority());}else assertNull(e.binding);}
  for(int i=1;i<4;i++)if(i!=origin&&state[i]==1)r.action(battle,players.get(i),CoopMessages.BattleTransitionAction.ACCEPT);
  r.action(battle,players.get(origin),CoopMessages.BattleTransitionAction.START);
  for(int i=1;i<4;i++)if(i!=origin&&state[i]==1)r.action(battle,players.get(i),CoopMessages.BattleTransitionAction.SCENE_READY);
  r.action(battle,players.get(origin),CoopMessages.BattleTransitionAction.COMMIT);
  for(int i=1;i<4;i++)if(i!=origin&&state[i]==1){
   var e=players.get(i);neutral(r);var ui=new CoopD11CXSupportEntryTest.UI(e,r,"npc");set(ui.bridge,"delegated",e.co);
   var b=e.binding;var t=new CoopBattleTransition(r.h.session.sessionId(),"st1."+battle,battle,b.authority(),b.replicas(),1);
   t.apply(CoopBattleTransition.Action.OFFER,b.authority(),"",1);for(var id:b.replicas())t.apply(CoopBattleTransition.Action.ACCEPT,id,"",1);t.apply(CoopBattleTransition.Action.START,b.authority(),"",1);
   set(ui.bridge,"sharedBattleTransition",t);set(ui.bridge,"consentGrantedTransitionId",t.transitionId());((List<String>)get(ui.bridge,"sharedTransitionNpcFleetIds")).add("npc");
   assertTrue(ui.bridge.dispatchAcceptedGuestEntry(ui.dialog));ui.wrapper.advance(.016f);assertEquals(1,ui.menu.calls);assertFalse(ui.bridge.dispatchAcceptedGuestEntry(ui.dialog));
   assertTrue(e.net.wire.stream().noneMatch(w->w.m().type()==CoopMessages.Type.BATTLE_INVITE_REQUEST));
  }
 }
}
