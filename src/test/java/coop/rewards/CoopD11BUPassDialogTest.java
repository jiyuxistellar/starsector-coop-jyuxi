package coop.rewards;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import coop.rewards.CoopRewardJson.ObjectValue;
import java.lang.reflect.Proxy;
import java.util.*;
import org.junit.jupiter.api.Test;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopD11BUPassDialogTest {
 static class Ui {
  boolean hiddenDialog; Object nativeChoice;
  InteractionDialogPlugin shown;final Map<Object,String> options=new LinkedHashMap<>();final Map<String,Object> keys=new LinkedHashMap<>();final List<String> text=new ArrayList<>();int opens,dismissals;
  final InteractionDialogAPI dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){
   case "getPlugin"->shown;case "setPlugin"->{shown=(InteractionDialogPlugin)a[0];yield null;}
   case "dismiss"->{shown=null;dismissals++;yield null;}
   case "getTextPanel"->api(TextPanelAPI.class,(n,b)->{if(n.equals("addPara"))text.add((String)b[0]);return null;});
   case "getOptionPanel"->api(OptionPanelAPI.class,(n,b)->{if(n.equals("hasOption"))return nativeChoice!=null&&nativeChoice.equals(b[0]);if(n.equals("clearOptions")){options.clear();keys.clear();}if(n.equals("addOption")){options.put(b[1].toString(),(String)b[0]);keys.put(b[1].toString(),b[1]);}return null;});default->null;});
  final CampaignUIAPI ui=api(CampaignUIAPI.class,(m,a)->switch(m){case "isShowingDialog"->hiddenDialog||shown!=null;case "getCurrentInteractionDialog"->shown==null?null:dialog;case "showInteractionDialog"->{shown=(InteractionDialogPlugin)a[0];opens++;shown.init(dialog);yield true;}default->null;});
  final SectorAPI sector;
  Ui(SectorAPI original){sector=(SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},(p,m,a)->m.getName().equals("getCampaignUI")?ui:m.invoke(original,a));}
  void use(){Global.setSector(sector);}
  void click(String key){assertTrue(keys.containsKey(key),"missing UI option "+key);shown.optionSelected(options.get(key),keys.get(key));}
  void pass(){click(options.containsKey("abandon")?"abandon":"later");}
 }
 static String capture(Rig r){r.h.captureCargo(loot(new ArrayList<>(List.of(stack("supplies",20)))),()->{},Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));return r.state().getString("id");}
 static void stateToGuest(Rig r){Global.setSector(r.guest.sector);r.g.handle(r.hn.sent.get(r.hn.sent.size()-1));}
 static void claimToHost(Rig r){Global.setSector(r.host.sector);r.h.handle(r.gn.sent.stream().filter(m->new ObjectValue(coop.net.CoopMessages.payload(m).requiredString("body")).getString("action").equals("CLAIM")).reduce((a,b)->b).orElseThrow());}
 @Test void guestPassIsASealedEmptyChoiceAndHostAloneWinsWithoutRoll(){try(var r=new Rig()){
  String id=capture(r);stateToGuest(r);var guest=new Ui(r.guest.sector);guest.use();r.g.tick();assertNotNull(guest.shown);guest.pass();claimToHost(r);
  assertTrue(r.state().getJSONObject("claims").has(r.gs.localPlayerId()));assertEquals(0,r.state().getJSONObject("claims").getJSONArray(r.gs.localPlayerId()).length());
  r.h.submitChoice(id,Set.of("cargo-0"));assertTrue(r.state().getBoolean("resolved"));var award=r.state().getJSONArray("awards").getJSONObject(0);assertEquals(r.hs.localPlayerId(),award.getString("winner"));assertFalse(award.getJSONObject("rolls").keys().hasNext());assertEquals(20,r.host.cargoItems.get("supplies"));assertTrue(r.guest.cargoItems.isEmpty());
 }}
 @Test void bothPassDiscardsStockAndDoesNotReopenEmptyResult(){try(var r=new Rig()){
  capture(r);stateToGuest(r);var guest=new Ui(r.guest.sector);guest.use();r.g.tick();guest.pass();claimToHost(r);
  var host=new Ui(r.host.sector);host.use();r.h.tick();assertNotNull(host.shown);host.pass();assertTrue(r.state().getBoolean("resolved"));assertEquals(0,r.state().getJSONArray("awards").length());
  host.use();r.h.tick();r.h.tick();assertNull(host.shown);assertEquals(1,host.opens);assertTrue(r.host.cargoItems.isEmpty());
  stateToGuest(r);guest.use();r.g.tick();r.g.tick();assertNull(guest.shown);assertEquals(1,guest.opens);assertTrue(r.guest.cargoItems.isEmpty());
 }}
 @Test void abandoningSelectedItemsRequiresExplicitConfirmation(){try(var r=new Rig()){
  capture(r);stateToGuest(r);var ui=new Ui(r.guest.sector);ui.use();r.g.tick();ui.click("cargo-0");ui.pass();assertTrue(ui.options.containsKey("confirmAbandon"));assertFalse(r.state().getJSONObject("claims").has(r.gs.localPlayerId()));ui.click("confirmAbandon");claimToHost(r);assertEquals(0,r.state().getJSONObject("claims").getJSONArray(r.gs.localPlayerId()).length());
 }}
 @Test void closingAnAlreadySubmittedChoiceKeepsItAndWaitsInBackground(){try(var r=new Rig()){
  String id=capture(r);stateToGuest(r);var ui=new Ui(r.guest.sector);ui.use();r.g.tick();ui.click("cargo-0");ui.click("submit");ui.click("later");claimToHost(r);
  assertEquals(Set.of("cargo-0"),CoopRewardCampaignLedger.strings(r.state().getJSONObject("claims").getJSONArray(r.gs.localPlayerId())));ui.use();r.g.tick();assertNull(ui.shown);assertEquals(1,ui.opens);
  Global.setSector(r.host.sector);r.h.submitChoice(id,Set.of());assertTrue(r.state().getBoolean("resolved"));stateToGuest(r);assertEquals(20,r.guest.cargoItems.get("supplies"));
 }}
 @Test void repeatedClickOnClosedPanelDoesNotDismissAnotherDialog(){try(var r=new Rig()){
  capture(r);var ui=new Ui(r.host.sector);ui.use();r.h.tick();var old=ui.shown;Object abandon=ui.keys.get("abandon");ui.pass();int count=ui.dismissals;old.optionSelected("再次放弃",abandon);assertEquals(count,ui.dismissals);
 }}
 @Test void submittingAnEmptySelectionAsLastPlayerAlsoClosesDiscardedPool(){try(var r=new Rig()){
  capture(r);stateToGuest(r);var guest=new Ui(r.guest.sector);guest.use();r.g.tick();guest.pass();claimToHost(r);
  var host=new Ui(r.host.sector);host.use();r.h.tick();host.click("submit");assertTrue(r.state().getBoolean("resolved"));assertEquals(0,r.state().getJSONArray("awards").length());assertNull(host.shown);
 }}
}
