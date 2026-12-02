package coop.combat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.compat.CoopFleetInteractionDialogWrapper;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.stream.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;
/** API simulations; not native Windows multiplayer. */
class CoopD11CZEntryReconnectTest {
 final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
 SectorAPI oldSector;
 @BeforeEach void setup(){oldSector=com.fs.starfarer.api.Global.getSector();settings.setup();}@AfterEach void reset(){settings.reset();com.fs.starfarer.api.Global.setSector(oldSector);}
 @Test void stockHostilityWarningUsesAlreadyAcceptedConsent(){
  com.fs.starfarer.api.Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?api(CampaignFleetAPI.class,(n,b)->n.equals("getFleetData")?api(FleetDataAPI.class,(k,c)->k.equals("getMembersListCopy")?List.of():null):null):null));
  var nativePlugin=new FleetInteractionDialogPluginImpl();
  var wrapper=new CoopFleetInteractionDialogWrapper(nativePlugin,null);
  var panel=api(OptionPanelAPI.class,(m,a)->m.equals("optionHasConfirmDelegate")?true:null);
  wrapper.attachExisting(api(InteractionDialogAPI.class,(m,a)->m.equals("getOptionPanel")?panel:null));
  assertFalse(wrapper.canRelayContinuationOption(OptionId.ENGAGE));
  assertTrue(wrapper.canStageAcceptedEngage(OptionId.ENGAGE));
  assertFalse(wrapper.canStageAcceptedEngage(OptionId.PURSUE));
 }
 @Test void customConfirmationStillProtected()throws Exception{try(var r=new Rig()){
  var ui=new CoopD11CXSupportEntryTest.UI(r.h,r,"npc");ui.confirm=true;
  assertFalse(ui.wrapper.canStageAcceptedEngage(OptionId.ENGAGE));
 }}
 @TestFactory Stream<DynamicTest> acceptedHostRetriesDelayedMenuForEveryGuest(){return IntStream.range(0,3).mapToObj(i->DynamicTest.dynamicTest("guest="+i,()->{try(var r=new Rig()){
  var owner=i==0?r.a:i==1?r.b:r.c;
  var ui=new CoopD11CSStationInitialTest.UI(r.h,r,"station-market:jangala");
  set(ui.bridge,"initialInitiatorTarget","station-market:jangala");set(ui.bridge,"pendingEncounterInitiator",owner.id());
  set(ui.bridge,"acceptedHostEntryDialog",ui.dialog);set(ui.bridge,"acceptedHostEntryTarget","station-market:jangala");
  set(ui.bridge,"acceptedHostEntryOwner",owner.id());set(ui.bridge,"acceptedHostEntryDeadline",Long.MAX_VALUE);
  ui.options.remove("mktEngage");ui.bridge.refreshEncounterContinuation(ui.dialog);
  assertNull(get(ui.bridge,"sharedBattleTransition"));
  ui.bridge.runNativeEncounterCall(ui.dialog,false,()->ui.options.add("mktEngage"));ui.bridge.refreshEncounterContinuation(ui.dialog);
  assertNotNull(get(ui.bridge,"sharedBattleTransition"));
  assertEquals(owner.id(),get(ui.bridge,"pendingEncounterInitiator"));
  assertNull(get(ui.bridge,"acceptedHostEntryDialog"));
  var t=(CoopBattleTransition)get(ui.bridge,"sharedBattleTransition");
  for(String player:t.participantPlayerIds())t.apply(CoopBattleTransition.Action.ACCEPT,player,"simulated consent",1);
  t.apply(CoopBattleTransition.Action.START,r.h.id(),"simulated start",1);
  ui.wrapper.advance(.01f);ui.wrapper.advance(.01f);
  assertEquals(List.of("mktEngage"),ui.nativeCalls);
  assertEquals(owner.id(),get(ui.bridge,"pendingEncounterInitiator"));
 }}));}
 @Test void acceptedEntryTimeoutCancelsWithoutStartingBattle()throws Exception{try(var r=new Rig()){
  var ui=new CoopD11CSStationInitialTest.UI(r.h,r,"h");
  set(ui.bridge,"acceptedHostEntryDialog",ui.dialog);set(ui.bridge,"acceptedHostEntryTarget","station-market:jangala");
  set(ui.bridge,"acceptedHostEntryOwner",r.a.id());set(ui.bridge,"acceptedHostEntryDeadline",0L);
  ui.bridge.refreshEncounterContinuation(ui.dialog);
  assertNull(get(ui.bridge,"acceptedHostEntryDialog"));assertNull(get(ui.bridge,"sharedBattleTransition"));
  assertTrue(ui.nativeCalls.isEmpty());
  assertTrue(r.h.net.wire.stream().anyMatch(w->w.to().equals(r.a.id())&&w.m().type()==coop.net.CoopMessages.Type.BATTLE_INVITE_DECLINE));
 }}
 @Test void temporaryDisconnectRetainsStreamInsteadOfResettingTick()throws Exception{try(var r=new Rig()){
  final boolean[] linkUp={true};
  r.h.net=new Net(coop.net.CoopConnectionRole.HOST,r.h.id()){public boolean isConnected(){return linkUp[0];}};
  var bridge=CoopD11BQPursuitTest.fresh(r.h,r);
  String id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),99);
  var t=new CoopBattleTransition(r.h.session.sessionId(),"st1."+id,id,r.h.id(),Set.of(r.a.id()),1);
  t.apply(CoopBattleTransition.Action.OFFER,r.h.id(),"",1);t.apply(CoopBattleTransition.Action.ACCEPT,r.a.id(),"",1);
  t.apply(CoopBattleTransition.Action.START,r.h.id(),"",1);
  t.apply(CoopBattleTransition.Action.SCENE_READY,r.a.id(),"",1);
  t.apply(CoopBattleTransition.Action.COMMIT,r.h.id(),"",1);
  r.h.session.recordSeedLock(123,"seed","fp");
  set(bridge,"sharedBattleTransition",t);set(bridge,"localBattleActive",true);set(bridge,"localBattleSharesTransition",true);
  set(bridge,"combatAuthorityCaptureBattleId",id);set(bridge,"combatAuthorityTick",3000L);
  var sender=new CoopCombatEntityStream.Sender(r.h.session.sessionId(),id,r.h.id());
  set(bridge,"entityStreamSender",sender);
  final boolean[] paused={false};
  var engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "isInCampaign"->true;case "isPaused"->paused[0];case "setPaused"->{paused[0]=(boolean)a[0];yield null;}default->null;});
  linkUp[0]=false;
  bridge.onCombatFrame(engine,1000);
  assertFalse(paused[0],"offline guests cannot pause native host combat");assertEquals(3000L,get(bridge,"combatAuthorityTick"));
  bridge.onCombatFrame(engine,2000);assertSame(sender,get(bridge,"entityStreamSender"));
  linkUp[0]=true;assertFalse(bridge.maintainAuthorityReconnectHold(engine));assertFalse(paused[0]);
  assertEquals(3000L,get(bridge,"combatAuthorityTick"));
  assertSame(sender,get(bridge,"entityStreamSender"));
  linkUp[0]=false;paused[0]=true;assertTrue(bridge.maintainAuthorityReconnectHold(engine));
  assertTrue(paused[0],"a host-requested native pause remains its own choice");
  linkUp[0]=true;assertFalse(bridge.maintainAuthorityReconnectHold(engine));assertTrue(paused[0]);
  paused[0]=false;linkUp[0]=false;bridge.maintainAuthorityReconnectHold(engine);
  r.h.session.reset();bridge.onCombatFrame(engine,3000);
  assertEquals(0L,get(bridge,"combatAuthorityTick"));assertNull(get(bridge,"entityStreamSender"));assertFalse(paused[0]);
 }}
}
