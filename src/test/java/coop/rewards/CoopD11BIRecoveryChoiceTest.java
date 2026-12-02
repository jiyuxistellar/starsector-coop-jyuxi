package coop.rewards;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11BIRecoveryChoiceTest {
 static void capture(CoopSharedRewardServiceTest.Rig r){
  r.h.setRecoveryOwner(m->new CoopSharedRewardService.RecoveryOwner(r.gs.localPlayerId(),"guest-original"));
  r.h.captureShips(List.of(CoopSharedRewardServiceTest.ship()),r.host.ships::addAll,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));
 }
 @Test void ownerChoosesInsteadOfBeingAutomaticallyRestored(){try(var r=new CoopSharedRewardServiceTest.Rig()){
  capture(r);assertFalse(r.state().getBoolean("resolved"));assertTrue(r.state().getJSONObject("claims").has(r.hs.localPlayerId()));assertTrue(r.host.ships.isEmpty());
 }}
 @Test void ownerCanAbandonRecovery(){try(var r=new CoopSharedRewardServiceTest.Rig()){
  capture(r);r.claim(r.gs.localPlayerId(),r.state().getString("id"),Set.of());assertTrue(r.state().getBoolean("resolved"));assertEquals(0,r.state().getJSONArray("awards").length());
 }}
 @Test void anotherPlayerCannotClaimOwnersShip(){try(var r=new CoopSharedRewardServiceTest.Rig()){
  capture(r);assertThrows(IllegalArgumentException.class,()->r.claim(r.hs.localPlayerId(),r.state().getString("id"),Set.of("ship-captured-ship")));
 }}
 @Test void ownerSelectionIsDurableAndHasNoRoll(){try(var r=new CoopSharedRewardServiceTest.Rig()){
  capture(r);String id=r.state().getString("id");Global.setSector(r.guest.sector);r.g.handle(r.hn.sent.get(r.hn.sent.size()-1));r.g.submitChoice(id,Set.of("ship-captured-ship"));assertTrue(r.guest.saved.containsKey("coop.sharedRewardPendingClaims.v1"));
  r.claim(r.gs.localPlayerId(),id,Set.of("ship-captured-ship"));var p=r.state();var a=p.getJSONArray("awards").getJSONObject(0);assertEquals(r.gs.localPlayerId(),a.getString("winner"));assertFalse(a.getJSONObject("rolls").keys().hasNext());assertEquals("guest-original",p.getJSONArray("items").getJSONObject(0).getString("memberId"));
 }}
 @Test void ownRecoveryOptionAppearsForGuestIncludingSoloRewardParticipant(){
  for(boolean solo:List.of(false,true))try(var r=new CoopSharedRewardServiceTest.Rig()){
   r.h.setRecoveryOwner(m->new CoopSharedRewardService.RecoveryOwner(r.gs.localPlayerId(),"guest-original"));r.h.captureShips(List.of(CoopSharedRewardServiceTest.ship()),r.host.ships::addAll,solo?Set.of(r.gs.localPlayerId()):Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));
   Global.setSector(r.guest.sector);r.g.handle(r.hn.sent.get(r.hn.sent.size()-1));var labels=new ArrayList<String>();var paragraphs=new ArrayList<String>();InteractionDialogPlugin[] shown={null};
   var options=CoopSharedRewardServiceTest.api(OptionPanelAPI.class,(m,a)->{if(m.equals("addOption"))labels.add((String)a[0]);return null;});var text=CoopSharedRewardServiceTest.api(TextPanelAPI.class,(m,a)->{if(m.equals("addPara"))paragraphs.add((String)a[0]);return null;});
   var dialog=CoopSharedRewardServiceTest.api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->shown[0];case "getOptionPanel"->options;case "getTextPanel"->text;default->null;});
   var ui=CoopSharedRewardServiceTest.api(CampaignUIAPI.class,(m,a)->switch(m){case "getCurrentInteractionDialog"->shown[0]==null?null:dialog;case "showInteractionDialog"->{shown[0]=(InteractionDialogPlugin)a[0];shown[0].init(dialog);yield true;}default->null;});
   var sector=(SectorAPI)java.lang.reflect.Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},(p,m,a)->m.getName().equals("getCampaignUI")?ui:m.invoke(r.guest.sector,a));
   Global.setSector(sector);r.g.tick();assertNotNull(shown[0]);assertTrue(paragraphs.contains("友方舰队维修抢救池"));assertTrue(labels.stream().anyMatch(l->l.contains("恢复本人战损舰船")),labels.toString());
  }
 }
 @Test void combinedSnapshotCannotSilentlyRecoverAGuestShipAsAHostAsset(){try(var r=new CoopSharedRewardServiceTest.Rig()){
  var ship=CoopSharedRewardServiceTest.ship();r.host.snapshot.add(ship);r.h.setRecoveryOwner(m->new CoopSharedRewardService.RecoveryOwner(r.gs.localPlayerId(),"guest-original"));r.h.captureShips(List.of(ship),r.host.ships::addAll,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));assertFalse(r.state().getBoolean("resolved"));assertTrue(r.host.ships.isEmpty());
 }}
}
