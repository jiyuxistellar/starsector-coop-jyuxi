package coop.rewards;
import com.fs.starfarer.api.Global;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DJRecoveryAndSelectTest {
 @Test void localRecoveryOwnershipSurvivesNativeUncombineAndServiceRecreation(){try(var r=new Rig()){
  var ship=ship();r.host.ships.add(ship);r.h.rememberLocalRecoveryFleet();r.host.ships.clear();r.host.snapshot.clear();
  var restored=new CoopSharedRewardService(r.hn,r.hs);assertEquals(r.hs.localPlayerId(),restored.recoveryOwnerFor(ship).playerId());
  restored.captureShips(List.of(ship),r.host.ships::addAll,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));var item=r.state().getJSONArray("items").getJSONObject(0);assertEquals(r.hs.localPlayerId(),item.getString("fixedOwner"));assertTrue(item.getBoolean("recoveryChoice"));
 }}
 @Test void guestRecoveryOwnershipAndOriginalMemberIdSurviveMirrorRegistryCleanup(){try(var r=new Rig()){
  var ship=ship();r.host.ships.add(ship);r.h.setRecoveryOwner(m->new CoopSharedRewardService.RecoveryOwner(r.gs.localPlayerId(),"original-guest-id"));r.h.rememberLocalRecoveryFleet();r.host.ships.clear();r.h.setRecoveryOwner(m->null);var owner=r.h.recoveryOwnerFor(ship);assertEquals(r.gs.localPlayerId(),owner.playerId());assertEquals("original-guest-id",owner.memberId());
 }}
 @Test void selectAllCoversEveryCargoPageAndClearReallyClears(){try(var r=new Rig()){
  var stacks=new ArrayList<com.fs.starfarer.api.campaign.CargoStackAPI>();for(int i=0;i<19;i++)stacks.add(stack("cargo"+i,2));r.h.captureCargo(loot(stacks),()->{},Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));var ui=new CoopD11BUPassDialogTest.Ui(r.host.sector);ui.use();r.h.tick();assertTrue(ui.options.containsKey("selectAll"));ui.click("selectAll");ui.click("clearAll");ui.click("selectAll");ui.click("submit");assertEquals(19,r.state().getJSONObject("claims").getJSONArray(r.hs.localPlayerId()).length());
 }}
 @Test void repairPoolSelectAllCannotClaimSomeoneElsesHull(){try(var r=new Rig()){
  var ship=ship();r.host.snapshot.add(ship);r.h.captureShips(List.of(ship),r.host.ships::addAll,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));
  var ui=new CoopD11BUPassDialogTest.Ui(r.host.sector);ui.use();r.h.tick();ui.click("selectAll");ui.click("submit");assertTrue(r.state().getBoolean("resolved"));assertEquals(r.hs.localPlayerId(),r.state().getJSONArray("awards").getJSONObject(0).getString("winner"));
 }}
}
