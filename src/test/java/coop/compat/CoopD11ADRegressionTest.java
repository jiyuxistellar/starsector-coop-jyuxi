package coop.compat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.impl.campaign.*;
import org.junit.jupiter.api.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11ADRegressionTest {
 @SuppressWarnings("unchecked") static <T>T api(Class<T> c,java.util.function.BiFunction<String,Object[],Object> f){return (T)Proxy.newProxyInstance(c.getClassLoader(),new Class[]{c},(p,m,a)->{Object v=f.apply(m.getName(),a);if(v!=null)return v;if(m.getReturnType()==boolean.class)return false;if(m.getReturnType()==int.class)return 0;if(m.getReturnType()==float.class)return 0f;if(m.getReturnType()==long.class)return 0L;return null;});}
 static class Resetting implements InteractionDialogPlugin {
  final AtomicReference<InteractionDialogPlugin> current;Resetting(AtomicReference<InteractionDialogPlugin> c){current=c;}
  public void init(InteractionDialogAPI d){}public void optionSelected(String s,Object o){current.set(this);}public void optionMousedOver(String s,Object o){}public void advance(float f){}public void backFromEngagement(EngagementResultAPI r){current.set(this);}public Object getContext(){return null;}public Map<String,com.fs.starfarer.api.campaign.rules.MemoryAPI> getMemoryMap(){return Map.of();}
 }
 @Test void wrapperSurvivesNativeReturnPluginReset(){var ref=new AtomicReference<InteractionDialogPlugin>();var nativeMenu=new Resetting(ref);var wrapper=new CoopFleetInteractionDialogWrapper(nativeMenu,(d,i,o,c)->false);ref.set(wrapper);var dialog=api(InteractionDialogAPI.class,(m,a)->{if(m.equals("getPlugin"))return ref.get();if(m.equals("setPlugin"))ref.set((InteractionDialogPlugin)a[0]);return null;});wrapper.attachExisting(dialog);wrapper.backFromEngagement(null);assertSame(wrapper,ref.get());}
 @Test void wrapperSurvivesVictoryContinuePluginReset(){var ref=new AtomicReference<InteractionDialogPlugin>();var nativeMenu=new Resetting(ref);var wrapper=new CoopFleetInteractionDialogWrapper(nativeMenu,(d,i,o,c)->false);ref.set(wrapper);var dialog=api(InteractionDialogAPI.class,(m,a)->{if(m.equals("getPlugin"))return ref.get();if(m.equals("setPlugin"))ref.set((InteractionDialogPlugin)a[0]);return null;});wrapper.attachExisting(dialog);wrapper.optionSelected("继续",FleetInteractionDialogPluginImpl.OptionId.CONTINUE_FROM_VICTORY_TRIGGERS);assertSame(wrapper,ref.get());}
 @Test void nativeWinningPathSideSizeExpressionSurvivesNativeCleanup(){
  var oldF=Global.getFactory();var oldS=Global.getSector();var oldSettings=Global.getSettings();
  try{
   var fleet=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?api(FleetDataAPI.class,(n,b)->n.equals("getMembersListCopy")?List.of():null):null);
   Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?fleet:null));Global.setSettings(api(SettingsAPI.class,(m,a)->null));Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createCargo")?api(CargoAPI.class,(n,b)->null):null));
   var enemy=api(CampaignFleetAPI.class,(m,a)->null);
   var encounterFixture=new FleetEncounterContext();var raw=api(BattleAPI.class,(m,a)->m.equals("getPlayerSideSnapshot")?List.of(fleet):m.equals("getNonPlayerSideSnapshot")?List.of(enemy):null);encounterFixture.setBattle(raw);
   var size=new AtomicInteger(-1);
   var nativeMenu=new FleetInteractionDialogPluginImpl(){public Object getContext(){return encounterFixture;}public void optionSelected(String s,Object o){size.set(encounterFixture.getBattle().getPlayerSide().size());}};
   var wrapper=new CoopFleetInteractionDialogWrapper(nativeMenu,(d,i,o,c)->false);
   wrapper.optionSelected("继续",FleetInteractionDialogPluginImpl.OptionId.CONTINUE_FROM_VICTORY_TRIGGERS);
   assertEquals(1,size.get());assertSame(raw,encounterFixture.getBattle());assertNull(raw.getPlayerSide());
  }finally{Global.setFactory(oldF);Global.setSector(oldS);Global.setSettings(oldSettings);}
 }
}
