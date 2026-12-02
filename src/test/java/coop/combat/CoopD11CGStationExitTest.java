package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import coop.compat.*;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CGStationExitTest {
 @BeforeAll static void initializeNativeColors()throws Exception{
  var old=Global.getSettings();try{Global.setSettings(coop.testing.ApiProxies.whiteSettings());
   Class.forName("com.fs.starfarer.api.util.Misc");Class.forName("com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl");
  }finally{Global.setSettings(old);}
 }
 @TestFactory Collection<DynamicTest> stationExitIsIndependentOfWhoHostsAndHowManyPlayersJoin(){
  var out=new ArrayList<DynamicTest>();
  for(int players:List.of(2,3,4))for(int actor=0;actor<players;actor++)for(String station:List.of("pirates","hegemony","academy","military","remnant")){
   final int count=players,index=actor;
   out.add(DynamicTest.dynamicTest(count+" players exit "+index+" "+station,()->{
    try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
     var current=new AtomicReference<InteractionDialogPlugin>();var nativeCalls=new AtomicInteger();var exits=new AtomicInteger();
     var options=api(OptionPanelAPI.class,(m,a)->m.equals("hasOption")?"marketLeave".equals(a[0]):null);
     var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->current.get();case "setPlugin"->{current.set((InteractionDialogPlugin)a[0]);yield null;}case "getOptionPanel"->options;case "dismiss"->{exits.incrementAndGet();yield null;}default->null;});
     var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?dialog:null);
     Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:m.equals("getPersistentData")?r.saved:null));
     var original=new RuleBasedInteractionDialogPluginImpl(){public void optionSelected(String t,Object data){nativeCalls.incrementAndGet();}};
     var peer=List.of(r.h,r.a,r.b,r.c).get(index);
     var bridge=new CoopBattleBridge(peer.net,peer.session,r.now::get,new CoopSharedPauseCoordinator());
     var wrapper=new CoopStationMarketDialog(original,bridge,dialog);current.set(wrapper);
     wrapper.optionSelected("leave","marketLeave");assertEquals(1,exits.get(),"leave after cancelling military action must not require a battle");
     wrapper.markBattleReturn();wrapper.optionSelected("leave","marketLeave");assertEquals(2,exits.get(),"exit must not require destroying the market");assertEquals(2,nativeCalls.get(),"native hooks still run first");
    }
   }));
  }
  return out;
 }
 @Test void nativePluginSwitchIsPreservedInsteadOfForcedDismissal(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
  var current=new AtomicReference<InteractionDialogPlugin>();var dismissals=new AtomicInteger();
  var other=new RuleBasedInteractionDialogPluginImpl();
  var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->current.get();case "setPlugin"->{current.set((InteractionDialogPlugin)a[0]);yield null;}case "getOptionPanel"->api(OptionPanelAPI.class,(n,b)->n.equals("hasOption")?true:null);case "dismiss"->{dismissals.incrementAndGet();yield null;}default->null;});
  var nativeDialog=new RuleBasedInteractionDialogPluginImpl(){public void optionSelected(String t,Object data){current.set(other);}};
  var wrapper=new CoopStationMarketDialog(nativeDialog,new CoopBattleBridge(r.h.net,r.h.session,r.now::get,new CoopSharedPauseCoordinator()),dialog);current.set(wrapper);wrapper.markBattleReturn();wrapper.optionSelected("leave","marketLeave");assertSame(other,current.get());assertEquals(0,dismissals.get());
 }}
 @Test void actualNativeReturnMarksRestoredMarketWithoutReinitializingIt(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
  var current=new AtomicReference<InteractionDialogPlugin>();var init=new AtomicInteger();
  var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->current.get();case "setPlugin"->{current.set((InteractionDialogPlugin)a[0]);yield null;}default->null;});
  var nativeMarket=new RuleBasedInteractionDialogPluginImpl(){public void init(InteractionDialogAPI d){init.incrementAndGet();}};
  var station=new CoopStationMarketDialog(nativeMarket,new CoopBattleBridge(r.h.net,r.h.session,r.now::get,new CoopSharedPauseCoordinator()),dialog);
  var delegate=new InteractionDialogPlugin(){public void init(InteractionDialogAPI d){}public void optionSelected(String t,Object o){}public void advance(float a){}public void optionMousedOver(String t,Object o){}public Object getContext(){return null;}public Map<String,com.fs.starfarer.api.campaign.rules.MemoryAPI> getMemoryMap(){return Map.of();}public void backFromEngagement(com.fs.starfarer.api.combat.EngagementResultAPI result){current.set(station);}};
  var wrapper=new CoopFleetInteractionDialogWrapper(delegate,null);wrapper.attachExisting(dialog);current.set(wrapper);
  assertFalse(station.hasBattleReturn());wrapper.backFromEngagement(null);assertSame(station,current.get());assertTrue(station.hasBattleReturn());assertEquals(0,init.get());
 }}

 @Test void nativeConfirmationIsNeverBypassed(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
  var current=new AtomicReference<InteractionDialogPlugin>();var exits=new AtomicInteger();
  var options=api(OptionPanelAPI.class,(m,a)->Set.of("hasOption","optionHasConfirmDelegate").contains(m)?true:null);
  var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->current.get();case "getOptionPanel"->options;case "dismiss"->{exits.incrementAndGet();yield null;}default->null;});
  var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?dialog:null);Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:null));
  var raw=new RuleBasedInteractionDialogPluginImpl(){public void optionSelected(String t,Object o){}};
  var station=new CoopStationMarketDialog(raw,new CoopBattleBridge(r.h.net,r.h.session,r.now::get,new CoopSharedPauseCoordinator()),dialog);station.markBattleReturn();current.set(station);station.optionSelected("leave","marketLeave");assertEquals(0,exits.get());
 }}

}
