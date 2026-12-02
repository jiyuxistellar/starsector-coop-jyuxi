package coop.compat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import org.lwjgl.util.vector.Vector2f;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CHMarketFlowTest {
 static class World {
  boolean station=true;final List<CampaignFleetAPI> patrols=new ArrayList<>();
  final FactionAPI faction=api(FactionAPI.class,(m,a)->null);
  final MemoryAPI memory=api(MemoryAPI.class,(m,a)->m.equals("get")&&station?this.body:null);
  final LocationAPI location=api(LocationAPI.class,(m,a)->m.equals("getFleets")?patrols:null);
  final MarketAPI market=api(MarketAPI.class,(m,a)->switch(m){case "getConnectedEntities"->Set.of(this.entity);case "getFaction"->faction;default->null;});
  final SectorEntityToken entity=api(SectorEntityToken.class,(m,a)->switch(m){case "getMarket"->market;case "hasTag"->true;case "getMemoryWithoutUpdate"->memory;case "getContainingLocation"->location;case "getLocation"->new Vector2f();case "getRadius"->100f;default->null;});
  final FleetDataAPI data=api(FleetDataAPI.class,(m,a)->switch(m){case "getNumMembers"->1;case "getMembersListCopy"->List.of(api(FleetMemberAPI.class,(n,b)->null));default->null;});
  final CampaignFleetAPI body=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:null);
  CampaignFleetAPI patrol(FactionAPI f){return api(CampaignFleetAPI.class,(m,a)->switch(m){case "getFaction"->f;case "getFleetData"->data;case "getLocation"->new Vector2f(1,1);default->null;});}
 }
 SettingsAPI prior;FactoryAPI priorFactory;
 @BeforeEach void settings(){prior=Global.getSettings();priorFactory=Global.getFactory();Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createCargo")?api(CargoAPI.class,(n,b)->null):null));Global.setSettings(coop.testing.ApiProxies.whiteSettings());}
 @AfterEach void restore(){Global.setSettings(prior);Global.setFactory(priorFactory);}
 @Test void usesActualNativeMarketResolverForStationThenSurvivingPatrolThenNoDefenders(){
  var w=new World();assertSame(w.body,CoopMarketDefenseQuery.target(w.entity));
  w.station=false;var patrol=w.patrol(w.faction);w.patrols.add(patrol);assertSame(patrol,CoopMarketDefenseQuery.target(w.entity));
  w.patrols.clear();assertNull(CoopMarketDefenseQuery.target(w.entity));
  w.patrols.add(w.patrol(api(FactionAPI.class,(m,a)->null)));assertNull(CoopMarketDefenseQuery.target(w.entity));
 }
 @Test void staleAttackRebuildsDisabledNativeMenuWithoutCreatingAFleetDialog(){
  var w=new World();w.station=false;var selected=new ArrayList<Object>();var disabled=new AtomicBoolean();
  var raw=new RuleBasedInteractionDialogPluginImpl(){public void optionSelected(String t,Object d){selected.add(d);}};
  var panel=api(OptionPanelAPI.class,(m,a)->switch(m){case "hasOption"->true;case "setEnabled"->{if("mktEngage".equals(a[0]))disabled.set(!(boolean)a[1]);yield null;}default->null;});
  var dialog=api(InteractionDialogAPI.class,(m,a)->m.equals("getInteractionTarget")?w.entity:m.equals("getOptionPanel")?panel:null);
  assertFalse(CoopMarketAttackGuard.allow(raw,dialog,"mktEngage"));assertEquals(List.of("marketConsiderHostile"),selected);assertTrue(disabled.get());
 }
 @TestFactory Collection<DynamicTest> cancellationAndFreshOffersForEachOfTwoThreeFourPlayers(){
  var tests=new ArrayList<DynamicTest>();
  for(int size:List.of(2,3,4))for(int actor=0;actor<size;actor++)for(String cancel:List.of("mktGoBack","marketLeave")){
   int count=size,index=actor;
   tests.add(DynamicTest.dynamicTest(count+" participants actor="+index+" cancel="+cancel,()->{
    var w=new World();var offers=new AtomicInteger();var cancels=new AtomicInteger();var nativeOptions=new ArrayList<Object>();
    var raw=new RuleBasedInteractionDialogPluginImpl(){public void optionSelected(String t,Object d){nativeOptions.add(d);}public void advance(float a){}};
    var current=new AtomicReference<InteractionDialogPlugin>();
    var wrapper=new CoopFleetInteractionDialogWrapper(raw,new CoopFleetInteractionDialogWrapper.EngageOptionListener(){
     public boolean onEngage(InteractionDialogAPI d,String t,Object o,String c){offers.incrementAndGet();return true;}
     public boolean shouldDeferNativeEngage(InteractionDialogAPI d,String t,Object o,String c){return true;}
     public CoopFleetInteractionDialogWrapper.DeferredEngageState deferredEngageState(InteractionDialogAPI d,String t,Object o,String c){return CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING;}
     public void onPreBattleCancellation(InteractionDialogAPI d,String t,Object o,String c){cancels.incrementAndGet();}
    });
    current.set(wrapper);var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getInteractionTarget"->w.entity;case "getPlugin"->current.get();case "setPlugin"->{current.set((InteractionDialogPlugin)a[0]);yield null;}default->null;});wrapper.attachExisting(dialog);
    wrapper.optionSelected("attack","mktEngage");wrapper.optionSelected("cancel",cancel);assertEquals(List.of(cancel),nativeOptions);assertEquals(1,cancels.get());
    wrapper.optionSelected("military","marketConsiderHostile");wrapper.optionSelected("attack again","mktEngage");assertEquals(2,offers.get());assertFalse(nativeOptions.contains("mktEngage"));
   }));
  }return tests;
 }
 @Test void defenderDisappearingWhileInvitationWaitsIsRevalidatedBeforeNativeStart(){
  var w=new World();var ready=new AtomicBoolean();var dispatched=new AtomicInteger();var invalid=new AtomicInteger();
  var raw=new RuleBasedInteractionDialogPluginImpl(){public void optionSelected(String t,Object d){if("mktEngage".equals(d))dispatched.incrementAndGet();}public void advance(float a){}};
  var current=new AtomicReference<InteractionDialogPlugin>();
  var wrapper=new CoopFleetInteractionDialogWrapper(raw,new CoopFleetInteractionDialogWrapper.EngageOptionListener(){
   public boolean onEngage(InteractionDialogAPI d,String t,Object o,String c){return true;}
   public boolean shouldDeferNativeEngage(InteractionDialogAPI d,String t,Object o,String c){return true;}
   public CoopFleetInteractionDialogWrapper.DeferredEngageState deferredEngageState(InteractionDialogAPI d,String t,Object o,String c){return ready.get()?CoopFleetInteractionDialogWrapper.DeferredEngageState.READY:CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING;}
   public void onUnavailableMarketTarget(InteractionDialogAPI d){invalid.incrementAndGet();}
  });
  current.set(wrapper);wrapper.attachExisting(api(InteractionDialogAPI.class,(m,a)->switch(m){case "getInteractionTarget"->w.entity;case "getPlugin"->current.get();case "setPlugin"->{current.set((InteractionDialogPlugin)a[0]);yield null;}default->null;}));wrapper.optionSelected("attack","mktEngage");
  w.station=false;ready.set(true);wrapper.advance(.1f);assertEquals(0,dispatched.get());assertEquals(1,invalid.get());
 }
 @Test void rewardsRegenerateTheRightNativeMenuAndNeverRestoreTheLossyList(){
  for(boolean military:List.of(true,false)){
   var selected=new ArrayList<Object>();var raw=new RuleBasedInteractionDialogPluginImpl(){public void optionSelected(String t,Object d){selected.add(d);}};
   var current=new AtomicReference<InteractionDialogPlugin>();var panel=api(OptionPanelAPI.class,(m,a)->{if(m.equals("restoreSavedOptions"))fail("loses disabled state and escape shortcut");return m.equals("hasOption")&&"mktGoBack".equals(a[0])?military:null;});
   var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->current.get();case "setPlugin"->{current.set((InteractionDialogPlugin)a[0]);yield null;}case "getOptionPanel"->panel;default->null;});
   var station=new CoopStationMarketDialog(raw,null,dialog);current.set(station);station.beforeRewards();station.resumeAfterRewards();assertEquals(List.of(military?"marketConsiderHostile":"mktGoBack"),selected);
  }
 }
 @Test void aFailedNativeInitCannotLeaveAnUnusableFleetDialogToHandleLeave(){
  var oldSector=Global.getSector();try{
  var ownData=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of():null);
  var own=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?ownData:null);
  Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?own:null));
  var w=new World();var current=new AtomicReference<InteractionDialogPlugin>();var target=new AtomicReference<SectorEntityToken>(w.entity);var actions=new ArrayList<Object>();
  var broken=new com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl(new com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.FIDConfig());
  var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->current.get();case "setPlugin"->{current.set((InteractionDialogPlugin)a[0]);yield null;}case "getInteractionTarget"->target.get();case "setInteractionTarget"->{target.set((SectorEntityToken)a[0]);yield null;}default->null;});
  var raw=new RuleBasedInteractionDialogPluginImpl(){public void optionSelected(String t,Object d){actions.add(d);if("mktEngage".equals(d)){current.set(broken);target.set(null);}}};
  var bridge=new coop.combat.CoopBattleBridge(new coop.net.CoopNetService(),new coop.session.CoopSessionState(),()->100L,new coop.time.CoopSharedPauseCoordinator());
  var station=new CoopStationMarketDialog(raw,bridge,dialog);current.set(station);station.optionSelected("attack","mktEngage");
  assertSame(station,current.get());assertSame(w.entity,target.get());assertEquals(List.of("mktEngage","mktGoBack"),actions);
  }finally{Global.setSector(oldSector);}
 }

}
