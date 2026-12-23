package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.compat.*;
import coop.net.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.stream.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;
/** Market wrappers and network/state-machine simulation, not Windows game acceptance. */
class CoopD11CSStationInitialTest {
 SettingsAPI old;FactoryAPI factory;
 @BeforeEach void setup(){old=Global.getSettings();factory=Global.getFactory();Global.setSettings(coop.testing.ApiProxies.whiteSettings());Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createCargo")?api(CargoAPI.class,(n,b)->null):null));}
 @AfterEach void reset(){Global.setSettings(old);Global.setFactory(factory);}
 static class UI {
  boolean confirmAttack;final Set<Object> options=new LinkedHashSet<>(List.of("mktEngage","mktGoBack"));final Map<Object,Boolean> enabled=new HashMap<>();final List<Object> nativeCalls=new ArrayList<>();final AtomicReference<InteractionDialogPlugin> plugin=new AtomicReference<>();
  final OptionPanelAPI panel=api(OptionPanelAPI.class,(m,a)->switch(m){case "hasOption"->options.contains(a[0]);case "optionHasConfirmDelegate"->confirmAttack&&"mktEngage".equals(a[0]);case "getSavedOptionList"->new ArrayList<>(options);case "clearOptions"->{options.clear();yield null;}case "addOption"->{options.add(a[1]);yield null;}case "setEnabled"->{enabled.put(a[0],(boolean)a[1]);yield null;}case "restoreSavedOptions"->{options.addAll((List<?>)a[0]);yield null;}case "removeOption"->{options.remove(a[0]);yield null;}default->null;});
  final CoopD11CEStationConsentTest.Station station;final InteractionDialogAPI dialog;final CoopBattleBridge bridge;final CoopStationMarketDialog wrapper;
  final Rig room;int dismissals;
  void show(){
   var gui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?dialog:null);
   Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?gui:m.equals("getPersistentData")?room.saved:null));
  }
  UI(End e,Rig r,String localId)throws Exception{room=r;
   if(e==r.h)e.session.recordSeedLock(123,"seed","fp");
   station=new CoopD11CEStationConsentTest.Station(localId);
   var originalBody=station.body.get();var fleetData=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of(api(com.fs.starfarer.api.fleet.FleetMemberAPI.class,(n,b)->null)):m.equals("getNumMembers")?1:null);
   station.body.set((CampaignFleetAPI)java.lang.reflect.Proxy.newProxyInstance(CampaignFleetAPI.class.getClassLoader(),new Class[]{CampaignFleetAPI.class},(o,m,args)->m.getName().equals("getFleetData")?fleetData:m.invoke(originalBody,args)));
   bridge=CoopD11BQPursuitTest.fresh(e,r);
   dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "dismiss"->{dismissals++;plugin.set(null);yield null;}case "getInteractionTarget"->station.token;case "getPlugin"->plugin.get();case "setPlugin"->{plugin.set((InteractionDialogPlugin)a[0]);yield null;}case "getOptionPanel"->panel;default->null;});
   var nativeMarket=new RuleBasedInteractionDialogPluginImpl(){public void optionSelected(String text,Object data){nativeCalls.add(data);}public void advance(float amount){}};
   wrapper=new CoopStationMarketDialog(nativeMarket,bridge,dialog);plugin.set(wrapper);show();
  }
  void arm(End initiator)throws Exception{show();set(bridge,"initialInitiatorTarget","station-market:jangala");set(bridge,"pendingEncounterInitiator",initiator.id());
   set(bridge,"acceptedHostEntryDialog",dialog);set(bridge,"acceptedHostEntryOwner",initiator.id());
   set(bridge,"acceptedHostEntryTarget","station-market:jangala");set(bridge,"acceptedHostEntryDeadline",Long.MAX_VALUE);}
 }
 static CoopMessages.Message decisionOffer(UI host,Rig r,End e)throws Exception{
  host.bridge.refreshEncounterContinuation(host.dialog);
  var round=(CoopBattleTransition)get(host.bridge,"sharedBattleTransition");
  assertNotNull(round);assertEquals(CoopBattleTransition.Phase.OFFERED,round.phase());
  for(var id:round.participantPlayerIds())host.bridge.handle(CoopMessages.battleTransition(r.h.session.sessionId(),100,1,
    round.transitionId(),round.battleId(),CoopMessages.BattleTransitionAction.ACCEPT,"consent","station","Corvus","station-market:jangala").withSenderId(id));
  assertEquals(CoopBattleTransition.Phase.ACCEPTED,round.phase());assertTrue(host.nativeCalls.isEmpty());
  return r.h.net.wire.stream().filter(w->w.to().equals(e.id())&&w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION&&CoopMessages.payload(w.m()).requiredString("action").equals("OFFER")).map(Wire::m).findFirst().orElseThrow();}
 @TestFactory Stream<DynamicTest> everyGuestCanContinueTheStationAttack(){return IntStream.range(0,3).mapToObj(index->DynamicTest.dynamicTest("guest-"+index,()->{try(var r=new Rig()){
  r.h.session.recordSeedLock(123,"seed","fp");var e=List.of(r.a,r.b,r.c).get(index);var host=new UI(r.h,r,"host-station");var guest=new UI(e,r,"guest-station");
  guest.wrapper.optionSelected("攻击空间站","mktEngage");assertTrue(guest.nativeCalls.isEmpty());host.arm(e);host.wrapper.advance(.01f);
  var offer=decisionOffer(host,r,e);String token=CoopMessages.payload(offer).requiredString("token");assertTrue(host.options.contains("coop.awaitInitiator"));
  host.wrapper.optionSelected("攻击空间站","mktEngage");assertTrue(host.nativeCalls.isEmpty());
  guest.show();guest.bridge.handle(offer);guest.wrapper.advance(.01f);assertTrue(guest.options.contains("coop.initialEngage:"+token),"options="+guest.options+" request="+get(guest.bridge,"requestedGuestFleetId")+" wire="+e.net.wire+" target="+CoopStationFleetIdentity.encounterTarget(guest.dialog));
  guest.wrapper.optionSelected("继续交战","coop.initialEngage:"+token);var select=e.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION).map(Wire::m).findFirst().orElseThrow();host.show();host.bridge.handle(select);
  var transition=(CoopBattleTransition)get(host.bridge,"sharedBattleTransition");
  assertEquals(CoopBattleTransition.Phase.STARTING,transition.phase());
  host.wrapper.advance(.01f);host.wrapper.advance(.01f);assertEquals(List.of("mktEngage"),host.nativeCalls);assertSame(host.wrapper,host.plugin.get());
  host.show();host.bridge.handle(select);assertEquals(1,host.nativeCalls.size());assertEquals(e.id(),get(host.bridge,"sharedEncounterInitiator"));
 }}));}
 @Test void stationCancellationUsesMarketBackOnBothEndsAndClearsOwnership()throws Exception{try(var r=new Rig()){
  var host=new UI(r.h,r,"h");var guest=new UI(r.a,r,"a");guest.wrapper.optionSelected("攻击","mktEngage");host.arm(r.a);host.wrapper.advance(.01f);var offer=decisionOffer(host,r,r.a);String token=CoopMessages.payload(offer).requiredString("token");guest.show();guest.bridge.handle(offer);guest.wrapper.advance(.01f);guest.wrapper.optionSelected("暂不交战","coop.initialLeave:"+token);
  var select=r.a.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION).map(Wire::m).findFirst().orElseThrow();host.show();host.bridge.handle(select);
  assertEquals(1,host.dismissals,"H dismisses the staged encounter on ABORT");
  assertTrue(host.nativeCalls.isEmpty(),"never invoke a dismissed market");
  assertEquals(CoopBattleTransition.Phase.ABORTED,((CoopBattleTransition)get(host.bridge,"sharedBattleTransition")).phase());
  host.bridge.handle(select);assertEquals(1,host.dismissals);
  assertTrue(guest.nativeCalls.contains("mktGoBack"),"host="+host.nativeCalls+" guest="+guest.nativeCalls);assertFalse(host.nativeCalls.contains(OptionId.LEAVE));assertEquals("",get(host.bridge,"initialInitiatorTarget"));assertEquals("",get(host.bridge,"pendingEncounterInitiator"));assertEquals("",get(guest.bridge,"requestedGuestFleetId"));
 }}
 @Test void stationRequiresExistingAttackOption()throws Exception{try(var r=new Rig()){
  var host=new UI(r.h,r,"h");host.options.remove("mktEngage");host.arm(r.a);host.wrapper.advance(.01f);assertTrue(r.h.net.wire.isEmpty());
 }}
 @Test void staleMarketPluginCannotExecuteAChoiceInAnotherDialog()throws Exception{try(var r=new Rig()){
  var host=new UI(r.h,r,"h");host.arm(r.a);host.wrapper.advance(.01f);var offer=decisionOffer(host,r,r.a);var replacement=new RuleBasedInteractionDialogPluginImpl();host.plugin.set(replacement);
  host.bridge.handle(CoopD11BFContinuationTest.choice(r,r.a.id(),CoopMessages.payload(offer).requiredString("token"),"ENGAGE"));assertTrue(host.nativeCalls.isEmpty());assertSame(replacement,host.plugin.get());
 }}
 @Test void wrongPlayerCannotConfirmTheMarketAttack()throws Exception{try(var r=new Rig()){
  var host=new UI(r.h,r,"h");host.arm(r.a);host.wrapper.advance(.01f);var offer=decisionOffer(host,r,r.a);host.bridge.handle(CoopD11BFContinuationTest.choice(r,r.b.id(),CoopMessages.payload(offer).requiredString("token"),"ENGAGE"));assertTrue(host.nativeCalls.isEmpty());assertNotEquals(CoopBattleTransition.Phase.STARTING,((CoopBattleTransition)get(host.bridge,"sharedBattleTransition")).phase());assertTrue(host.options.contains("coop.awaitInitiator"));
 }}
 @Test void stationNativeConfirmationCannotBeBypassedByARemoteClick()throws Exception{try(var r=new Rig()){
  var host=new UI(r.h,r,"h");host.confirmAttack=true;host.arm(r.a);host.wrapper.advance(.01f);assertTrue(r.h.net.wire.isEmpty());
  // The remote initiator owns presentation even when native confirmation prevents an OFFER.
  assertTrue(host.options.contains("coop.awaitInitiator"));assertEquals(false,host.enabled.get("coop.awaitInitiator"));assertFalse(host.options.contains("mktEngage"));assertTrue(host.nativeCalls.isEmpty());
 }}
}
