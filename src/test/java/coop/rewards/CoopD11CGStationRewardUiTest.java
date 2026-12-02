package coop.rewards;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import coop.combat.CoopBattleBridge;
import coop.compat.CoopStationMarketDialog;
import coop.time.CoopSharedPauseCoordinator;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CGStationRewardUiTest {
 @org.junit.jupiter.api.BeforeAll static void initializeNativeColors()throws Exception{
  var old=Global.getSettings();try{Global.setSettings(coop.testing.ApiProxies.whiteSettings());
   Class.forName("com.fs.starfarer.api.util.Misc");Class.forName("com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl");
  }finally{Global.setSettings(old);}
 }

 @Test void materialPoolPrecedesMarketExitAndRestoresTheExactNativeOptions(){
  for(boolean host:List.of(true,false))try(var r=new Rig()){
   Global.setSector(r.host.sector);r.h.captureCargo(loot(new ArrayList<>(List.of(stack("supplies",20)))),()->{},Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));
   if(!host){Global.setSector(r.guest.sector);r.g.handle(r.hn.sent.get(r.hn.sent.size()-1));}
   var world=host?r.host:r.guest;var service=host?r.h:r.g;
   var current=new AtomicReference<InteractionDialogPlugin>();var saved=new ArrayList<Object>();saved.add("native market options");
   var restored=new AtomicReference<Object>();var nativeOptions=new AtomicInteger();var dismissals=new AtomicInteger();
   var keys=new HashMap<String,Object>();var options=api(OptionPanelAPI.class,(m,a)->switch(m){case "addOption"->{keys.put(a[1].toString(),a[1]);yield null;}case "clearOptions"->{keys.clear();yield null;}case "getSavedOptionList"->saved;case "restoreSavedOptions"->{restored.set(a[0]);yield null;}default->null;});
   var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->current.get();case "setPlugin"->{current.set((InteractionDialogPlugin)a[0]);yield null;}case "getOptionPanel"->options;case "getTextPanel"->api(TextPanelAPI.class,(n,b)->null);case "dismiss"->{dismissals.incrementAndGet();yield null;}default->null;});
   var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?dialog:null);
   var sector=(SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},(p,m,a)->m.getName().equals("getCampaignUI")?ui:m.invoke(world.sector,a));Global.setSector(sector);
   var nativeDialog=new RuleBasedInteractionDialogPluginImpl(){public void optionSelected(String t,Object o){nativeOptions.incrementAndGet();}};
   var bridge=new CoopBattleBridge(host?r.hn:r.gn,host?r.hs:r.gs,()->100L,new CoopSharedPauseCoordinator());
   var station=new CoopStationMarketDialog(nativeDialog,bridge,dialog);station.markBattleReturn();current.set(station);
   service.tick();assertTrue(coop.time.CoopMarketTradePolicy.nativeMarketPlugin(current.get()));assertNotSame(station,current.get(),"pool must open before leaving or destroying station");
   current.get().optionSelected("暂不考虑",keys.get("abandon"));assertSame(station,current.get());assertNull(restored.get());assertEquals(1,nativeOptions.get(),"rebuild native market instead of restoring lossy saved options");assertEquals(0,dismissals.get());
  }
 }
 @Test void unrelatedUnreturnedMarketIsNotOverwrittenByAnOldPool(){try(var r=new Rig()){
  r.h.captureCargo(loot(new ArrayList<>(List.of(stack("supplies",20)))),()->{},Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));
  var ui=new CoopD11BUPassDialogTest.Ui(r.host.sector);ui.use();
  var station=new CoopStationMarketDialog(new RuleBasedInteractionDialogPluginImpl(),new CoopBattleBridge(r.hn,r.hs,()->100L,new CoopSharedPauseCoordinator()),ui.dialog);ui.shown=station;r.h.tick();assertSame(station,ui.shown);
 }}
}
