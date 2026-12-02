package coop.compat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import coop.combat.CoopBattleBridge;
import coop.net.*;
import coop.session.CoopSessionState;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CIMarketBackTest {
 SettingsAPI prior;SectorAPI old;
 @BeforeEach void setup(){prior=Global.getSettings();old=Global.getSector();Global.setSettings(coop.testing.ApiProxies.whiteSettings());}
 @AfterEach void restore(){Global.setSettings(prior);Global.setSector(old);}
 static class Menu {
  final Map<String,Object> memory=new HashMap<>();final Set<Object> options=new LinkedHashSet<>(List.of("mktGoBack","mktBombard"));final Map<Object,Integer> keys=new HashMap<>();
  final AtomicReference<InteractionDialogPlugin> current=new AtomicReference<>();int dismissals,rebuilds;boolean failedRefresh;
  final MemoryAPI local=api(MemoryAPI.class,(m,a)->switch(m){case "get"->memory.get(a[0]);case "set"->{memory.put((String)a[0],a[1]);yield null;}case "contains"->memory.containsKey(a[0]);default->null;});
  final OptionPanelAPI panel=api(OptionPanelAPI.class,(m,a)->switch(m){case "hasOption"->options.contains(a[0]);case "hasOptions"->!options.isEmpty();case "clearOptions"->{options.clear();yield null;}case "addOption"->{options.add(a[1]);yield null;}case "removeOption"->{options.remove(a[0]);yield null;}case "setShortcut"->{keys.put(a[0],(int)a[1]);yield null;}default->null;});
  final SectorEntityToken target=api(SectorEntityToken.class,(m,a)->m.equals("getMarket")?api(MarketAPI.class,(n,b)->null):null);
  final InteractionDialogAPI dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->current.get();case "setPlugin"->{current.set((InteractionDialogPlugin)a[0]);yield null;}case "getInteractionTarget"->target;case "getOptionPanel"->panel;case "dismiss"->{dismissals++;yield null;}default->null;});
  final RuleBasedInteractionDialogPluginImpl raw=new RuleBasedInteractionDialogPluginImpl(){
   public void optionSelected(String t,Object d){} // native return rule fails to produce a main menu
   public Map<String,MemoryAPI> getMemoryMap(){return Map.of("local",local);}
   public boolean fireAll(String trigger){rebuilds++;assertEquals("PopulateOptions",trigger);if(failedRefresh)throw new IllegalStateException("native redraw unavailable");if("main".equals(memory.get("$menuState"))){options.add("marketLeave");options.add("marketOpenCoreUI");}return true;}
  };
  CoopStationMarketDialog open(){
   var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?dialog:null);Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:null));
   var station=new CoopStationMarketDialog(raw,new CoopBattleBridge(new CoopNetService(),new CoopSessionState(),()->100L,new CoopSharedPauseCoordinator()),dialog);current.set(station);return station;
  }
 }
 @TestFactory Collection<DynamicTest> returnsAndLeavesWithoutBombardingForEveryTwoThreeFourPlayerRole(){
  var out=new ArrayList<DynamicTest>();for(int count:List.of(2,3,4))for(int role=0;role<count;role++)for(boolean postbattle:List.of(false,true)){
   out.add(DynamicTest.dynamicTest(count+" players role="+role+" postbattle="+postbattle,()->{
    var m=new Menu();var station=m.open();if(postbattle)station.markBattleReturn();station.optionSelected("返回","mktGoBack");
    assertTrue(m.options.contains("marketLeave"),"return must reach an actual leave option before bombardment");assertEquals(1,m.keys.get("marketLeave"));assertFalse(m.options.contains("mktGoBack"));
    station.optionSelected("离开","marketLeave");assertEquals(1,m.dismissals);
   }));
  }return out;
 }
 @Test void missingLocalMenuStateIsRebuiltOnlyOnExplicitReturn(){
  var m=new Menu();var station=m.open();station.optionSelected("其它菜单","other");assertFalse(m.memory.containsKey("$menuState"));station.optionSelected("返回","mktGoBack");assertEquals("main",m.memory.get("$menuState"));assertTrue(m.options.contains("marketOpenCoreUI"));
 }
 @Test void nativeRedrawFailureStillOffersANativeExplicitLeave(){
  var m=new Menu();m.failedRefresh=true;var station=m.open();station.markBattleReturn();assertDoesNotThrow(()->station.optionSelected("返回","mktGoBack"));assertTrue(m.options.contains("marketLeave"));station.optionSelected("离开","marketLeave");assertEquals(1,m.dismissals);
 }
 @Test void validNativePluginSwitchIsNotReplacedByTheMarketReturnFallback(){
  var m=new Menu();var station=m.open();var other=new RuleBasedInteractionDialogPluginImpl();
  var raw=new RuleBasedInteractionDialogPluginImpl(){public void optionSelected(String t,Object d){m.current.set(other);}};
  var wrapper=new CoopStationMarketDialog(raw,new CoopBattleBridge(new CoopNetService(),new CoopSessionState(),()->100L,new CoopSharedPauseCoordinator()),m.dialog);m.current.set(wrapper);wrapper.optionSelected("返回","mktGoBack");assertSame(other,m.current.get());assertEquals(0,m.rebuilds);
 }
}
