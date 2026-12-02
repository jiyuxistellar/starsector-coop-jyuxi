package coop.compat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.util.MutableValue;
import coop.net.*;
import coop.session.*;
import coop.rewards.CoopSharedRewardService;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static coop.compat.CoopD11ADRegressionTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11AFRewardHooksTest {
 static final class NativeMenu implements InteractionDialogPlugin {
  InteractionDialogAPI dialog;VisualPanelAPI visual;NativeMenu(InteractionDialogAPI d,VisualPanelAPI v){dialog=d;visual=v;}
  public void init(InteractionDialogAPI d){dialog=d;visual=d.getVisualPanel();}public void optionSelected(String t,Object o){}public void advance(float a){}public void optionMousedOver(String t,Object o){}public void backFromEngagement(EngagementResultAPI r){}public Object getContext(){return null;}public Map<String,com.fs.starfarer.api.campaign.rules.MemoryAPI> getMemoryMap(){return Map.of();}
 }
 @Test void nativeCachedVisualPanelIsInterceptedAndBothOriginalFieldsAreRestored(){var old=Global.getSector();try{
  var saved=new LinkedHashMap<String,Object>();var wallet=new MutableValue(0);var nativePickerCalls=new AtomicInteger();var dismissed=new AtomicInteger();
  var stack=api(CargoStackAPI.class,(m,a)->switch(m){case "getSize"->20f;case "getData","getDisplayName"->"supplies";case "getType"->CargoAPI.CargoItemType.RESOURCES;default->null;});var rows=new ArrayList<>(List.of(stack));
  var loot=api(CargoAPI.class,(m,a)->{if(m.equals("getCredits"))return wallet;if(m.equals("getStacksCopy"))return new ArrayList<>(rows);if(m.equals("clear"))rows.clear();return null;});
  var fleet=api(CampaignFleetAPI.class,(m,a)->m.equals("getCargo")?loot:null);Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?saved:m.equals("getPlayerFleet")?fleet:null));
  var visual=api(VisualPanelAPI.class,(m,a)->{if(m.equals("showLoot"))nativePickerCalls.incrementAndGet();return null;});var dialog=api(InteractionDialogAPI.class,(m,a)->m.equals("getVisualPanel")?visual:null);var menu=new NativeMenu(dialog,visual);
  var session=new CoopSessionState();session.startHost("主机");session.hostAcceptGuest(new CoopPlayerInfo("guest","客机"));session.hostAcceptHandshake();
  menu.init(CoopNativeRewardHooks.bind(menu,dialog));var boundDialog=menu.dialog;var boundVisual=menu.visual;
  var service=new CoopSharedRewardService(new CoopNetService(){@Override public CoopConnectionRole role(){return CoopConnectionRole.HOST;}},session);
  CoopNativeRewardHooks.run(menu,dialog,service,Set.of(session.localPlayerId(),"guest"),null,()->menu.visual.showLoot("战利品",loot,true,dismissed::incrementAndGet));
  assertSame(boundDialog,menu.dialog);assertSame(boundVisual,menu.visual);assertTrue(rows.isEmpty());assertEquals(0,nativePickerCalls.get());assertEquals(1,dismissed.get());assertTrue(saved.containsKey("coop.sharedRewardPools.v1"));
 }finally{Global.setSector(old);}}
}
