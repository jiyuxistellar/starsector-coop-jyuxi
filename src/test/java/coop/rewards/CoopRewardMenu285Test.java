package coop.rewards;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import coop.compat.CoopFleetInteractionDialogWrapper;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.stream.Stream;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Finite real reward-handler/native-hover composition; no graphical game, pressure or real clients. */
class CoopRewardMenu285Test {
 static final class StockHover extends FleetInteractionDialogPluginImpl {
  int restoreCalls,hoverCalls;
  @Override public Object getContext(){return null;}
  @Override public void optionSelected(String text,Object data){assertSame(OptionId.REINIT_CONTINUE,data);restoreCalls++;}
  @Override public void optionMousedOver(String text,Object data){hoverCalls++;if(data==OptionId.LEAVE||data==null)return;super.optionMousedOver(text,data);}
 }
 @TestFactory Stream<DynamicTest> everyParticipantInThreeAndFourPlayerPoolsKeepsOptionOwnership(){
  var tests=new ArrayList<DynamicTest>();for(int count:new int[]{3,4})for(int local=0;local<count;local++){
   int n=count,index=local;tests.add(DynamicTest.dynamicTest(count+"p local="+local,()->run(n,index)));
  }return tests.stream();
 }
 static void run(int count,int index)throws Exception{
  var oldSettings=Global.getSettings();var oldFactory=Global.getFactory();
  try{
   Global.setSettings(coop.testing.ApiProxies.whiteSettings());Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createCargo")?loot(new ArrayList<>()):null));
   Class.forName("com.fs.starfarer.api.util.Misc");Class.forName("com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl");
   try(var party=new CoopD11AHRewardAuthorityTest.Party()){
    var members=new ArrayList<>(List.of(party.host,party.a,party.b,party.c));if(count==3){party.host.session.removePeer(party.c.id());members.remove(3);}
    var players=new LinkedHashSet<String>();for(var e:members)players.add(e.id());
    party.host.use();party.host.rewards.captureCargo(loot(new ArrayList<>(List.of(stack("supplies",20)))),()->{},players);
    var local=members.get(index);if(index>0)party.deliver(party.host,local);
    var active=new AtomicReference<InteractionDialogPlugin>();var tokens=new LinkedHashMap<String,Object>();
    var panel=api(OptionPanelAPI.class,(m,a)->switch(m){case "addOption"->{tokens.put(a[1].toString(),a[1]);yield null;}case "clearOptions"->{tokens.clear();yield null;}case "hasOption"->tokens.containsValue(a[0]);default->null;});
    var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->active.get();case "setPlugin"->{active.set((InteractionDialogPlugin)a[0]);yield null;}case "getOptionPanel"->panel;case "getTextPanel"->api(TextPanelAPI.class,(n,b)->null);default->null;});
    var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?dialog:null);
    var sector=(SectorAPI)java.lang.reflect.Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},(p,m,a)->m.getName().equals("getCampaignUI")?ui:m.invoke(local.world.sector,a));Global.setSector(sector);
    var nativeDelegate=new StockHover();var wrapper=new CoopFleetInteractionDialogWrapper(nativeDelegate,null);wrapper.attachExisting(dialog);active.set(wrapper);
    local.rewards.tick();var pool=active.get();assertNotSame(wrapper,pool);Object token=tokens.get("later");assertNotNull(token);assertTrue(token.getClass().getName().contains("PoolDialog$Option"));
    assertDoesNotThrow(()->wrapper.optionMousedOver("latewhileoverlay",token));assertDoesNotThrow(()->wrapper.optionSelected("latewhileoverlay",token));assertEquals(0,nativeDelegate.hoverCalls);assertEquals(0,nativeDelegate.restoreCalls);assertSame(pool,active.get());
    pool.optionSelected("稍后再选",token);assertSame(wrapper,active.get());assertEquals(1,nativeDelegate.restoreCalls,"programmatic REINIT need not be a visible option");
    assertDoesNotThrow(()->wrapper.optionMousedOver("lateafterrestore",token));assertDoesNotThrow(()->wrapper.optionSelected("lateafterrestore",token));assertEquals(0,nativeDelegate.hoverCalls);assertEquals(1,nativeDelegate.restoreCalls);
    tokens.put("native-leave",FleetInteractionDialogPluginImpl.OptionId.LEAVE);wrapper.optionMousedOver("validnative",FleetInteractionDialogPluginImpl.OptionId.LEAVE);wrapper.optionMousedOver(null,null);assertEquals(2,nativeDelegate.hoverCalls,"valid hover and tooltip clearing remain live");
    pool.optionSelected("lateclosedpool",token);assertSame(wrapper,active.get());assertEquals(1,nativeDelegate.restoreCalls);
    assertTrue(local.world.cargoItems.isEmpty(),"closing UI never bypasses escrow/grant");
   }
  }finally{Global.setFactory(oldFactory);Global.setSettings(oldSettings);}
 }
 @Test void anotherPluginOwnsDialogWhileNativeAndNexActionsRemainValidWhenRestored(){
  final class Delegate implements InteractionDialogPlugin{
   int selected,hover;Object last;
   public void init(InteractionDialogAPI d){}public void optionSelected(String t,Object data){selected++;last=data;}public void optionMousedOver(String t,Object data){hover++;last=data;}public void advance(float amount){}public void backFromEngagement(EngagementResultAPI r){}public Object getContext(){return null;}public Map<String,MemoryAPI> getMemoryMap(){return Map.of();}
  }
  var own=new Delegate();var other=new Delegate();var active=new AtomicReference<InteractionDialogPlugin>(other);var choices=new HashSet<Object>(Set.of("nex-native"));
  var panel=api(OptionPanelAPI.class,(m,a)->m.equals("hasOption")?choices.contains(a[0]):null);
  var dialog=api(InteractionDialogAPI.class,(m,a)->m.equals("getPlugin")?active.get():m.equals("getOptionPanel")?panel:null);
  var wrapper=new CoopFleetInteractionDialogWrapper(own,null);wrapper.attachExisting(dialog);
  wrapper.optionMousedOver("unowned","nex-native");wrapper.optionSelected("unowned","nex-native");assertEquals(0,own.hover);assertEquals(0,own.selected);
  active.set(wrapper);wrapper.optionMousedOver("owned","nex-native");wrapper.optionSelected("owned","nex-native");assertEquals(1,own.hover);assertEquals(1,own.selected);assertEquals("nex-native",own.last);
 }
}
