package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import coop.compat.*;
import coop.time.*;
import coop.net.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CEStationConsentTest {
 SettingsAPI oldSettings;FactoryAPI oldFactory;
 @BeforeEach void settings(){oldSettings=Global.getSettings();oldFactory=Global.getFactory();
 Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createCargo")?api(CargoAPI.class,(n,b)->null):null));Global.setSettings(coop.testing.ApiProxies.whiteSettings());}
 @AfterEach void restore(){Global.setSettings(oldSettings);Global.setFactory(oldFactory);}
 static class Station {
  AtomicReference<CampaignFleetAPI> body=new AtomicReference<>();AtomicReference<MarketAPI> marketRef=new AtomicReference<>();
  MemoryAPI marketMemory=api(MemoryAPI.class,(m,a)->m.equals("get")?body.get():null);
  SectorEntityToken token=api(SectorEntityToken.class,(m,a)->switch(m){case "getMarket"->marketRef.get();case "hasTag"->true;case "getMemoryWithoutUpdate"->marketMemory;default->null;});
  MarketAPI market=api(MarketAPI.class,(m,a)->switch(m){case "getId"->"jangala";case "getConnectedEntities"->Set.of(token);default->null;});
  Station(String localId){marketRef.set(market);var memory=api(MemoryAPI.class,(m,a)->m.equals("get")?market:null);
   body.set(api(CampaignFleetAPI.class,(m,a)->switch(m){case "isStationMode"->true;case "getId"->localId;case "getName"->"station";case "getMemoryWithoutUpdate"->memory;default->null;}));}
 }
 @Test void nativeStationBodiesWithDifferentEngineIdsHaveOneMarketIdentity(){
  assertEquals("station-market:jangala",CoopStationFleetIdentity.id(new Station("host-local").body.get()));
  assertEquals("station-market:jangala",CoopStationFleetIdentity.id(new Station("guest-local").body.get()));
 }
 @Test void marketAttackRequestsHostConsentBeforeNativeStraightToEngage()throws Exception{
  try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
   var station=new Station("guest-local");var raw=new RuleBasedInteractionDialogPluginImpl();var plug=new AtomicReference<InteractionDialogPlugin>(raw);
   var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getInteractionTarget"->station.token;case "getPlugin"->plug.get();case "setPlugin"->{plug.set((InteractionDialogPlugin)a[0]);yield null;}case "getOptionPanel"->api(OptionPanelAPI.class,(n,b)->null);default->null;});
   var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?dialog:m.equals("getCurrentCoreTab")?CoreUITabId.CARGO:null);
   var sector=api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:m.equals("getPersistentData")?r.saved:null);Global.setSector(sector);
   var bridge=new CoopBattleBridge(r.a.net,r.a.session,r.now::get,new CoopSharedPauseCoordinator());bridge.ensureGuestEncounterWrapped(sector);
   assertInstanceOf(CoopStationMarketDialog.class,plug.get());
   ((RuleBasedInteractionDialogPluginImpl)plug.get()).setCustom1("kept");assertEquals("kept",raw.getCustom1());
   assertTrue(CoopMarketTradePolicy.isTrading(ui),"wrapping must not break the existing market clock policy");
   assertTrue(bridge.onGuestFleetEngageSelected(dialog,"attack","mktEngage","market"));
   var invite=r.a.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.BATTLE_INVITE_REQUEST).findFirst().orElseThrow().m();
   assertEquals("station-market:jangala",CoopMessages.payload(invite).requiredString("fleetId"));
  }
 }
 @Test void hostMarketOfferUsesCanonicalStationIdAndHoldsNativeOption()throws Exception{
  try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
   r.h.session.recordSeedLock(123,"seed","fp");var station=new Station("host-local");
   var raw=new RuleBasedInteractionDialogPluginImpl();var dialog=api(InteractionDialogAPI.class,(m,a)->m.equals("getPlugin")?raw:m.equals("getInteractionTarget")?station.token:null);
   var bridge=new CoopBattleBridge(r.h.net,r.h.session,r.now::get,new CoopSharedPauseCoordinator());
   assertTrue(bridge.onHostFleetEngageSelected(dialog,"attack","mktEngage","market"));
   assertTrue(bridge.shouldDeferHostNativeEngage(dialog));
   assertEquals(CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING,bridge.hostNativeEngageGateState(dialog));
   var offer=r.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION).findFirst().orElseThrow().m();
   assertEquals("station-market:jangala",CoopMessages.parseBattleTransition(offer).npcFleetIds());
  }
 }
 @Test void marketNativeActionIsDeferredThenDispatchedExactlyOnce(){
  int[] calls={0};var ready=new AtomicBoolean();
  var raw=new RuleBasedInteractionDialogPluginImpl(){public void optionSelected(String text,Object data){calls[0]++;}public void advance(float amount){}};
  var wrapper=new CoopFleetInteractionDialogWrapper(raw,new CoopFleetInteractionDialogWrapper.EngageOptionListener(){
   public boolean onEngage(InteractionDialogAPI d,String t,Object o,String c){return true;}
   public boolean shouldDeferNativeEngage(InteractionDialogAPI d,String t,Object o,String c){return true;}
   public CoopFleetInteractionDialogWrapper.DeferredEngageState deferredEngageState(InteractionDialogAPI d,String t,Object o,String c){return ready.get()?CoopFleetInteractionDialogWrapper.DeferredEngageState.READY:CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING;}
  });
  var oldSector=Global.getSector();
  var dialog=api(InteractionDialogAPI.class,(m,a)->m.equals("getPlugin")?wrapper:null);
  var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?dialog:null);
  try{
   Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:null));
   wrapper.attachExisting(dialog);wrapper.optionSelected("attack","mktEngage");wrapper.advance(.1f);assertEquals(0,calls[0]);
   ready.set(true);wrapper.advance(.1f);wrapper.advance(.1f);assertEquals(1,calls[0]);
  }finally{Global.setSector(oldSector);}
 }
 @Test void stationNativeFleetPluginIsRetainedEvenWhenBattleAlreadyStarted()throws Exception{
  try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
   r.h.session.recordSeedLock(123,"seed","fp");
   var data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of():null);
   var own=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:null);
   Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?own:m.equals("getPersistentData")?r.saved:null));
   var raw=new com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl(new com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.FIDConfig());
   var plugin=new AtomicReference<InteractionDialogPlugin>(raw);
   var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->plugin.get();case "setPlugin"->{plugin.set((InteractionDialogPlugin)a[0]);yield null;}default->null;});
   var bridge=new CoopBattleBridge(r.h.net,r.h.session,r.now::get,new CoopSharedPauseCoordinator());
   CoopDelegatedBattleCoordinatorTest.set(bridge,"localBattleActive",true);
   bridge.retainNativeEncounterWrapper(dialog);
   assertInstanceOf(CoopFleetInteractionDialogWrapper.class,plugin.get());
   assertSame(raw,((CoopFleetInteractionDialogWrapper)plugin.get()).nativeDelegate());
  }
 }
 @Test void nativeMenuRestorationKeepsTheRuleBasedPluginType(){
  try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
   var current=new AtomicReference<InteractionDialogPlugin>();
   var raw=new RuleBasedInteractionDialogPluginImpl(){public void optionSelected(String text,Object data){current.set(this);}};
   var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->current.get();case "setPlugin"->{current.set((InteractionDialogPlugin)a[0]);yield null;}default->null;});
   var bridge=new CoopBattleBridge(r.a.net,r.a.session,r.now::get,new CoopSharedPauseCoordinator());
   var wrapper=new CoopStationMarketDialog(raw,bridge,dialog);current.set(wrapper);
   wrapper.optionSelected("normal menu","marketOpenCoreUI");assertSame(wrapper,current.get());
   assertInstanceOf(RuleBasedInteractionDialogPluginImpl.class,current.get());
  }
 }
}
