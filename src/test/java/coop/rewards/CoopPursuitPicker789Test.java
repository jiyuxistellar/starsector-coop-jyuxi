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


/** V2-13 H31665-69. An offered repair pool cannot replace the picker delegate. */
class CoopPursuitPicker789Test {
 @org.junit.jupiter.params.ParameterizedTest
 @org.junit.jupiter.params.provider.ValueSource(strings={"ok","cancel","callbackError","nested","guest","openError"})
 void repairCanOnlyTakeOverAfterTheNativeCallback(String path)throws Exception {
  int count=3,index=path.equals("guest")?1:0;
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
    var captured=new AtomicReference<FleetMemberPickerListener>();
    var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->active.get();case "showFleetMemberPickerDialog"->{if(path.equals("openError"))throw new IllegalStateException("open");captured.set((FleetMemberPickerListener)a[9]);yield null;}case "setPlugin"->{active.set((InteractionDialogPlugin)a[0]);yield null;}case "getOptionPanel"->panel;case "getTextPanel"->api(TextPanelAPI.class,(n,b)->null);default->null;});
    var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?dialog:null);
    var sector=(SectorAPI)java.lang.reflect.Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},(p,m,a)->m.getName().equals("getCampaignUI")?ui:m.invoke(local.world.sector,a));Global.setSector(sector);
    var nativeDelegate=new CoopRewardMenu285Test.StockHover();var wrapper=new CoopFleetInteractionDialogWrapper(nativeDelegate,null);wrapper.attachExisting(dialog);active.set(wrapper);

    var bound=coop.compat.CoopRewardUiGuard.observeLoot(dialog,()->{});
    AtomicInteger received=new AtomicInteger();
    Runnable pick=()->bound.showFleetMemberPickerDialog("Pursue","Ok","Cancel",1,1,32,true,true,List.of(),new FleetMemberPickerListener(){
      public void pickedFleetMembers(List<com.fs.starfarer.api.fleet.FleetMemberAPI> members){
        received.incrementAndGet();
        local.rewards.tick();
        assertSame(wrapper,active.get(),"callback must finish first");
        if(path.equals("callbackError"))throw new IllegalArgumentException("native");
      }
      public void cancelledFleetMemberPicking(){received.incrementAndGet();}
    });
    if(path.equals("openError")){
      assertThrows(IllegalStateException.class,pick::run);
      local.rewards.tick();assertNotSame(wrapper,active.get());
      assertEquals(0,received.get());return;
    }
    pick.run();var listener=captured.get();assertNotNull(listener);
    local.rewards.tick();assertSame(wrapper,active.get(),"native picker still visible");
    if(path.equals("nested")){
       pick.run();listener.cancelledFleetMemberPicking();local.rewards.tick();
       assertSame(wrapper,active.get());listener=captured.get();
    }
    var last=listener;
    if(path.equals("callbackError"))assertThrows(IllegalArgumentException.class,()->last.pickedFleetMembers(List.of()));
    else if(path.equals("cancel"))last.cancelledFleetMemberPicking();
    else last.pickedFleetMembers(List.of());
    assertEquals(path.equals("nested")?2:1,received.get());
    local.rewards.tick();assertNotSame(wrapper,active.get());assertNotNull(tokens.get("later"));
    assertTrue(local.world.cargoItems.isEmpty());
   }
  }finally{Global.setFactory(oldFactory);Global.setSettings(oldSettings);}
 }
}
