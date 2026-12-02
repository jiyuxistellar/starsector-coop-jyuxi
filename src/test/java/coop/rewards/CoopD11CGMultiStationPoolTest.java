package coop.rewards;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import coop.combat.CoopBattleBridge;
import coop.compat.CoopStationMarketDialog;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.*;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CGMultiStationPoolTest {
 @org.junit.jupiter.api.BeforeAll static void initializeNativeColors()throws Exception{
  var old=Global.getSettings();try{Global.setSettings(coop.testing.ApiProxies.whiteSettings());
   Class.forName("com.fs.starfarer.api.util.Misc");Class.forName("com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl");
  }finally{Global.setSettings(old);}
 }

 @TestFactory Collection<DynamicTest> twoThreeFourParticipantsCanChooseOrPassBeforeLeavingTheMarket(){
  var cases=new ArrayList<DynamicTest>();
  for(int count:List.of(2,3,4))for(int chooser=-1;chooser<count;chooser++){
   final int size=count,winner=chooser;
   cases.add(DynamicTest.dynamicTest("station participants="+size+" sole chooser="+winner,()->{
    try(var game=new CoopD11BKExperienceTest.Game()){
     var all=List.of(game.host,game.a,game.b,game.c);var players=new LinkedHashSet<String>();all.subList(0,size).forEach(e->players.add(e.id()));
     game.host.use();game.host.rewards.captureCargo(loot(new ArrayList<>(List.of(stack("supplies",20)))),()->{},players);game.deliverAll();
     for(int n=0;n<size;n++){
      var e=all.get(n);var current=new AtomicReference<InteractionDialogPlugin>();var restored=new AtomicInteger();var nativeCalls=new AtomicInteger();
      var saved=List.of("market military options");
      var keys=new HashMap<String,Object>();var options=api(OptionPanelAPI.class,(m,a)->switch(m){case "addOption"->{keys.put(a[1].toString(),a[1]);yield null;}case "clearOptions"->{keys.clear();yield null;}case "getSavedOptionList"->saved;case "restoreSavedOptions"->{assertSame(saved,a[0]);restored.incrementAndGet();yield null;}default->null;});
      var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->current.get();case "setPlugin"->{current.set((InteractionDialogPlugin)a[0]);yield null;}case "getOptionPanel"->options;case "getTextPanel"->api(TextPanelAPI.class,(k,b)->null);case "dismiss"->throw new AssertionError("must return to market");default->null;});
      var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?dialog:null);
      var sector=(SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},(p,m,a)->m.getName().equals("getCampaignUI")?ui:m.invoke(e.world.sector,a));Global.setSector(sector);
      var raw=new RuleBasedInteractionDialogPluginImpl(){public void optionSelected(String t,Object data){nativeCalls.incrementAndGet();}};
      var market=new CoopStationMarketDialog(raw,new CoopBattleBridge(e.net,e.session,()->100L,new CoopSharedPauseCoordinator()),dialog);market.markBattleReturn();current.set(market);
      e.rewards.tick();assertNotSame(market,current.get());
      if(n==winner){current.get().optionSelected("select",keys.get("cargo-0"));current.get().optionSelected("submit",keys.get("submit"));current.get().optionSelected("close",keys.get("later"));}
      else current.get().optionSelected("pass",keys.get("abandon"));
      assertSame(market,current.get());assertEquals(0,restored.get());assertEquals(1,nativeCalls.get());game.deliverAll();
     }
     assertTrue(game.pool().getBoolean("resolved"));assertEquals(winner<0?0:1,game.pool().getJSONArray("awards").length());
     for(int n=0;n<4;n++)assertEquals(n==winner?20f:0f,all.get(n).world.cargoItems.getOrDefault("supplies",0f));
    }
   }));
  }
  return cases;
 }
}
